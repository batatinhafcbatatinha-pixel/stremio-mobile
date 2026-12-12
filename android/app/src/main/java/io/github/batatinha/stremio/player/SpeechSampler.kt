package io.github.batatinha.stremio.player

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.nio.ByteOrder
import kotlin.math.*

/** Decode only the selected audio stream, off the UI thread, without seeking mpv. */
internal object SpeechSampler {
    suspend fun sample(url: String, duration: Int, audioIndex: Int): SubtitleAlignment {
        val extractor = MediaExtractor()
        HttpSource(url).use { source ->
            try {
                extractor.setDataSource(source)
                val tracks = (0 until extractor.trackCount).filter {
                    extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
                }
                val index = tracks.getOrNull(audioIndex) ?: tracks.first()
                val format = extractor.getTrackFormat(index)
                extractor.selectTrack(index)
                val codec = MediaCodec.createDecoderByType(requireNotNull(format.getString(MediaFormat.KEY_MIME)))
                try {
                    codec.configure(format, null, null, 0)
                    codec.start()
                    val windows = (0..3).map { i ->
                        currentCoroutineContext().ensureActive()
                        val start = ((duration - 40000) * (i + 0.5) / 4).roundToInt()
                        extractor.seekTo(start * 1000L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                        if (i > 0) codec.flush()
                        decode(extractor, codec, start)
                    }
                    return SubtitleAlignment(duration, windows)
                } finally { codec.release() }
            } finally { extractor.release() }
        }
    }

    private suspend fun decode(ex: MediaExtractor, codec: MediaCodec, start: Int): SubtitleAlignment.Window {
        val info = MediaCodec.BufferInfo()
        val energy = DoubleArray(2000)
        var samples = 0
        var rate = 0
        var last = 0.0
        var high = 0.0
        var low = 0.0
        var idle = 0
        while (rate == 0 || samples < rate * 40) {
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
                val hp = 1 / (1 + 2 * PI * 150 / rate)
                val lp = 1 - exp(-2 * PI * 4000 / rate)
                while (pcm.remaining() >= channels && samples < rate * 40) {
                    var x = 0.0
                    repeat(channels) { x += pcm.get().toDouble() }
                    x /= channels * 32768.0
                    high = hp * (high + x - last)
                    last = x
                    low += lp * (high - low)
                    energy[samples * 50 / rate] += low * low
                    samples++
                }
            } finally { codec.releaseOutputBuffer(output, false) }
        }
        val db = energy.map { 10 * log10(it * 50 / rate + 1e-10) }.sorted()
        val floor = db[300]
        val threshold = 10.0.pow((floor + max(6.0, 0.4 * (db[1900] - floor))) / 10)
        val speech = BooleanArray(energy.size) { energy[it] * 50 / rate > threshold }
        var previous = -100
        for (i in speech.indices) if (speech[i]) {
            if (i - previous <= 16) speech.fill(true, previous + 1, i)
            previous = i
        }
        var from = 0
        for (i in 0..speech.size) if (i == speech.size || !speech[i]) {
            if (i - from < 5) speech.fill(false, from, i)
            from = i + 1
        }
        return SubtitleAlignment.Window(start, speech)
    }
}
