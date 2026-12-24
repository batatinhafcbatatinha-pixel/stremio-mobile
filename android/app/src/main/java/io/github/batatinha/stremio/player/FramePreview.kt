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
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.ByteBuffer

/**
 * Frames for the seek bar preview, decoded on the phone with the hardware
 * decoder from the same URL mpv plays (the phone's streaming server has no
 * ffmpeg, so the web player's /thumb.jpg does not exist here).
 *
 * The slow part is the network, not the decoder: a remote file (debrid, a
 * torrent's pieces) takes seconds per jump. So several readers, each its own
 * MediaExtractor over one shared block cache (HttpSource), fetch key frames
 * at the same time, and one decoder turns them into small bitmaps. Reader 0
 * is kept for the finger; the others fill a grid across the whole video in
 * the background, so the bar has a nearby frame for any point.
 *
 * Anything it cannot read (HLS, no video track) marks the video as failed and
 * the bar shows only the time.
 */
class FramePreview(
    private val url: String,
    private val store: ThumbStore? = null,
    /** A torrent: no read-ahead or retries, and reads are dropped when the finger lifts ([cancelReads]). */
    private val lean: Boolean = false,
) {
    class Frame(val bitmap: Bitmap, val atSeconds: Double)

    private class Sample(val data: ByteBuffer, val timeUs: Long)

    private val source = HttpSource(url, lean)

    // When reads were last dropped on purpose: errors from them are not the video's fault.
    @Volatile private var cancelledAt = 0L

    /**
     * Drops the reads in flight. Over a torrent each one makes the swarm fetch
     * pieces far from where the film plays; once the finger lifts they only
     * compete with it.
     */
    fun cancelReads() {
        cancelledAt = SystemClock.uptimeMillis()
        source.cancel()
    }
    @Volatile private var format: MediaFormat? = null
    // Two decoders on two threads: key frames (all in memory, a few ms each)
    // never wait behind an exact frame, which reads the network as it decodes.
    private val keyCodec = Codec()
    private val exactCodec = Codec()
    private val readers = Array(READERS) { Reader() }
    private val finger get() = readers[FINGER]
    @Volatile var failed = false
        private set

    // Key frames already decoded, by time: the grid's and the ones the finger visited.
    private val keyFrames = java.util.TreeMap<Double, Frame>()
    @Volatile private var gridStep = 0.0

    /** While the user scrubs, the grid readers pause so the finger's frame goes first. */
    @Volatile var scrubbing = false

    // X-Ray's frame goes first too: the grid waits while one is being read.
    @Volatile private var stills = 0

    /** The decoded key frame for [seconds] without decoding: the one before it (same shot), else the nearest. */
    fun cached(seconds: Double): Frame? = synchronized(keyFrames) {
        val before = keyFrames.floorEntry(seconds)?.value
        if (before != null && seconds - before.atSeconds <= MAX_GOP_SECONDS) return before
        val after = keyFrames.ceilingEntry(seconds)?.value
        listOfNotNull(before, after)
            .minByOrNull { kotlin.math.abs(it.atSeconds - seconds) }
            ?.takeIf { kotlin.math.abs(it.atSeconds - seconds) <= maxOf(NEAREST_SECONDS, gridStep) }
    }

    /** The key frame of the shot at [seconds], if decoded: for the strip, where a far one would mislead. */
    fun scene(seconds: Double): Frame? = synchronized(keyFrames) {
        keyFrames.floorEntry(seconds + 0.05)?.value?.takeIf { seconds - it.atSeconds <= MAX_GOP_SECONDS }
    }

    /**
     * Key frames across the whole video, nearest to [fromSeconds] first, by
     * the background readers in parallel. At most [MAX_GRID] (~16 MB).
     */
    suspend fun prefetchGrid(durationSeconds: Double, fromSeconds: Double) {
        if (failed || durationSeconds <= 0) return
        val step = maxOf(MIN_GRID_STEP, durationSeconds / MAX_GRID)
        gridStep = step
        val points = Channel<Double>(Channel.UNLIMITED)
        (0 until (durationSeconds / step).toInt())
            .map { it * step + step / 2 }
            .sortedBy { kotlin.math.abs(it - fromSeconds) }
            .forEach { points.trySend(it) }
        points.close()
        val started = SystemClock.uptimeMillis()
        coroutineScope {
            for (r in FIRST_GRID until READERS) launch(Dispatchers.IO) {
                for (at in points) {
                    while (scrubbing || stills > 0) delay(150)
                    if (failed) return@launch
                    val near = synchronized(keyFrames) {
                        keyFrames.floorEntry(at + step / 2)?.value?.takeIf { it.atSeconds > at - step / 2 }
                    }
                    if (near == null) keyFrame(readers[r], at, GRID_TIMEOUT_MS)
                }
            }
        }
        Log.d(TAG, "grid done: ${keyFrames.size} frames, every ${step.toInt()} s, in ${(SystemClock.uptimeMillis() - started) / 1000} s")
    }

    /** The frame at [seconds]: exact, or the key frame before it (fast). Null when it could not be read in time. */
    suspend fun frame(seconds: Double, exact: Boolean): Frame? {
        if (failed) return null
        return if (exact) exactFrame(seconds) else keyFrame(finger, seconds, KEY_TIMEOUT_MS)
    }

    private suspend fun keyFrame(reader: Reader, seconds: Double, timeoutMs: Long): Frame? {
        val started = SystemClock.uptimeMillis()
        val frame = try {
            val sample = withTimeoutOrNull(timeoutMs) {
                withContext(Dispatchers.IO) { reader.keySample((seconds * 1_000_000).toLong()) }
            } ?: run {
                Log.w(TAG, "key at=${seconds.toInt()}: no frame in $timeoutMs ms")
                // The read goes on in its thread: over a torrent, drop it.
                if (lean) cancelReads()
                return null
            }
            val read = SystemClock.uptimeMillis() - started
            withContext(decoderThread) { decodeOne(sample) }?.also {
                Log.d(TAG, "key at=${seconds.toInt()}: read $read ms, ${sample.data.limit() / 1024} KB, decode ${SystemClock.uptimeMillis() - started - read} ms")
            }
        } catch (error: Throwable) {
            fail(error)
            null
        }
        Log.d(TAG, "key at=${seconds.toInt()} -> ${frame?.atSeconds?.toInt()} in ${SystemClock.uptimeMillis() - started} ms")
        if (frame != null) failures.set(0)
        if (frame != null) {
            remember(frame)
            store?.save(frame)
        }
        return frame
    }

    /**
     * A frame at [seconds] big enough to find faces in (X-Ray). Not exact: the
     * shot's key frame before it, one sample to read and decode (fast; a cut
     * always starts a key frame, so it is the same shot). Exact: decoded up
     * to the very frame, which can take a while over the network.
     */
    suspend fun still(seconds: Double, exact: Boolean): Bitmap? {
        if (failed) return null
        val started = SystemClock.uptimeMillis()
        stills++
        val bitmap = try {
            withTimeoutOrNull(STILL_TIMEOUT_MS) {
                val atUs = (seconds * 1_000_000).toLong()
                if (exact) readers[EXACT].lock.withLock {
                    withContext(exactThread) {
                        val job = coroutineContext[kotlinx.coroutines.Job]
                        decodeExact(readers[EXACT], atUs, STILL_WIDTH, STILL_TIMEOUT_MS) { job?.isActive != false }?.bitmap
                    }
                } else {
                    val sample = withContext(Dispatchers.IO) { readers[STILL].keySample(atUs) }
                    sample?.let { withContext(decoderThread) { decodeOne(it, STILL_WIDTH)?.bitmap } }
                }
            }
        } catch (error: Throwable) {
            if (error is kotlinx.coroutines.CancellationException) throw error
            Log.w(TAG, "still: $error")
            null
        } finally {
            stills--
        }
        Log.d(TAG, "still at=${seconds.toInt()} exact=$exact: ${if (bitmap != null) "${bitmap.width}px" else "none"} in ${SystemClock.uptimeMillis() - started} ms")
        return bitmap
    }

    private suspend fun exactFrame(seconds: Double): Frame? = try {
        withTimeoutOrNull(EXACT_TIMEOUT_MS) {
            readers[EXACT].lock.withLock {
                withContext(exactThread) {
                    val job = coroutineContext[kotlinx.coroutines.Job]
                    decodeExact(readers[EXACT], (seconds * 1_000_000).toLong()) { job?.isActive != false }
                }
            }
        }
    } catch (error: Throwable) {
        fail(error)
        null
    }

    private fun remember(frame: Frame) = synchronized(keyFrames) {
        keyFrames[frame.atSeconds] = frame
        if (keyFrames.size > MAX_GRID + MAX_VISITED) keyFrames.pollFirstEntry()
    }

    /**
     * Every reader opens the file now (the first one reads the index, the rest
     * find it in memory), so the finger's first frame does not pay for it.
     */
    suspend fun warmUp() = withContext(Dispatchers.IO) {
        if (failed) return@withContext
        try {
            finger.lock.withLock { finger.open() }
            coroutineScope { readers.drop(1).forEach { r -> launch { r.lock.withLock { r.open() } } } }
        } catch (error: Throwable) {
            fail(error)
        }
    }

    /** Thumbnails saved by an earlier viewing of this video: the bar has them at once. */
    suspend fun loadSaved() {
        val saved = store?.load() ?: return
        saved.forEach(::remember)
        if (saved.isNotEmpty()) Log.d(TAG, "${saved.size} saved frames")
    }

    private val failures = java.util.concurrent.atomic.AtomicInteger()

    /** Off for this video only after several reads in a row failed (as the web player does). */
    private fun fail(error: Throwable) {
        if (error is kotlinx.coroutines.CancellationException) throw error
        if (SystemClock.uptimeMillis() - cancelledAt < CANCEL_GRACE_MS) return
        val count = failures.incrementAndGet()
        Log.w(TAG, "read failed ($count in a row): $error")
        if (count >= MAX_FAILURES && !failed) {
            Log.w(TAG, "preview off for this video")
            failed = true
            release()
        }
    }

    /** One MediaExtractor over the shared blocks; one caller at a time. */
    private inner class Reader {
        val lock = Mutex()
        private var extractor: MediaExtractor? = null
        private var buffer: ByteBuffer? = null

        fun open(): MediaExtractor {
            extractor?.let { return it }
            val ex = MediaExtractor()
            source.pinning { ex.setDataSource(source) }
            val index = (0 until ex.trackCount).firstOrNull {
                ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            } ?: run { ex.release(); throw IllegalStateException("no video track") }
            ex.selectTrack(index)
            if (format == null) format = ex.getTrackFormat(index)
            extractor = ex
            return ex
        }

        /** The key frame at or before [atUs], as read from the file. */
        suspend fun keySample(atUs: Long): Sample? = lock.withLock {
            val ex = open()
            ex.seekTo(atUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val time = ex.sampleTime
            if (time < 0) return@withLock null
            val size = ex.sampleSize.takeIf { it > 0 }?.toInt() ?: MAX_SAMPLE
            val buf = buffer?.takeIf { it.capacity() >= size }
                ?: ByteBuffer.allocateDirect(maxOf(size, 512 * 1024)).also { buffer = it }
            buf.clear()
            val read = ex.readSampleData(buf, 0)
            if (read <= 0) return@withLock null
            // A copy: the reader's buffer is reused by its next jump.
            buf.position(0)
            buf.limit(read)
            val copy = ByteBuffer.allocateDirect(read)
            copy.put(buf)
            copy.flip()
            Sample(copy, time)
        }

        fun release() {
            try { extractor?.release() } catch (_: Throwable) {}
            extractor = null
        }
    }

    private inner class Codec {
        private var codec: MediaCodec? = null

        fun open(): MediaCodec {
            codec?.let { return it }
            val f = format ?: error("no video format yet")
            f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            // As fast as the hardware goes, not at playback speed.
            f.setInteger(MediaFormat.KEY_OPERATING_RATE, Short.MAX_VALUE.toInt())
            f.setInteger(MediaFormat.KEY_PRIORITY, 1)
            val c = MediaCodec.createDecoderByType(f.getString(MediaFormat.KEY_MIME)!!)
            c.configure(f, null, null, 0)
            c.start()
            codec = c
            return c
        }

        fun release() {
            val c = codec ?: return
            codec = null
            try { c.stop() } catch (_: Throwable) {}
            try { c.release() } catch (_: Throwable) {}
        }
    }

    /** A key frame alone, then end of stream: the decoder hands it out at once. */
    private fun decodeOne(sample: Sample, width: Int = WIDTH): Frame? {
        val c = keyCodec.open()
        c.flush()
        val deadline = SystemClock.uptimeMillis() + DECODE_TIMEOUT_MS
        val info = MediaCodec.BufferInfo()
        var fed = 0
        while (SystemClock.uptimeMillis() < deadline) {
            if (fed < 2) {
                val inIndex = c.dequeueInputBuffer(1_000)
                if (inIndex >= 0) {
                    if (fed == 0) {
                        val input = c.getInputBuffer(inIndex)!!
                        input.clear()
                        sample.data.rewind()
                        input.put(sample.data)
                        c.queueInputBuffer(inIndex, 0, sample.data.limit(), sample.timeUs, 0)
                    } else {
                        c.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    }
                    fed++
                }
            }
            val outIndex = c.dequeueOutputBuffer(info, 2_000)
            if (outIndex < 0) continue
            if (info.size > 0) {
                val image = c.getOutputImage(outIndex)
                if (image == null) Log.w(TAG, "decoder gave no image (${c.outputFormat})")
                val bitmap = image?.use { toBitmap(it, width) }
                c.releaseOutputBuffer(outIndex, false)
                c.flush()
                return bitmap?.let { Frame(it, sample.timeUs / 1_000_000.0) }
            }
            c.releaseOutputBuffer(outIndex, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
        }
        c.flush()
        return null
    }

    /** From the key frame before [atUs] up to the frame at it. */
    private fun decodeExact(reader: Reader, atUs: Long, width: Int = WIDTH, timeoutMs: Long = EXACT_TIMEOUT_MS, alive: () -> Boolean): Frame? {
        val ex = reader.open()
        val c = exactCodec.open()
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        ex.seekTo(atUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        c.flush()
        if (ex.sampleTime < 0) return null
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        // Stops between samples when its caller gave up (the finger moved on, X-Ray closed).
        while (SystemClock.uptimeMillis() < deadline && alive()) {
            while (!inputDone) {
                val inIndex = c.dequeueInputBuffer(0)
                if (inIndex < 0) break
                val size = ex.readSampleData(c.getInputBuffer(inIndex)!!, 0)
                if (size < 0) {
                    c.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    inputDone = true
                } else {
                    val time = ex.sampleTime
                    // Frames before the wanted one are decoded but never drawn.
                    val skip = Build.VERSION.SDK_INT >= 34 && time < atUs - SKIP_MARGIN_US
                    c.queueInputBuffer(inIndex, 0, size, time, if (skip) MediaCodec.BUFFER_FLAG_DECODE_ONLY else 0)
                    ex.advance()
                    if (time >= atUs) {
                        // Nothing past the wanted frame is needed.
                        val eos = c.dequeueInputBuffer(1_000)
                        if (eos >= 0) c.queueInputBuffer(eos, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    }
                }
            }
            val outIndex = c.dequeueOutputBuffer(info, 2_000)
            if (outIndex < 0) continue
            val pts = info.presentationTimeUs
            if (info.size > 0 && pts >= atUs - HALF_FRAME_US) {
                val bitmap = c.getOutputImage(outIndex)?.use { toBitmap(it, width) }
                c.releaseOutputBuffer(outIndex, false)
                c.flush()
                return bitmap?.let { Frame(it, pts / 1_000_000.0) }
            }
            c.releaseOutputBuffer(outIndex, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
        }
        c.flush()
        return null
    }

    fun release() {
        val all = readers.toList()
        Thread {
            keyCodec.release()
            exactCodec.release()
            all.forEach { it.release() }
            source.close()
        }.start()
    }

    private companion object {
        const val TAG = "StremioPreview"
        // One reader for the finger, one for X-Ray's frame, one for exact frames, the rest for the grid.
        const val FINGER = 0
        const val STILL = 1
        const val EXACT = 2
        const val FIRST_GRID = 3
        const val READERS = 8
        const val MAX_FAILURES = 3
        // Errors this soon after cancelReads come from the dropped reads.
        const val CANCEL_GRACE_MS = 3_000L
        // Small (RGB 565): the grid keeps hundreds of them.
        const val WIDTH = 256
        const val KEY_TIMEOUT_MS = 8_000L
        const val GRID_TIMEOUT_MS = 20_000L
        const val EXACT_TIMEOUT_MS = 8_000L
        const val STILL_TIMEOUT_MS = 15_000L
        const val STILL_WIDTH = 1280
        const val DECODE_TIMEOUT_MS = 1_500L
        const val MAX_GOP_SECONDS = 12.0
        // While a frame loads, one this far away still says where you are (as the web player does).
        const val NEAREST_SECONDS = 60.0
        const val MAX_GRID = 240
        const val MAX_VISITED = 60
        const val MIN_GRID_STEP = 10.0
        const val MAX_SAMPLE = 4 * 1024 * 1024
        const val HALF_FRAME_US = 21_000L
        // ImageFormat.YCBCR_P010 (API 31); by value, so older SDK levels still build.
        const val YCBCR_P010 = 0x36
        const val SKIP_MARGIN_US = 200_000L

        /** One thread: MediaCodec calls of one decoder must not overlap. */
        @OptIn(ExperimentalCoroutinesApi::class)
        val decoderThread = Dispatchers.IO.limitedParallelism(1)
        @OptIn(ExperimentalCoroutinesApi::class)
        val exactThread = Dispatchers.IO.limitedParallelism(1)

        /**
         * YUV → a small bitmap, scaled while converting (nearest pixel). 8-bit
         * YUV_420_888, or the 10-bit P010 that HEVC Main10 / HDR (most 4K
         * remuxes) decodes to: 16-bit little-endian samples with the value in
         * the top bits, so the high byte is the 8-bit value.
         */
        fun toBitmap(image: Image, width: Int): Bitmap? {
            val high = when (image.format) {
                ImageFormat.YUV_420_888 -> 0
                YCBCR_P010 -> 1
                else -> {
                    Log.w(TAG, "frame format ${image.format} not supported")
                    return null
                }
            }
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
                    val luma = (y.get(yBase + sx * yPix + high).toInt() and 0xff) - 16
                    val uvIndex = uvBase + (sx / 2) * uvPix
                    val cb = (u.get(uvIndex + high).toInt() and 0xff) - 128
                    val cr = (v.get(uvIndex + high).toInt() and 0xff) - 128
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
