package io.github.batatinha.stremio.player

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * X-Ray cast: actor, character and photo (who is on screen: Faces). Ported from the
 * web app (src/common/xray): open sources that need no key, TVmaze for series
 * (with the episode's guests) and Wikidata for movies. Cinemeta only has names.
 *
 * Nothing is fetched until the player is paused.
 */
object Xray {
    data class Member(val actor: String, val character: String?, val photo: String?, val guest: Boolean, val dubber: String? = null)

    private const val TAG = "StremioXray"
    private const val CACHE_DAYS = 7
    private const val MAX_CAST = 30

    private val memory = object : LinkedHashMap<String, List<Member>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<Member>>?) = size > 32
    }

    // -- cast --

    /** [videoId]: the episode ("tt0903747:1:3") or the movie ("tt0133093"). [billing]: Cinemeta's cast, top billed first. */
    suspend fun cast(context: Context, videoId: String, billing: List<String>, service: String? = null): List<Member> = withContext(Dispatchers.IO) {
        val parts = videoId.split(':')
        val imdbId = parts[0]
        if (!Regex("""^tt\d+$""").matches(imdbId)) return@withContext emptyList()
        val series = parts.size == 3
        val key = if (series) videoId else "v3-$imdbId"
        synchronized(memory) { memory[key] }?.let { return@withContext it }
        readCache(context, key)?.let { cached ->
            synchronized(memory) { memory[key] = cached }
            return@withContext cached
        }
        val loaded = runCatching {
            if (series) {
                runCatching { seriesCast(imdbId, parts[1].toIntOrNull(), parts[2].toIntOrNull()) }
                    .getOrDefault(emptyList()).ifEmpty { companionCast(service, imdbId, billing) }
            } else {
                companionCast(service, imdbId, billing).ifEmpty { movieCast(imdbId, billing) }
            }
        }.onFailure { Log.w(TAG, "cast for $key: $it") }.getOrDefault(emptyList()).take(MAX_CAST)
        Log.d(TAG, "cast for $key: ${loaded.size}")
        if (loaded.isNotEmpty()) {
            synchronized(memory) { memory[key] = loaded }
            writeCache(context, key, loaded)
        }
        loaded
    }

    private fun companionCast(service: String?, id: String, billing: List<String>): List<Member> {
        if (service.isNullOrBlank()) return emptyList()
        return runCatching {
            val conn = URL(service.trimEnd('/') + "/xray/cast").openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = 1800
                conn.readTimeout = 8000
                conn.requestMethod = "POST"
                conn.setRequestProperty("Content-Type", "application/json")
                conn.doOutput = true
                val body = JSONObject().put("imdbId", id).put("billing", JSONArray(billing.take(12)))
                conn.outputStream.use { it.write(body.toString().toByteArray()) }
                JSONArray(conn.inputStream.bufferedReader().use { it.readText() }).objects().mapNotNull {
                    val actor = it.optString("actor").takeIf { name -> name.isNotBlank() } ?: return@mapNotNull null
                    Member(actor, if (it.isNull("character")) null else it.optString("character"),
                        if (it.isNull("photo")) null else https(it.optString("photo")), false)
                }
            } finally { conn.disconnect() }
        }.getOrDefault(emptyList())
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

    private suspend fun seriesCast(imdbId: String, season: Int?, episode: Int?): List<Member> = coroutineScope {
        val show = getJson("https://api.tvmaze.com/lookup/shows?imdb=$imdbId") as? JSONObject ?: return@coroutineScope emptyList()
        val id = show.optInt("id").takeIf { it > 0 } ?: return@coroutineScope emptyList()
        val credits = async(Dispatchers.IO) { runCatching { (getJson("https://api.tvmaze.com/shows/$id/cast") as? JSONArray).objects().mapNotNull { fromTvmaze(it, false) } }.getOrDefault(emptyList()) }
        val guests = if (season != null && episode != null) runCatching {
            val found = getJson("https://api.tvmaze.com/shows/$id/episodebynumber?season=$season&number=$episode") as? JSONObject
            val episodeId = found?.optInt("id")?.takeIf { it > 0 } ?: return@runCatching emptyList()
            (getJson("https://api.tvmaze.com/episodes/$episodeId/guestcast") as? JSONArray).objects().mapNotNull { fromTvmaze(it, true) }
        }.getOrDefault(emptyList()) else emptyList()
        val main = credits.await()
        val seen = main.map { it.actor }.toSet()
        main + guests.filter { it.actor !in seen }
    }

    // 'mul': Wikidata keeps many people's names only as the multilingual
    // label; without it Hugo Weaving was a bare Q42204 and left out of The Matrix.
    private fun movieCast(imdbId: String, billing: List<String>): List<Member> {
        val query = """SELECT ?actor ?actorLabel ?roleLabel ?image WHERE {
            ?film wdt:P345 "$imdbId" .
            { ?film p:P161 ?statement . ?statement ps:P161 ?actor . }
            UNION { ?film p:P725 ?statement . ?statement ps:P725 ?actor . }
            OPTIONAL { ?statement pq:P453 ?role . }
            OPTIONAL { ?actor wdt:P18 ?image . }
            SERVICE wikibase:label { bd:serviceParam wikibase:language "en,mul,pt". }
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

    // "xray2": casts kept before the 'mul' labels lack those actors.
    private fun prefs(context: Context) = context.getSharedPreferences("xray2", Context.MODE_PRIVATE)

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
