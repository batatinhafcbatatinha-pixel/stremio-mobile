package io.github.batatinha.stremio.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** When a seasonal theme shows: month * 100 + day, or days around Easter Sunday. */
data class Season(val from: Int, val until: Int, val easter: Boolean = false) {
    /** The same dates as @stremio/themes, which the web app uses. */
    fun covers(date: LocalDate): Boolean {
        if (easter) return nearEaster(date)
        val today = date.monthValue * 100 + date.dayOfMonth
        // New Year's goes over the end of the year.
        return if (from <= until) today in from..until else today >= from || today <= until
    }

    /** Easter Sunday, the western or the orthodox one. */
    private fun nearEaster(date: LocalDate): Boolean {
        val year = date.year
        val century = year / 100
        val correction = century - century / 4
        val cycle = year % 19
        val moon = (19 * cycle + 15 + correction - (8 * century + 13) / 25) % 30
        val western = moon - (if (moon == 29 || (moon == 28 && cycle > 10)) 1 else 0)
        val orthodox = (19 * cycle + 15) % 30 + correction - 2
        // 1 for the first of March.
        val marchDay = ChronoUnit.DAYS.between(LocalDate.of(year, 3, 1), date).toInt() + 1
        return listOf(western, orthodox).any { offset ->
            val sunday = 28 + offset - (year + year / 4 + offset + 2 - correction) % 7
            marchDay in (sunday + from)..(sunday + until)
        }
    }
}

/** A seasonal theme's lights at the two top corners, behind the screen. They stand still. */
@Composable
fun SeasonLights(@DrawableRes lights: Int, modifier: Modifier = Modifier) {
    val painter = painterResource(lights)
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val width = min(maxWidth * 0.48f, 300.dp)
        val side = Modifier.size(width, width * (116f / 480f))
        Image(painter, null, side.align(Alignment.TopStart), contentScale = ContentScale.FillBounds)
        Image(painter, null, side.align(Alignment.TopEnd).scale(-1f, 1f), contentScale = ContentScale.FillBounds)
    }
}
