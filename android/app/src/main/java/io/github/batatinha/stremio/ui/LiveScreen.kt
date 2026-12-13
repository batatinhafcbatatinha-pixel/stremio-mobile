package io.github.batatinha.stremio.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.batatinha.stremio.R
import io.github.batatinha.stremio.core.Actions
import io.github.batatinha.stremio.core.Catalogs
import io.github.batatinha.stremio.core.Core
import io.github.batatinha.stremio.core.Preview
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * Live TV, as in the web and TV apps: the channel catalogs of the installed
 * addons (type "tv"). A tap tunes in (the first playable source starts at
 * once); in the player, CH+/CH− (or its buttons) move along the row the
 * channel was picked in. What is on air comes from the addon's guide (the
 * channel meta's videos with startTime/endTime, as stremio-livetv gives).
 */
object Lineup {
    private var channels: List<Preview> = emptyList()
    /** +1 / −1 from the remote or the player's buttons. */
    val steps = MutableSharedFlow<Int>(extraBufferCapacity = 4)

    fun set(row: List<Preview>) { channels = row }

    fun contains(id: String?) = id != null && channels.any { it.id == id }

    /** The channel [step] away from [id], wrapping around; null outside a lineup. */
    fun neighbour(id: String?, step: Int): Preview? {
        val index = channels.indexOfFirst { it.id == id }
        if (index < 0 || channels.size < 2) return null
        return channels[(index + step + channels.size) % channels.size]
    }
}

object Guide {
    private const val CACHE_MS = 5 * 60 * 1000L
    // stremio-livetv fills days without a schedule with blocks named like this.
    private const val NO_SCHEDULE = "Sem programação"
    private val client = OkHttpClient.Builder().callTimeout(10, TimeUnit.SECONDS).build()
    private val cache = HashMap<String, Pair<Long, List<Programme>>>()

    data class Programme(val title: String, val start: Long, val end: Long)
    data class OnAir(val title: String, val progress: Float, val minutesLeft: Long)

    suspend fun load(addonUrl: String, type: String, id: String): List<Programme> = withContext(Dispatchers.IO) {
        val base = addonUrl.removeSuffix("/manifest.json").trimEnd('/')
        val key = "$base|$type|$id"
        synchronized(cache) { cache[key]?.takeIf { System.currentTimeMillis() - it.first < CACHE_MS }?.let { return@withContext it.second } }
        val enc = { s: String -> URLEncoder.encode(s, "UTF-8").replace("+", "%20") }
        val list = runCatching {
            client.newCall(Request.Builder().url("$base/meta/${enc(type)}/${enc(id)}.json").build()).execute().use { response ->
                val videos = JSONObject(response.body?.string() ?: "{}").optJSONObject("meta")?.optJSONArray("videos")
                if (videos == null) emptyList() else (0 until videos.length()).mapNotNull { i ->
                    val v = videos.optJSONObject(i) ?: return@mapNotNull null
                    val start = runCatching { Instant.parse(v.optString("startTime")).toEpochMilli() }.getOrNull() ?: return@mapNotNull null
                    val end = runCatching { Instant.parse(v.optString("endTime")).toEpochMilli() }.getOrNull() ?: return@mapNotNull null
                    Programme(v.optString("title").ifEmpty { v.optString("name") }, start, end)
                }
            }
        }.getOrDefault(emptyList())
        synchronized(cache) { cache[key] = System.currentTimeMillis() to list }
        list
    }

    fun onAir(programmes: List<Programme>, now: Long = System.currentTimeMillis()): OnAir? {
        val p = programmes.firstOrNull { it.start <= now && now < it.end } ?: return null
        if (p.title.isEmpty() || p.title == NO_SCHEDULE) return null
        return OnAir(p.title, (now - p.start).toFloat() / (p.end - p.start), (p.end - now + 59_999) / 60_000)
    }
}

@Composable
fun LiveScreen(nav: Navigator) {
    val live by Core.flow<Catalogs>("search").collectAsState()
    LaunchedEffect(Unit) {
        Core.send(Actions.loadLive(), "search")
        Core.send(Actions.loadRange(0, 40), "search")
    }
    val rows = live?.rows.orEmpty().filter { it.type == "tv" && it.items.isNotEmpty() }
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PaddingValues(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { SectionTitle(stringResource(R.string.live_tv)) }
        if (rows.isEmpty()) item {
            Text(stringResource(R.string.live_empty), Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items(rows, key = { it.key }) { row ->
            val addonUrl = row.key.substringBefore('|')
            Column {
                SectionTitle(row.title)
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(row.items, key = { it.id }) { channel ->
                        ChannelCard(channel, addonUrl) {
                            Lineup.set(row.items)
                            nav.push(Route.Details(channel.type, channel.id, channel.id, autoplay = true))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChannelCard(channel: Preview, addonUrl: String, onTune: () -> Unit) {
    val onAir by produceState<Guide.OnAir?>(null, channel.id) {
        delay(300)
        val programmes = Guide.load(addonUrl, channel.type, channel.id)
        while (true) {
            value = Guide.onAir(programmes)
            delay(30_000)
        }
    }
    Column(Modifier.width(posterWidth() * 4 / 3)) {
        Poster(channel.poster, channel.name, posterWidth() * 4 / 3, "landscape", onClick = onTune)
        Text(channel.name, Modifier.padding(top = 4.dp), fontSize = 13.sp, maxLines = 1)
        onAir?.let { now ->
            Text(now.title, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            Box(Modifier.padding(top = 3.dp).fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)).background(Surface2)) {
                Box(Modifier.fillMaxWidth(now.progress.coerceIn(0f, 1f)).height(3.dp).background(Accent))
            }
            Text(stringResource(R.string.minutes_left, now.minutesLeft.toInt()), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
