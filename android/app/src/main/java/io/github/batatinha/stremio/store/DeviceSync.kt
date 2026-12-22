package io.github.batatinha.stremio.store

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Device sync, as in the web and TV apps (common/deviceSync.js): what a
 * person chose here (lists, intro marks, Discover filters, extensions)
 * travels between the account's devices through the PC's service
 * (stremio-subgen /sync). Key by key, the most recent change wins; the
 * first time, what this phone had is kept aside (deviceSync.backup.*).
 */
object DeviceSync {
    val KEYS = listOf("lists.custom", "skip.marks", "discover.filters", "stremioExtensions", DisabledAddons.KEY)
    private const val STAMPS_KEY = "deviceSync.stamps"
    private const val BACKUP_PREFIX = "deviceSync.backup."
    private const val PUSH_DELAY_MS = 1500L
    private const val PULL_EVERY_MS = 60_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private var loop: Job? = null
    private var pending: Job? = null
    private var target: String? = null
    private var known = HashMap<String, Long>()

    /**
     * The app is on screen (MainActivity between onStart and onStop). The
     * streaming server's foreground service keeps the process alive in the
     * background, so without this the pull below ran every minute for as long
     * as the phone was on. Local changes still go up right away.
     */
    val visible = MutableStateFlow(false)

    private fun stamps(): MutableMap<String, Long> {
        val o = runCatching { JSONObject(LocalStore.get(STAMPS_KEY) ?: "{}") }.getOrElse { JSONObject() }
        return o.keys().asSequence().associateWith { o.optLong(it) }.toMutableMap()
    }

    private fun saveStamps(stamps: Map<String, Long>) = LocalStore.set(STAMPS_KEY, JSONObject(stamps).toString(), fromSync = true)

    /** Starts (or moves) the sync for [account] through [service]; nulls stop it. */
    fun start(service: String?, account: String?) {
        val url = if (service != null && account != null && Regex("^[a-f0-9]{16,64}$").matches(account.lowercase())) "$service/sync/${account.lowercase()}" else null
        if (url == target) return
        target = url
        loop?.cancel()
        known = HashMap()
        if (url == null) { LocalStore.onLocalWrite = null; return }
        LocalStore.onLocalWrite = { key ->
            if (key in KEYS) {
                val stamps = stamps()
                stamps[key] = System.currentTimeMillis()
                saveStamps(stamps)
                pending?.cancel()
                pending = scope.launch { delay(PUSH_DELAY_MS); sync() }
            }
        }
        loop = scope.launch { pollWhile(visible, PULL_EVERY_MS) { sync() } }
    }

    /** Right away (the app comes back to the screen). */
    fun now() { if (target != null) scope.launch { sync() } }

    private fun request(method: String, body: JSONObject?): JSONObject? {
        val url = target ?: return null
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 5_000
        connection.readTimeout = 10_000
        connection.requestMethod = method
        if (body != null) {
            connection.doOutput = true
            connection.setRequestProperty("content-type", "application/json")
        }
        return try {
            body?.let { b -> connection.outputStream.use { it.write(b.toString().toByteArray()) } }
            if (connection.responseCode in 200..299) JSONObject(connection.inputStream.bufferedReader().readText()) else null
        } finally {
            connection.disconnect()
        }
    }

    private fun apply(entries: JSONObject?) {
        if (entries == null) return
        val stamps = stamps()
        KEYS.forEach { key ->
            val remote = entries.optJSONObject(key) ?: return@forEach
            val updatedAt = remote.optLong("updatedAt")
            known[key] = updatedAt
            val local = stamps[key] ?: 0L
            if (updatedAt <= local) return@forEach
            val value = if (remote.isNull("value")) null else remote.optString("value")
            val current = LocalStore.get(key)
            if (current != value) {
                if (key !in stamps && current != null) LocalStore.set(BACKUP_PREFIX + key, current, fromSync = true)
                LocalStore.set(key, value, fromSync = true)
            }
            stamps[key] = updatedAt
        }
        saveStamps(stamps)
    }

    private suspend fun sync() = lock.withLock {
        runCatching {
            val pulled = request("GET", null) ?: return@runCatching
            apply(pulled.optJSONObject("entries"))
            val stamps = stamps()
            val changes = JSONObject()
            KEYS.forEach { key ->
                val local = stamps[key]
                if (local == null) {
                    // Never synced: what is here goes up only if the account has none.
                    if (known[key] == null && LocalStore.get(key) != null) {
                        val now = System.currentTimeMillis()
                        changes.put(key, JSONObject().put("value", LocalStore.get(key)).put("updatedAt", now))
                        stamps[key] = now
                    }
                } else if (local > (known[key] ?: 0L)) {
                    changes.put(key, JSONObject().put("value", LocalStore.get(key) ?: JSONObject.NULL).put("updatedAt", local))
                }
            }
            if (changes.length() > 0) {
                saveStamps(stamps)
                apply(request("POST", JSONObject().put("changes", changes))?.optJSONObject("entries"))
            }
        }.onFailure { Log.w("DeviceSync", "sync: $it") }
    }
}

/**
 * Runs [block] every [everyMs] while [visible] is true; while it is false it
 * waits, and runs [block] as soon as it turns true again.
 */
internal suspend fun pollWhile(visible: StateFlow<Boolean>, everyMs: Long, block: suspend () -> Unit): Nothing {
    while (true) {
        visible.first { it }
        block()
        delay(everyMs)
    }
}
