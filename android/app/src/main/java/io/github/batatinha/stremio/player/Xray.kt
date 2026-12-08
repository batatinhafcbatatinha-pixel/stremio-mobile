package io.github.batatinha.stremio.player

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * X-Ray: actor, character and photo, and who is in the scene. Ported from the
 * web app (src/common/xray): open sources that need no key, TVmaze for series
 * (with the episode's guests) and Wikidata for movies. Cinemeta only has names.
 *
 * Nothing is fetched until the player is paused.
 */
object Xray {
    data class Member(val actor: String, val character: String?, val photo: String?, val guest: Boolean)

    /** A subtitle line, in seconds. */
    data class Cue(val start: Double, val end: Double, val text: String)

    private const val TAG = "StremioXray"
    private const val CACHE_DAYS = 7
    private const val MAX_CAST = 30
    private const val MAX_SUBTITLE = 2 * 1024 * 1024

    private val memory = HashMap<String, List<Member>>()
    private val cues = object : LinkedHashMap<String, List<Cue>>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<Cue>>?) = size > 8
    }

    // -- cast --

    /** [videoId]: the episode ("tt0903747:1:3") or the movie ("tt0133093"). [billing]: Cinemeta's cast, top billed first. */
    suspend fun cast(context: Context, videoId: String, billing: List<String>): List<Member> = withContext(Dispatchers.IO) {
        val parts = videoId.split(':')
        val imdbId = parts[0]
        if (!Regex("""^tt\d+$""").matches(imdbId)) return@withContext emptyList()
        val series = parts.size == 3
        val key = if (series) videoId else imdbId
        synchronized(memory) { memory[key] }?.let { return@withContext it }
        readCache(context, key)?.let { cached ->
            synchronized(memory) { memory[key] = cached }
            return@withContext cached
        }
        val loaded = runCatching {
            if (series) seriesCast(imdbId, parts[1].toIntOrNull(), parts[2].toIntOrNull()) else movieCast(imdbId, billing)
        }.onFailure { Log.w(TAG, "cast for $key: $it") }.getOrDefault(emptyList()).take(MAX_CAST)
        if (loaded.isNotEmpty()) {
            synchronized(memory) { memory[key] = loaded }
            writeCache(context, key, loaded)
        }
        loaded
    }

    private fun https(url: String?) = url?.takeIf { it.isNotEmpty() }?.replaceFirst(Regex("^http:"), "https:")

    private fun fromTvmaze(credit: JSONObject, guest: Boolean): Member? {
        val person = credit.optJSONObject("person") ?: return null
        val actor = person.optString("name").takeIf { it.isNotEmpty() } ?: return null
        val character = credit.optJSONObject("character")
        return Member(
            actor = actor,
            character = character?.optString("name")?.takeIf { it.isNotEmpty() },
            // The actor's own photo first: it is who the viewer sees on screen.
            photo = https(person.optJSONObject("image")?.optString("medium")) ?: https(character?.optJSONObject("image")?.optString("medium")),
            guest = guest,
        )
    }

    private fun seriesCast(imdbId: String, season: Int?, episode: Int?): List<Member> {
        val show = getJson("https://api.tvmaze.com/lookup/shows?imdb=$imdbId") as? JSONObject ?: return emptyList()
        val id = show.optInt("id").takeIf { it > 0 } ?: return emptyList()
        val main = (getJson("https://api.tvmaze.com/shows/$id/cast") as? JSONArray).objects().mapNotNull { fromTvmaze(it, false) }
        val guests = if (season != null && episode != null) runCatching {
            val found = getJson("https://api.tvmaze.com/shows/$id/episodebynumber?season=$season&number=$episode") as? JSONObject
            val episodeId = found?.optInt("id")?.takeIf { it > 0 } ?: return@runCatching emptyList()
            (getJson("https://api.tvmaze.com/episodes/$episodeId/guestcast") as? JSONArray).objects().mapNotNull { fromTvmaze(it, true) }
        }.getOrDefault(emptyList()) else emptyList()
        val seen = main.map { it.actor }.toSet()
        return main + guests.filter { it.actor !in seen }
    }

    private fun movieCast(imdbId: String, billing: List<String>): List<Member> {
        val query = """SELECT ?actor ?actorLabel ?roleLabel ?image WHERE {
            ?film wdt:P345 "$imdbId" .
            { ?film p:P161 ?statement . ?statement ps:P161 ?actor . }
            UNION { ?film p:P725 ?statement . ?statement ps:P725 ?actor . }
            OPTIONAL { ?statement pq:P453 ?role . }
            OPTIONAL { ?actor wdt:P18 ?image . }
            SERVICE wikibase:label { bd:serviceParam wikibase:language "en,pt". }
        }"""
        val data = getJson(
            "https://query.wikidata.org/sparql?format=json&query=" + URLEncoder.encode(query, "UTF-8"),
            accept = "application/sparql-results+json",
        ) as? JSONObject ?: return emptyList()
        val qid = Regex("""^Q\d+$""")
        val byActor = LinkedHashMap<String, Member>()
        data.optJSONObject("results")?.optJSONArray("bindings").objects().forEach { row ->
            val actor = row.optJSONObject("actorLabel")?.optString("value")?.takeIf { it.isNotEmpty() && !qid.matches(it) } ?: return@forEach
            val role = row.optJSONObject("roleLabel")?.optString("value")?.takeIf { it.isNotEmpty() && !qid.matches(it) }
            val image = row.optJSONObject("image")?.optString("value")?.let { "${https(it)}?width=240" }
            val current = byActor[actor]
            byActor[actor] = Member(actor, current?.character ?: role, current?.photo ?: image, false)
        }
        // Wikidata has no billing order: Cinemeta's list (top billed) leads.
        fun rank(m: Member) = billing.indexOf(m.actor).let { if (it == -1) billing.size else it }
        return byActor.values.sortedBy(::rank)
    }

    // -- in this scene --

    /** The cues of a subtitle file (SRT or WebVTT), cached; empty when it cannot be read. */
    suspend fun cues(url: String): List<Cue> = withContext(Dispatchers.IO) {
        synchronized(cues) { cues[url] }?.let { return@withContext it }
        val parsed = runCatching {
            val text = fetch(url, null)
            if (text.length > MAX_SUBTITLE) emptyList() else parseCues(text)
        }.getOrDefault(emptyList())
        synchronized(cues) { cues[url] = parsed }
        parsed
    }

    private val timeRegex = Regex("""(?:(\d+):)?(\d{1,2}):(\d{2})[,.](\d{1,3})""")

    private fun timeOf(value: String): Double? {
        val m = timeRegex.find(value) ?: return null
        val (h, min, s, ms) = m.destructured
        return (h.toIntOrNull() ?: 0) * 3600.0 + min.toInt() * 60 + s.toInt() + ms.padEnd(3, '0').toInt() / 1000.0
    }

    fun parseCues(source: String): List<Cue> =
        source.replace(Regex("\r\n?"), "\n").split(Regex("\n{2,}")).mapNotNull { block ->
            val lines = block.split('\n')
            val timing = lines.indexOfFirst { "-->" in it }
            if (timing == -1) return@mapNotNull null
            val (from, to) = lines[timing].split("-->", limit = 2).let { it[0] to it.getOrElse(1) { "" } }
            val start = timeOf(from) ?: return@mapNotNull null
            val end = timeOf(to) ?: return@mapNotNull null
            val text = lines.drop(timing + 1).joinToString(" ")
                .replace(Regex("<[^>]*>"), "")
                .replace(Regex("""\{[^}]*\}"""), "")
                .trim()
            if (text.isEmpty()) null else Cue(start, end, text)
        }

    // Words that show up in character names but are not names.
    private val notNames = setOf(
        "the", "and", "mr", "mrs", "ms", "miss", "dr", "doctor", "agent", "officer", "detective", "captain", "sir", "lady", "lord",
        "young", "old", "little", "big", "self", "himself", "herself", "themselves", "voice", "narrator", "uncredited", "jr", "sr",
        "man", "woman", "boy", "girl", "guy", "kid", "mom", "dad", "father", "mother", "brother", "sister", "king", "queen",
    )

    /** The words of a character name worth looking for ("Walter 'Walt' White" -> Walter, Walt, White). */
    fun nameWords(character: String): List<String> =
        character.split(Regex("""[\s"'“”‘’()/,.\-]+"""))
            .filter { it.length >= 3 && it[0].isUpperCase() && it.lowercase() !in notNames }
            .distinct()

    /** Indexes of the characters named between [time] - [windowSeconds] and [time], most recent first. */
    fun namedInScene(cues: List<Cue>, time: Double, characters: List<String?>, windowSeconds: Double = 180.0): List<Int> {
        val recent = cues.filter { it.start <= time && it.end >= time - windowSeconds }
        if (recent.isEmpty()) return emptyList()
        val lastSeen = HashMap<Int, Double>()
        characters.forEachIndexed { index, character ->
            val words = character?.let(::nameWords).orEmpty()
            if (words.isEmpty()) return@forEachIndexed
            // Capitalised, whole word: "White" the name, not "white" the colour.
            val pattern = Regex("""(^|[^\p{L}])(${words.joinToString("|") { Regex.escape(it) }})(?![\p{L}])""")
            recent.forEach { cue ->
                if (pattern.containsMatchIn(cue.text)) lastSeen[index] = maxOf(lastSeen[index] ?: 0.0, cue.start)
            }
        }
        return lastSeen.entries.sortedByDescending { it.value }.map { it.key }
    }

    // -- plumbing --

    private fun JSONArray?.objects(): List<JSONObject> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

    /** JSON, one more try when the server stumbles (Wikidata answers 502/503 for a moment). */
    private fun getJson(url: String, accept: String? = null, retries: Int = 1): Any? {
        repeat(retries + 1) { attempt ->
            try {
                val text = fetch(url, accept)
                return if (text.trimStart().startsWith("[")) JSONArray(text) else JSONObject(text)
            } catch (error: ServerError) {
                if (attempt < retries) Thread.sleep(1500)
            } catch (error: NotFound) {
                return null
            }
        }
        return null
    }

    private class ServerError : Exception()
    private class NotFound : Exception()

    private fun fetch(url: String, accept: String?): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 10_000
            // Wikidata asks every client to say what it is.
            connection.setRequestProperty("User-Agent", "StremioMobileXray/1.0")
            accept?.let { connection.setRequestProperty("Accept", it) }
            val code = connection.responseCode
            if (code >= 500) throw ServerError()
            if (code >= 400) throw NotFound()
            return connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    private fun prefs(context: Context) = context.getSharedPreferences("xray", Context.MODE_PRIVATE)

    private fun readCache(context: Context, key: String): List<Member>? = runCatching {
        val o = JSONObject(prefs(context).getString(key, null) ?: return null)
        if (System.currentTimeMillis() - o.getLong("at") > CACHE_DAYS * 86_400_000L) return null
        o.getJSONArray("cast").objects().map {
            Member(it.getString("actor"), it.optString("character").ifEmpty { null }, it.optString("photo").ifEmpty { null }, it.optBoolean("guest"))
        }
    }.getOrNull()

    private fun writeCache(context: Context, key: String, cast: List<Member>) {
        val array = JSONArray()
        cast.forEach {
            array.put(JSONObject().put("actor", it.actor).put("character", it.character ?: "").put("photo", it.photo ?: "").put("guest", it.guest))
        }
        prefs(context).edit().putString(key, JSONObject().put("at", System.currentTimeMillis()).put("cast", array).toString()).apply()
    }
}
