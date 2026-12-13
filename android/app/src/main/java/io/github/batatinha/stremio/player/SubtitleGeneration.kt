package io.github.batatinha.stremio.player

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * "Gerar legenda com IA": the PC's service (stremio-subgen: Whisper and a
 * local model) transcribes and translates the file, as in the web and TV
 * apps. The phone only asks and polls; nothing runs here.
 */
object SubtitleGeneration {
    data class Job(val id: String, val status: String, val progress: Int, val error: String?, val outputs: List<String>, val subtitles: List<Pair<String, String>>)

    /** Status of the current file's job; null when no job. */
    val job = MutableStateFlow<Job?>(null)
    val available = MutableStateFlow(false)

    private val toStremio = mapOf("en" to "eng", "pt-BR" to "por", "pt" to "por", "es" to "spa", "fr" to "fre", "de" to "ger", "it" to "ita", "ja" to "jpn")
    private val fromStremio = mapOf("por" to "pt-BR", "pob" to "pt-BR", "pt" to "pt-BR", "pt-br" to "pt-BR", "pt-pt" to "pt-BR", "eng" to "en", "en" to "en", "spa" to "es", "es" to "es")

    /** The subtitle language first (it gets selected), then the interface one. */
    fun targets(subtitlesLanguage: String?, interfaceLanguage: String?): List<String> =
        listOf(subtitlesLanguage, interfaceLanguage).mapNotNull { fromStremio[it?.lowercase()] }.distinct().ifEmpty { listOf("pt-BR") }

    /**
     * The address the PC can read the media from: an http link as is; a
     * torrent playing through this phone's server, the same torrent through
     * the PC's streaming server (port 11470, next to the service).
     */
    fun pcMediaUrl(url: String?, service: String): String? {
        if (url == null || !url.startsWith("http")) return null
        val uri = android.net.Uri.parse(url)
        val local = uri.host == "127.0.0.1" || uri.host == "localhost"
        if (!local) return url
        val match = Regex("^/([0-9a-fA-F]{40})/(-?\\d+)").find(uri.path ?: "") ?: return null
        val pc = android.net.Uri.parse(service).host ?: return null
        return "http://$pc:11470/${match.groupValues[1].lowercase()}/${match.groupValues[2]}"
    }

    fun keyOf(mediaUrl: String) = "url:${mediaUrl.substringBefore('?')}"

    private fun request(url: String, body: JSONObject? = null): JSONObject? {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 5_000
        connection.readTimeout = 15_000
        if (body != null) {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
        }
        return try {
            body?.let { b -> connection.outputStream.use { it.write(b.toString().toByteArray()) } }
            if (connection.responseCode in 200..299) JSONObject(connection.inputStream.bufferedReader().readText()) else null
        } finally {
            connection.disconnect()
        }
    }

    private fun parse(o: JSONObject): Job {
        val subs = o.optJSONArray("subtitles") ?: JSONArray()
        return Job(
            o.optString("id"), o.optString("status"), Math.round(o.optDouble("progress", 0.0) * 100).toInt(),
            o.optString("error").takeIf { it.isNotEmpty() && it != "null" },
            (0 until (o.optJSONArray("outputs")?.length() ?: 0)).map { o.optJSONArray("outputs")!!.optString(it) },
            (0 until subs.length()).mapNotNull { i -> subs.optJSONObject(i)?.let { it.optString("lang") to it.optString("url") } },
        )
    }

    /** Whether the service is there, and an earlier job for this file (its subtitles added). */
    suspend fun check(service: String, mediaUrl: String, onSubtitle: (url: String, lang: String) -> Unit) = withContext(Dispatchers.IO) {
        job.value = null
        available.value = runCatching { (URL("$service/health").openConnection() as HttpURLConnection).run { connectTimeout = 4_000; try { responseCode == 200 } finally { disconnect() } } }.getOrDefault(false)
        if (!available.value) return@withContext
        val existing = runCatching { request("$service/jobs?key=${URLEncoder.encode(keyOf(mediaUrl), "UTF-8")}") }.getOrNull() ?: return@withContext
        follow(service, parse(existing), onSubtitle)
    }

    /** Asks for subtitles in [targets]; they are added (the first selected) as they come. */
    suspend fun generate(service: String, mediaUrl: String, targets: List<String>, videoId: String?, onSubtitle: (url: String, lang: String) -> Unit) = withContext(Dispatchers.IO) {
        val body = JSONObject().put("mediaUrl", mediaUrl).put("key", keyOf(mediaUrl)).put("targets", JSONArray(targets)).put("stremioId", videoId ?: JSONObject.NULL)
        val created = runCatching { request("$service/jobs", body) }.getOrNull()
        if (created == null) {
            job.value = Job("", "failed", 0, "service", emptyList(), emptyList())
            return@withContext
        }
        follow(service, parse(created), onSubtitle)
    }

    private suspend fun follow(service: String, first: Job, onSubtitle: (String, String) -> Unit) {
        val added = HashSet<String>()
        var current = first
        while (true) {
            job.value = current
            current.subtitles.forEach { (lang, url) ->
                if (added.add(lang)) withContext(Dispatchers.Main) { onSubtitle(url, toStremio[lang] ?: lang) }
            }
            if (current.status != "queued" && current.status != "running") return
            delay(3_000)
            current = runCatching { request("$service/jobs/${current.id}") }.getOrNull()?.let(::parse) ?: current
        }
    }

}
