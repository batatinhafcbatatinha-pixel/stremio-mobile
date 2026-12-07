package io.github.batatinha.stremio.player

import android.util.Log
import io.github.batatinha.stremio.core.Segment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Recap, intro and credits of an episode, for the skip button. The core's
 * own data (Stremio's API) comes first; when it has none, which is most of
 * the time, TheIntroDB (api.skipdb.tv), as the web fork does.
 */
object SkipSegments {
    private val episode = Regex("""^(tt\d+):(\d+):(\d+)$""")
    private val cache = HashMap<String, List<Segment>>()

    /** TheIntroDB's segments for [videoId] ("tt…:season:episode"); empty when unknown. */
    suspend fun fromIntroDb(videoId: String, durationMs: Long): List<Segment> {
        val (imdb, season, number) = episode.find(videoId)?.destructured ?: return emptyList()
        synchronized(cache) { cache[videoId] }?.let { return it }
        val segments = withContext(Dispatchers.IO) {
            runCatching {
                val query = listOf("imdb_id" to imdb, "season" to season, "episode" to number, "duration" to (durationMs / 1000).toString())
                    .joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }
                val connection = URL("https://api.skipdb.tv/api/segments?$query").openConnection() as HttpURLConnection
                connection.connectTimeout = 8_000
                connection.readTimeout = 8_000
                try {
                    if (connection.responseCode != 200) return@runCatching emptyList()
                    parse(JSONObject(connection.inputStream.bufferedReader().readText()))
                } finally {
                    connection.disconnect()
                }
            }.onFailure { Log.w("StremioSkip", "TheIntroDB: $it") }.getOrDefault(emptyList())
        }
        synchronized(cache) { cache[videoId] = segments }
        return segments
    }

    private fun parse(data: JSONObject): List<Segment> {
        val segments = data.optJSONObject("segments") ?: return emptyList()
        return listOf("recap", "intro", "outro").mapNotNull { type ->
            val item = segments.optJSONObject(type) ?: return@mapNotNull null
            if (item.optString("match") == "out-of-range") return@mapNotNull null
            val start = item.optLong("start_ms", -1)
            val end = item.optLong("end_ms", -1)
            if (start < 0 || end <= start) null else Segment(type, start, end)
        }
    }

    /**
     * What the skip button does at [timeMs]: the recap or the intro it is in
     * (a recap followed right away by the intro skips both), as (type, to).
     */
    fun skipAt(segments: List<Segment>, timeMs: Long): Pair<String, Long>? {
        val recap = segments.firstOrNull { it.type == "recap" }
        val intro = segments.firstOrNull { it.type == "intro" }
        val current = listOfNotNull(recap, intro).firstOrNull { timeMs >= it.start && timeMs < it.end - 1_000 } ?: return null
        if (current === recap && intro != null && intro.start - recap.end < 5_000 && intro.start >= recap.start) {
            return "intro" to intro.end
        }
        return current.type to current.end
    }

    /** Whether the credits have started at [timeMs]. */
    fun inCredits(segments: List<Segment>, timeMs: Long): Boolean =
        segments.any { it.type == "outro" && timeMs >= it.start }
}
