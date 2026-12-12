package io.github.batatinha.stremio.player

import org.junit.Assert.*
import org.junit.Test
import java.util.Locale
import kotlin.random.Random

class SubtitleAlignmentTest {
    private val random = Random(91)
    private val times = generateSequence(0) { it + random.nextInt(60, 170) * 20 }.take(100).toList()
    private val windows = listOf(0, 50000, 100000, 150000).map { start ->
        SubtitleAlignment.Window(start, BooleanArray(2000) { bin ->
            times.any { start + bin * 20 in it until it + 1000 }
        })
    }
    private fun stamp(ms: Int) = String.format(Locale.US, "00:%02d:%02d,%03d", ms / 60000, ms / 1000 % 60, ms % 1000)
    private fun captions(delay: Int) = times.mapIndexed { i, t ->
        "$i\n" + stamp(t + delay) + " --> " + stamp(t + delay + 1000) + "\nline"
    }.joinToString("\n\n")

    @Test fun correctsDelayAndWritesWebVtt() {
        val result = requireNotNull(SubtitleAlignment(240000, windows).evaluate(captions(4200)))
        assertEquals(-4200, result.offset)
        assertTrue(result.vtt.startsWith("WEBVTT\n\n00:00:00.000 --> 00:00:01.000"))
    }

    @Test fun rejectsSilenceAndMalformedTracks() {
        val silent = windows.map { it.copy(speech = BooleanArray(2000)) }
        assertNull(SubtitleAlignment(240000, silent).evaluate(captions(4200)))
        assertNull(SubtitleAlignment(240000, windows).evaluate("not timed"))
    }
}
