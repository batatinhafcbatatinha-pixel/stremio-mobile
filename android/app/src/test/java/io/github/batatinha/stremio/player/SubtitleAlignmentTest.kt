package io.github.batatinha.stremio.player

import org.junit.Assert.*
import org.junit.Test
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.random.Random

/** Same synthetic cases as the TV's subtitleConsensus.spec.js. */
class SubtitleAlignmentTest {
    private data class Line(val start: Int, val end: Int, val text: String)

    private val duration = 100 * 60000

    // Lines of dialogue: 0.8–4 s, pauses of 0.3–4 s, over the whole film.
    private fun dialogue(seed: Int): List<Line> {
        val random = Random(seed)
        val lines = ArrayList<Line>()
        var time = 5000.0
        while (time < duration - 5000) {
            val length = 800 + random.nextDouble() * 3200
            lines.add(Line(time.roundToInt(), (time + length).roundToInt(), "line ${lines.size}"))
            time += length + 300 + random.nextDouble() * 3700
        }
        return lines
    }

    // What speech detection reports for 12 windows of 30 s: the spoken lines,
    // with ragged edges and some noise.
    private fun windowsFor(spoken: List<Line>): List<SubtitleAlignment.Window> {
        val random = Random(7)
        val usable = duration - 30000
        return (0 until 12).map { i ->
            val start = (usable * (i + 0.5) / 12).roundToInt()
            val speech = BooleanArray(1500)
            for (line in spoken) {
                val from = ((line.start - start + (random.nextDouble() - 0.5) * 300) / 20).roundToInt()
                val to = ((line.end - start + (random.nextDouble() - 0.5) * 300) / 20).roundToInt()
                for (b in maxOf(0, from) until minOf(1500, to)) speech[b] = true
            }
            for (b in speech.indices) if (random.nextDouble() < 0.04) speech[b] = !speech[b]
            SubtitleAlignment.Window(start, speech)
        }
    }

    private fun stamp(ms: Int) = String.format(Locale.US, "%02d:%02d:%02d,%03d", ms / 3600000, ms / 60000 % 60, ms / 1000 % 60, ms % 1000)
    private fun srt(lines: List<Line>) = lines.filter { it.start >= 0 }.mapIndexed { i, l ->
        "${i + 1}\n${stamp(l.start)} --> ${stamp(l.end)}\n${l.text}"
    }.joinToString("\n\n")

    private val time = Regex("""(\d\d):(\d\d):(\d\d)\.(\d{3}) --> """)
    // Median distance from each placed line to where it is really spoken.
    private fun medianError(vtt: String, truth: List<Line>): Int {
        val starts = truth.associate { it.text to it.start }
        val errors = vtt.split("\n\n").mapNotNull { block ->
            val m = time.find(block) ?: return@mapNotNull null
            val (h, mi, s, ms) = m.destructured
            val at = ((h.toInt() * 60 + mi.toInt()) * 60 + s.toInt()) * 1000 + ms.toInt()
            starts[block.lines().last()]?.let { abs(at - it) }
        }.sorted()
        return errors[errors.size / 2]
    }

    private val film = dialogue(1)
    private val alignment = SubtitleAlignment(duration, windowsFor(film))

    @Test fun movesASubtitleLateByAConstantDelay() {
        val late = film.map { it.copy(start = it.start - 22700, end = it.end - 22700) }
        val result = requireNotNull(alignment.evaluate(srt(late)))
        assertTrue(abs(result.offset - 22700) <= 200)
        assertEquals(0, result.cuts)
        assertTrue(result.vtt.startsWith("WEBVTT\n\n"))
        assertTrue(medianError(result.vtt, film) <= 200)
    }

    @Test fun undoesAFrameRateConversion() {
        val pal = film.map { it.copy(start = (it.start * 23.976 / 25 + 3000).roundToInt(), end = (it.end * 23.976 / 25 + 3000).roundToInt()) }
        val result = requireNotNull(alignment.evaluate(srt(pal)))
        assertTrue(medianError(result.vtt, film) <= 200)
    }

    @Test fun followsAReleaseWithAnExtraScene() {
        val cut = 40 * 60000
        val longer = film.map { if (it.start < cut) it else it.copy(start = it.start + 95000, end = it.end + 95000) }
        val result = requireNotNull(alignment.evaluate(srt(longer)))
        assertEquals(1, result.cuts)
        assertTrue(medianError(result.vtt, film) <= 200)
    }

    @Test fun rejectsAnotherFilmSilenceAndMalformedText() {
        assertNull(alignment.evaluate(srt(dialogue(99))))
        val silent = windowsFor(film).map { SubtitleAlignment.Window(it.start, BooleanArray(1500)) }
        assertNull(SubtitleAlignment(duration, silent).evaluate(srt(film)))
        assertNull(alignment.evaluate("not timed"))
    }
}
