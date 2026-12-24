package io.github.batatinha.stremio.player

import android.util.Log
import io.github.batatinha.stremio.core.Segment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Recap, intro and credits of an episode, for the skip button. The core's
 * own data (Stremio's API) comes first; when it has none, which is most of
 * the time, TheIntroDB (api.skipdb.tv), as the web fork does, and IntroDB
 * (introdb.app) for what that one does not know.
 */
object SkipSegments {
    private val episode = Regex("""^(tt\d+):(\d+):(\d+)$""")
    private val cache = HashMap<String, List<Segment>>()

    /** The two databases' segments for [videoId] ("tt…:season:episode"); empty when unknown. */
    suspend fun fromIntroDb(videoId: String, durationMs: Long): List<Segment> {
        val (imdb, season, number) = episode.find(videoId)?.destructured ?: return emptyList()
        synchronized(cache) { cache[videoId] }?.let { return it }
        val segments = withContext(Dispatchers.IO) {
            val query = "imdb_id=$imdb&season=$season&episode=$number"
            val first = ask("https://api.skipdb.tv/api/segments?$query&duration=${durationMs / 1000}")?.optJSONObject("segments")
            val known = first?.let(::parse).orEmpty()
            if (known.any { it.type == "intro" }) known
            else merge(known, ask("https://api.introdb.app/segments?$query")?.let(::parse).orEmpty())
        }
        synchronized(cache) { cache[videoId] = segments }
        return segments
    }

    private fun ask(address: String): JSONObject? = runCatching {
        val connection = URL(address).openConnection() as HttpURLConnection
        connection.connectTimeout = 8_000
        connection.readTimeout = 8_000
        try {
            if (connection.responseCode != 200) null else JSONObject(connection.inputStream.bufferedReader().readText())
        } finally {
            connection.disconnect()
        }
    }.onFailure { Log.w("StremioSkip", "$address: $it") }.getOrNull()

    private fun parse(segments: JSONObject): List<Segment> {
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

    // --- marks made by hand (key "skip.marks", the web and TV format) ---

    private const val MARKS_KEY = "skip.marks"

    fun isEpisode(videoId: String?) = videoId != null && episode.matches(videoId)

    fun localMarks(videoId: String): List<Segment> {
        val all = runCatching { JSONObject(io.github.batatinha.stremio.store.LocalStore.get(MARKS_KEY) ?: "{}") }.getOrElse { JSONObject() }
        val marks = all.optJSONObject(videoId) ?: return emptyList()
        return marks.keys().asSequence().mapNotNull { type ->
            val m = marks.optJSONObject(type) ?: return@mapNotNull null
            Segment(type, m.optLong("start"), m.optLong("end")).takeIf { it.end > it.start && type in listOf("recap", "intro", "outro") }
        }.toList()
    }

    /** Saves (or with nulls clears) a hand-made segment, here and on the PC's service when there is one. */
    suspend fun saveMark(videoId: String, type: String, startMs: Long?, endMs: Long?, service: String?) {
        val all = runCatching { JSONObject(io.github.batatinha.stremio.store.LocalStore.get(MARKS_KEY) ?: "{}") }.getOrElse { JSONObject() }
        val marks = all.optJSONObject(videoId) ?: JSONObject()
        if (startMs == null || endMs == null) marks.remove(type) else marks.put(type, JSONObject().put("start", startMs).put("end", endMs))
        if (marks.length() == 0) all.remove(videoId) else all.put(videoId, marks)
        io.github.batatinha.stremio.store.LocalStore.set(MARKS_KEY, all.toString())
        if (service != null) withContext(Dispatchers.IO) {
            runCatching {
                post("$service/segments/$videoId/mark", JSONObject().put("type", type).put("start", startMs ?: JSONObject.NULL).put("end", endMs ?: JSONObject.NULL))
            }
        }
    }

    /** One segment per type; earlier lists win. */
    fun merge(vararg lists: List<Segment>): List<Segment> =
        lists.flatMap { it }.filter { it.end > it.start }.distinctBy { it.type }.sortedBy { it.start }

    // --- the PC's service: its marks, audio detection, IntroDB and TheIntroDB ---

    data class Remote(val segments: List<Segment>, val busy: Boolean)

    private fun post(url: String, body: JSONObject): String? {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 8_000
        connection.readTimeout = 15_000
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "application/json")
        return try {
            connection.outputStream.use { it.write(body.toString().toByteArray()) }
            if (connection.responseCode in 200..299) connection.inputStream.bufferedReader().readText() else null
        } finally {
            connection.disconnect()
        }
    }

    /**
     * The service's segments; when it has no intro yet and [mediaUrl] is one
     * the PC can open, it is asked to find it by the audio (busy: ask again later).
     */
    suspend fun fromService(service: String, videoId: String, durationMs: Long, mediaUrl: String?, askDetection: Boolean): Remote? = withContext(Dispatchers.IO) {
        runCatching {
            val connection = URL("$service/segments/$videoId?duration=$durationMs").openConnection() as HttpURLConnection
            connection.connectTimeout = 5_000
            connection.readTimeout = 10_000
            val data = try {
                if (connection.responseCode != 200) return@runCatching null
                JSONObject(connection.inputStream.bufferedReader().readText())
            } finally {
                connection.disconnect()
            }
            val list = data.optJSONArray("segments")
            val segments = if (list == null) emptyList() else (0 until list.length()).mapNotNull { i ->
                val o = list.optJSONObject(i) ?: return@mapNotNull null
                Segment(o.optString("type"), o.optLong("start", -1), o.optLong("end", -1)).takeIf { it.start >= 0 && it.end > it.start }
            }
            var busy = data.optString("detection") in setOf("queued", "running")
            if (askDetection && !busy && segments.none { it.type == "intro" } && mediaUrl != null) {
                post("$service/segments/$videoId/detect", JSONObject().put("url", mediaUrl).put("duration", durationMs))
                busy = true
            }
            Remote(segments, busy)
        }.onFailure { Log.w("StremioSkip", "service: $it") }.getOrNull()
    }

    /** Whether the credits have started at [timeMs]. */
    fun inCredits(segments: List<Segment>, timeMs: Long): Boolean =
        segments.any { it.type == "outro" && timeMs >= it.start }
}
