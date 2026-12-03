package io.github.batatinha.stremio

import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * Seek bar preview frames decoded on the phone, so the Web UI's
 * `thumb.jpg?at=` requests are answered here instead of by a new FFmpeg on
 * the streaming server, which reads the video's index again for every frame.
 *
 * Each video keeps two open decoders (MediaExtractor + hardware MediaCodec):
 * one for the frame under the user's finger, one for the background grid
 * (`grid=1`). A grid request decodes only the key frame at or before the
 * time, which reads one sample over the network; the user's frame is exact.
 * `X-Frame-At` says which time the frame shows. Anything this cannot decode
 * returns null and goes to the streaming server as before.
 */
class Thumbnails(private val metered: () -> Boolean) {
    private class Frame(val jpeg: ByteArray, val atUs: Long)

    private class Decoder(private val source: HttpSource) {
        private var extractor: MediaExtractor? = null
        private var codec: MediaCodec? = null
        private var track = -1
        private var durationUs = -1L
        // Where the decoder stands, to go on forward instead of seeking again.
        private var lastPts = Long.MIN_VALUE
        var lastUse = SystemClock.uptimeMillis()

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
            format.setInteger(MediaFormat.KEY_PRIORITY, 0)
            val c = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            c.configure(format, null, null, 0)
            c.start()
            extractor = ex
            codec = c
            track = index
            durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else -1L
        }

        @Synchronized
        fun frame(atUs: Long, keyOnly: Boolean, next: Boolean, width: Int, timeoutMs: Long): Frame? {
            lastUse = SystemClock.uptimeMillis()
            open()
            // Counted from here: opening reads the video's index once, slowly.
            val deadline = SystemClock.uptimeMillis() + timeoutMs
            val ex = extractor!!
            val c = codec!!
            ex.seekTo(atUs, if (next) MediaExtractor.SEEK_TO_NEXT_SYNC else MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            c.flush()
            // The page trusts what this says about key frames (none between the
            // answer and the time), so a seek that landed oddly, as a failed
            // read does, is "busy", never a frame or the end.
            val landed = ex.sampleTime
            if (next && landed < 0) {
                return if (durationUs > 0 && atUs >= durationUs - MAX_GOP_US) END else null
            }
            if (landed < 0) return null
            // On the wrong side of the time asked: the seek did not work.
            if (next && landed < atUs - HALF_FRAME_US || !next && landed > atUs + HALF_FRAME_US) return null
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var fed = 0
            while (SystemClock.uptimeMillis() < deadline) {
                var progressed = false
                // Every free input buffer at once, so the decoder never waits.
                while (!inputDone) {
                    val inIndex = c.dequeueInputBuffer(0)
                    if (inIndex < 0) break
                    progressed = true
                    val buffer = c.getInputBuffer(inIndex)!!
                    val size = ex.readSampleData(buffer, 0)
                    // A key frame alone: end the stream after it so the
                    // decoder hands it out without waiting for more.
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
                    val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    val pts = info.presentationTimeUs
                    val wanted = info.size > 0 && (keyOnly || pts >= atUs - HALF_FRAME_US)
                    if (wanted) {
                        val image = c.getOutputImage(outIndex)
                        val jpeg = image?.let { toJpeg(it, width) }
                        image?.close()
                        c.releaseOutputBuffer(outIndex, false)
                        // Samples already queued past this frame: the next
                        // call seeks rather than continuing from here.
                        c.flush()
                        lastPts = Long.MIN_VALUE
                        // A key frame request must give that key frame, nothing else.
                        if (keyOnly && kotlin.math.abs(pts - landed) > HALF_FRAME_US) return null
                        return jpeg?.let { Frame(it, pts) }
                    }
                    c.releaseOutputBuffer(outIndex, false)
                    if (eos) {
                        c.flush()
                        lastPts = Long.MIN_VALUE
                        return null
                    }
                }
            }
            // Too slow: start clean next time.
            c.flush()
            lastPts = Long.MIN_VALUE
            return null
        }

        @Synchronized
        fun release() {
            try { codec?.stop() } catch (_: Throwable) {}
            try { codec?.release() } catch (_: Throwable) {}
            try { extractor?.release() } catch (_: Throwable) {}
            codec = null
            extractor = null
        }
    }

    // Per video: decoder 0 for the user's frame, 1 for the grid.
    private val decoders = ConcurrentHashMap<String, Array<Decoder>>()
    private val sources = ConcurrentHashMap<String, HttpSource>()

    /** The PC's streaming server, read directly instead of through the app's proxy. */
    @Volatile var directServer: String? = null
    private val failed = ConcurrentHashMap.newKeySet<String>()

    fun intercept(request: WebResourceRequest): WebResourceResponse? {
        val url = request.url ?: return null
        if (request.method != "GET" || url.path?.endsWith("/thumb.jpg") != true) return null
        val at = url.getQueryParameter("at")?.toDoubleOrNull() ?: return null
        val media = mediaUrl(url) ?: return null
        if (media in failed) return null
        // The whole-video grid reads ~150 MB: not over mobile data.
        if (url.getQueryParameter("grid") == "1" && metered()) {
            return empty("stop")
        }
        // grid: background; key: the key frame at or before the time, which
        // is nearly always the same shot (encoders start one at each cut);
        // next: the key frame at or after it, to walk the whole video.
        val grid = url.getQueryParameter("grid") == "1"
        val key = grid || url.getQueryParameter("key") == "1"
        val next = url.getQueryParameter("next") == "1"
        val started = SystemClock.uptimeMillis()
        val set = decoders.getOrPut(media) {
            trim(media)
            val source = sources.getOrPut(media) { HttpSource(media) }
            Array(DECODERS) { Decoder(source) }
        }
        val frame = try {
            pick(set, grid).frame((at * 1_000_000).toLong(), key, next, if (key) GRID_WIDTH else WIDTH, if (grid) GRID_TIMEOUT_MS else TIMEOUT_MS)
        } catch (error: Throwable) {
            Log.w(TAG, "decoder failed, the streaming server takes over: $error")
            failed.add(media)
            decoders.remove(media)?.forEach { it.release() }
            sources.remove(media)?.close()
            return null
        }
        // Too slow this time (the network is busy): the page asks again.
        if (frame === null) {
            Log.d(TAG, "frame at=$at grid=$grid busy after ${SystemClock.uptimeMillis() - started}ms")
            return empty("busy")
        }
        if (frame === END) return empty("end")
        Log.d(TAG, "frame at=$at grid=$grid -> ${frame.atUs / 1000}ms ${frame.jpeg.size}B in ${SystemClock.uptimeMillis() - started}ms")
        return WebResourceResponse("image/jpeg", null, 200, "OK", mapOf(
            "Access-Control-Allow-Origin" to "*",
            "Access-Control-Expose-Headers" to "X-Frame-At",
            "X-Frame-At" to "%.3f".format(java.util.Locale.ROOT, frame.atUs / 1_000_000.0),
            "Cache-Control" to "no-store",
        ), ByteArrayInputStream(frame.jpeg))
    }

    private fun empty(state: String) = WebResourceResponse("image/jpeg", null, 204, "No Content", mapOf(
        "Access-Control-Allow-Origin" to "*",
        "Access-Control-Expose-Headers" to "X-Frame-At",
        "X-Frame-At" to state,
    ), ByteArrayInputStream(ByteArray(0)))

    /** Decoder 0 is kept for the user's frame; grid requests take turns on the rest. */
    private val turn = java.util.concurrent.atomic.AtomicInteger()
    private fun pick(set: Array<Decoder>, grid: Boolean): Decoder =
        if (grid) set[1 + Math.floorMod(turn.getAndIncrement(), set.size - 1)] else set[0]

    /** `/<hash>/<idx>/thumb.jpg` → `/<hash>/<idx>`; `/thumb.jpg?from=` → from. */
    private fun mediaUrl(url: Uri): String? {
        url.getQueryParameter("from")?.let { return it }
        val path = url.path ?: return null
        val base = path.removeSuffix("/thumb.jpg")
        if (base.isEmpty() || base == path) return null
        val direct = directServer?.let { Uri.parse(it) }
        val local = url.host == "127.0.0.1" || url.host == "localhost"
        if (local && direct?.host != null && direct.scheme in setOf("http", "https")) {
            return direct.buildUpon().path(base).clearQuery().build().toString()
        }
        return url.buildUpon().path(base).clearQuery().build().toString()
    }

    /** Keeps decoders for the newest videos only. */
    private fun trim(keep: String) {
        decoders.entries
            .filter { it.key != keep }
            .sortedByDescending { entry -> entry.value.maxOf { it.lastUse } }
            .drop(MAX_VIDEOS - 1)
            .forEach { entry ->
                decoders.remove(entry.key)
                val source = sources.remove(entry.key)
                Thread { entry.value.forEach { it.release() }; source?.close() }.start()
            }
    }

    fun release() {
        val all = decoders.values.toList()
        decoders.clear()
        sources.values.forEach { it.close() }
        sources.clear()
        Thread { all.forEach { set -> set.forEach { it.release() } } }.start()
    }

    private companion object {
        val END = Frame(ByteArray(0), -1)
        const val TAG = "StremioThumbs"
        const val MAX_VIDEOS = 2
        const val DECODERS = 3
        const val WIDTH = 384
        const val GRID_WIDTH = 256
        const val QUALITY = 60
        const val TIMEOUT_MS = 4_000L
        const val GRID_TIMEOUT_MS = 10_000L
        // No video keeps a key frame farther apart than this (x264 defaults to ~10 s).
        const val MAX_GOP_US = 20_000_000L
        const val HALF_FRAME_US = 21_000L
        const val SKIP_MARGIN_US = 200_000L

        /** YUV_420_888 → a small JPEG, scaled while converting (nearest pixel). */
        fun toJpeg(image: Image, width: Int): ByteArray? {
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
            val bitmap = Bitmap.createBitmap(pixels, dstW, dstH, Bitmap.Config.ARGB_8888)
            val out = ByteArrayOutputStream(16 * 1024)
            bitmap.compress(Bitmap.CompressFormat.JPEG, QUALITY, out)
            bitmap.recycle()
            return out.toByteArray()
        }
    }
}
