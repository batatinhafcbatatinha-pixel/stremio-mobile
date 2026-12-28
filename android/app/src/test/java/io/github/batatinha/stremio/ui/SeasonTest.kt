package io.github.batatinha.stremio.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

class SeasonTest {
    private fun on(year: Int, month: Int, day: Int) =
        Themes.BUILT_IN.firstOrNull { it.season?.covers(LocalDate.of(year, month, day)) == true }?.id

    @Test fun followsTheDatesOfTheWebApp() {
        assertEquals(null, on(2026, 11, 24))
        assertEquals("christmas", on(2026, 11, 25))
        assertEquals("christmas", on(2026, 12, 28))
        assertEquals("newyear", on(2026, 12, 29))
        assertEquals("newyear", on(2027, 1, 5))
        assertEquals(null, on(2027, 1, 6))
        assertEquals("valentine", on(2027, 2, 14))
        assertEquals("halloween", on(2027, 10, 31))
        // Western Easter: 28 March 2027. Orthodox: 2 May 2027.
        assertEquals(null, on(2027, 3, 20))
        assertEquals("easter", on(2027, 3, 21))
        assertEquals(null, on(2027, 4, 15))
        assertEquals("easter", on(2027, 5, 2))
    }
}
