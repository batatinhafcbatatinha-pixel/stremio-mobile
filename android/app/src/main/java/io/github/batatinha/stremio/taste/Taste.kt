package io.github.batatinha.stremio.taste

import io.github.batatinha.stremio.core.Preview
import io.github.batatinha.stremio.core.Watched
import io.github.batatinha.stremio.store.CustomLists
import io.github.batatinha.stremio.store.LocalStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Taste profile and recommendations from what was watched on this phone, as
 * in the web and TV apps (common/tasteProfile.js): genres, cast and
 * directors from Cinemeta (each watched title's meta, cached under
 * "taste.meta"); candidates are Cinemeta's top and best rated per genre.
 */
object Taste {
    private const val CINEMETA = "https://v3-cinemeta.strem.io"
    private const val CACHE_KEY = "taste.meta"
    private const val CACHE_MAX = 1000
    private const val TTL_MS = 30L * 24 * 60 * 60 * 1000
    private const val MAX_SEEDS = 40
    private const val TOP_GENRES = 3
    private const val HOUR_MS = 3_600_000.0
    private const val MIN_SEED_MS = 15 * 60 * 1000L

    private val client = OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).build()

    data class Weighted(val name: String, val weight: Double)
    data class Profile(val genres: List<Weighted>, val people: List<Weighted>, val types: Map<String, Double>)
    private data class Seed(val id: String, val type: String, val weight: Double)
    private data class Slim(val genres: List<String>, val director: List<String>, val cast: List<String>, val at: Long)

    private fun isImdb(id: String) = Regex("^tt\\d+$").matches(id)

    private fun finished(w: Watched) = w.timesWatched > 0 || w.flaggedWatched > 0

    /** Titles already seen (any time watched, or marked watched). */
    fun seenIds(history: List<Watched>): Set<String> = history.filter { it.overallMs > 0 || finished(it) }.map { it.id }.toSet()

    private fun seeds(history: List<Watched>): List<Seed> = history
        .filter { isImdb(it.id) && it.type in setOf("movie", "series") && (it.overallMs >= MIN_SEED_MS || finished(it)) }
        .map { Seed(it.id, it.type, ln(1 + max(0.0, it.overallMs / HOUR_MS)) + (if (finished(it)) 1.0 else 0.0) + (if (it.removed) 0.0 else 0.5)) }
        .sortedByDescending { it.weight }
        .take(MAX_SEEDS)

    private fun ranked(weights: Map<String, Double>) = weights.entries.sortedByDescending { it.value }.map { Weighted(it.key, it.value) }

    private fun buildProfile(seeds: List<Seed>, metas: Map<String, Slim>): Profile {
        val genres = HashMap<String, Double>()
        val people = HashMap<String, Double>()
        val types = HashMap<String, Double>()
        seeds.forEach { seed ->
            types[seed.type] = (types[seed.type] ?: 0.0) + seed.weight
            val meta = metas[seed.id] ?: return@forEach
            meta.genres.forEach { genres[it] = (genres[it] ?: 0.0) + seed.weight }
            meta.director.forEach { people[it] = (people[it] ?: 0.0) + seed.weight }
            meta.cast.take(4).forEach { people[it] = (people[it] ?: 0.0) + seed.weight * 0.5 }
        }
        return Profile(ranked(genres), ranked(people), types)
    }

    private fun strings(o: JSONObject, name: String): List<String> {
        val array = o.optJSONArray(name) ?: return emptyList()
        return (0 until array.length()).mapNotNull { array.optString(it).takeIf { s -> s.isNotEmpty() } }
    }

    private fun score(candidates: List<JSONObject>, profile: Profile, excluded: Set<String>): List<JSONObject> {
        val genreWeights = profile.genres.associate { it.name to it.weight }
        val peopleWeights = profile.people.associate { it.name to it.weight }
        val maxGenre = profile.genres.firstOrNull()?.weight ?: 1.0
        val maxPerson = profile.people.firstOrNull()?.weight ?: 1.0
        val seen = HashSet<String>()
        return candidates
            .filter { val id = it.optString("id"); isImdb(id) && id !in excluded && seen.add(id) }
            .map { meta ->
                val genres = strings(meta, "genres")
                val genreScore = genres.sumOf { (genreWeights[it] ?: 0.0) / maxGenre } / max(1.0, sqrt(genres.size.toDouble()))
                val people = strings(meta, "director") + strings(meta, "cast").take(4)
                val peopleScore = people.sumOf { (peopleWeights[it] ?: 0.0) / maxPerson }
                val rating = meta.optString("imdbRating").toDoubleOrNull() ?: 6.0
                meta to genreScore + 0.6 * peopleScore + 0.15 * rating
            }
            .sortedByDescending { it.second }
            .map { it.first }
    }

    // --- network / cache ---

    private fun fetch(url: String): JSONObject? = runCatching {
        client.newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (!response.isSuccessful) null else JSONObject(response.body?.string() ?: return null)
        }
    }.getOrNull()

    private fun loadCache(): MutableMap<String, Slim> {
        val root = runCatching { JSONObject(LocalStore.get(CACHE_KEY) ?: "{}") }.getOrElse { JSONObject() }
        val out = HashMap<String, Slim>()
        root.keys().forEach { id ->
            val o = root.optJSONObject(id) ?: return@forEach
            out[id] = Slim(strings(o, "genres"), strings(o, "director"), strings(o, "cast"), o.optLong("at"))
        }
        return out
    }

    private fun saveCache(cache: Map<String, Slim>) {
        val root = JSONObject()
        cache.entries.sortedByDescending { it.value.at }.take(CACHE_MAX).forEach { (id, m) ->
            root.put(id, JSONObject().put("genres", JSONArray(m.genres)).put("director", JSONArray(m.director)).put("cast", JSONArray(m.cast)).put("at", m.at))
        }
        LocalStore.set(CACHE_KEY, root.toString())
    }

    private suspend fun seedMetas(seeds: List<Seed>): Map<String, Slim> = coroutineScope {
        val cache = loadCache()
        val now = System.currentTimeMillis()
        val missing = seeds.filter { cache[it.id]?.let { m -> now - m.at > TTL_MS } ?: true }
        missing.map { seed ->
            async(Dispatchers.IO) {
                fetch("$CINEMETA/meta/${seed.type}/${seed.id}.json")?.optJSONObject("meta")?.let { meta ->
                    val genres = strings(meta, "genres").ifEmpty { strings(meta, "genre") }
                    seed.id to Slim(genres, strings(meta, "director"), strings(meta, "cast").take(6), now)
                }
            }
        }.awaitAll().filterNotNull().forEach { (id, slim) -> cache[id] = slim }
        if (missing.isNotEmpty()) saveCache(cache)
        cache
    }

    private suspend fun candidates(profile: Profile, onlyType: String? = null): List<JSONObject> = coroutineScope {
        val types = onlyType?.let { listOf(it) } ?: profile.types.keys.filter { it == "movie" || it == "series" }
        val genres = profile.genres.take(TOP_GENRES).map { it.name }
        types.flatMap { type -> genres.flatMap { genre -> listOf("top", "imdbRating").map { Triple(type, it, genre) } } }
            .map { (type, catalog, genre) ->
                async(Dispatchers.IO) {
                    val metas = fetch("$CINEMETA/catalog/$type/$catalog/genre=${URLEncoder.encode(genre, "UTF-8").replace("+", "%20")}.json")?.optJSONArray("metas")
                    if (metas == null) emptyList() else (0 until metas.length()).mapNotNull { metas.optJSONObject(it) }
                }
            }.awaitAll().flatten()
    }

    private fun toPreview(meta: JSONObject) = Preview(meta.optString("id"), meta.optString("type"), meta.optString("name"), meta.optString("poster").takeIf { it.isNotEmpty() }, "poster")

    /** "Recomendado para você": never what was already watched, nor abandoned. */
    suspend fun recommend(history: List<Watched>, limit: Int = 20): Pair<Profile?, List<Preview>> = withContext(Dispatchers.Default) {
        val abandoned = CustomLists.abandonedIds()
        val seeds = seeds(history.filter { it.id !in abandoned })
        if (seeds.isEmpty()) return@withContext null to emptyList()
        val profile = buildProfile(seeds, seedMetas(seeds))
        if (profile.genres.isEmpty()) return@withContext profile to emptyList()
        val excluded = history.map { it.id }.toSet() + abandoned
        profile to score(candidates(profile), profile, excluded).take(limit).map(::toPreview)
    }

    /** Favourite genres and people from the cached metas only (statistics; no network). */
    fun profileFromCache(history: List<Watched>): Profile? {
        val seeds = seeds(history)
        return if (seeds.isEmpty()) null else buildProfile(seeds, loadCache())
    }

    /** "Semelhantes": same type, its genres and people, nothing already seen. */
    suspend fun similarTo(id: String, type: String, history: List<Watched>, limit: Int = 12): List<Preview> = withContext(Dispatchers.Default) {
        if (!isImdb(id) || type !in setOf("movie", "series")) return@withContext emptyList()
        val seed = Seed(id, type, 1.0)
        val profile = buildProfile(listOf(seed), seedMetas(listOf(seed)))
        if (profile.genres.isEmpty()) return@withContext emptyList()
        score(candidates(profile, type), profile, setOf(id) + CustomLists.abandonedIds() + seenIds(history)).take(limit).map(::toPreview)
    }

    /** "Mais do diretor": the films of the title's first director, oldest first. */
    suspend fun moreFromDirector(id: String, type: String, limit: Int = 20): Pair<String?, List<Preview>> = withContext(Dispatchers.Default) {
        if (!isImdb(id) || type != "movie") return@withContext null to emptyList()
        val director = seedMetas(listOf(Seed(id, type, 1.0)))[id]?.director?.firstOrNull() ?: return@withContext null to emptyList()
        val results = withContext(Dispatchers.IO) {
            fetch("$CINEMETA/catalog/movie/top/search=${URLEncoder.encode(director, "UTF-8").replace("+", "%20")}.json")?.optJSONArray("metas")
        } ?: return@withContext director to emptyList()
        val found = (0 until results.length()).mapNotNull { results.optJSONObject(it) }.filter { isImdb(it.optString("id")) && it.optString("id") != id }
        val details = seedMetas(found.map { Seed(it.optString("id"), "movie", 1.0) })
        director to found
            .filter { details[it.optString("id")]?.director?.contains(director) == true }
            .sortedBy { it.optString("releaseInfo").take(4).toIntOrNull() ?: 9999 }
            .take(limit)
            .map(::toPreview)
    }
}
