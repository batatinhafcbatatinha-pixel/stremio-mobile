package io.github.batatinha.stremio.ui

import android.content.res.Configuration
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import io.github.batatinha.stremio.R
import io.github.batatinha.stremio.core.Actions
import io.github.batatinha.stremio.core.Core
import io.github.batatinha.stremio.core.Meta
import io.github.batatinha.stremio.core.MetaDetails
import io.github.batatinha.stremio.core.StreamGroup
import io.github.batatinha.stremio.core.StreamItem
import io.github.batatinha.stremio.streams.Ranked
import io.github.batatinha.stremio.streams.StreamInfo
import io.github.batatinha.stremio.streams.StreamQueue
import io.github.batatinha.stremio.streams.StreamSort
import io.github.batatinha.stremio.streams.rank
import androidx.compose.runtime.produceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import io.github.batatinha.stremio.core.Video

@Composable
fun DetailsScreen(route: Route.Details, nav: Navigator) {
    var videoId by rememberSaveable(route) { mutableStateOf(route.videoId) }
    LaunchedEffect(route, videoId) {
        Core.send(Actions.loadMeta(route.type, route.id, videoId), "meta_details")
    }
    val state by Core.flow<MetaDetails>("meta_details").collectAsState()
    // The model may still hold the previous title for a frame: show it only once it is this one.
    val details = state?.takeIf { it.meta == null || it.meta.id == route.id }
    val meta = details?.meta
    val context = LocalContext.current
    val failed = stringResource(R.string.play_failed)

    // Plays one of the listed streams; the rest, in the order shown, are the
    // player's fallbacks if it fails to open.
    val play: (List<Ranked>, Int) -> Unit = { list, at ->
        StreamQueue.list = list
        StreamQueue.position = at
        val r = list[at]
        Core.playStream(r.group, r.index) { error ->
            if (error.isEmpty()) nav.push(Route.Player)
            else android.os.Handler(context.mainLooper).post {
                Toast.makeText(context, "$failed: $error", Toast.LENGTH_SHORT).show()
            }
        }
    }
    var sort by rememberSaveable { mutableStateOf(StreamSort.Recommended) }
    // Reading every stream's text is cheap but not free: off the main thread.
    val runtimeMs = remember(meta?.runtime) { runtimeMs(meta?.runtime) }
    // Kept while more addons answer, or what was hidden would flash back.
    var counted by remember(videoId) { mutableStateOf(emptyMap<String, Int>()) }
    val ranked by produceState(emptyList<Ranked>(), details?.groups, sort, runtimeMs) {
        val groups = details?.groups.orEmpty()
        val internet = io.github.batatinha.stremio.streams.NetworkSpeed.mbps(context)
        value = withContext(Dispatchers.Default) { rank(groups, sort, runtimeMs, internet, counted) }
        // The addons' numbers can be weeks old: the list again with the seeders there are now.
        val hashes = groups.flatMap { it.streams }.mapNotNull { it.infoHash }.distinct()
        if (hashes.isEmpty()) return@produceState
        val now = withContext(Dispatchers.IO) { io.github.batatinha.stremio.core.Core.countSeeders(hashes) }
        if (now == counted) return@produceState
        counted = now
        value = withContext(Dispatchers.Default) { rank(groups, sort, runtimeMs, internet, now) }
    }
    // What the texts say at once; then again with the title's original language, which the network tells.
    val flags by produceState(emptyMap<String, List<String>>(), details?.groups, videoId) {
        val texts = details?.groups.orEmpty().flatMap { it.streams }.filter { it.kind != "external" }.map { it.audioText }.distinct()
        if (texts.isEmpty()) return@produceState
        if (value.isEmpty()) value = withContext(Dispatchers.IO) { Core.flagsOf("", texts) }
        withContext(Dispatchers.IO) { Core.flagsOf(route.id, texts) }.let { if (it.isNotEmpty()) value = it }
    }
    val streams = StreamsState(details?.groups.orEmpty(), ranked, flags, sort, { sort = it }, play, details?.remaining.takeIf { route.type != "tv" })
    // The torrent at the top of the list, once the addons have answered, is
    // started on the streaming server (peers, metadata) while the page is
    // read: pressing play then skips that wait. Not while something plays
    // (full or mini player). Closed again if the page is left without playing it.
    var warmed by remember(route, videoId) { mutableStateOf<String?>(null) }
    LaunchedEffect(route, videoId) {
        delay(WARM_AFTER_MS)
        var waited = 0
        while (waited < WARM_WAIT_STEPS && state?.groups.orEmpty().let { g -> g.isEmpty() || g.any { it.state == "loading" } }) {
            delay(500)
            waited++
        }
        if (PlayerSession.mini.value || io.github.batatinha.stremio.player.Mpv.currentUrl != null || state?.meta?.id != route.id) return@LaunchedEffect
        val top = ranked.firstOrNull { it.stream.kind == "url" || it.stream.kind == "torrent" }?.stream ?: return@LaunchedEffect
        if (top.kind != "torrent") return@LaunchedEffect
        val url = top.url ?: return@LaunchedEffect
        warmed = url
        io.github.batatinha.stremio.player.PlaybackPreparation.warmUp(context, url)
    }
    DisposableEffect(warmed) {
        val url = warmed
        onDispose { if (url != null) io.github.batatinha.stremio.player.PlaybackPreparation.coolDown(url) }
    }
    // A live channel tuned from Live TV: the first playable source starts at once.
    var autoplayed by rememberSaveable(route) { mutableStateOf(!route.autoplay) }
    LaunchedEffect(ranked, autoplayed) {
        if (autoplayed) return@LaunchedEffect
        val playable = ranked.filter { it.stream.kind == "url" || it.stream.kind == "torrent" }
        if (playable.isNotEmpty()) {
            autoplayed = true
            play(playable, 0)
        }
    }
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val isSeries = meta != null && (meta.videos.size > 1 || (meta.type == "series" && meta.videos.isNotEmpty()))
    val episode = meta?.videos?.firstOrNull { it.id == videoId }
    // The season shown in the episode list (null: the first one).
    val seasons = remember(meta?.videos) { seasonsOf(meta?.videos.orEmpty()) }
    var pickedSeason by rememberSaveable(route) { mutableStateOf<Int?>(null) }
    val episodes = EpisodesState(seasons, pickedSeason?.takeIf { it in seasons } ?: seasons.firstOrNull()) { pickedSeason = it }

    // The page draws under the system navigation bar (no Scaffold padding here):
    // the lists end above it so the last stream can be reached.
    // Plus room to scroll the last sources out from under the mini player in the corner.
    val miniPlayer by PlayerSession.mini
    val bottom = 24.dp + androidx.compose.foundation.layout.WindowInsets.navigationBars
        .asPaddingValues().calculateBottomPadding() + (if (miniPlayer) MINI_PLAYER_ROOM else 0.dp)

    // Landscape, as the official app: the title on the left; on the right its
    // episodes, then the chosen episode's streams.
    if (landscape && meta != null) {
        Row(Modifier.fillMaxSize()) {
            val page = rememberLazyListState()
            LazyColumn(Modifier.weight(1f).fillMaxHeight().clockStrip(page), page, PaddingValues(bottom = bottom)) {
                item(key = "header") { Header(meta, onBack = { nav.pop() }) }
                item(key = "info") { Info(meta) }
                item(key = "lists") { Box(Modifier.padding(horizontal = 16.dp)) { ListButtons(meta.id, meta.type, meta.name, meta.poster) } }
                item(key = "related") { RelatedRows(meta.id, meta.type, nav) }
            }
            LazyColumn(
                Modifier.weight(1f).fillMaxHeight().statusBarsPadding(),
                contentPadding = PaddingValues(top = 8.dp, bottom = bottom),
            ) {
                episodesOrStreams(meta, isSeries, episode, episodes, streams) { videoId = it }
            }
        }
        return
    }

    val page = rememberLazyListState()
    LazyColumn(Modifier.fillMaxSize().clockStrip(page), page, PaddingValues(bottom = bottom)) {
        item(key = "header") { Header(meta, onBack = { nav.pop() }) }
        if (meta == null) {
            item(key = "loading") {
                Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) {
                    if (details?.metaState == "error") Text(stringResource(R.string.not_found))
                    else CircularProgressIndicator(color = Accent)
                }
            }
            return@LazyColumn
        }
        // Portrait: the same flow under the title (episodes, then the episode's streams).
        item(key = "info") { Info(meta) }
        item(key = "lists") { Box(Modifier.padding(horizontal = 16.dp)) { ListButtons(meta.id, meta.type, meta.name, meta.poster) } }
        episodesOrStreams(meta, isSeries, episode, episodes, streams) { videoId = it }
        item(key = "related") { RelatedRows(meta.id, meta.type, nav) }
    }
}

/** After the page opens, before the top torrent is started on the server. */
private const val WARM_AFTER_MS = 1_500L

/** Then up to this many half seconds for the addons still answering. */
private const val WARM_WAIT_STEPS = 8

/** What the streams list needs: the addons' groups, the ranked streams, the order and play. */
private class StreamsState(
    val groups: List<StreamGroup>,
    val ranked: List<Ranked>,
    /** The flags of the languages each source is heard in, by [audioText]. */
    val flags: Map<String, List<String>>,
    val sort: StreamSort,
    val onSort: (StreamSort) -> Unit,
    val play: (List<Ranked>, Int) -> Unit,
    /** Milliseconds left of the video, to say when it ends. */
    val remaining: Long?,
)

/** A series' episodes until one is picked, then that episode's streams; a movie's streams. */
private fun LazyListScope.episodesOrStreams(
    meta: Meta, isSeries: Boolean, episode: Video?, episodes: EpisodesState, streams: StreamsState, onEpisode: (String?) -> Unit,
) {
    if (isSeries && episode == null) {
        episodeItems(meta.videos, episodes) { onEpisode(it.id) }
        return
    }
    if (isSeries && episode != null) item(key = "back-to-episodes") {
        Row(
            Modifier.fillMaxWidth().clickable { onEpisode(null) }.padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, null, Modifier.padding(8.dp))
            Text(
                listOfNotNull(
                    episode.season?.let { s -> episode.episode?.let { e -> "S$s E$e" } },
                    episode.title.takeIf { it.isNotBlank() },
                ).joinToString("  ·  "),
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
    streamItems(streams)
}

/** The order chips, then the streams (ranked across addons, or by addon). */
private fun LazyListScope.streamItems(streams: StreamsState) {
    val groups = streams.groups
    if (groups.isEmpty()) {
        item(key = "streams-loading") {
            Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Accent)
            }
        }
        return
    }
    if (streams.remaining != null && streams.ranked.isNotEmpty()) item(key = "ends") {
        EndsAt(streams.remaining, MaterialTheme.colorScheme.onSurfaceVariant, Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
    }
    item(key = "sort") { SortChips(streams.sort, streams.onSort) }
    groups.forEachIndexed { g, group ->
        if (group.state == "loading") item(key = "g$g-loading") {
            Text(
                stringResource(R.string.addon_loading, group.addon),
                Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
    val list = streams.ranked
    // Every addon answered and none had a source: say so, instead of an empty page under the chips.
    if (list.isEmpty() && groups.none { it.state == "loading" }) item(key = "streams-empty") {
        Text(
            stringResource(if (groups.all { it.state == "error" }) R.string.streams_failed else R.string.streams_none),
            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 24.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
    }
    itemsIndexed(list, key = { _, r -> "s${r.group}-${r.index}" }, contentType = { _, _ -> "stream" }) { i, r ->
        StreamCard(r, streams.flags[r.stream.audioText].orEmpty()) { streams.play(list, i) }
    }
}

@Composable
private fun SortChips(sort: StreamSort, onSort: (StreamSort) -> Unit) {
    val options = listOf(
        StreamSort.Recommended to R.string.sort_recommended,
        StreamSort.Best to R.string.sort_best,
        StreamSort.Quality to R.string.sort_quality,
        StreamSort.Seeders to R.string.sort_seeders,
        StreamSort.Size to R.string.sort_size,
        StreamSort.Addon to R.string.sort_addon,
    )
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(options) { (value, label) ->
            FilterChip(selected = sort == value, onClick = { onSort(value) }, label = { Text(stringResource(label)) })
        }
    }
}

/** The page goes up to the top edge for its picture; once that scrolls away, the texts must not run behind the clock. */
@Composable
private fun Modifier.clockStrip(page: LazyListState): Modifier {
    val height = WindowInsets.statusBars.getTop(LocalDensity.current).toFloat()
    val color = MaterialTheme.colorScheme.background
    return drawWithContent {
        drawContent()
        val header = page.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "header" }
        if (header == null || header.offset + header.size < height * 2) drawRect(color, size = Size(size.width, height))
    }
}

@Composable
private fun Header(meta: Meta?, onBack: () -> Unit) {
    Box(Modifier.fillMaxWidth().aspectRatio(16f / 10f)) {
        AsyncImage(
            model = meta?.background ?: meta?.poster,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(0.4f to Color.Transparent, 1f to MaterialTheme.colorScheme.background),
            ),
        )
        if (meta?.logo != null) {
            AsyncImage(
                model = meta.logo, contentDescription = meta.name, contentScale = ContentScale.Fit,
                modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp).fillMaxWidth(0.6f).height(80.dp),
            )
        }
        // A dark circle behind the arrow: on a light backdrop the white arrow vanished.
        IconButton(
            onClick = onBack,
            modifier = Modifier.statusBarsPadding().padding(4.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.45f)),
        ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back), tint = Color.White)
        }
    }
}

@Composable
private fun Info(meta: Meta) {
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (meta.logo == null) Text(meta.name, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text(
            listOfNotNull(meta.runtime, meta.releaseInfo, meta.imdbRating?.let { "IMDb $it" }).joinToString("  ·  "),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        meta.description?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        if (meta.genres.isNotEmpty()) Chips(meta.genres)
        if (meta.cast.isNotEmpty()) {
            Text(stringResource(R.string.cast), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Chips(meta.cast.take(12))
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun Chips(values: List<String>) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(values) {
            Text(
                it,
                Modifier.clip(RoundedCornerShape(50)).background(Surface2).padding(horizontal = 14.dp, vertical = 6.dp),
                style = MaterialTheme.typography.labelLarge,
            )
        }
    }
}

/** A series' seasons (specials last), the one shown, and how to pick another. */
private class EpisodesState(val seasons: List<Int>, val season: Int?, val onSeason: (Int) -> Unit)

private fun seasonsOf(videos: List<Video>): List<Int> =
    videos.mapNotNull { it.season }.distinct().sorted().let { s -> s.filter { it > 0 } + s.filter { it == 0 } }

/**
 * The season chips, then that season's episodes as items of the page's list:
 * only the rows on screen are composed (a long season used to compose every
 * row, thumbnail included, in one go when the page opened).
 */
private fun LazyListScope.episodeItems(videos: List<Video>, state: EpisodesState, onSelect: (Video) -> Unit) {
    val season = state.season
    if (state.seasons.size > 1) item(key = "seasons") {
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(state.seasons) { s ->
                FilterChip(
                    selected = s == season, onClick = { state.onSeason(s) },
                    label = { Text(if (s == 0) stringResource(R.string.specials) else stringResource(R.string.season, s)) },
                )
            }
        }
    }
    val shown = videos.filter { season == null || it.season == season }
    // By position: addons may repeat an id, and a repeated key would crash the list.
    itemsIndexed(shown, key = { i, _ -> "episode-$season-$i" }, contentType = { _, _ -> "episode" }) { _, video ->
        EpisodeRow(video) { onSelect(video) }
    }
}

@Composable
private fun EpisodeRow(video: Video, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AsyncImage(
            model = video.thumbnail, contentDescription = null, contentScale = ContentScale.Crop,
            modifier = Modifier.width(120.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)).background(Surface2),
        )
        Column(Modifier.padding(start = 12.dp).weight(1f)) {
            Text(
                listOfNotNull(video.episode?.let { "$it." }, video.title).joinToString(" "),
                maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium,
            )
            video.released?.take(10)?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** What the addon wrote of a stream: its languages are read from it. */
private val StreamItem.audioText get() = listOfNotNull(name, description).joinToString("\n")

/** The most flags on a card; the rest are a number. */
private const val MOST_FLAGS = 4

/** A stream: its name, what it is (badges), the release, seeders/size/audio, and a warning when the phone struggles with it. */
@Composable
private fun StreamCard(r: Ranked, flags: List<String>, onPlay: () -> Unit) {
    val info = r.info
    val stream = r.stream
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier
            .padding(horizontal = 16.dp, vertical = 5.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Surface1)
            .clickable(onClick = onPlay)
            .padding(14.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(Modifier.size(32.dp).clip(CircleShape).background(Color(0xFF22B365)), contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.PlayArrow, null, tint = Color.White, modifier = Modifier.size(20.dp))
        }
        Column(Modifier.padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    (stream.name ?: r.addon).replace("\n", " "), Modifier.weight(1f),
                    fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (flags.isNotEmpty()) Text(
                    (flags.take(MOST_FLAGS) + listOfNotNull("+${flags.size - MOST_FLAGS}".takeIf { flags.size > MOST_FLAGS })).joinToString(" "),
                    Modifier.padding(start = 8.dp), maxLines = 1, style = MaterialTheme.typography.bodyMedium, color = muted,
                )
            }
            val badges = listOfNotNull(
                info.resolution?.let { if (it == 2160) "4K" else "${it}p" },
                info.hdr, info.codec, info.source, info.audio,
            )
            if (badges.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                badges.forEachIndexed { i, b -> Badge(b, strong = i == 0 && info.resolution != null) }
            }
            info.title?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            val facts = listOfNotNull(
                when (info.debrid) {
                    StreamInfo.Debrid.Cached -> stringResource(R.string.debrid_cached)
                    StreamInfo.Debrid.Uncached -> stringResource(R.string.debrid_uncached)
                    null -> info.seeders?.let { stringResource(R.string.seeders, it) }
                },
                info.sizeBytes?.let { formatSize(it) },
            )
            if (facts.isNotEmpty()) Text(facts.joinToString("  ·  "), style = MaterialTheme.typography.bodySmall, color = muted)
            if (facts.isEmpty() && info.title == null) stream.description?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = muted, maxLines = 4, overflow = TextOverflow.Ellipsis)
            }
            info.warning?.let { w ->
                Text(
                    stringResource(
                        when (w) {
                            StreamInfo.Warning.DolbyVision -> R.string.warn_dolby_vision
                            StreamInfo.Warning.SoftwareAv1 -> R.string.warn_av1
                            StreamInfo.Warning.SoftwareHevc -> R.string.warn_hevc
                            StreamInfo.Warning.No4k -> R.string.warn_no_4k
                            StreamInfo.Warning.Cam -> R.string.warn_cam
                        },
                    ),
                    style = MaterialTheme.typography.bodySmall, color = Color(0xFFE8B04B),
                )
            }
        }
    }
}

@Composable
private fun Badge(text: String, strong: Boolean) {
    Text(
        text,
        Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(if (strong) Accent.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.07f))
            .padding(horizontal = 7.dp, vertical = 2.dp),
        style = MaterialTheme.typography.labelMedium,
        color = if (strong) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
        fontWeight = if (strong) FontWeight.SemiBold else FontWeight.Medium,
        maxLines = 1,
    )
}

private fun formatSize(bytes: Long): String =
    if (bytes >= 1_000_000_000) "%.1f GB".format(bytes / 1e9) else "%d MB".format(bytes / 1_000_000)

/** "92 min", "1h 32min", "2h": in milliseconds, else null. */
private fun runtimeMs(runtime: String?): Long? {
    if (runtime == null) return null
    val hours = Regex("""(\d+)\s*h""", RegexOption.IGNORE_CASE).find(runtime)?.groupValues?.get(1)?.toLong() ?: 0
    val minutes = Regex("""(\d+)\s*m""", RegexOption.IGNORE_CASE).find(runtime)?.groupValues?.get(1)?.toLong() ?: 0
    return (hours * 60 + minutes).takeIf { it > 0 }?.times(60_000)
}

// The mini player: 240 dp wide at 16:9 (135 dp), 88 dp above the bottom, plus a gap.
private val MINI_PLAYER_ROOM = 240.dp
