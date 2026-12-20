package io.github.batatinha.stremio.player

import io.github.batatinha.stremio.core.Subtitle
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Per playback: every subtitle is lined up against the speech of the video and
 * only those that fit are offered, already moved into place, so nobody has to
 * touch the delay. Same rule as the TV and Web players.
 */
class AutoSubtitles(private val dir: File, private val url: String, private val duration: Int) {
    private val lock = Mutex()
    private val files = mutableListOf<File>()
    private var closed = false
    private var humanKey: Triple<String?, String?, String?>? = null
    private var humans = emptyList<Subtitle>()
    private var matcher: SubtitleAlignment? = null
    private var sampleTries = 0
    private val attempts = mutableMapOf<String, Int>()
    // url -> result (null: does not fit); one entry per subtitle checked.
    private val results = mutableMapOf<String, Pair<Double, Subtitle>?>()
    private val contents = mutableSetOf<String>()

    /** True once sampling failed for good: nothing can be verified. */
    val gaveUp get() = matcher == null && sampleTries >= SAMPLE_RETRIES

    private fun read(address: String): String {
        val request = Request.Builder().url(address).build()
        return client.newCall(request).execute().use { response ->
            check(response.isSuccessful)
            val body = requireNotNull(response.body)
            val source = body.source()
            check(!source.request(2_097_153))
            body.string()
        }
    }

    private fun human(service: String?, id: String?, filename: String?): List<Subtitle> {
        if (service == null || id == null || !id.startsWith("tt")) return emptyList()
        val endpoint = service.toHttpUrlOrNull()?.newBuilder()?.addPathSegments("human/list")
            ?.addQueryParameter("id", id)?.addQueryParameter("duration_ms", duration.toString())
            ?: return emptyList()
        if (!filename.isNullOrBlank()) endpoint.addQueryParameter("filename", filename)
        val subs = JSONObject(read(endpoint.build().toString())).getJSONArray("subtitles")
        return List(subs.length()) { i ->
            val sub = subs.getJSONObject(i)
            val lang = if (sub.optString("label").contains("Brasil")) "pt-BR" else sub.getString("lang")
            Subtitle(sub.getString("id"), lang, sub.getString("url"),
                origin = sub.optString("source"), release = sub.optString("release").ifBlank { null })
        }
    }

    /** Speech windows from Subgen on the PC (Silero VAD), when it can read the media. */
    private fun companionSpeech(service: String?, positionMs: Long): List<SubtitleAlignment.Window>? {
        // A server on the phone itself is out of the PC's reach.
        val host = url.toHttpUrlOrNull()?.host ?: return null
        if (service == null || host == "127.0.0.1" || host == "localhost") return null
        val endpoint = service.toHttpUrlOrNull()?.newBuilder()?.addPathSegments("speech")
            ?.addQueryParameter("position_ms", positionMs.coerceAtLeast(0).toString())
            ?.addQueryParameter("media", url)?.addQueryParameter("duration_ms", duration.toString())
            ?.build() ?: return null
        val body = speechClient.newCall(Request.Builder().url(endpoint).build()).execute().use { response ->
            if (!response.isSuccessful) return null
            JSONObject(requireNotNull(response.body).string())
        }
        val list = body.optJSONArray("windows") ?: return null
        return List(list.length()) { i ->
            val w = list.getJSONObject(i)
            val speech = BooleanArray(w.optInt("bins"))
            val runs = w.optJSONArray("runs")
            if (runs != null) for (r in 0 until runs.length()) {
                val run = runs.getJSONArray(r)
                val from = run.getInt(0).coerceIn(0, speech.size)
                val to = run.getInt(1).coerceIn(0, speech.size)
                if (to > from) speech.fill(true, from, to)
            }
            SubtitleAlignment.Window(w.getInt("start"), speech)
        }.filter { it.speech.isNotEmpty() }.takeIf { it.isNotEmpty() }
    }

    /**
     * The subtitles that fit, best first, at most [MAX_PER_LANGUAGE] per
     * language; null while the speech could not be sampled (try again later).
     */
    suspend fun select(addons: List<Subtitle>, service: String?, id: String?, filename: String?, audio: Int, order: List<String>, positionMs: Long): List<Subtitle>? =
        withContext(Dispatchers.IO) { lock.withLock {
            val key = Triple(service, id, filename)
            if (humanKey != key) {
                humans = runCatching { human(service, id, filename) }.getOrDefault(emptyList())
                humanKey = key
            }
            val available = (humans + addons).distinctBy { it.url }
            val selected = order.firstOrNull { lang -> available.any { language(it) == lang } }
            val candidates = available.filter { language(it) == selected }
            if (candidates.isEmpty()) return@withLock emptyList<Subtitle>()
            if (matcher == null) {
                if (sampleTries >= SAMPLE_RETRIES) return@withLock emptyList<Subtitle>()
                sampleTries++
                val windows = try {
                    runCatching { companionSpeech(service, positionMs) }.getOrNull()
                        ?: SpeechSampler.sample(url, duration, audio)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null // Unsupported container or codec, torrent still starting: try again later.
                }
                matcher = windows?.let { SubtitleAlignment(duration, it) } ?: return@withLock null
            }
            val matcher = matcher!!
            dir.mkdirs()
            // Addons may return hundreds of releases: bound the work per language.
            val todo = candidates.filterNot { it.url in results }.filter { sub ->
                val lang = language(sub)
                val count = attempts[lang] ?: 0
                (count < MAX_ATTEMPTS).also { if (it) attempts[lang] = count + 1 }
            }
            for (batch in todo.chunked(3)) {
                ensureActive()
                val checked = coroutineScope {
                    batch.map { sub -> async {
                        try {
                            val text = read(sub.url)
                            ensureActive()
                            val match = matcher.evaluate(text) ?: return@async null
                            // Mirrors of one file end up identical once in place.
                            synchronized(contents) { if (!contents.add(language(sub) + "\n" + match.vtt)) return@async null }
                            val file = File.createTempFile("sync-", ".vtt", dir)
                            synchronized(files) {
                                if (closed) { file.delete(); throw CancellationException() }
                                files.add(file)
                            }
                            file.writeText(match.vtt)
                            synchronized(files) { if (closed) file.delete() }
                            match.score to sub.copy(id = "sync-" + sub.id, url = file.path)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        }
                    } }.awaitAll()
                }
                batch.forEachIndexed { index, sub -> results[sub.url] = checked[index] }
            }
            results.values.filterNotNull().groupBy { language(it.second) }.values.flatMap { group ->
                group.sortedByDescending { it.first }.take(MAX_PER_LANGUAGE).map { it.second }
            }
        } }

    fun close() = synchronized(files) {
        closed = true
        files.forEach { it.delete() }
    }

    companion object {
        const val SAMPLE_RETRIES = 3
        const val SAMPLE_RETRY_MS = 30_000L
        private const val MAX_PER_LANGUAGE = 6
        private const val MAX_ATTEMPTS = 16
        private fun language(sub: Subtitle) = Languages.normalize(sub.lang) ?: sub.lang
        private val client = OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).build()
        // Subgen decodes 12 windows of the media: allow it time.
        private val speechClient = OkHttpClient.Builder().callTimeout(180, TimeUnit.SECONDS).readTimeout(180, TimeUnit.SECONDS).build()
    }
}
