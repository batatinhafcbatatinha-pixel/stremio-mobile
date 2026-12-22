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
    // Read so far: those that do not fit on their own are tried beside one that does.
    private val texts = mutableMapOf<String, String>()
    private var beside: SubtitleAlignment? = null

    // A torrent: the speech is sampled only from the stretch already played
    // (on the streaming server's disk), once it is long enough.
    private val torrent = TORRENT.containsMatchIn(url)
    private var playedFrom = -1L
    private var playedTo = -1L
    private var playedAt = 0L

    /** Follows the position between calls; a jump (seek) starts a new stretch. */
    private fun played(positionMs: Long) {
        val now = android.os.SystemClock.uptimeMillis()
        val elapsed = now - playedAt
        if (playedFrom < 0 || positionMs < playedTo - JUMP_MS || positionMs > playedTo + 3 * elapsed + JUMP_MS) playedFrom = positionMs
        playedTo = positionMs
        playedAt = now
    }

    /** [text] in place by the speech, or else beside a subtitle already in place. */
    private fun place(sub: Subtitle, text: String): Pair<Double, Subtitle>? {
        // One that needs many cuts belongs to another version of the film.
        val match = matcher?.evaluate(text) ?: beside?.evaluate(text)?.takeIf { it.cuts <= 1 } ?: return null
        // Mirrors of one file end up identical once in place.
        synchronized(contents) { if (!contents.add(language(sub) + "\n" + match.vtt)) return null }
        val file = File.createTempFile("sync-", ".vtt", dir)
        synchronized(files) {
            if (closed) { file.delete(); throw CancellationException() }
            files.add(file)
        }
        file.writeText(match.vtt)
        synchronized(files) { if (closed) file.delete() }
        return match.score to sub.copy(id = "sync-" + sub.id, url = file.path)
    }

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
        return body.optJSONArray("windows")?.let(SubtitleAlignment::fromJson)?.takeIf { it.isNotEmpty() }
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
                var fromMs = 0
                var toMs = duration
                if (torrent) {
                    played(positionMs)
                    // Not enough played yet: ask again later (this is not a failed try).
                    if (playedTo - playedFrom < TORRENT_PLAYED_MS) return@withLock null
                    fromMs = (playedFrom + EDGE_MS).toInt()
                    toMs = (playedTo - EDGE_MS).toInt().coerceAtMost(duration)
                }
                sampleTries++
                val windows = try {
                    runCatching { companionSpeech(service, positionMs) }.getOrNull()
                        ?: SpeechSampler.sample(url, duration, audio, fromMs, toMs, lean = torrent)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null // Unsupported container or codec, torrent still starting: try again later.
                }
                matcher = windows?.let { SubtitleAlignment(duration, it) } ?: return@withLock null
            }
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
                            val text = synchronized(texts) { texts[sub.url] } ?: read(sub.url)
                            ensureActive()
                            synchronized(texts) { texts[sub.url] = text }
                            place(sub, text)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        }
                    } }.awaitAll()
                }
                batch.forEachIndexed { index, sub -> results[sub.url] = checked[index] }
            }
            // Those that did not fit on their own: beside the first one sure of
            // its place, which then also serves the other languages.
            val failed = candidates.filter { results[it.url] == null && it.url in texts }
            if (failed.isNotEmpty() && beside == null) {
                beside = matcher!!.anchored(candidates.sortedByDescending { results[it.url] != null }.mapNotNull { texts[it.url] }.take(ANCHOR_TEXTS))
                if (beside != null) for (sub in failed) {
                    ensureActive()
                    results[sub.url] = place(sub, texts.getValue(sub.url))
                }
            }
            if (torrent && candidates.none { results[it.url] != null } && playedTo - playedFrom < TORRENT_ENOUGH_MS) {
                // Little was heard: again when more has been played.
                matcher = null
                sampleTries--
                candidates.forEach { results.remove(it.url) }
                attempts.remove(selected)
                return@withLock null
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
        private val TORRENT = Regex("""^https?://[^/]+/[0-9a-fA-F]{40}/""")
        // Played before a torrent's speech is first sampled: 3 windows of 30 s,
        // where a subtitle that others confirm is already sure of its place.
        private const val TORRENT_PLAYED_MS = 100_000L
        // While nothing fits, sampled again as the film goes on, up to this much.
        private const val TORRENT_ENOUGH_MS = 5 * 60_000L
        private const val ANCHOR_TEXTS = 6
        // Kept off the stretch's ends (a seek's first seconds, the piece being fetched).
        private const val EDGE_MS = 5_000L
        // A position this far off the expected one is a seek, not playback.
        private const val JUMP_MS = 15_000L
        private const val MAX_PER_LANGUAGE = 6
        private const val MAX_ATTEMPTS = 16
        private fun language(sub: Subtitle) = Languages.normalize(sub.lang) ?: sub.lang
        private val client = OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).build()
        // Subgen decodes 12 windows of the media: allow it time.
        private val speechClient = OkHttpClient.Builder().callTimeout(180, TimeUnit.SECONDS).readTimeout(180, TimeUnit.SECONDS).build()
    }
}
