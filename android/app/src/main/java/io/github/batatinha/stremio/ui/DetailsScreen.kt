package io.github.batatinha.stremio.ui

import android.content.res.Configuration
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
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
import io.github.batatinha.stremio.core.StreamItem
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

    val play: (Int, Int) -> Unit = { g, i ->
        Core.playStream(g, i) { error ->
            if (error.isEmpty()) nav.push(Route.Player)
            else android.os.Handler(context.mainLooper).post {
                Toast.makeText(context, "$failed: $error", Toast.LENGTH_SHORT).show()
            }
        }
    }
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    // Landscape, as the official app: the title on the left; on the right its
    // episodes, then the chosen episode's streams.
    if (landscape && meta != null) {
        val isSeries = meta.videos.size > 1 || (meta.type == "series" && meta.videos.isNotEmpty())
        Row(Modifier.fillMaxSize()) {
            LazyColumn(Modifier.weight(1f).fillMaxHeight(), contentPadding = PaddingValues(bottom = 24.dp)) {
                item(key = "header") { Header(meta, onBack = { nav.pop() }) }
                item(key = "info") { Info(meta) }
            }
            LazyColumn(
                Modifier.weight(1f).fillMaxHeight().statusBarsPadding(),
                contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp),
            ) {
                val episode = meta.videos.firstOrNull { it.id == videoId }
                when {
                    isSeries && episode == null -> item(key = "episodes") {
                        Episodes(meta.videos, videoId) { videoId = it.id }
                    }
                    else -> {
                        if (isSeries && episode != null) item(key = "back-to-episodes") {
                            Row(
                                Modifier.fillMaxWidth().clickable { videoId = null }.padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, null, Modifier.padding(8.dp))
                                Text(
                                    listOfNotNull(
                                        episode.season?.let { s -> episode.episode?.let { e -> "S$s E$e" } },
                                        episode.title.takeIf { it.isNotBlank() },
                                    ).joinToString("  ·  "),
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                )
                            }
                        }
                        streamItems(details, play)
                    }
                }
            }
        }
        return
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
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
        titleItems(meta, videoId) { videoId = it }
        if (videoId != null) streamItems(details, play)
    }
}

/** The title's information and, for a series, its episodes. */
private fun LazyListScope.titleItems(meta: Meta, videoId: String?, onEpisode: (String) -> Unit) {
    item(key = "info") { Info(meta) }
    val isSeries = meta.videos.size > 1 || (meta.type == "series" && meta.videos.isNotEmpty())
    if (isSeries) {
        item(key = "episodes") {
            Episodes(meta.videos, videoId) { onEpisode(it.id) }
        }
    }
}

/** The streams, by addon; [play] takes the group and the stream's index. */
private fun LazyListScope.streamItems(details: MetaDetails, play: (Int, Int) -> Unit) {
    val groups = details.groups
    if (groups.isEmpty()) {
        item(key = "streams-loading") {
            Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Accent)
            }
        }
    }
    groups.forEachIndexed { g, group ->
        if (group.state == "loading") {
            item(key = "g$g-loading") {
                Text(
                    stringResource(R.string.addon_loading, group.addon),
                    Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        itemsIndexed(group.streams, key = { i, _ -> "g$g-$i" }, contentType = { _, _ -> "stream" }) { i, stream ->
            StreamCard(group.addon, stream) { play(g, i) }
        }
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
        IconButton(onClick = onBack, modifier = Modifier.statusBarsPadding().padding(4.dp)) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, null, tint = Color.White)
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

@Composable
private fun Episodes(videos: List<Video>, selected: String?, onSelect: (Video) -> Unit) {
    val seasons = remember(videos) { videos.mapNotNull { it.season }.distinct().sorted().let { s -> s.filter { it > 0 } + s.filter { it == 0 } } }
    var season by rememberSaveable(videos) {
        mutableStateOf(videos.firstOrNull { it.id == selected }?.season ?: seasons.firstOrNull())
    }
    Column {
        if (seasons.size > 1) {
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(seasons) { s ->
                    FilterChip(
                        selected = s == season, onClick = { season = s },
                        label = { Text(if (s == 0) stringResource(R.string.specials) else stringResource(R.string.season, s)) },
                    )
                }
            }
        }
        videos.filter { season == null || it.season == season }.forEach { video ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { onSelect(video) }
                    .background(if (video.id == selected) Accent.copy(alpha = 0.18f) else Color.Transparent)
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
    }
}

@Composable
private fun StreamCard(addon: String, stream: StreamItem, onPlay: () -> Unit) {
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
        Column(Modifier.padding(start = 12.dp)) {
            Text(
                (stream.name ?: addon).replace("\n", " "),
                fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            stream.description?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 6, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
