package io.github.batatinha.stremio.player

import java.util.Locale
import kotlin.math.*

/** Same 20 ms speech bins and global timing search as the TV and Web players. */
class SubtitleAlignment(private val duration: Int, private val windows: List<Window>) {
    data class Window(val start: Int, val speech: BooleanArray)
    data class Result(val score: Double, val offset: Int, val vtt: String)
    private data class Cue(val start: Int, val end: Int, val text: String)
    private val prefix = DoubleArray(duration / 20 + 2)

    init {
        val mean = windows.sumOf { w -> w.speech.count { it } }.toDouble() /
            windows.sumOf { it.speech.size }.coerceAtLeast(1)
        for (w in windows) for (i in w.speech.indices) {
            val bin = (w.start / 20.0).roundToInt() + i + 1
            if (bin in prefix.indices) prefix[bin] = (if (w.speech[i]) 1.0 else 0.0) - mean
        }
        for (i in 1..prefix.lastIndex) prefix[i] += prefix[i - 1]
    }

    private val time = Regex("""(?:(\d{1,2}):)?(\d\d):(\d\d)[,.](\d{1,3})""")
    private fun millis(m: MatchResult): Int {
        val g = m.groupValues
        return ((g[1].toIntOrNull() ?: 0) * 3600 + g[2].toInt() * 60 + g[3].toInt()) * 1000 +
            g[4].padEnd(3, '0').toInt()
    }

    private fun stamp(t: Int) = String.format(Locale.US, "%02d:%02d:%02d.%03d",
        t / 3600000, t / 60000 % 60, t / 1000 % 60, t % 1000)

    fun evaluate(text: String): Result? {
        val cues = text.replace("\r", "").split(Regex("\n[ \t]*\n")).mapNotNull { block ->
            val lines = block.lines()
            val index = lines.indexOfFirst { "-->" in it }
            if (index < 0) return@mapNotNull null
            val times = time.findAll(lines[index]).take(2).map(::millis).toList()
            val body = lines.drop(index + 1).joinToString("\n").trim()
            if (times.size == 2 && times[1] > times[0] && body.isNotEmpty()) Cue(times[0], times[1], body) else null
        }
        if (cues.size !in 10..10000 || windows.size < 3) return null
        var best = 0.0
        var confidence = 0.0
        var rate = 1.0
        var offset = 0
        for (scale in doubleArrayOf(1.0, 25 / 23.976, 23.976 / 25, 24 / 23.976, 23.976 / 24, 25.0 / 24, 24.0 / 25)) {
            val starts = IntArray(cues.size) { (cues[it].start * scale / 20).roundToInt() }
            val ends = IntArray(cues.size) { (cues[it].end * scale / 20).roundToInt() }
            fun score(shift: Int): Double {
                var total = 0.0
                for (i in starts.indices) {
                    total += prefix[(ends[i] + shift).coerceIn(0, prefix.lastIndex)] -
                        prefix[(starts[i] + shift).coerceIn(0, prefix.lastIndex)]
                }
                return total
            }
            val coarse = DoubleArray(1201) { score(it * 5 - 3000) }
            val center = coarse.indices.maxBy { coarse[it] } * 5 - 3000
            val shift = (center - 4..center + 4).maxBy { score(it) }
            val peak = score(shift)
            if (peak <= best) continue
            val other = coarse.indices.filter { abs(it * 5 - 3000 - shift) > 100 }.maxOf { coarse[it] }
            best = peak
            confidence = (peak - max(0.0, other)) / peak
            offset = shift * 20
            rate = scale
        }
        if (confidence < 0.25) return null
        val fixed = cues.map { Cue((it.start * rate).roundToInt() + offset, (it.end * rate).roundToInt() + offset, it.text) }
        if (fixed.count { it.start > duration } >= 3) return null
        var covered = 0
        var matched = 0
        val scores = windows.map { w ->
            val mask = BooleanArray(w.speech.size)
            for (cue in fixed) {
                val start = max(0, ((cue.start - w.start) / 20.0).roundToInt())
                val end = min(mask.size, ((cue.end - w.start) / 20.0).roundToInt())
                if (end > start) mask.fill(true, start, end)
            }
            val n = mask.size
            val voice = w.speech.count { it }.toDouble()
            val caption = mask.count { it }
            val both = mask.indices.count { mask[it] && w.speech[it] }
            covered += caption
            matched += both
            val denominator = sqrt(voice * caption * (n - voice) * (n - caption))
            if (denominator > 0) (both * n - voice * caption) / denominator else 0.0
        }
        if (matched * 2 < covered || scores.min() < -0.1 || scores.average() < 0.2 ||
            scores.count { it > 0.18 } * 3 < scores.size * 2) return null
        return Result(scores.average(), offset, buildString {
            append("WEBVTT\n\n")
            for (cue in fixed) if (cue.end > 0 && cue.start < duration) {
                append(stamp(max(0, cue.start))).append(" --> ").append(stamp(min(duration, cue.end)))
                append('\n').append(cue.text).append("\n\n")
            }
        })
    }
}
