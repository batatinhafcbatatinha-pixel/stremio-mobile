package io.github.batatinha.stremio.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.batatinha.stremio.R
import io.github.batatinha.stremio.core.Actions
import io.github.batatinha.stremio.core.Core
import io.github.batatinha.stremio.core.Discover
import io.github.batatinha.stremio.core.DiscoverItem
import io.github.batatinha.stremio.core.DiscoverOption
import io.github.batatinha.stremio.core.Library
import io.github.batatinha.stremio.core.Preview
import io.github.batatinha.stremio.core.Watched
import io.github.batatinha.stremio.store.CustomLists
import io.github.batatinha.stremio.store.LocalStore
import io.github.batatinha.stremio.taste.Taste
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import org.json.JSONObject
import java.time.OffsetDateTime
import java.time.YearMonth

// ---------------------------------------------------------------- Discover

/**
 * Filters applied here to the loaded catalog (addons do not offer them), as
 * in the web and TV apps (key "discover.filters", same values).
 */
object DiscoverFilters {
    const val KEY = "discover.filters"
    val OPTIONS = mapOf(
        "year" to listOf("any", "2020", "2010", "2000", "older"),
        "runtime" to listOf("any", "30", "60", "120"),
        "rating" to listOf("any", "6", "7", "8"),
        "state" to listOf("any", "unwatched", "inLibrary", "notInLibrary"),
    )

    fun load(): Map<String, String> {
        val stored = runCatching { JSONObject(LocalStore.get(KEY) ?: "{}") }.getOrElse { JSONObject() }
        return OPTIONS.mapValues { (key, values) -> stored.optString(key).takeIf { it in values } ?: "any" }
    }

    fun save(filters: Map<String, String>) = LocalStore.set(KEY, JSONObject(filters).toString())

    fun year(releaseInfo: String?) = Regex("\\b(18|19|20)\\d{2}\\b").find(releaseInfo ?: "")?.value?.toInt()

    /** "2h 28min", "148 min", "1h", "45m" → minutes. */
    fun runtime(text: String?): Int? {
        if (text == null) return null
        val h = Regex("(\\d+)\\s*h", RegexOption.IGNORE_CASE).find(text)?.groupValues?.get(1)?.toInt()
        val m = Regex("(\\d+)\\s*m", RegexOption.IGNORE_CASE).find(text)?.groupValues?.get(1)?.toInt()
        return if (h == null && m == null) null else (h ?: 0) * 60 + (m ?: 0)
    }

    fun matches(item: DiscoverItem, f: Map<String, String>): Boolean {
        f["year"]?.takeIf { it != "any" }?.let { want ->
            val y = year(item.releaseInfo) ?: return false
            if (if (want == "older") y >= 2000 else y < want.toInt()) return false
        }
        f["runtime"]?.takeIf { it != "any" }?.let { want ->
            val minutes = runtime(item.runtime) ?: return false
            if (minutes > want.toInt()) return false
        }
        f["rating"]?.takeIf { it != "any" }?.let { want ->
            val r = item.rating?.takeIf { it > 0 && it <= 10 } ?: return false
            if (r < want.toDouble()) return false
        }
        return when (f["state"]) {
            "unwatched" -> !item.watched
            "inLibrary" -> item.inLibrary
            "notInLibrary" -> !item.inLibrary
            else -> true
        }
    }
}

@Composable
private fun OptionChip(label: String, options: List<Pair<String, String>>, selected: String?, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        FilterChip(selected = selected != null && selected != options.firstOrNull()?.first, onClick = { open = true }, label = {
            Text(options.firstOrNull { it.first == selected }?.second?.let { "$label: $it" } ?: label, maxLines = 1)
        })
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { (value, text) ->
                DropdownMenuItem(text = { Text(text) }, onClick = { open = false; onPick(value) })
            }
        }
    }
}

@Composable
fun DiscoverScreen(nav: Navigator) {
    val discover by Core.flow<Discover>("discover").collectAsState()
    LaunchedEffect(Unit) { if (discover?.items.isNullOrEmpty()) Core.send(Actions.loadDiscover(), "discover") }
    var filters by remember { mutableStateOf(DiscoverFilters.load()) }
    val d = discover
    val shown = remember(d?.items, filters) { d?.items.orEmpty().filter { DiscoverFilters.matches(it, filters) } }
    val grid = rememberLazyGridState()
    // Near the end: the next page (also when filters leave few on screen).
    LaunchedEffect(grid, d?.hasMore) {
        snapshotFlow { grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
            .distinctUntilChanged()
            .filter { it >= grid.layoutInfo.totalItemsCount - 8 }
            .collect { if (discover?.hasMore == true && discover?.state != "loading") Core.send(Actions.discoverNextPage(), "discover") }
    }
    val any = stringResource(R.string.filter_any)
    fun pick(option: DiscoverOption) = Core.send(Actions.loadDiscover(option.request), "discover")
    fun setFilter(key: String, value: String) {
        filters = filters + (key to value)
        DiscoverFilters.save(filters)
    }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionTitle(stringResource(R.string.tab_discover), Modifier.weight(1f))
            FilterChip(selected = false, onClick = { nav.push(Route.Live) }, label = { Text(stringResource(R.string.live_tv)) }, modifier = Modifier.padding(end = 16.dp))
        }
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (d != null && d.types.isNotEmpty()) item {
                OptionChip(stringResource(R.string.filter_type), d.types.map { it.request to typeName(it.label) }, d.types.firstOrNull { it.selected }?.request) { r ->
                    d.types.firstOrNull { it.request == r }?.let(::pick)
                }
            }
            if (d != null && d.catalogs.isNotEmpty()) item {
                OptionChip(stringResource(R.string.filter_catalog), d.catalogs.map { it.request to listOfNotNull(it.label, it.addon).joinToString(" · ") }, d.catalogs.firstOrNull { it.selected }?.request) { r ->
                    d.catalogs.firstOrNull { it.request == r }?.let(::pick)
                }
            }
            if (d != null && d.genres.isNotEmpty()) item {
                OptionChip(stringResource(R.string.filter_genre), d.genres.map { it.request to it.label.ifEmpty { any } }, d.genres.firstOrNull { it.selected }?.request) { r ->
                    d.genres.firstOrNull { it.request == r }?.let(::pick)
                }
            }
            item { LocalFilter("year", R.string.filter_year, filters, ::setFilter) }
            item { LocalFilter("runtime", R.string.filter_runtime, filters, ::setFilter) }
            item { LocalFilter("rating", R.string.filter_rating, filters, ::setFilter) }
            item { LocalFilter("state", R.string.filter_state, filters, ::setFilter) }
        }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(110.dp),
            state = grid,
            contentPadding = PaddingValues(16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(shown, key = { it.type + it.id }, contentType = { "poster" }) { item ->
                Poster(item.poster, item.name, 110.dp, item.shape) {
                    nav.push(Route.Details(item.type, item.id, item.id.takeIf { item.type == "movie" }))
                }
            }
            if (d?.state == "loading") item(span = { GridItemSpan(maxLineSpan) }) {
                Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Accent) }
            } else if (shown.isEmpty() && d != null && d.state != "idle") item(span = { GridItemSpan(maxLineSpan) }) {
                Text(stringResource(R.string.not_found), Modifier.padding(8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun LocalFilter(key: String, label: Int, filters: Map<String, String>, onSet: (String, String) -> Unit) {
    val names = mapOf(
        "any" to stringResource(R.string.filter_any),
        "older" to stringResource(R.string.filter_older),
        "unwatched" to stringResource(R.string.filter_unwatched),
        "inLibrary" to stringResource(R.string.filter_in_library),
        "notInLibrary" to stringResource(R.string.filter_not_in_library),
    )
    val upTo = stringResource(R.string.filter_up_to_minutes)
    val describe: (String) -> String = { value ->
        names[value] ?: when (key) {
            "year" -> "$value+"
            "runtime" -> upTo.format(value.toInt())
            "rating" -> "IMDb $value+"
            else -> value
        }
    }
    OptionChip(stringResource(label), DiscoverFilters.OPTIONS.getValue(key).map { it to describe(it) }, filters[key]) { onSet(key, it) }
}

@Composable
internal fun typeName(type: String): String = when (type) {
    "movie" -> stringResource(R.string.type_movie)
    "series" -> stringResource(R.string.type_series)
    "channel" -> stringResource(R.string.type_channel)
    "tv" -> stringResource(R.string.type_tv)
    else -> type.replaceFirstChar { it.uppercase() }
}

// ---------------------------------------------------------------- Lists

/** Favourites, watch again and abandoned, as toggles under a title. */
@Composable
fun ListButtons(id: String, type: String, name: String, poster: String?) {
    val changes by LocalStore.changes.collectAsState(initial = "")
    val lists = remember(changes, id) { CustomLists.load() }
    val labels = mapOf("favorites" to R.string.list_favorites, "rewatch" to R.string.list_rewatch, "abandoned" to R.string.list_abandoned)
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(CustomLists.LISTS) { list ->
            FilterChip(
                selected = lists[list].orEmpty().any { it.id == id },
                onClick = { CustomLists.toggle(list, id, type, name, poster) },
                label = { Text(stringResource(labels.getValue(list))) },
            )
        }
    }
}

/** The lists as rows (the library screen). */
@Composable
fun ListRows(nav: Navigator) {
    val changes by LocalStore.changes.collectAsState(initial = "")
    val lists = remember(changes) { CustomLists.load() }
    val labels = mapOf("favorites" to R.string.list_favorites, "rewatch" to R.string.list_rewatch, "abandoned" to R.string.list_abandoned)
    Column {
        CustomLists.LISTS.forEach { list ->
            val entries = lists[list].orEmpty()
            if (entries.isNotEmpty()) {
                PreviewRow(stringResource(labels.getValue(list)), entries.map { Preview(it.id, it.type, it.name, it.poster, "poster") }) { p ->
                    nav.push(Route.Details(p.type, p.id, p.id.takeIf { p.type == "movie" }))
                }
            }
        }
    }
}

// ---------------------------------------------------------------- Taste

/** How long "Recomendado para você" waits after the Home screen opens. */
private const val RECOMMEND_AFTER_MS = 3_000L

/** "Recomendado para você" on the home screen, from what was watched here. */
@Composable
fun RecommendedRow(nav: Navigator) {
    val library by Core.flow<Library>("library").collectAsState()
    LaunchedEffect(Unit) { if (library == null) Core.send(Actions.loadLibrary(), "library") }
    val history = library?.history.orEmpty()
    val items by produceState(emptyList<Preview>(), history.size) {
        // After the Home rows: its Cinemeta requests would compete with the addons' at start.
        if (history.isEmpty()) return@produceState
        kotlinx.coroutines.delay(RECOMMEND_AFTER_MS)
        value = runCatching { Taste.recommend(history).second }.getOrDefault(emptyList())
    }
    if (items.isNotEmpty()) {
        PreviewRow(stringResource(R.string.recommended_for_you), items) { p -> nav.push(Route.Details(p.type, p.id, p.id.takeIf { p.type == "movie" })) }
    }
}

/** Below a title: its franchise, "Semelhantes" (never what was watched) and, for a film, more from its director. */
@Composable
fun RelatedRows(id: String, type: String, nav: Navigator) {
    val library by Core.flow<Library>("library").collectAsState()
    val similar by produceState(emptyList<Preview>(), id) {
        kotlinx.coroutines.delay(1200)
        value = runCatching { Taste.similarTo(id, type, library?.history.orEmpty()) }.getOrDefault(emptyList())
    }
    val director by produceState<Pair<String?, List<Preview>>>(null to emptyList(), id) {
        kotlinx.coroutines.delay(1500)
        value = runCatching { Taste.moreFromDirector(id, type) }.getOrDefault(null to emptyList())
    }
    val franchise by produceState(emptyList<Preview>(), id) {
        if (type != "movie") return@produceState
        kotlinx.coroutines.delay(1200)
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Core.franchiseOf(id) }
    }
    val open: (Preview) -> Unit = { p -> nav.push(Route.Details(p.type, p.id, p.id.takeIf { p.type == "movie" })) }
    Column {
        if (franchise.isNotEmpty()) PreviewRow(stringResource(R.string.same_franchise), franchise, open)
        if (similar.isNotEmpty()) PreviewRow(stringResource(R.string.more_like_this), similar, open)
        val (name, films) = director
        if (name != null && films.isNotEmpty()) PreviewRow(stringResource(R.string.more_from_director, name), films, open)
    }
}

// ---------------------------------------------------------------- Statistics

data class Stats(
    val titles: Int, val completed: Int, val hours: Double, val thisYear: Int,
    val byType: Map<String, Pair<Int, Double>>, val months: List<Pair<YearMonth, Double>>, val top: List<Pair<Watched, Double>>,
)

/** The same numbers as the web and TV statistics (common/watchStats.js). */
fun computeStats(history: List<Watched>, now: YearMonth = YearMonth.now()): Stats {
    val watched = history.filter { it.overallMs > 0 || it.timesWatched > 0 || it.flaggedWatched > 0 }
    val hours = { w: Watched -> w.overallMs / 3_600_000.0 }
    val byType = watched.groupBy { if (it.type in setOf("movie", "series", "tv")) it.type else "other" }
        .mapValues { (_, list) -> list.size to list.sumOf(hours) }
    val months = (0 until 12).map { now.minusMonths((11 - it).toLong()) }
    val last = { w: Watched -> w.lastWatched?.let { runCatching { YearMonth.from(OffsetDateTime.parse(it)) }.getOrNull() } }
    val perMonth = months.map { month -> month to watched.filter { last(it) == month }.sumOf(hours) }
    return Stats(
        titles = watched.size,
        completed = watched.count { it.timesWatched > 0 || it.flaggedWatched > 0 },
        hours = watched.sumOf(hours),
        thisYear = watched.count { last(it)?.year == now.year },
        byType = byType,
        months = perMonth,
        top = watched.filter { it.overallMs > 0 }.sortedByDescending { it.overallMs }.take(10).map { it to hours(it) },
    )
}

fun formatHours(hours: Double): String = when {
    hours >= 10 -> "${Math.round(hours)} h"
    hours >= 1 -> "%.1f h".format(hours)
    else -> "${Math.round(hours * 60)} min"
}

@Composable
fun StatsScreen(nav: Navigator) {
    val library by Core.flow<Library>("library").collectAsState()
    LaunchedEffect(Unit) { Core.send(Actions.loadLibrary(), "library") }
    val history = library?.history.orEmpty()
    val stats = remember(history) { computeStats(history) }
    val taste = remember(history) { Taste.profileFromCache(history) }
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item { SectionTitle(stringResource(R.string.stats_title)) }
        item {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatTile(formatHours(stats.hours), stringResource(R.string.stats_watched), Modifier.weight(1f))
                StatTile(stats.titles.toString(), stringResource(R.string.stats_titles), Modifier.weight(1f))
                StatTile(stats.thisYear.toString(), stringResource(R.string.stats_this_year), Modifier.weight(1f))
            }
        }
        item {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                stats.byType.forEach { (type, value) ->
                    Text("${typeName(type)}: ${value.first} · ${formatHours(value.second)}", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        item { SectionTitle(stringResource(R.string.stats_months)) }
        item { MonthBars(stats.months) }
        if (taste != null && taste.genres.isNotEmpty()) {
            item { SectionTitle(stringResource(R.string.stats_genres)) }
            item { Tags(taste.genres.take(6).map { it.name }) }
        }
        if (taste != null && taste.people.isNotEmpty()) {
            item { SectionTitle(stringResource(R.string.stats_people)) }
            item { Tags(taste.people.take(6).map { it.name }) }
        }
        if (stats.top.isNotEmpty()) {
            item { SectionTitle(stringResource(R.string.stats_top)) }
            items(stats.top) { (w, h) ->
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(w.name, Modifier.weight(1f), maxLines = 1)
                    Text(formatHours(h), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun StatTile(value: String, label: String, modifier: Modifier) {
    Column(modifier.clip(RoundedCornerShape(12.dp)).background(Surface2).padding(12.dp)) {
        Text(value, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Accent)
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun MonthBars(months: List<Pair<YearMonth, Double>>) {
    val max = months.maxOfOrNull { it.second }?.takeIf { it > 0 } ?: 1.0
    Row(Modifier.fillMaxWidth().height(120.dp).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.Bottom) {
        months.forEach { (month, hours) ->
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.fillMaxWidth().height((80 * hours / max).dp.coerceAtLeast(2.dp)).clip(RoundedCornerShape(3.dp)).background(Accent))
                Text(month.monthValue.toString(), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun Tags(values: List<String>) {
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(values) {
            Text(it, Modifier.clip(RoundedCornerShape(50)).background(Surface2).padding(horizontal = 14.dp, vertical = 6.dp), style = MaterialTheme.typography.labelLarge)
        }
    }
}

