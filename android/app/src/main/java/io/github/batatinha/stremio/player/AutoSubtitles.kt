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

    // A torrent: listened to a stretch at a time, ahead of the film.
    private val torrent = TORRENT.containsMatchIn(url)
    // Heard so far: they serve any language, also when this one was left halfway.
    private val heard = mutableListOf<SubtitleAlignment.Window>()

    /**
     * Listens where the subtitles have dialogue until one of them is sure of
     * its place; null when none is. The film comes first: while a torrent's
     * download is not [roomy], it is the stretch just played, already on the
     * server's disk, that is listened to.
     */
    private suspend fun listen(candidates: List<Subtitle>, audio: Int, position: () -> Long, roomy: () -> Boolean): SubtitleAlignment? = coroutineScope {
        // The first few that come say where to listen, not the slowest addon's;
        // the others still count when the sound is compared.
        val known = java.util.concurrent.CopyOnWriteArrayList<String>()
        val useful = java.util.concurrent.CopyOnWriteArrayList<List<LongRange>>()
        val enough = CompletableDeferred<Unit>()
        val readers = launch {
            candidates.take(ANCHOR_TEXTS).map { sub -> launch {
                val text = synchronized(texts) { texts[sub.url] } ?: try {
                    runInterruptible { read(sub.url) }.also { synchronized(texts) { texts[sub.url] = it } }
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    return@launch
                }
                known += text
                // Signs and songs only: they say nothing about the dialogue.
                SubtitleAlignment.spans(text).takeIf { it.size >= 200 }?.let { useful += it }
                if (useful.size >= ENOUGH_TEXTS) enough.complete(Unit)
            } }.joinAll()
            enough.complete(Unit)
        }
        try {
        enough.await()
        val spans = useful.toList()
        fun sure() = SubtitleAlignment(duration, heard.sortedBy { it.start }).takeIf { trial ->
            heard.size >= ANCHOR_WINDOWS && (known.any { trial.evaluate(it) != null } || trial.anchored(known) != null)
        }
        sure()?.let { return@coroutineScope it }
        HttpSource(url, lean = torrent).use { source ->
            var failures = 0
            val ahead = ArrayDeque(SpeechStretches.pick(position(), duration, spans))
            // Played since here without a jump.
            var played = position()
            var last = played
            while (ahead.isNotEmpty()) {
                var window: SubtitleAlignment.Window? = null
                var start = 0
                while (window == null && failures < MAX_FAILURES) {
                    while (true) {
                        val now = position()
                        if (now < last || now > last + JUMP_MS) played = now
                        last = now
                        if (!torrent || roomy()) { start = ahead.first(); break }
                        if (now - played >= SpeechSampler.WINDOW_MS + EDGE_MS) { start = played.toInt(); break }
                        delay(ROOM_CHECK_MS)
                    }
                    if (heard.any { kotlin.math.abs(it.start - start) < SpeechSampler.WINDOW_MS }) {
                        if (start == ahead.first()) ahead.removeFirst() else played += SpeechSampler.WINDOW_MS
                        if (ahead.isEmpty()) break
                        continue
                    }
                    window = try {
                        SpeechSampler.window(source, start, audio)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Throwable) {
                        // A piece the swarm has not sent yet: it is on its way now.
                        android.util.Log.w(TAG, "speech at ${start / 1000}s: $error")
                        failures++
                        null
                    }
                    last = position()
                }
                heard += window ?: break
                if (start == ahead.first()) ahead.removeFirst() else played += SpeechSampler.WINDOW_MS
                val found = sure()
                android.util.Log.i(TAG, "heard ${heard.size}, at ${start / 1000}s: ${if (found != null) "in place" else "not sure"}")
                if (found != null) return@coroutineScope found
            }
        }
        null
        } finally {
            readers.cancel()
        }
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

    private fun read(address: String, client: OkHttpClient = Companion.client): String {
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
        val subs = JSONObject(read(endpoint.build().toString(), serviceClient)).getJSONArray("subtitles")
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
    suspend fun select(addons: List<Subtitle>, service: String?, id: String?, filename: String?, audio: Int, order: List<String>, position: () -> Long, roomy: () -> Boolean): List<Subtitle>? =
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
                matcher = try {
                    val windows = runCatching { companionSpeech(service, position()) }.getOrNull()
                    when {
                        windows != null -> SubtitleAlignment(duration, windows)
                        // Two stretches are often enough; twelve all over the
                        // video only when that is not, and never over a torrent.
                        else -> listen(candidates, audio, position, roomy)
                            ?: if (torrent) null else SubtitleAlignment(duration, SpeechSampler.sample(url, duration, audio))
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null // Unsupported container or codec, torrent still starting: try again later.
                }
                // Counted once done: leaving halfway (another language) is not a failure.
                sampleTries++
                if (matcher == null) return@withLock null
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
        private const val TAG = "StremioSubs"
        // As few as a subtitle that others confirm needs to be sure of its place.
        private const val ANCHOR_WINDOWS = 2
        private const val MAX_FAILURES = 6
        private const val ROOM_CHECK_MS = 500L
        // Between two checks: more is a seek, not playback.
        private const val JUMP_MS = 5_000L
        // The end of what was played may still be in the player's hands only.
        private const val EDGE_MS = 5_000L
        private const val ANCHOR_TEXTS = 6
        // Three outvote one that is out of time.
        private const val ENOUGH_TEXTS = 3
        private const val MAX_PER_LANGUAGE = 6
        private const val MAX_ATTEMPTS = 16
        private fun language(sub: Subtitle) = Languages.normalize(sub.lang) ?: sub.lang
        private val client = OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).build()
        // The PC's service: when it is off, nobody waits long for it.
        private val serviceClient = client.newBuilder().connectTimeout(2, TimeUnit.SECONDS).build()
        // Subgen decodes 12 windows of the media: allow it time.
        private val speechClient = OkHttpClient.Builder().connectTimeout(2, TimeUnit.SECONDS).callTimeout(180, TimeUnit.SECONDS).readTimeout(180, TimeUnit.SECONDS).build()
    }
}
