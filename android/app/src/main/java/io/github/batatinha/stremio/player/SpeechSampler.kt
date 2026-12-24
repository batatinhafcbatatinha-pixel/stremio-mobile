package io.github.batatinha.stremio.player

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import io.github.batatinha.stremio.Native
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.nio.ByteOrder
import kotlin.math.*

/**
 * Speech windows found on the phone: decode only the selected audio stream,
 * off the UI thread, without seeking mpv. Used when the companion service on
 * the PC (Subgen) cannot be reached; both tell voices by the same model.
 */
internal object SpeechSampler {
    const val WINDOWS = 12
    // The consensus needs at least 3 agreeing windows.
    const val MIN_WINDOWS = 4
    const val WINDOW_MS = 30000

    /**
     * The windows that could be read. A window whose read fails (debrid servers
     * drop connections) is skipped, on a fresh extractor, instead of losing all.
     *
     * Spread over the whole video. A torrent goes one window at a time instead
     * (AutoSubtitles.listen): this would make the swarm fetch minutes of it
     * from all over the file, against the film.
     */
    suspend fun sample(url: String, duration: Int, audioIndex: Int): List<SubtitleAlignment.Window> =
        HttpSource(url).use { source ->
            val windows = ArrayList<SubtitleAlignment.Window>()
            var failures = 0
            for (i in 0 until WINDOWS) {
                currentCoroutineContext().ensureActive()
                val start = ((duration - WINDOW_MS) * (i + 0.5) / WINDOWS).roundToInt()
                try {
                    windows += window(source, start, audioIndex)
                } catch (error: kotlinx.coroutines.CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    android.util.Log.w("StremioSubs", "speech window at ${start / 1000}s: $error")
                    // A source that never answers: stop instead of waiting on all of them.
                    if (++failures > WINDOWS / 2) break
                }
            }
            check(windows.size >= MIN_WINDOWS) { "only ${windows.size} speech windows" }
            windows
        }

    /** The speech in the 30 s from [start] (ms). */
    suspend fun window(source: HttpSource, start: Int, audioIndex: Int): SubtitleAlignment.Window {
        val (sound, rate) = sound(source, start, audioIndex)
        return SubtitleAlignment.Window(start, checkNotNull(Native.speech(sound, rate)))
    }

    /** The sound of the 30 s from [start] (ms), mono, and its samples per second. */
    suspend fun sound(source: HttpSource, start: Int, audioIndex: Int): Pair<FloatArray, Int> {
        val extractor = MediaExtractor()
        try {
            // The file's header and index stay in the source between windows.
            source.pinning { extractor.setDataSource(source) }
            val tracks = (0 until extractor.trackCount).filter {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            }
            // The playing track, or, when the phone has no decoder for it (DTS,
            // TrueHD), another audio track of the file: the speech is at the same times.
            val decoders = android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS)
            val index = (listOfNotNull(tracks.getOrNull(audioIndex)) + tracks).firstOrNull {
                decoders.findDecoderForFormat(extractor.getTrackFormat(it).apply {
                    // findDecoderForFormat refuses formats that carry a frame rate.
                    if (containsKey(MediaFormat.KEY_FRAME_RATE)) setString(MediaFormat.KEY_FRAME_RATE, null)
                }) != null
            } ?: error("no decodable audio track")
            val format = extractor.getTrackFormat(index)
            extractor.selectTrack(index)
            extractor.seekTo(start * 1000L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val codec = MediaCodec.createDecoderByType(requireNotNull(format.getString(MediaFormat.KEY_MIME)))
            try {
                codec.configure(format, null, null, 0)
                codec.start()
                return decode(extractor, codec, start)
            } finally { codec.release() }
        } finally { extractor.release() }
    }

    private suspend fun decode(ex: MediaExtractor, codec: MediaCodec, start: Int): Pair<FloatArray, Int> {
        val info = MediaCodec.BufferInfo()
        var sound = FloatArray(0)
        var samples = 0
        var rate = 0
        var idle = 0
        while (rate == 0 || samples < rate * (WINDOW_MS / 1000)) {
            currentCoroutineContext().ensureActive()
            check(++idle < 500)
            val input = codec.dequeueInputBuffer(5000)
            if (input >= 0) {
                val size = ex.readSampleData(requireNotNull(codec.getInputBuffer(input)), 0)
                check(size >= 0)
                codec.queueInputBuffer(input, 0, size, ex.sampleTime, 0)
                ex.advance()
            }
            val output = codec.dequeueOutputBuffer(info, 5000)
            if (output < 0) continue
            try {
                if (info.size == 0) continue
                idle = 0
                val format = codec.outputFormat
                rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                check(rate in 8000..192000 && channels in 1..16)
                if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                    check(format.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_16BIT)
                }
                val pcm = requireNotNull(codec.getOutputBuffer(output)).order(ByteOrder.nativeOrder()).asShortBuffer()
                val skip = ((start * 1000L - info.presentationTimeUs) * rate / 1000000)
                    .coerceIn(0, (pcm.remaining() / channels).toLong()).toInt()
                pcm.position(skip * channels)
                if (sound.isEmpty()) sound = FloatArray(rate * (WINDOW_MS / 1000))
                while (pcm.remaining() >= channels && samples < rate * (WINDOW_MS / 1000)) {
                    var x = 0f
                    repeat(channels) { x += pcm.get() }
                    sound[samples++] = x / (channels * 32768f)
                }
            } finally { codec.releaseOutputBuffer(output, false) }
        }
        return sound to rate
    }
}
