package io.github.batatinha.stremio.store

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.Toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Stremio Extensions, as in the web and TV apps (same extension.json, same
 * `stremio` API, same permissions; key "stremioExtensions", so device sync
 * brings what was installed elsewhere). Each runs in its own hidden WebView
 * with no access to the app: it only talks through a bridge that checks
 * every call against what was approved.
 */
object Extensions {
    const val KEY = "stremioExtensions"
    private const val MAX_CODE = 512 * 1024
    private const val TOAST_GAP_MS = 3000L
    private const val MAX_BUTTONS = 3

    val PERMISSIONS = listOf("player.read", "player.control", "metadata.read", "ui.notify", "ui.buttons", "subtitles.add", "network")
    private val methodPermission = mapOf(
        "player.getState" to "player.read", "player.play" to "player.control", "player.pause" to "player.control",
        "player.seek" to "player.control", "meta.current" to "metadata.read", "ui.toast" to "ui.notify",
        "ui.addButton" to "ui.buttons", "ui.removeButton" to "ui.buttons", "subtitles.add" to "subtitles.add",
    )
    private val eventPermission = mapOf(
        "player.time" to "player.read", "player.state" to "player.read", "player.ended" to "player.read", "meta.change" to "metadata.read",
    )

    data class Manifest(val id: String, val name: String, val version: String, val description: String, val main: String, val permissions: List<String>)
    data class Installed(val url: String, val manifest: Manifest, val code: String, val granted: List<String>, val enabled: Boolean, val installedAt: Long)
    data class Pending(val url: String, val manifest: Manifest, val code: String, val update: Boolean)
    data class Button(val key: String, val extensionId: String, val extensionName: String, val label: String)

    /** What the player gives the extensions while something plays. */
    interface Player {
        fun state(): JSONObject
        fun play()
        fun pause()
        fun seek(seconds: Double)
        fun meta(): JSONObject?
        fun addSubtitle(url: String, lang: String, label: String)
    }

    @Volatile var player: Player? = null
    val buttons = MutableStateFlow<List<Button>>(emptyList())

    // ---- manifest and store ----

    fun parseManifest(raw: JSONObject, base: String): Manifest {
        fun text(name: String, max: Int) = raw.optString(name).trim().take(max)
        val id = text("id", 64)
        require(Regex("^[a-z0-9][a-z0-9._-]{1,63}$", RegexOption.IGNORE_CASE).matches(id)) { "invalid \"id\"" }
        val name = text("name", 60).ifEmpty { throw IllegalArgumentException("missing \"name\"") }
        val version = text("version", 32)
        require(Regex("^\\d+(\\.\\d+){0,3}([-+][0-9a-z.-]+)?$", RegexOption.IGNORE_CASE).matches(version)) { "invalid \"version\"" }
        val mainPath = text("main", 500).ifEmpty { throw IllegalArgumentException("missing \"main\"") }
        val main = runCatching { URL(URL(base), mainPath) }.getOrElse { throw IllegalArgumentException("invalid \"main\"") }
        require(main.protocol == "https" || main.protocol == "http") { "\"main\" must be http(s)" }
        val requested = raw.optJSONArray("permissions")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
        val unknown = requested.filter { it !in PERMISSIONS }
        require(unknown.isEmpty()) { "unknown permission: ${unknown.joinToString(", ")}" }
        return Manifest(id, name, version, text("description", 300), main.toString(), requested.distinct())
    }

    private fun manifestJson(m: Manifest) = JSONObject().put("id", m.id).put("name", m.name).put("version", m.version)
        .put("description", m.description).put("main", m.main).put("permissions", JSONArray(m.permissions))

    fun list(): List<Installed> {
        val array = runCatching { JSONArray(LocalStore.get(KEY) ?: "[]") }.getOrElse { JSONArray() }
        return (0 until array.length()).mapNotNull { i ->
            val o = array.optJSONObject(i) ?: return@mapNotNull null
            val m = o.optJSONObject("manifest") ?: return@mapNotNull null
            val manifest = runCatching { parseManifest(m, m.optString("main")) }.getOrNull() ?: return@mapNotNull null
            val granted = o.optJSONArray("granted")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
            Installed(o.optString("url"), manifest, o.optString("code"), granted, o.optBoolean("enabled", true), o.optLong("installedAt"))
        }
    }

    private fun write(items: List<Installed>) {
        LocalStore.set(KEY, JSONArray(items.map {
            JSONObject().put("url", it.url).put("manifest", manifestJson(it.manifest)).put("code", it.code)
                .put("granted", JSONArray(it.granted)).put("enabled", it.enabled).put("installedAt", it.installedAt)
        }).toString())
    }

    private fun fetchText(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 8_000
        c.readTimeout = 15_000
        return try {
            if (c.responseCode != 200) throw IllegalStateException("$url: HTTP ${c.responseCode}")
            c.inputStream.bufferedReader().readText()
        } finally {
            c.disconnect()
        }
    }

    /** Downloads an extension; nothing is installed until it is approved. */
    suspend fun prepare(input: String): Pending = withContext(Dispatchers.IO) {
        var url = runCatching { URL(input.trim()) }.getOrElse { throw IllegalArgumentException("invalid URL") }
        if (!url.path.endsWith(".json")) url = URL(url.toString().let { if (it.endsWith("/")) it else "$it/" } + "extension.json")
        val raw = runCatching { JSONObject(fetchText(url.toString())) }.getOrElse { throw IllegalArgumentException(it.message ?: "extension.json is not JSON") }
        val manifest = parseManifest(raw, url.toString())
        val code = fetchText(manifest.main)
        require(code.length <= MAX_CODE) { "script too large" }
        Pending(url.toString(), manifest, code, list().any { it.manifest.id == manifest.id })
    }

    fun confirm(p: Pending) {
        val previous = list().firstOrNull { it.manifest.id == p.manifest.id }
        write(list().filter { it.manifest.id != p.manifest.id } + Installed(p.url, p.manifest, p.code, p.manifest.permissions, previous?.enabled ?: true, previous?.installedAt ?: System.currentTimeMillis()))
    }

    fun setEnabled(id: String, enabled: Boolean) = write(list().map { if (it.manifest.id == id) it.copy(enabled = enabled) else it })

    fun remove(id: String) = write(list().filter { it.manifest.id != id })

    // ---- running ----

    private class Running(val extension: Installed, val view: WebView?) {
        val subscriptions = HashSet<String>()
        var lastToast = 0L
    }

    private val main = Handler(Looper.getMainLooper())
    private val running = HashMap<String, Running>()
    private lateinit var appContext: Context

    // The `stremio` object an extension sees (the web SDK, talking to the bridge instead of a parent frame).
    private const val SDK = """
(function () {
    var seq = 0, pending = {}, handlers = {};
    function send(m) { StremioBridge.post(JSON.stringify(m)); }
    function call(method) {
        var args = Array.prototype.slice.call(arguments, 1);
        return new Promise(function (resolve, reject) {
            var id = ++seq;
            pending[id] = { resolve: resolve, reject: reject };
            send({ type: 'call', id: id, method: method, args: args });
        });
    }
    function on(name, handler) {
        (handlers[name] = handlers[name] || []).push(handler);
        if (name.indexOf('button:') !== 0) call('subscribe', name).catch(function (error) { console.warn('[extension]', error.message); });
        return function () { handlers[name] = (handlers[name] || []).filter(function (h) { return h !== handler; }); };
    }
    window.__stremioDeliver = function (m) {
        if (m.type === 'result' && pending[m.id]) {
            var p = pending[m.id]; delete pending[m.id];
            if (m.error) p.reject(new Error(m.error)); else p.resolve(m.value);
        } else if (m.type === 'event') {
            (handlers[m.name] || []).forEach(function (h) { try { h(m.data); } catch (error) { console.error('[extension]', error); } });
        }
    };
    var buttons = 0;
    window.stremio = Object.freeze({
        player: Object.freeze({
            getState: function () { return call('player.getState'); },
            play: function () { return call('player.play'); },
            pause: function () { return call('player.pause'); },
            seek: function (seconds) { return call('player.seek', seconds); },
            on: function (name, handler) { return on('player.' + name, handler); }
        }),
        meta: Object.freeze({
            current: function () { return call('meta.current'); },
            on: function (name, handler) { return on('meta.' + name, handler); }
        }),
        ui: Object.freeze({
            toast: function (title, message) { return call('ui.toast', title, message); },
            addButton: function (options, onClick) {
                var id = 'b' + (++buttons);
                on('button:' + id, onClick);
                return call('ui.addButton', { id: id, label: options && options.label }).then(function () {
                    return { remove: function () { return call('ui.removeButton', id); } };
                });
            }
        }),
        subtitles: Object.freeze({ add: function (track) { return call('subtitles.add', track); } })
    });
})();
"""

    private fun inline(code: String) = code.replace(Regex("</(script)", RegexOption.IGNORE_CASE), "<\\\\/$1").replace("<!--", "<\\!--")

    private fun document(e: Installed): String {
        val connect = if ("network" in e.granted) "*" else "'none'"
        return "<!DOCTYPE html><html><head><meta charset=\"utf-8\">" +
            "<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; script-src 'unsafe-inline'; connect-src $connect\">" +
            "</head><body><script>${inline(SDK)}</script><script>${inline(e.code)}\n//# sourceURL=extension:${e.manifest.id}</script></body></html>"
    }

    /** Runs what is installed and on; call again after a change (sync, install, toggle). */
    fun start(context: Context) {
        appContext = context.applicationContext
        main.post(::sync)
    }

    private fun sync() {
        if (!::appContext.isInitialized) return
        val wanted = list().filter { it.enabled }.associateBy { it.manifest.id }
        running.keys.toList().forEach { id ->
            val now = wanted[id]
            val item = running[id]
            if (now == null || item == null || now.code != item.extension.code || now.granted != item.extension.granted) unload(id)
        }
        wanted.forEach { (id, e) -> if (id !in running) load(e) }
    }

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    private fun load(e: Installed) {
        val view = WebView(appContext)
        val item = Running(e, view)
        view.settings.javaScriptEnabled = true
        view.settings.allowFileAccess = false
        view.settings.allowContentAccess = false
        view.settings.domStorageEnabled = false
        view.addJavascriptInterface(object {
            @JavascriptInterface
            fun post(message: String) { main.post { onMessage(item, message) } }
        }, "StremioBridge")
        view.loadDataWithBaseURL(null, document(e), "text/html", "utf-8", null)
        running[e.manifest.id] = item
    }

    private fun unload(id: String) {
        running.remove(id)?.view?.destroy()
        buttons.value = buttons.value.filter { it.extensionId != id }
    }

    private fun post(item: Running, message: JSONObject) {
        main.post { item.view?.evaluateJavascript("window.__stremioDeliver && window.__stremioDeliver(${message});", null) }
    }

    /** Sends an event to the extensions that asked for it and may see it. */
    fun emit(name: String, data: Any?) {
        val permission = eventPermission[name] ?: return
        main.post {
            running.values.forEach { item ->
                if (name in item.subscriptions && permission in item.extension.granted) {
                    post(item, JSONObject().put("type", "event").put("name", name).put("data", data ?: JSONObject.NULL))
                }
            }
        }
    }

    fun click(key: String) {
        val button = buttons.value.firstOrNull { it.key == key } ?: return
        val item = running[button.extensionId] ?: return
        post(item, JSONObject().put("type", "event").put("name", "button:${key.substringAfter('/')}").put("data", JSONObject.NULL))
    }

    private fun onMessage(item: Running, raw: String) {
        val message = runCatching { JSONObject(raw) }.getOrNull() ?: return
        if (message.optString("type") != "call") return
        val id = message.opt("id")
        val args = message.optJSONArray("args") ?: JSONArray()
        val reply = JSONObject().put("type", "result").put("id", id)
        runCatching { call(item, message.optString("method"), args) }
            .onSuccess { reply.put("value", it ?: JSONObject.NULL) }
            .onFailure { reply.put("error", it.message ?: "error") }
        post(item, reply)
    }

    /** Every call goes through here: the permission first, then the arguments. */
    private fun call(item: Running, method: String, args: JSONArray): Any? {
        val e = item.extension
        if (method == "subscribe") {
            val name = args.optString(0)
            val permission = eventPermission[name] ?: error("unknown event: $name")
            check(permission in e.granted) { "permission \"$permission\" not granted" }
            item.subscriptions += name
            return true
        }
        val permission = methodPermission[method] ?: error("unknown method: $method")
        check(permission in e.granted) { "permission \"$permission\" not granted" }
        fun player() = player ?: error("nothing is playing")
        return when (method) {
            "player.getState" -> player().state()
            "player.play" -> { player().play(); null }
            "player.pause" -> { player().pause(); null }
            "player.seek" -> {
                val seconds = args.optDouble(0, Double.NaN)
                require(seconds.isFinite() && seconds >= 0) { "seek: seconds must be a number >= 0" }
                player().seek(seconds); null
            }
            "meta.current" -> player?.meta()
            "ui.toast" -> {
                val now = System.currentTimeMillis()
                check(now - item.lastToast >= TOAST_GAP_MS) { "toast: too many, wait a little" }
                item.lastToast = now
                val title = args.optString(0).take(80)
                val text = args.optString(1).take(200)
                Toast.makeText(appContext, listOf("${e.manifest.name}: $title", text).filter { it.isNotBlank() }.joinToString("\n"), Toast.LENGTH_LONG).show()
                null
            }
            "ui.addButton" -> {
                val options = args.optJSONObject(0) ?: JSONObject()
                val label = options.optString("label").trim().take(24)
                val bid = options.optString("id")
                require(label.isNotEmpty() && Regex("^b\\d+$").matches(bid)) { "addButton: a label is needed" }
                check(buttons.value.count { it.extensionId == e.manifest.id } < MAX_BUTTONS) { "addButton: at most $MAX_BUTTONS buttons" }
                val key = "${e.manifest.id}/$bid"
                buttons.value = buttons.value.filter { it.key != key } + Button(key, e.manifest.id, e.manifest.name, label)
                true
            }
            "ui.removeButton" -> {
                buttons.value = buttons.value.filter { it.key != "${e.manifest.id}/${args.optString(0)}" }
                true
            }
            "subtitles.add" -> {
                val track = args.optJSONObject(0) ?: JSONObject()
                val url = runCatching { URL(track.optString("url")) }.getOrElse { error("subtitles.add: invalid url") }
                require(url.protocol == "https" || url.protocol == "http") { "subtitles.add: url must be http(s)" }
                val lang = track.optString("lang").ifEmpty { "und" }.take(12)
                player().addSubtitle(url.toString(), lang, track.optString("label").ifEmpty { lang }.take(60))
                null
            }
            else -> error("unknown method: $method")
        }
    }
}
