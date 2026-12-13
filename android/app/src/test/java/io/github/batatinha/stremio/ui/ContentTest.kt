package io.github.batatinha.stremio.ui

import io.github.batatinha.stremio.core.DiscoverItem
import io.github.batatinha.stremio.core.Watched
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.YearMonth

class ContentTest {
    private fun item(release: String? = "2015", runtime: String? = "1h 30min", rating: Double? = 7.5, watched: Boolean = false, inLibrary: Boolean = false) =
        DiscoverItem("tt1", "movie", "X", null, "poster", release, runtime, rating, inLibrary, watched)

    private val any = mapOf("year" to "any", "runtime" to "any", "rating" to "any", "state" to "any")

    @Test fun parsesRuntimeAndYear() {
        assertEquals(148, DiscoverFilters.runtime("2h 28min"))
        assertEquals(148, DiscoverFilters.runtime("148 min"))
        assertEquals(60, DiscoverFilters.runtime("1h"))
        assertEquals(1999, DiscoverFilters.year("1999–2003"))
    }

    @Test fun filtersLikeTheWeb() {
        assertTrue(DiscoverFilters.matches(item(), any))
        assertTrue(DiscoverFilters.matches(item(), any + ("year" to "2010")))
        assertFalse(DiscoverFilters.matches(item(), any + ("year" to "2020")))
        assertFalse(DiscoverFilters.matches(item(), any + ("year" to "older")))
        assertFalse(DiscoverFilters.matches(item(), any + ("runtime" to "60")))
        assertTrue(DiscoverFilters.matches(item(), any + ("rating" to "7")))
        assertFalse(DiscoverFilters.matches(item(rating = null), any + ("rating" to "6")))
        assertFalse(DiscoverFilters.matches(item(watched = true), any + ("state" to "unwatched")))
        assertTrue(DiscoverFilters.matches(item(inLibrary = true), any + ("state" to "inLibrary")))
    }

    @Test fun countsHoursAndMonths() {
        val now = YearMonth.of(2026, 12)
        val stats = computeStats(listOf(
            Watched("tt1", "movie", "A", null, false, false, 2 * 3_600_000L, 1, 0, "2026-12-01T10:00:00Z"),
            Watched("tt2", "series", "B", null, true, false, 3_600_000L, 0, 0, "2026-11-05T10:00:00Z"),
            Watched("tt3", "movie", "C", null, false, true, 0, 0, 0, null),
        ), now)
        assertEquals(2, stats.titles)
        assertEquals(1, stats.completed)
        assertEquals(3.0, stats.hours, 1e-9)
        assertEquals(2, stats.thisYear)
        assertEquals(2.0, stats.months.last().second, 1e-9)
        assertEquals("tt1", stats.top.first().first.id)
    }
}
