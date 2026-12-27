package io.github.batatinha.stremio.core

import androidx.compose.runtime.Immutable
import org.json.JSONArray
import org.json.JSONObject

// The core's views (core/src/app/view.rs) as immutable Kotlin objects, so
// Compose can skip redrawing anything that did not change.

@Immutable data class Preview(val id: String, val type: String, val name: String, val poster: String?, val shape: String)

@Immutable data class CatalogRow(val key: String, val title: String, val type: String, val state: String, val items: List<Preview>)

@Immutable data class Catalogs(val rows: List<CatalogRow>)

@Immutable data class ContinueItem(
    val id: String, val type: String, val name: String, val poster: String?,
    val progress: Float, val videoId: String?,
)

@Immutable data class ContinueWatching(val items: List<ContinueItem>)

@Immutable data class Video(
    val id: String, val title: String, val season: Int?, val episode: Int?,
    val released: String?, val thumbnail: String?, val overview: String?,
)

@Immutable data class Meta(
    val id: String, val type: String, val name: String,
    val poster: String?, val background: String?, val logo: String?,
    val description: String?, val releaseInfo: String?, val runtime: String?, val imdbRating: String?,
    val genres: List<String>, val cast: List<String>, val directors: List<String>, val writers: List<String>,
    val videos: List<Video>,
)

@Immutable data class StreamItem(val name: String?, val description: String?, val kind: String, val url: String?, val externalUrl: String?, val infoHash: String? = null)

@Immutable data class StreamGroup(val addon: String, val state: String, val streams: List<StreamItem>)

@Immutable data class MetaDetails(
    val metaState: String, val meta: Meta?, val selectedVideoId: String?,
    val inLibrary: Boolean, val groups: List<StreamGroup>,
    /** Milliseconds left of the selected video, from where it stopped; null: not known. */
    val remaining: Long? = null,
)

/** A subtitle from an addon or Subgen; [origin] is who offers it, [release] the file it was made for. */
@Immutable data class Subtitle(val id: String, val lang: String, val url: String, val origin: String = "", val release: String? = null)

/** A stretch to skip, in milliseconds: "recap", "intro" or "outro" (credits). */
@Immutable data class Segment(val type: String, val start: Long, val end: Long)

@Immutable data class PlayerState(
    val stream: StreamItem, val title: String?, val timeOffset: Long?, val videoId: String?,
    val nextVideo: Video?, val subtitles: List<Subtitle>,
    val hasNextStream: Boolean, val segments: List<Segment>,
)

@Immutable data class Profile(
    val email: String?, val avatar: String?, val streamingServerUrl: String, val userId: String? = null, val theme: String? = null,
    val subtitleStyle: SubtitleStyle = SubtitleStyle(),
    val primarySub: String? = null, val secondarySub: String? = null,
)

/** The account's look for subtitles (shared with the TV and web apps); colours are #RRGGBBAA. */
@Immutable data class SubtitleStyle(
    val size: Int = 100, val offset: Int = 5,
    val text: String = "#FFFFFFFF", val background: String = "#00000000", val outline: String = "#000000FF",
)

@Immutable data class LibraryItem(val id: String, val type: String, val name: String, val poster: String?, val shape: String, val progress: Float)

/** A title the core keeps (removed and watched-only too), with its watch time: statistics and taste. */
@Immutable data class Watched(
    val id: String, val type: String, val name: String, val poster: String?, val removed: Boolean, val temp: Boolean,
    val overallMs: Long, val timesWatched: Int, val flaggedWatched: Int, val lastWatched: String?,
)

@Immutable data class Library(val items: List<LibraryItem>, val history: List<Watched> = emptyList())

/** One choice in Discover (type, catalog or genre) and the request that picks it. */
@Immutable data class DiscoverOption(val label: String, val addon: String?, val selected: Boolean, val request: String)

@Immutable data class DiscoverItem(
    val id: String, val type: String, val name: String, val poster: String?, val shape: String,
    val releaseInfo: String?, val runtime: String?, val rating: Double?, val inLibrary: Boolean, val watched: Boolean,
)

@Immutable data class Discover(
    val types: List<DiscoverOption>, val catalogs: List<DiscoverOption>, val genres: List<DiscoverOption>,
    val items: List<DiscoverItem>, val state: String, val hasMore: Boolean,
)

/** An addon, installed or not; a [system] one (Cinemeta) can't be turned off or removed. */
@Immutable data class Addon(
    val name: String, val version: String, val description: String, val logo: String?, val transportUrl: String,
    val system: Boolean, val installed: Boolean, val configurable: Boolean, val needsConfiguration: Boolean,
)

/** Stremio's list of addons to install. */
@Immutable data class RemoteAddons(val types: List<DiscoverOption>, val addons: List<Addon>, val state: String)

/** The addon at a pasted address. */
@Immutable data class AddonDetails(val url: String?, val state: String, val addon: Addon?)

@Immutable data class AuthLink(val state: String, val code: String?, val link: String?, val qrcode: String?, val authKey: String?)

@Immutable data class StreamingServerState(val baseUrl: String?, val ready: Boolean, val cacheBytes: Long? = null)

object Views {
    private fun JSONObject.str(name: String): String? = if (isNull(name)) null else optString(name)
    private fun JSONObject.int(name: String): Int? = if (isNull(name) || !has(name)) null else optInt(name)
    private fun JSONArray?.strings(): List<String> =
        if (this == null) emptyList() else List(length()) { unescape(getString(it)) }

    private val entity = Regex("""&(#\d+|#x[0-9a-fA-F]+|amp|lt|gt|quot|apos|nbsp);""")

    /** Addons send some text HTML-escaped ("O&apos;Dea"): shown as plain text. */
    fun unescape(text: String): String = if ('&' !in text) text else entity.replace(text) { m ->
        when (val name = m.groupValues[1]) {
            "amp" -> "&"; "lt" -> "<"; "gt" -> ">"; "quot" -> "\""; "apos" -> "'"; "nbsp" -> " "
            else -> (if (name.startsWith("#x")) name.drop(2).toIntOrNull(16) else name.drop(1).toIntOrNull())
                ?.let { String(Character.toChars(it)) } ?: m.value
        }
    }

    private fun JSONObject.text(name: String): String? = str(name)?.let(::unescape)
    private inline fun <T> JSONArray?.map(f: (JSONObject) -> T): List<T> =
        if (this == null) emptyList() else List(length()) { f(getJSONObject(it)) }

    private fun preview(o: JSONObject) = Preview(
        o.getString("id"), o.getString("type"), unescape(o.getString("name")), o.str("poster"), o.optString("shape", "poster"),
    )

    fun catalogs(o: JSONObject) = Catalogs(o.optJSONArray("catalogs").map {
        CatalogRow(it.getString("key"), it.getString("title"), it.getString("type"), it.getString("state"), it.optJSONArray("items").map(::preview))
    })

    fun continueWatching(o: JSONObject) = ContinueWatching(o.optJSONArray("items").map {
        ContinueItem(
            it.getString("id"), it.getString("type"), it.getString("name"), it.str("poster"),
            // The core gives a percentage (0-100); the posters draw a fraction.
            (it.optDouble("progress", 0.0) / 100).toFloat(), it.str("videoId"),
        )
    })

    private fun video(o: JSONObject) = Video(
        o.getString("id"), unescape(o.optString("title")), o.int("season"), o.int("episode"),
        o.str("released"), o.str("thumbnail"), o.str("overview"),
    )

    private fun meta(o: JSONObject) = Meta(
        o.getString("id"), o.getString("type"), unescape(o.getString("name")),
        o.str("poster"), o.str("background"), o.str("logo"),
        o.text("description"), o.str("releaseInfo"), o.str("runtime"), o.str("imdbRating"),
        o.optJSONArray("genres").strings(), o.optJSONArray("cast").strings(),
        o.optJSONArray("directors").strings(), o.optJSONArray("writers").strings(),
        o.optJSONArray("videos").map(::video),
    )

    private fun stream(o: JSONObject) = StreamItem(o.text("name"), o.text("description"), o.optString("kind"), o.str("url"), o.str("externalUrl"), o.str("infoHash"))

    fun metaDetails(o: JSONObject) = MetaDetails(
        o.optString("metaState", "loading"),
        o.optJSONObject("meta")?.let(::meta),
        o.str("selectedVideoId"),
        o.optBoolean("inLibrary"),
        o.optJSONArray("streamGroups").map {
            StreamGroup(it.optString("addon"), it.optString("state"), it.optJSONArray("streams").map(::stream))
        },
        if (o.isNull("remaining")) null else o.optLong("remaining"),
    )

    fun player(o: JSONObject) = PlayerState(
        stream(o.getJSONObject("stream")), o.str("title"),
        if (o.isNull("timeOffset")) null else o.optLong("timeOffset"),
        o.str("videoId"), o.optJSONObject("nextVideo")?.let { Video(it.getString("id"), it.optString("title"), null, null, null, null, null) },
        o.optJSONArray("subtitles").map { Subtitle(it.optString("id"), it.optString("lang"), it.optString("url"), it.optString("origin")) },
        o.optBoolean("hasNextStream"),
        introOutro(o.optJSONObject("introOutro")),
    )

    /** The core's intro/credits (Stremio's API) as segments; credits run to the end. */
    private fun introOutro(o: JSONObject?): List<Segment> {
        if (o == null) return emptyList()
        val intro = o.optJSONObject("intro")?.let { Segment("intro", it.optLong("from"), it.optLong("to")) }
        val outro = if (o.isNull("outro") || !o.has("outro")) null else Segment("outro", o.optLong("outro"), Long.MAX_VALUE)
        return listOfNotNull(intro, outro).filter { it.end > it.start }
    }

    fun profile(o: JSONObject) = Profile(
        o.optJSONObject("user")?.str("email"), o.optJSONObject("user")?.str("avatar"),
        o.optJSONObject("settings")?.optString("streamingServerUrl") ?: "",
        o.optJSONObject("user")?.str("id"),
        o.optJSONObject("settingsAll")?.str("interfaceTheme"),
        o.optJSONObject("settingsAll")?.let { s ->
            val default = SubtitleStyle()
            SubtitleStyle(
                s.optInt("subtitlesSize", default.size), s.optInt("subtitlesOffset", default.offset),
                s.str("subtitlesTextColor") ?: default.text, s.str("subtitlesBackgroundColor") ?: default.background,
                s.str("subtitlesOutlineColor") ?: default.outline,
            )
        } ?: SubtitleStyle(),
        o.optJSONObject("settingsAll")?.str("subtitlesLanguage"),
        o.optJSONObject("settingsAll")?.str("secondarySubtitlesLanguage"),
    )

    private fun addon(o: JSONObject) = Addon(
        o.text("name") ?: "", o.str("version") ?: "", o.text("description") ?: "", o.str("logo"), o.optString("transportUrl"),
        o.optBoolean("protected"), o.optBoolean("installed"), o.optBoolean("configurable"), o.optBoolean("needsConfiguration"),
    )

    fun addons(o: JSONObject) = o.optJSONArray("addons").map(::addon)

    fun remoteAddons(o: JSONObject) = RemoteAddons(
        o.optJSONArray("types").map(::option), o.optJSONArray("addons").map(::addon), o.optString("state"),
    )

    fun addonDetails(o: JSONObject) = AddonDetails(o.str("url"), o.optString("state"), o.optJSONObject("addon")?.let(::addon))

    fun library(o: JSONObject) = Library(
        o.optJSONArray("items").map {
            LibraryItem(it.getString("id"), it.getString("type"), it.getString("name"), it.str("poster"), it.optString("shape"), (it.optDouble("progress", 0.0) / 100).toFloat())
        },
        o.optJSONArray("history").map {
            Watched(
                it.getString("id"), it.getString("type"), it.getString("name"), it.str("poster"),
                it.optBoolean("removed"), it.optBoolean("temp"), it.optLong("overallTimeWatched"),
                it.optInt("timesWatched"), it.optInt("flaggedWatched"), it.str("lastWatched"),
            )
        },
    )

    private fun option(o: JSONObject) = DiscoverOption(
        o.str("label") ?: "", o.str("addon"), o.optBoolean("selected"), o.optJSONObject("request")?.toString() ?: "{}",
    )

    fun discover(o: JSONObject) = Discover(
        o.optJSONArray("types").map(::option), o.optJSONArray("catalogs").map(::option), o.optJSONArray("genres").map(::option),
        o.optJSONArray("items").map {
            DiscoverItem(
                it.getString("id"), it.getString("type"), unescape(it.getString("name")), it.str("poster"), it.optString("shape", "poster"),
                it.str("releaseInfo"), it.str("runtime"), it.str("rating")?.toDoubleOrNull(), it.optBoolean("inLibrary"), it.optBoolean("watched"),
            )
        },
        o.optString("state"), o.optBoolean("hasMore"),
    )

    fun authLink(o: JSONObject) = AuthLink(o.optString("state"), o.str("code"), o.str("link"), o.str("qrcode"), o.str("authKey"))

    fun streamingServer(o: JSONObject) = StreamingServerState(o.str("baseUrl"), o.optBoolean("ready"),
        o.optJSONObject("settings")?.takeUnless { it.isNull("cacheSize") }?.optLong("cacheSize"))
}

/** The core's actions, as stremio-web sends them. */
object Actions {
    private fun obj(vararg pairs: Pair<String, Any?>) = JSONObject().apply {
        for ((k, v) in pairs) put(k, v ?: JSONObject.NULL)
    }

    private fun path(resource: String, type: String, id: String) =
        obj("resource" to resource, "type" to type, "id" to id, "extra" to JSONArray())

    fun loadBoard() = obj("action" to "Load", "args" to obj(
        "model" to "CatalogsWithExtra", "args" to obj("type" to null, "extra" to JSONArray()),
    ))

    /** Fetches the board/search rows [start]..[end] (the core only loads what is shown). */
    fun loadRange(start: Int, end: Int) = obj("action" to "CatalogsWithExtra", "args" to obj(
        "action" to "LoadRange", "args" to obj("start" to start, "end" to end),
    ))

    fun search(query: String) = obj("action" to "Load", "args" to obj(
        "model" to "CatalogsWithExtra",
        "args" to obj("type" to null, "extra" to JSONArray().put(JSONArray().put("search").put(query))),
    ))

    /** Details of [type]/[id]; with [videoId] its streams load too (a film: its own id). */
    fun loadMeta(type: String, id: String, videoId: String?) = obj("action" to "Load", "args" to obj(
        "model" to "MetaDetails",
        "args" to obj(
            "metaPath" to path("meta", type, id),
            "streamPath" to videoId?.let { path("stream", type, it) },
            "guessStream" to false,
        ),
    ))

    fun loadLibrary() = obj("action" to "Load", "args" to obj(
        "model" to "LibraryWithFilters",
        "args" to obj("request" to obj("type" to null, "sort" to "lastwatched", "page" to 1)),
    ))

    fun login(email: String, password: String) = obj("action" to "Ctx", "args" to obj(
        "action" to "Authenticate",
        "args" to obj("type" to "Login", "email" to email, "password" to password, "facebook" to false),
    ))

    fun loginWithToken(token: String) = obj("action" to "Ctx", "args" to obj(
        "action" to "Authenticate", "args" to obj("type" to "LoginWithToken", "token" to token),
    ))

    /** A new code for "log in with QR code" (link.stremio.com). */
    fun loadLink() = obj("action" to "Load", "args" to obj("model" to "Link"))

    /** Asks link.stremio.com whether the code was approved in a browser. */
    fun readLink() = obj("action" to "Link", "args" to obj("action" to "ReadData"))

    fun updateSettings(settings: JSONObject) = obj("action" to "Ctx", "args" to obj("action" to "UpdateSettings", "args" to settings))
    fun logout() = obj("action" to "Ctx", "args" to obj("action" to "Logout"))

    /** Discover: the default catalog, or the one [request] (from a Discover option) names. */
    fun loadDiscover(request: String? = null) = obj("action" to "Load", "args" to obj(
        "model" to "CatalogWithFilters",
        "args" to (request?.let { obj("request" to JSONObject(it)) } ?: JSONObject.NULL),
    ))

    /** Addons to install: everything, or the list [request] (from one of its types) names. */
    fun loadRemoteAddons(request: String? = null) = obj("action" to "Load", "args" to obj(
        "model" to "CatalogWithFilters",
        "args" to obj("request" to (request?.let(::JSONObject) ?: obj(
            "base" to "https://v3-cinemeta.strem.io/manifest.json", "path" to path("addon_catalog", "all", "community"),
        ))),
    ))

    /** Reads the addon at [url] (a manifest.json; stremio:// too). */
    fun loadAddon(url: String) = obj("action" to "Load", "args" to obj("model" to "AddonDetails", "args" to obj("transportUrl" to url)))

    /** Live TV: the addons' channel catalogs (type "tv"). */
    fun loadLive() = obj("action" to "Load", "args" to obj(
        "model" to "CatalogsWithExtra", "args" to obj("type" to "tv", "extra" to JSONArray()),
    ))

    fun discoverNextPage() = obj("action" to "CatalogWithFilters", "args" to obj("action" to "LoadNextPage"))

    fun updateCache(settings: JSONObject, bytes: Long) = obj("action" to "StreamingServer",
        "args" to obj("action" to "UpdateSettings", "args" to JSONObject(settings.toString()).put("cacheSize", bytes)))

    fun reloadStreamingServer() = obj("action" to "StreamingServer", "args" to obj("action" to "Reload"))

    fun timeChanged(timeMs: Long, durationMs: Long) = obj("action" to "Player", "args" to obj(
        "action" to "TimeChanged", "args" to obj("time" to timeMs, "duration" to durationMs, "device" to "android"),
    ))

    fun pausedChanged(paused: Boolean) = obj("action" to "Player", "args" to obj(
        "action" to "PausedChanged", "args" to obj("paused" to paused),
    ))

    fun ended() = obj("action" to "Player", "args" to obj("action" to "Ended"))

    fun unload() = obj("action" to "Unload")
}
