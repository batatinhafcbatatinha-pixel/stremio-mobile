package io.github.batatinha.stremio.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import coil.imageLoader
import coil.request.ImageRequest
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.batatinha.stremio.R
import io.github.batatinha.stremio.core.Actions
import io.github.batatinha.stremio.core.Catalogs
import io.github.batatinha.stremio.core.ContinueWatching
import io.github.batatinha.stremio.core.Core

@Composable
fun HomeScreen(nav: Navigator) {
    val board by Core.flow<Catalogs>("board").collectAsState()
    val continueWatching by Core.flow<ContinueWatching>("continue_watching_preview").collectAsState()
    LaunchedEffect(Unit) {
        // The view exists (empty) before the board is loaded: test its rows, not null.
        if (board?.rows.isNullOrEmpty()) Core.send(Actions.loadBoard(), "board")
    }
    // Posters of the rows already loaded are fetched and decoded at the drawn
    // size before they scroll in, so the first pass does not decode on screen.
    val context = LocalContext.current
    val width = posterWidth()
    val posterPx = with(LocalDensity.current) { width.roundToPx() }
    val prefetched = remember { HashSet<String>() }
    LaunchedEffect(board) {
        val loader = context.imageLoader
        board?.rows.orEmpty().forEach { row ->
            row.items.take(PREFETCH_PER_ROW).forEach { item ->
                val url = item.poster
                if (url != null && item.shape == "poster" && prefetched.add(url)) {
                    loader.enqueue(ImageRequest.Builder(context).data(url).size(posterPx, posterPx * 3 / 2).build())
                }
            }
        }
    }
    val list = rememberLazyListState()
    // Ask the core for the rows on screen (and a few below) as the list scrolls.
    LaunchedEffect(list) {
        snapshotFlow {
            val offset = if (continueWatching?.items.isNullOrEmpty()) 0 else 1
            val visible = list.layoutInfo.visibleItemsInfo
            val first = (visible.firstOrNull()?.index ?: 0) - offset
            val last = (visible.lastOrNull()?.index ?: 0) - offset
            first.coerceAtLeast(0) to (last + 3).coerceAtLeast(5)
        }.distinctUntilChanged().collect { (start, end) ->
            Core.send(Actions.loadRange(start, end), "board")
        }
    }
    LazyColumn(
        state = list,
        modifier = Modifier.statusBarsPadding(),
        contentPadding = PaddingValues(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val cw = continueWatching?.items.orEmpty()
        if (cw.isNotEmpty()) {
            item(key = "continue", contentType = "continue") {
                Column {
                    SectionTitle(stringResource(R.string.continue_watching))
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(cw, key = { it.id }, contentType = { "poster" }) { item ->
                            Poster(item.poster, item.name, width, progress = item.progress) {
                                nav.push(Route.Details(item.type, item.id, item.videoId ?: item.id.takeIf { item.type == "movie" }))
                            }
                        }
                    }
                }
            }
        }
        item(key = "recommended", contentType = "recommended") { RecommendedRow(nav) }
        items(board?.rows.orEmpty(), key = { it.key }, contentType = { it.state }) { row ->
            when {
                row.items.isNotEmpty() -> PreviewRow(row.title, row.items) { p ->
                    nav.push(Route.Details(p.type, p.id, p.id.takeIf { p.type == "movie" }))
                }
                row.state != "error" -> LoadingRow(row.title)
            }
        }
    }
}

/** Posters per row fetched ahead: the ones on screen when the row scrolls in. */
private const val PREFETCH_PER_ROW = 5
