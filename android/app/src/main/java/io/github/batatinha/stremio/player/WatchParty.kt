package io.github.batatinha.stremio.player

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Watch party ("Assistir juntos"), the web app's (src/routes/Player/watchParty.js
 * and useWatchParty.js) on the phone: players in a room on the companion
 * service (stremio-subgen, `WS /party/{room}` on the PC) follow each other's
 * play, pause and position. Same rules: whoever acts last leads and keeps the
 * room's clock fresh; a remote state is followed when we drift over 2 s.
 */
object WatchParty {
    enum class Status { Off, Connecting, On, Error }

    data class Person(val id: Int, val name: String, val avatar: String?)

    data class Emote(val id: Int, val name: String, val emote: String, val at: Long)

    private class Remote(val paused: Boolean, val time: Long, val at: Long)

    private const val TAG = "StremioParty"
    private const val DRIFT_MS = 2000L
    private const val HEARTBEAT_MS = 5000L
    private const val ECHO_MS = 1500L
    private const val EMOTE_SHOW_MS = 3500L
    private const val ROOM_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    val EMOTES = listOf("funny", "love", "wow", "scared", "sad", "angry", "bored", "clap")

    val status = MutableStateFlow(Status.Off)
    val room = MutableStateFlow<String?>(null)
    val people = MutableStateFlow<List<Person>>(emptyList())
    val selfId = MutableStateFlow<Int?>(null)
    val emotes = MutableStateFlow<List<Emote>>(emptyList())

    private val client by lazy { OkHttpClient.Builder().pingInterval(20, TimeUnit.SECONDS).build() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var socket: WebSocket? = null
    private var loop: Job? = null
    @Volatile private var leader = false
    @Volatile private var applyingUntil = 0L
    @Volatile private var lastSeen: Remote? = null

    fun newRoomCode(): String = (1..6).map { ROOM_ALPHABET.random() }.joinToString("")

    fun validRoom(code: String) = Regex("^[A-Za-z0-9-]{3,32}$").matches(code)

    // -- the PC's service: remembered on the phone --

    private fun prefs(context: Context) = context.getSharedPreferences("party", Context.MODE_PRIVATE)

    /** The companion's address: the one typed last, else the streaming server's PC on port 7861. */
    fun service(context: Context, streamingServerUrl: String?): String? {
        prefs(context).getString("service", null)?.let { return it }
        val host = streamingServerUrl?.let { runCatching { java.net.URI(it).host }.getOrNull() }
        return if (host == null || host == "127.0.0.1" || host == "localhost") null else "http://$host:7861"
    }

    fun rememberService(context: Context, url: String) {
        prefs(context).edit().putString("service", url.trim().trimEnd('/')).apply()
    }

    /** A link anyone on the PC/TV app (served by the companion at /app/) opens straight into the room. */
    fun inviteLink(service: String, type: String, id: String, videoId: String?, code: String): String {
        val path = listOfNotNull("detail", type, id, videoId).joinToString("/") { java.net.URLEncoder.encode(it, "UTF-8") }
        return "$service/app/#/$path?party=$code&partyServer=${java.net.URLEncoder.encode(service, "UTF-8")}"
    }

    // -- the room --

    fun join(service: String, code: String, name: String, media: String, avatar: String? = null) {
        leave()
        room.value = code.uppercase()
        status.value = Status.Connecting
        val url = service.trimEnd('/').replaceFirst(Regex("^http"), "ws") + "/party/" + code.uppercase()
        socket = client.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(JSONObject().put("type", "join").put("name", name).put("media", media).put("avatar", avatar).toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (webSocket !== socket) return
                val message = runCatching { JSONObject(text) }.getOrNull() ?: return
                when (message.optString("type")) {
                    "welcome" -> {
                        status.value = Status.On
                        selfId.value = message.optInt("id", -1).takeIf { it >= 0 }
                        val state = message.optJSONObject("state")
                        if (state != null) follow(state) else sendState()
                    }
                    "members" -> {
                        val list = message.optJSONArray("people")
                        people.value = if (list != null) (0 until list.length()).mapNotNull { i ->
                            list.optJSONObject(i)?.let { Person(it.optInt("id"), it.optString("name"), it.optString("avatar").ifEmpty { null }) }
                        } else message.optJSONArray("members")?.let { names ->
                            (0 until names.length()).map { Person(-1 - it, names.optString(it), null) }
                        }.orEmpty()
                    }
                    "state" -> follow(message)
                    "emote" -> {
                        val now = System.currentTimeMillis()
                        val e = Emote(message.optInt("id"), message.optString("name"), message.optString("emote"), now)
                        emotes.value = emotes.value.filter { now - it.at < EMOTE_SHOW_MS && it.id != e.id } + e
                        scope.launch {
                            delay(EMOTE_SHOW_MS)
                            val later = System.currentTimeMillis()
                            emotes.value = emotes.value.filter { later - it.at < EMOTE_SHOW_MS }
                        }
                    }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Log.w(TAG, "socket: $t")
                if (webSocket === socket) status.value = Status.Error
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (webSocket === socket) status.value = Status.Error
            }
        })
        loop = scope.launch { watchLocal() }
    }

    fun leave() {
        loop?.cancel()
        loop = null
        socket?.close(1000, null)
        socket = null
        leader = false
        lastSeen = null
        room.value = null
        people.value = emptyList()
        selfId.value = null
        emotes.value = emptyList()
        status.value = Status.Off
    }

    fun sendEmote(emote: String) {
        socket?.send(JSONObject().put("type", "emote").put("emote", emote).toString())
    }

    fun sendAvatar(avatar: String) {
        socket?.send(JSONObject().put("type", "avatar").put("avatar", avatar).toString())
    }

    // -- sync --

    private fun localNow() = Remote(Mpv.paused.value, (Mpv.position.value * 1000).toLong(), System.currentTimeMillis())

    private fun sendState() {
        val local = localNow()
        if (Mpv.duration.value <= 0) return
        leader = true
        socket?.send(JSONObject().put("type", "state").put("paused", local.paused).put("time", local.time).toString())
    }

    /** Position of a remote state now (it kept playing since it was sent). */
    private fun expected(paused: Boolean, time: Long, at: Long, now: Long) = if (paused) time else time + maxOf(0, now - at)

    private fun follow(state: JSONObject) {
        leader = false
        val paused = state.optBoolean("paused")
        val time = state.optLong("time")
        val at = state.optLong("at", System.currentTimeMillis())
        val now = System.currentTimeMillis()
        val target = expected(paused, time, at, now)
        val local = localNow()
        val seek = abs(local.time - target) > DRIFT_MS
        val pause = local.paused != paused
        lastSeen = Remote(paused, target, now)
        if (!seek && !pause) return
        applyingUntil = now + ECHO_MS
        scope.launch(Dispatchers.Main) {
            if (seek) Mpv.seekTo(target / 1000.0)
            if (pause) Mpv.setPaused(paused)
        }
    }

    /** Local play / pause / seek goes to the room (not the echo of a remote one); the leader keeps it fresh. */
    private suspend fun watchLocal() {
        var lastBeat = 0L
        while (kotlin.coroutines.coroutineContext.isActive) {
            delay(300)
            if (status.value != Status.On || Mpv.duration.value <= 0) continue
            val now = System.currentTimeMillis()
            val current = localNow()
            val previous = lastSeen
            lastSeen = current
            if (now >= applyingUntil && previous != null) {
                val expectedTime = if (previous.paused) previous.time else previous.time + (now - previous.at)
                if (previous.paused != current.paused || abs(current.time - expectedTime) > DRIFT_MS) {
                    sendState()
                    lastBeat = now
                    continue
                }
            }
            if (leader && !current.paused && now - lastBeat >= HEARTBEAT_MS) {
                sendState()
                lastBeat = now
            }
        }
    }
}
