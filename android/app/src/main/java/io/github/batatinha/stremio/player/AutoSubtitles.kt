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

/** Per playback: reuse the speech reference when addons deliver more results. */
class AutoSubtitles(private val dir: File, private val url: String, private val duration: Int) {
    private val lock = Mutex()
    private val files = mutableListOf<File>()
    private var closed = false
    private var humanKey: Triple<String?, String?, String?>? = null
    private var humans = emptyList<Subtitle>()
    private var sampled = false
    private var reference: SubtitleAlignment? = null
    private val results = mutableMapOf<String, Pair<Double, Subtitle>?>()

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
            Subtitle(sub.getString("id"), lang, sub.getString("url"))
        }
    }

    suspend fun select(addons: List<Subtitle>, service: String?, id: String?, filename: String?, audio: Int) =
        withContext(Dispatchers.IO) { lock.withLock {
            val key = Triple(service, id, filename)
            if (humanKey != key) {
                humans = runCatching { human(service, id, filename) }.getOrDefault(emptyList())
                humanKey = key
            }
            val candidates = (humans + addons).distinctBy { it.url }
                .groupBy { Languages.normalize(it.lang)?.substringBefore('-') ?: it.lang }
            if (candidates.isEmpty()) return@withLock emptyList<Subtitle>()
            if (!sampled) {
                reference = try {
                    SpeechSampler.sample(url, duration, audio)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null // Unsupported container or codec: keep one original option per language.
                }
                sampled = true
            }
            val matcher = reference ?: return@withLock candidates.values.map { it.first() }
            dir.mkdirs()
            val batches = candidates.values.map { it.take(12) }
            for (batch in batches.flatten().filterNot { it.url in results }.chunked(3)) {
                ensureActive()
                val checked = coroutineScope {
                    batch.map { sub -> async {
                        try {
                            val text = read(sub.url)
                            ensureActive()
                            val match = matcher.evaluate(text) ?: return@async null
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
            batches.mapNotNull { group ->
                group.mapNotNull { results[it.url] }.maxByOrNull { it.first }?.second
            }
        } }

    fun close() = synchronized(files) {
        closed = true
        files.forEach { it.delete() }
    }

    private companion object {
        val client = OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).build()
    }
}
