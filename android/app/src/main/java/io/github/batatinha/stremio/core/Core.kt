package io.github.batatinha.stremio.core

import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * stremio-core, running in Rust (core/src/app). Actions go in as JSON; when a
 * model changes the core says which, and its view is read again off the main
 * thread and published in a StateFlow the screens collect.
 */
object Core {
    init {
        System.loadLibrary("stremio_mobile")
    }

    @JvmStatic private external fun init(dataDir: String): String
    @JvmStatic private external fun dispatch(json: String): String
    @JvmStatic private external fun state(field: String): String
    @JvmStatic private external fun play(group: Int, index: Int): String
    @JvmStatic private external fun playNext(): String
    @JvmStatic private external fun seeders(hashes: String): String
    @JvmStatic private external fun audioFlags(imdb: String, texts: String): String
    @JvmStatic private external fun franchise(imdb: String, language: String): String
    @JvmStatic private external fun disableAddons(transportUrls: String)
    @JvmStatic private external fun failing(): String
    @JvmStatic private external fun uninstallAddon(transportUrl: String): String
    @JvmStatic private external fun installAddon(transportUrl: String): String

    @OptIn(ExperimentalCoroutinesApi::class)
    private val worker = Dispatchers.Default.limitedParallelism(2)
    private val scope = CoroutineScope(SupervisorJob() + worker)
    /** Actions run one at a time, in the order sent. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val actions = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))

    /** Actions sent before the core has started wait for it. */
    private val ready = CompletableDeferred<Unit>()

    private val flows = ConcurrentHashMap<String, MutableStateFlow<Any?>>()
    private val dirty = ConcurrentHashMap<String, AtomicBoolean>()
    private val parsers = mapOf<String, (JSONObject) -> Any>(
        "ctx" to Views::profile,
        "board" to Views::catalogs,
        "search" to Views::catalogs,
        "continue_watching_preview" to Views::continueWatching,
        "meta_details" to Views::metaDetails,
        "player" to Views::player,
        "library" to Views::library,
        "discover" to Views::discover,
        "streaming_server" to Views::streamingServer,
        "auth_link" to Views::authLink,
        "installed_addons" to Views::addons,
        "remote_addons" to Views::remoteAddons,
        "addon_details" to Views::addonDetails,
    )

    /** Starts the core (blocking: storage is read here); "" or the reason. */
    fun start(dataDir: String): String {
        Log.i("Core", "start: init…")
        val error = init(dataDir)
        Log.i("Core", "start: init returned '$error'")
        if (error.isEmpty()) {
            ready.complete(Unit)
            parsers.keys.forEach(::refresh)
        }
        return error
    }

    @Suppress("UNCHECKED_CAST")
    fun <T> flow(field: String): StateFlow<T?> =
        flows.getOrPut(field) { MutableStateFlow(null) } as StateFlow<T?>

    fun send(action: JSONObject, field: String? = null) {
        val request = JSONObject().put("action", action).put("field", field ?: JSONObject.NULL).toString()
        actions.launch {
            ready.await()
            val error = dispatch(request)
            if (error.isNotEmpty()) Log.e("Core", "dispatch: $error")
        }
    }

    /** [field]'s view as the core gives it (blocking; after [start]). */
    fun view(field: String): JSONObject? = runCatching { JSONObject(state(field)) }.getOrNull()

    /** Loads the player with stream [index] of group [group] on the details page. */
    fun playStream(group: Int, index: Int, done: (String) -> Unit) {
        actions.launch { ready.await(); done(play(group, index)) }
    }

    /** The other films of a film's franchise, oldest first. Blocks on the network. */
    fun franchiseOf(imdb: String): List<Preview> = runCatching {
        val films = org.json.JSONArray(franchise(imdb, java.util.Locale.getDefault().language))
        List(films.length()) { i ->
            films.getJSONObject(i).let { Preview(it.getString("id"), it.getString("type"), it.getString("name"), it.optString("poster"), "poster") }
        }
    }.getOrDefault(emptyList())

    /**
     * The flags of the languages each source is heard in, by what the addon wrote of it.
     * Blocks on the network (the title's original language) unless [imdb] is empty.
     */
    fun flagsOf(imdb: String, texts: Collection<String>): Map<String, List<String>> = runCatching {
        val flags = org.json.JSONArray(audioFlags(imdb, org.json.JSONArray(texts).toString()))
        texts.withIndex().associate { (i, text) -> text to flags.getJSONArray(i).let { a -> List(a.length(), a::getString) } }
    }.getOrDefault(emptyMap())

    /** The seeders each torrent has now, by hash; those no tracker knows are left out. Blocks for up to two seconds. */
    fun countSeeders(hashes: Collection<String>): Map<String, Int> = runCatching {
        val counted = JSONObject(seeders(org.json.JSONArray(hashes).toString()))
        counted.keys().asSequence().associateWith(counted::getInt)
    }.getOrDefault(emptyMap())

    /** Plays the next episode with the stream the core picked for it. */
    fun playNextEpisode(done: (String) -> Unit) {
        actions.launch { ready.await(); done(playNext()) }
    }

    /** The addons turned off (a JSON list of manifest addresses): nothing is asked of them. */
    fun setDisabledAddons(json: String) = disableAddons(json)

    /** Manifest addresses of the addons that did not answer when last asked for something. */
    fun failingAddons(): Set<String> = runCatching {
        val list = org.json.JSONArray(failing())
        List(list.length()) { list.getString(it) }.toSet()
    }.getOrDefault(emptySet())

    /** Puts an addon the lists have loaded into the account. */
    fun addAddon(transportUrl: String) {
        actions.launch {
            ready.await()
            val error = installAddon(transportUrl)
            if (error.isNotEmpty()) Log.e("Core", "install addon: $error")
        }
    }

    /** Takes an addon out of the account. */
    fun removeAddon(transportUrl: String) {
        actions.launch {
            ready.await()
            val error = uninstallAddon(transportUrl)
            if (error.isNotEmpty()) Log.e("Core", "remove addon: $error")
        }
    }

    /** Re-reads [field]'s view; repeated calls while one runs collapse into one. */
    private fun refresh(field: String) {
        val parse = parsers[field] ?: return
        val flag = dirty.getOrPut(field) { AtomicBoolean(false) }
        if (flag.getAndSet(true)) return
        scope.launch {
            flag.set(false)
            val json = state(field)
            Log.d("Core", "view $field: ${json.length} chars")
            val value = if (json == "null") null else runCatching { parse(JSONObject(json)) }
                .onFailure { Log.e("Core", "view $field", it) }
                .getOrNull()
            flows.getOrPut(field) { MutableStateFlow(null) }.value = value
        }
    }

    /** From Rust, on a core thread. */
    @JvmStatic
    fun onEvent(json: String) {
        val event = runCatching { JSONObject(json) }.getOrNull() ?: return
        when (event.optString("name")) {
            "NewState" -> {
                val fields = event.optJSONArray("args") ?: return
                for (i in 0 until fields.length()) {
                    val field = fields.getString(i)
                    refresh(field)
                    // The details page shows "in library", the home row comes from ctx.
                    if (field == "ctx") {
                        refresh("continue_watching_preview")
                        // Whether an addon is installed comes from ctx too.
                        refresh("installed_addons")
                        refresh("remote_addons")
                    }
                }
            }
            "CoreEvent" -> {
                val core = event.optJSONObject("args") ?: return
                events.value = core
                if (core.optString("event") == "Error") Log.w("Core", core.toString())
            }
        }
    }

    /** The last core event (login done, errors...), for screens that wait on one. */
    val events = MutableStateFlow<JSONObject?>(null)
}
