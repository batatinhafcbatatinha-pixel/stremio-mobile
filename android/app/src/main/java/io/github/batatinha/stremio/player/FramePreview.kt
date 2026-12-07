package io.github.batatinha.stremio.player

import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.withContext

/**
 * Frames for the seek bar preview, decoded on the phone with the hardware
 * decoder (MediaExtractor + MediaCodec) from the same URL mpv plays, read in
 * small cached blocks (HttpSource). While the finger moves it shows the key
 * frame at or before the time (one sample read, ~0.1-0.25 s); when it stops,
 * the exact frame. Ported from the WebView app's Thumbnails.kt.
 *
 * One video at a time; anything it cannot decode (HLS, no video track) marks
 * the video as failed and the bar shows only the time.
 */
class FramePreview(private val url: String) {
    class Frame(val bitmap: Bitmap, val atSeconds: Double)

    private val source = HttpSource(url)
    private var extractor: MediaExtractor? = null
    private var codec: MediaCodec? = null
    private var durationUs = -1L
    @Volatile var failed = false
        private set

    // Key frames already decoded, by time: the grid's and the ones the finger visited.
    private val keyFrames = java.util.TreeMap<Double, Frame>()
    @Volatile private var gridStep = 0.0

    /** While the user scrubs the grid waits, so their frame is decoded next. */
    @Volatile var scrubbing = false

    /** The decoded key frame nearest [seconds] (the one before it when close enough), without decoding. */
    fun cached(seconds: Double): Frame? = synchronized(keyFrames) {
        val window = maxOf(MAX_GOP_SECONDS, gridStep)
        val before = keyFrames.floorEntry(seconds)?.value?.takeIf { seconds - it.atSeconds < window }
        val after = keyFrames.ceilingEntry(seconds)?.value?.takeIf { it.atSeconds - seconds < window }
        when {
            before == null -> after
            after == null -> before
            seconds - before.atSeconds <= MAX_GOP_SECONDS -> before
            else -> if (seconds - before.atSeconds <= after.atSeconds - seconds) before else after
        }
    }

    /**
     * Decodes key frames across the whole video in the background, nearest to
     * [fromSeconds] first, so the bar has a frame for any point at once. At
     * most [MAX_GRID] frames (~16 MB); call it on unmetered networks only.
     */
    suspend fun prefetchGrid(durationSeconds: Double, fromSeconds: Double) {
        if (failed || durationSeconds <= 0) return
        val step = maxOf(MIN_GRID_STEP, durationSeconds / MAX_GRID)
        gridStep = step
        val points = (0 until (durationSeconds / step).toInt())
            .map { it * step + step / 2 }
            .sortedBy { kotlin.math.abs(it - fromSeconds) }
        for (at in points) {
            while (scrubbing) kotlinx.coroutines.delay(200)
            if (failed) return
            val near = synchronized(keyFrames) {
                keyFrames.floorEntry(at + step / 2)?.value?.takeIf { it.atSeconds > at - step / 2 }
            }
            if (near == null) frame(at, exact = false)
        }
        Log.d(TAG, "grid done: ${keyFrames.size} frames, every ${step.toInt()} s")
    }

    /** The frame at [seconds]: exact, or the key frame before it (fast). Null when busy or failed. */
    suspend fun frame(seconds: Double, exact: Boolean): Frame? {
        if (failed) return null
        return withContext(decoderThread) {
            try {
                val started = SystemClock.uptimeMillis()
                decode((seconds * 1_000_000).toLong(), !exact).also {
                    Log.d(TAG, "at=$seconds exact=$exact -> ${it?.atSeconds} in ${SystemClock.uptimeMillis() - started} ms")
                    if (it != null && !exact) synchronized(keyFrames) {
                        keyFrames[it.atSeconds] = it
                        if (keyFrames.size > MAX_GRID + MAX_VISITED) keyFrames.pollFirstEntry()
                    }
                }
            } catch (error: Throwable) {
                Log.w(TAG, "preview off for this video: $error")
                failed = true
                release()
                null
            }
        }
    }

    private fun open() {
        if (codec != null) return
        val ex = MediaExtractor()
        ex.setDataSource(source)
        val index = (0 until ex.trackCount).firstOrNull {
            ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
        } ?: run { ex.release(); throw IllegalStateException("no video track") }
        ex.selectTrack(index)
        val format = ex.getTrackFormat(index)
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        // As fast as the hardware goes, not at playback speed.
        format.setInteger(MediaFormat.KEY_OPERATING_RATE, Short.MAX_VALUE.toInt())
        format.setInteger(MediaFormat.KEY_PRIORITY, 1)
        val c = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        c.configure(format, null, null, 0)
        c.start()
        extractor = ex
        codec = c
        durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else -1L
    }

    private fun decode(atUs: Long, keyOnly: Boolean): Frame? {
        open()
        val deadline = SystemClock.uptimeMillis() + if (keyOnly) KEY_TIMEOUT_MS else EXACT_TIMEOUT_MS
        val ex = extractor!!
        val c = codec!!
        ex.seekTo(atUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        c.flush()
        val landed = ex.sampleTime
        if (landed < 0 || landed > atUs + HALF_FRAME_US) {
            Log.d(TAG, "seek to $atUs landed at $landed")
            return null
        }
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var fed = 0
        while (SystemClock.uptimeMillis() < deadline) {
            var progressed = false
            while (!inputDone) {
                val inIndex = c.dequeueInputBuffer(0)
                if (inIndex < 0) break
                progressed = true
                val buffer = c.getInputBuffer(inIndex)!!
                val size = ex.readSampleData(buffer, 0)
                // A key frame alone: end the stream after it so the decoder hands it out at once.
                if (size < 0 || keyOnly && fed >= 1) {
                    c.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    inputDone = true
                } else {
                    val time = ex.sampleTime
                    // Frames before the wanted one are decoded but never drawn.
                    val skip = !keyOnly && Build.VERSION.SDK_INT >= 34 && time < atUs - SKIP_MARGIN_US
                    c.queueInputBuffer(inIndex, 0, size, time, if (skip) MediaCodec.BUFFER_FLAG_DECODE_ONLY else 0)
                    ex.advance()
                    fed++
                }
            }
            while (true) {
                val outIndex = c.dequeueOutputBuffer(info, if (progressed) 0 else 1_000)
                if (outIndex < 0) break
                progressed = true
                val pts = info.presentationTimeUs
                if (info.size > 0 && (keyOnly || pts >= atUs - HALF_FRAME_US)) {
                    val bitmap = c.getOutputImage(outIndex)?.use { toBitmap(it, WIDTH) }
                    c.releaseOutputBuffer(outIndex, false)
                    c.flush()
                    return bitmap?.let { Frame(it, pts / 1_000_000.0) }
                }
                c.releaseOutputBuffer(outIndex, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                    c.flush()
                    return null
                }
            }
        }
        c.flush()
        return null
    }

    fun release() {
        val c = codec
        val ex = extractor
        codec = null
        extractor = null
        Thread {
            try { c?.stop() } catch (_: Throwable) {}
            try { c?.release() } catch (_: Throwable) {}
            try { ex?.release() } catch (_: Throwable) {}
            source.close()
        }.start()
    }

    private companion object {
        const val TAG = "StremioPreview"
        // Small (RGB 565): the grid keeps hundreds of them.
        const val WIDTH = 256
        const val KEY_TIMEOUT_MS = 6_000L
        const val EXACT_TIMEOUT_MS = 6_000L
        const val MAX_GOP_SECONDS = 12.0
        const val MAX_GRID = 240
        const val MAX_VISITED = 60
        const val MIN_GRID_STEP = 10.0
        const val HALF_FRAME_US = 21_000L
        const val SKIP_MARGIN_US = 200_000L

        /** One thread: MediaCodec calls of one decoder must not overlap. */
        @OptIn(ExperimentalCoroutinesApi::class)
        val decoderThread = Dispatchers.IO.limitedParallelism(1)

        /** YUV_420_888 → a small bitmap, scaled while converting (nearest pixel). */
        fun toBitmap(image: Image, width: Int): Bitmap? {
            if (image.format != ImageFormat.YUV_420_888) return null
            val crop = image.cropRect
            val srcW = crop.width()
            val srcH = crop.height()
            if (srcW <= 0 || srcH <= 0) return null
            val dstW = minOf(width, srcW)
            val dstH = maxOf(1, (srcH.toLong() * dstW / srcW).toInt())
            val (yPlane, uPlane, vPlane) = image.planes
            val y = yPlane.buffer
            val u = uPlane.buffer
            val v = vPlane.buffer
            val yRow = yPlane.rowStride
            val yPix = yPlane.pixelStride
            val uvRow = uPlane.rowStride
            val uvPix = uPlane.pixelStride
            val pixels = IntArray(dstW * dstH)
            for (dy in 0 until dstH) {
                val sy = crop.top + dy * srcH / dstH
                val yBase = sy * yRow
                val uvBase = (sy / 2) * uvRow
                for (dx in 0 until dstW) {
                    val sx = crop.left + dx * srcW / dstW
                    val luma = (y.get(yBase + sx * yPix).toInt() and 0xff) - 16
                    val uvIndex = uvBase + (sx / 2) * uvPix
                    val cb = (u.get(uvIndex).toInt() and 0xff) - 128
                    val cr = (v.get(uvIndex).toInt() and 0xff) - 128
                    val l = 1192 * maxOf(luma, 0)
                    val r = ((l + 1634 * cr) shr 10).coerceIn(0, 255)
                    val g = ((l - 833 * cr - 400 * cb) shr 10).coerceIn(0, 255)
                    val b = ((l + 2066 * cb) shr 10).coerceIn(0, 255)
                    pixels[dy * dstW + dx] = (0xff shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
            return Bitmap.createBitmap(pixels, dstW, dstH, Bitmap.Config.RGB_565)
        }
    }
}
