package io.github.batatinha.stremio.player

import org.junit.Assert.*
import org.junit.Test

class SpeechStretchesTest {
    private val duration = 100 * 60_000

    // A caption of 2 s every 4 s between two moments of the film.
    private fun talk(fromS: Int, toS: Int) = (fromS until toS step 4).map { it * 1000L..it * 1000L + 2000 }

    @Test fun skipsTheQuietPart() {
        val starts = SpeechStretches.pick(600_000, duration, listOf(talk(900, 1500), talk(900, 1500)))
        assertEquals(900_000, starts.first())
        assertEquals(12, starts.size)
    }

    @Test fun oneOutOfTimeDoesNotDecide() {
        val good = talk(900, 1500)
        assertEquals(900_000, SpeechStretches.pick(600_000, duration, listOf(good, good, talk(600, 800))).first())
    }

    @Test fun withoutSubtitlesGoesInOrder() {
        assertEquals(listOf(600_000, 630_000, 660_000), SpeechStretches.pick(600_000, duration, emptyList()).take(3))
    }

    @Test fun staysInsideTheVideo() {
        assertTrue(SpeechStretches.pick(duration - 1000L, duration, emptyList()).all { it + 30_000 <= duration })
        assertTrue(SpeechStretches.pick(0, 60_000, emptyList()).all { it >= 0 && it + 30_000 <= 60_000 })
    }
}
