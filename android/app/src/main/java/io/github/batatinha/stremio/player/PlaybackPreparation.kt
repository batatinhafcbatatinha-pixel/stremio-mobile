package io.github.batatinha.stremio.player

import io.github.batatinha.stremio.R
import android.content.Context
import android.net.Uri
import io.github.batatinha.stremio.streams.Decoders
import kotlinx.coroutines.*
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/** Optional disk preparation. HTTP work is bounded and never runs on the UI thread. */
object PlaybackPreparation {
    fun preferences(context: Context) = context.getSharedPreferences("playback", Context.MODE_PRIVATE)
    private suspend fun request(url: String, body: JSONObject? = null): JSONObject = withContext(Dispatchers.IO) {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 5000
        connection.readTimeout = 10000
        try {
            if (body != null) {
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(body.toString().toByteArray()) }
            }
            JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
        } finally { connection.disconnect() }
    }

    private val TorrentFile = Regex("""^(https?://[^/]+)/([0-9a-fA-F]{40})/""")
    private val warmed = java.util.Collections.synchronizedSet(HashSet<String>())
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** A warmed torrent left unplayed is closed this long after its page (unless warmed again). */
    private const val COOL_AFTER_MS = 10_000L

    /**
     * Starts [url]'s torrent on its streaming server ahead of play: the
     * engine finds peers and reads the torrent's metadata, which is most of
     * the seconds before the first frame. Nothing of the file is selected,
     * so nothing is downloaded until it plays. Same peer sources as the
     * player's request (its tr= list), which no longer counts once the
     * engine exists. Only on an unmetered network, once per torrent.
     */
    suspend fun warmUp(context: Context, url: String) {
        val match = TorrentFile.find(url) ?: return
        val connectivity = context.getSystemService(android.net.ConnectivityManager::class.java) ?: return
        if (connectivity.isActiveNetworkMetered) return
        val hash = match.groupValues[2].lowercase()
        if (!warmed.add(hash)) return
        val body = JSONObject()
        val trackers = Uri.parse(url).getQueryParameters("tr")
        if (trackers.isNotEmpty()) {
            // The server's own numbers for a player request with trackers (enginefs getDefaults).
            body.put("peerSearch", JSONObject().put("min", 40).put("max", 150).put("sources", org.json.JSONArray(trackers)))
        }
        try {
            request("${match.groupValues[1]}/$hash/create", body)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The server answers once the metadata is in, which may take longer
            // than the timeout; the engine goes on starting regardless.
        }
    }

    /**
     * The page that warmed [url] is gone. An engine nobody streamed from is
     * never closed by the server on its own (it keeps its peers): unless the
     * torrent is playing, was warmed again meanwhile, or was streamed at all
     * (the server then closes it after its own idle time, keeping it for a
     * quick reopen), it is removed.
     */
    fun coolDown(url: String) {
        val match = TorrentFile.find(url) ?: return
        val hash = match.groupValues[2].lowercase()
        if (!warmed.remove(hash)) return
        background.launch {
            delay(COOL_AFTER_MS)
            if (hash in warmed || Mpv.currentUrl?.contains(hash, ignoreCase = true) == true) return@launch
            val base = match.groupValues[1]
            try {
                val stats = request("$base/$hash/stats.json")
                if (stats.optLong("downloaded", 0L) > 0L) return@launch
                request("$base/$hash/remove")
            } catch (_: Exception) { }
        }
    }

    suspend fun resolve(
        context: Context, url: String, server: String?, bypass: () -> Boolean,
        status: (String?) -> Unit,
    ): String {
        val prefs = preferences(context)
        val prepare = prefs.getBoolean("prepare", false)
        val width = prefs.getString("width", "original") ?: "original"
        val torrent = Regex("^(https?://[^/]+/[0-9a-fA-F]{40}/-?[0-9]+)(?:[/?].*)?$").find(url)
        val base = server?.takeIf { it.startsWith("http://") || it.startsWith("https://") }?.trimEnd('/') ?: Uri.parse(url).let { "${it.scheme}://${it.authority}" }
        val host = Uri.parse(base).host
        val remote = host != null && host !in listOf("localhost", "127.0.0.1", "::1", "[::1]")
        if (!prepare && width == "original") return url
        var probe: JSONObject? = null
        try {
            // The phone has no standalone FFmpeg. Only a configured PC probes/transcodes.
            if (remote) probe = try {
                request("$base/hlsv2/probe?mediaURL=" + Uri.encode(url))
            } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            if (prepare && torrent != null && !bypass()) {
                status(context.getString(R.string.preparing))
                // Open the source once to create its torrent engine, before requesting a lease.
                withContext(Dispatchers.IO) {
                    val c = URL(url).openConnection() as HttpURLConnection
                    c.connectTimeout = 5000
                    c.readTimeout = 10000
                    c.setRequestProperty("Range", "bytes=0-0")
                    try { c.inputStream.use { it.read() } } catch (_: Exception) { } finally { c.disconnect() }
                }
                val endpoint = torrent.groupValues[1] + "/prepare"
                val token = UUID.randomUUID().toString()
                try {
                    while (!bypass()) {
                        currentCoroutineContext().ensureActive()
                        val body = JSONObject().put("token", token)
                        probe?.optJSONObject("format")?.optDouble("duration")?.takeIf { it.isFinite() && it > 0 }
                            ?.let { body.put("durationSeconds", it) }
                        val result = request(endpoint, body)
                        if (result.optBoolean("ready")) break
                        val seconds = result.optDouble("waitSeconds", Double.NaN)
                        val percent = (100.0 * result.optDouble("downloaded", 0.0) /
                            result.optDouble("target", 1.0).coerceAtLeast(1.0)).toInt().coerceIn(0, 100)
                        status(if (seconds.isFinite()) context.getString(R.string.preparing_eta, percent, (seconds / 60).toInt() + 1)
                            else context.getString(R.string.preparing_no_eta, percent))
                        delay(2000)
                    }
                } catch (e: CancellationException) { throw e } catch (_: Exception) {
                    // Optional preparation failed. Continue playback even without a visible dialog.
                } finally {
                    withContext(NonCancellable) {
                        try { request(endpoint, JSONObject().put("token", token).put("cancel", true)) } catch (_: Exception) { }
                    }
                }
            }
            val streams = probe?.optJSONArray("streams")
            val video = streams?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) }.firstOrNull { it.optString("track") == "video" } }
            val originalWidth = video?.optInt("width", 0) ?: 0
            val target = if (width == "auto") {
                if (originalWidth > 2016 && video != null && !Decoders.supports(
                    video.optString("codec"), originalWidth, video.optInt("height"), video.optDouble("frameRate", 24.0)
                )) 1920 else null
            } else width.toIntOrNull()
            if (remote && target != null && originalWidth > target) {
                return Uri.parse("$base/hlsv2/${UUID.randomUUID().toString().replace("-", "")}/master.m3u8").buildUpon()
                    .appendQueryParameter("mediaURL", url).appendQueryParameter("videoCodecs", "none")
                    .appendQueryParameter("audioCodecs", "aac").appendQueryParameter("maxAudioChannels", "2")
                    .appendQueryParameter("maxWidth", target.toString()).build().toString()
            }
            return url
        } finally { status(null) }
    }
}
