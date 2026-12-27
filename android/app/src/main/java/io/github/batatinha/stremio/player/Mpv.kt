package io.github.batatinha.stremio.player

import android.content.Context
import android.view.SurfaceHolder
import dev.jdtech.mpv.MPVLib
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * mpv, created once per process and drawn into whatever SurfaceView the player
 * screen attaches. The settings are the official app's for phones: hardware
 * decoding straight to the GPU (no copy) and cheap scaling.
 */
object Mpv : MPVLib.EventObserver {
    private var created = false

    /**
     * Reads go through here: asked before it exists, mpv ends the whole app
     * (exit 1, no crash report), and a screen may ask while it first draws.
     */
    @Volatile private var ready = false
    private fun readInt(name: String): Int? = if (ready) MPVLib.getPropertyInt(name) else null
    private fun readDouble(name: String): Double? = if (ready) MPVLib.getPropertyDouble(name) else null
    private fun readBoolean(name: String): Boolean? = if (ready) MPVLib.getPropertyBoolean(name) else null
    private fun readString(name: String): String? = if (ready) MPVLib.getPropertyString(name) else null

    private val SYSTEM_FONTS = listOf(
        "/system/fonts/Roboto-Regular.ttf",
        "/system/fonts/NotoSans-Regular.ttf",
        "/system/fonts/DroidSans.ttf",
    )

    val position = MutableStateFlow(0.0)
    val duration = MutableStateFlow(0.0)
    val paused = MutableStateFlow(false)
    val buffering = MutableStateFlow(true)
    val ended = MutableStateFlow(false)
    val tracks = MutableStateFlow(0L)

    /** The file ended before it ever played: it did not open (dead torrent, broken link...). */
    val failed = MutableStateFlow(false)
    @Volatile private var loading = false

    /** What mpv was last asked to play; null once stopped. */
    @Volatile var currentUrl: String? = null
        private set

    /** mpv's read-ahead for links (see [cacheMiB]); set once in [create]. */
    private var readAheadMiB = 64

    /** A torrent served by this phone's own streaming server: (127.0.0.1/infohash)/file. */
    private val LOCAL_TORRENT = Regex("""^https?://(127\.0\.0\.1|localhost|\[::1])(:\d+)?/[0-9a-fA-F]{40}/""")

    /**
     * A local torrent is read from the phone's disk (the server keeps up to
     * 1 GiB of it there), so mpv's RAM copy only has to cover a read hiccup:
     * 128 MiB is ~2.5 min of a 7 Mbit/s 4K file, ~17 s of a 60 Mbit/s remux.
     * The 512 MiB + 256 MiB of a 12 GB phone took the player to 927 MB.
     */
    private const val LOCAL_TORRENT_CACHE_MIB = 128
    private const val LOCAL_TORRENT_BACK_MIB = 32

    /** A torrent from any streaming server (this phone's or a PC's). */
    private val TORRENT = Regex("""^https?://[^/]+/[0-9a-fA-F]{40}/""")

    /**
     * After a stall, how many seconds of video mpv gathers before playing on
     * (its default is 1). A torrent that only just keeps up stopped every
     * few seconds with 1 s (12 stalls in 3.5 min of a 4K film); a longer
     * wait makes fewer, slightly longer stops.
     */
    private const val TORRENT_PAUSE_WAIT_S = 4

    /** When the last seek was asked for (uptime ms): a stall right after it is the seek's. */
    @Volatile var lastSeekAt = 0L
        private set

    fun create(context: Context) {
        if (created) return
        created = true
        MPVLib.create(context.applicationContext)
        // Android has no fontconfig: without ~~/subfont.ttf libass draws no subtitle at all.
        val configDir = context.filesDir
        val font = java.io.File(configDir, "subfont.ttf")
        if (!font.exists()) {
            SYSTEM_FONTS.map { java.io.File(it) }.firstOrNull { it.canRead() }?.let { system ->
                runCatching { system.copyTo(font) }
            }
        }
        readAheadMiB = cacheMiB(context)
        // libmpv ignores config-dir unless config is on (there is no mpv.conf there).
        MPVLib.setOptionString("config", "yes")
        MPVLib.setOptionString("config-dir", configDir.path)
        mapOf(
            "vo" to "gpu",
            "gpu-context" to "android",
            "opengl-es" to "yes",
            "hwdec" to "mediacodec,mediacodec-copy",
            "hwdec-codecs" to "h264,hevc,mpeg4,mpeg2video,vp8,vp9,av1",
            "ao" to "audiotrack,opensles",
            "scale" to "bilinear",
            "dscale" to "bilinear",
            "dither" to "no",
            "correct-downscaling" to "no",
            "linear-downscaling" to "no",
            "sigmoid-upscaling" to "no",
            "hdr-compute-peak" to "no",
            "tls-verify" to "no",
            "cache" to "yes",
            "demuxer-max-bytes" to "${readAheadMiB}MiB",
            "demuxer-max-back-bytes" to "${readAheadMiB / 2}MiB",
            // Only when decoding in software (no hardware decoder for the
            // codec or size): skip the deblocking filter outside keyframes and
            // drop late frames instead of falling behind. Hardware decoding,
            // the usual case, is untouched.
            "vd-lavc-fast" to "yes",
            "vd-lavc-skiploopfilter" to "nonkey",
            "framedrop" to "decoder+vo",
            "idle" to "yes",
            "keep-open" to "yes",
            "force-window" to "no",
            "input-default-bindings" to "no",
            "save-position-on-quit" to "no",
            "sub-ass" to "yes",
            "sub-border-style" to "outline-and-shadow",
            "sub-scale" to "1.0",
        ).forEach { (k, v) -> MPVLib.setOptionString(k, v) }
        MPVLib.init()
        ready = true
        setAnime4K(context, anime4KMode(context))
        setSharpness(context, sharpness(context))
        MPVLib.addObserver(this)
        MPVLib.observeProperty("time-pos", MPVLib.MPV_FORMAT_DOUBLE)
        MPVLib.observeProperty("duration", MPVLib.MPV_FORMAT_DOUBLE)
        MPVLib.observeProperty("pause", MPVLib.MPV_FORMAT_FLAG)
        MPVLib.observeProperty("paused-for-cache", MPVLib.MPV_FORMAT_FLAG)
        MPVLib.observeProperty("eof-reached", MPVLib.MPV_FORMAT_FLAG)
        MPVLib.observeProperty("track-list/count", MPVLib.MPV_FORMAT_INT64)
    }

    /**
     * mpv's read-ahead in RAM: rides out Wi-Fi dips (a 4K film is 3-9 MB/s).
     * The torrent itself is buffered on disk by the streaming server; this is
     * only what mpv holds. Low-memory phones keep the small default.
     */
    private fun cacheMiB(context: Context): Int {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        if (am.isLowRamDevice) return 32
        val total = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.totalMem
        val gib = total / (1024.0 * 1024 * 1024)
        // About 1 min of 4K remux (~60 Mbit/s) on 12 GB phones; with the
        // back buffer (half) it stays under 7% of their RAM.
        return when {
            gib >= 11.5 -> 512
            gib >= 7.5 -> 256
            gib >= 3.5 -> 128
            else -> 64
        }
    }

    fun load(url: String, startSeconds: Double) {
        failed.value = false
        currentUrl = url
        // The previous file's end-file comes after this; it is not a failure of this one.
        loading = true
        ended.value = false
        buffering.value = true
        position.value = startSeconds
        duration.value = 0.0
        // Per-file options: mpv puts the global ones back when the file ends.
        val options = buildList {
            if (startSeconds > 1) add("start=$startSeconds")
            if (TORRENT.containsMatchIn(url)) add("cache-pause-wait=$TORRENT_PAUSE_WAIT_S")
            if (LOCAL_TORRENT.containsMatchIn(url)) {
                add("demuxer-max-bytes=${minOf(readAheadMiB, LOCAL_TORRENT_CACHE_MIB)}MiB")
                add("demuxer-max-back-bytes=${minOf(readAheadMiB / 2, LOCAL_TORRENT_BACK_MIB)}MiB")
            }
        }.joinToString(",")
        MPVLib.setPropertyDouble("speed", 1.0)
        MPVLib.setPropertyDouble("sub-delay", 0.0)
        setRightMargin(0.0)
        // The player picks the subtitle itself (pt-BR first, or the series' choice).
        MPVLib.setPropertyString("sid", "no")
        MPVLib.command(arrayOf("loadfile", url, "replace", "-1", options))
        MPVLib.setPropertyBoolean("pause", false)
    }

    fun stop() {
        currentUrl = null
        MPVLib.command(arrayOf("stop"))
    }

    fun togglePause() = MPVLib.setPropertyBoolean("pause", !paused.value)

    fun setPaused(value: Boolean) = MPVLib.setPropertyBoolean("pause", value)

    /**
     * To [seconds]. With [keyframes], to the key frame before it: no decoding
     * up to the exact frame, and less of the file to fetch first (a torrent).
     * A little past [seconds], or rounding could pick the key frame before the one meant.
     */
    fun seekTo(seconds: Double, keyframes: Boolean = false) {
        lastSeekAt = android.os.SystemClock.uptimeMillis()
        MPVLib.command(if (keyframes) arrayOf("seek", (seconds + 0.05).toString(), "absolute+keyframes") else arrayOf("seek", seconds.toString(), "absolute"))
    }

    fun seekBy(seconds: Double) {
        lastSeekAt = android.os.SystemClock.uptimeMillis()
        MPVLib.command(arrayOf("seek", seconds.toString(), "relative"))
    }

    fun setSpeed(speed: Double) = MPVLib.setPropertyDouble("speed", speed)

    /** "fit" (whole picture), "fill" (crop to the screen) or "stretch". */
    fun setScaling(mode: String) {
        MPVLib.setPropertyString("keepaspect", if (mode == "stretch") "no" else "yes")
        MPVLib.setPropertyDouble("panscan", if (mode == "fill") 1.0 else 0.0)
    }

    /** Adds an external subtitle (addon, file or URL) and shows it. */
    fun addSubtitle(url: String, title: String, lang: String? = null) =
        MPVLib.command(listOfNotNull("sub-add", url, "select", title, lang).toTypedArray())

    /** Subtitle delay in seconds (positive: later). */
    /** The picture's shape as shown (aspect applied); 0 × 0 before the first frame. */
    fun videoSize(): Pair<Int, Int> =
        (readInt("video-params/dw") ?: 0) to (readInt("video-params/dh") ?: 0)

    /** Bytes per second mpv is reading into its cache (0 when the cache is full). */
    fun cacheSpeed(): Double? = readDouble("cache-speed")

    /** 0-100: how much of [TORRENT_PAUSE_WAIT_S] (cache-pause-wait) is gathered while stalled. */
    fun bufferingPercent(): Int? = runCatching { readInt("cache-buffering-state") }.getOrNull()

    /** Seconds of video mpv holds ahead of what plays. */
    fun cacheSeconds(): Double? = runCatching { readDouble("demuxer-cache-duration") }.getOrNull()

    /** The hardware decoder in use ("mediacodec", "mediacodec-copy"), or "no" (software). */
    fun hwdec(): String? = runCatching { readString("hwdec-current") }.getOrNull()

    /** The file's average bitrate: its size over its duration. */
    fun bitrateMbps(): Double? {
        val size = readDouble("file-size") ?: return null
        val seconds = readDouble("duration")?.takeIf { it > 0 } ?: return null
        return size * 8 / seconds / 1_000_000
    }

    fun subtitleDelay(): Double = readDouble("sub-delay") ?: 0.0

    // --- Anime4K (bloc97, MIT): sharper, cleaner animation, heavy on the GPU ---

    /** The phone-friendly modes (the M/S networks); the desktop's VL ones are too slow here. */
    val ANIME4K_MODES = listOf("off", "a-fast", "b-fast", "c-fast")
    private val anime4kFiles = mapOf(
        "a-fast" to listOf("Clamp_Highlights", "Restore_CNN_M", "Upscale_CNN_x2_M", "AutoDownscalePre_x2", "AutoDownscalePre_x4", "Upscale_CNN_x2_S"),
        "b-fast" to listOf("Clamp_Highlights", "Restore_CNN_Soft_M", "Upscale_CNN_x2_M", "AutoDownscalePre_x2", "AutoDownscalePre_x4", "Upscale_CNN_x2_S"),
        "c-fast" to listOf("Clamp_Highlights", "Upscale_Denoise_CNN_x2_M", "AutoDownscalePre_x2", "AutoDownscalePre_x4", "Upscale_CNN_x2_S"),
    )

    fun anime4KMode(context: Context): String =
        context.getSharedPreferences("player", Context.MODE_PRIVATE).getString("anime4k", "off")?.takeIf { it in ANIME4K_MODES } ?: "off"

    /** "#RRGGBBAA" or "#RRGGBB" (the account's) to mpv's "#AARRGGBB". */
    private fun mpvColor(color: String): String? {
        val hex = color.trim().removePrefix("#").uppercase()
        return when {
            Regex("[0-9A-F]{8}").matches(hex) -> "#" + hex.substring(6) + hex.substring(0, 6)
            Regex("[0-9A-F]{6}").matches(hex) -> "#FF$hex"
            else -> null
        }
    }

    /**
     * Size (%), height above the bottom (%) and colours of text subtitles. A
     * visible background draws a box behind the lines (in place of the outline).
     */
    fun setSubtitleStyle(style: io.github.batatinha.stremio.core.SubtitleStyle) {
        MPVLib.setPropertyDouble("sub-scale", style.size.coerceIn(25, 400) / 100.0)
        MPVLib.setPropertyString("sub-pos", (100 - style.offset.coerceIn(0, 100)).toString())
        mpvColor(style.text)?.let { MPVLib.setPropertyString("sub-color", it) }
        val background = mpvColor(style.background)
        val boxed = background != null && !background.startsWith("#00")
        MPVLib.setPropertyString("sub-border-style", if (boxed) "opaque-box" else "outline-and-shadow")
        (if (boxed) background else mpvColor(style.outline))?.let { MPVLib.setPropertyString("sub-border-color", it) }
    }

    // --- Sharpness (mpv's unsharp mask: one light pass; over 1 it draws halos) ---

    val SHARPNESS_LEVELS = listOf("0", "0.25", "0.5", "1")

    fun sharpness(context: Context): String =
        context.getSharedPreferences("player", Context.MODE_PRIVATE).getString("sharpen", "0")?.takeIf { it in SHARPNESS_LEVELS } ?: "0"

    fun setSharpness(context: Context, level: String) {
        context.getSharedPreferences("player", Context.MODE_PRIVATE).edit().putString("sharpen", level).apply()
        if (created) runCatching { MPVLib.setPropertyString("sharpen", level) }
    }

    /** Saves and applies [mode] ("off" clears the shaders); the files are copied out of the APK once. */
    fun setAnime4K(context: Context, mode: String) {
        context.getSharedPreferences("player", Context.MODE_PRIVATE).edit().putString("anime4k", mode).apply()
        val names = anime4kFiles[mode].orEmpty()
        val dir = java.io.File(context.filesDir, "anime4k").apply { mkdirs() }
        val paths = names.mapNotNull { name ->
            val file = java.io.File(dir, "Anime4K_$name.glsl")
            if (!file.exists()) runCatching {
                context.assets.open("anime4k/Anime4K_$name.glsl").use { input -> file.outputStream().use { input.copyTo(it) } }
            }
            file.takeIf { it.exists() }?.path
        }
        if (created) runCatching { MPVLib.setPropertyString("glsl-shaders", paths.joinToString(":")) }
    }

    /** One frame forward or back; mpv pauses on it. */
    fun frameStep(back: Boolean) = MPVLib.command(arrayOf(if (back) "frame-back-step" else "frame-step"))

    /** A-B repeat: mpv jumps back to [a] whenever playback passes [b]; nulls clear it. */
    fun setAbLoop(a: Double?, b: Double?) {
        MPVLib.setPropertyString("ab-loop-a", a?.toString() ?: "no")
        MPVLib.setPropertyString("ab-loop-b", b?.toString() ?: "no")
    }

    /** What the technical panel shows: label to value, only what mpv knows now. */
    fun techInfo(): List<Pair<String, String>> {
        fun str(name: String) = runCatching { readString(name) }.getOrNull()?.takeIf { it.isNotBlank() }
        fun num(name: String) = runCatching { readDouble(name) }.getOrNull()
        fun int(name: String) = runCatching { readInt(name) }.getOrNull()
        val rows = mutableListOf<Pair<String, String>>()
        val w = int("video-params/w"); val h = int("video-params/h")
        if (w != null && h != null && w > 0) rows += "resolution" to "${w}×${h}"
        str("video-codec")?.let { rows += "video" to it.substringBefore(" (") }
        num("container-fps")?.takeIf { it > 0 }?.let { rows += "fps" to "%.3f".format(it).trimEnd('0').trimEnd('.') }
        val gamma = str("video-params/gamma"); val primaries = str("video-params/primaries")
        rows += "hdr" to when {
            str("video-params/colormatrix")?.contains("dolbyvision") == true -> "Dolby Vision"
            gamma == "pq" -> "HDR10" + (primaries?.let { " ($it)" } ?: "")
            gamma == "hlg" -> "HLG"
            else -> "SDR"
        }
        str("video-params/pixelformat")?.let { rows += "pixel" to it }
        rows += "decoder" to (str("hwdec-current")?.takeIf { it != "no" }?.let { "HW ($it)" } ?: "SW")
        str("audio-codec-name")?.let { codec ->
            val channels = int("audio-params/channel-count")
            rows += "audio" to codec.uppercase() + (channels?.let { " · $it ch" } ?: "")
        }
        bitrateMbps()?.let { rows += "bitrate" to "%.1f Mb/s".format(it) }
        num("video-bitrate")?.takeIf { it > 0 }?.let { rows += "now" to "%.1f Mb/s".format(it / 1_000_000) }
        val dropped = (int("frame-drop-count") ?: 0) + (int("decoder-frame-drop-count") ?: 0)
        rows += "dropped" to dropped.toString()
        num("demuxer-cache-duration")?.let { rows += "buffer" to "%.0f s".format(it) }
        cacheSpeed()?.takeIf { it > 0 }?.let { rows += "download" to "%.1f MB/s".format(it / 1_000_000) }
        return rows
    }

    fun setSubtitleDelay(seconds: Double) = MPVLib.setPropertyDouble("sub-delay", seconds)

    /** Part of the width (0–1) kept free on the right: the video and its subtitles move left of a panel. */
    fun setRightMargin(ratio: Double) {
        try { MPVLib.setPropertyDouble("video-margin-ratio-right", ratio) } catch (_: Throwable) {}
    }

    /**
     * Tracks of [type] ("audio", "sub"): the whole track-list in one read, as
     * JSON (mpv prints node properties as JSON), instead of six reads per
     * track, which also logged an error for every track without a language
     * or title. Falls back to the reads one by one if the JSON cannot be used.
     */
    fun trackList(type: String): List<Track> =
        runCatching { trackListJson(type) }.getOrNull() ?: trackListByIndex(type)

    private fun trackListJson(type: String): List<Track>? {
        val json = readString("track-list") ?: return null
        val all = org.json.JSONArray(json)
        fun org.json.JSONObject.text(name: String) = if (isNull(name)) null else optString(name).takeIf { it.isNotEmpty() }
        return (0 until all.length()).mapNotNull { i ->
            val t = all.getJSONObject(i)
            if (t.optString("type") != type || !t.has("id")) return@mapNotNull null
            Track(
                id = t.getInt("id"),
                lang = t.text("lang"),
                title = t.text("title"),
                selected = t.optBoolean("selected"),
                external = t.optBoolean("external"),
                file = t.text("external-filename"),
            )
        }
    }

    private fun trackListByIndex(type: String): List<Track> {
        val count = readInt("track-list/count") ?: 0
        return (0 until count).mapNotNull { i ->
            if (readString("track-list/$i/type") != type) return@mapNotNull null
            Track(
                id = readInt("track-list/$i/id") ?: return@mapNotNull null,
                lang = readString("track-list/$i/lang"),
                title = readString("track-list/$i/title"),
                selected = readBoolean("track-list/$i/selected") == true,
                external = readBoolean("track-list/$i/external") == true,
                file = readString("track-list/$i/external-filename"),
            )
        }
    }

    fun selectTrack(type: String, id: Int?) {
        val property = if (type == "sub") "sid" else "aid"
        MPVLib.setPropertyString(property, id?.toString() ?: "no")
    }

    val surfaceCallback = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) {
            MPVLib.attachSurface(holder.surface)
            MPVLib.setOptionString("force-window", "yes")
            MPVLib.setPropertyString("vo", "gpu")
        }

        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            MPVLib.setPropertyString("android-surface-size", "${width}x$height")
            // Paused, mpv keeps the old frame for the old size and the new surface stays
            // black (mini player, PiP, rotation): seeking to where it is draws it again.
            if (paused.value && duration.value > 0) MPVLib.command(arrayOf("seek", "0", "relative+exact"))
        }

        override fun surfaceDestroyed(holder: SurfaceHolder) {
            MPVLib.setPropertyString("vo", "null")
            MPVLib.setOptionString("force-window", "no")
            MPVLib.detachSurface()
        }
    }

    // -- mpv's event thread --

    override fun eventProperty(property: String) {}

    override fun eventProperty(property: String, value: Long) {
        if (property == "track-list/count") tracks.value = value
    }

    override fun eventProperty(property: String, value: Double) {
        when (property) {
            "time-pos" -> position.value = value
            "duration" -> duration.value = value
        }
    }

    override fun eventProperty(property: String, value: Boolean) {
        when (property) {
            "pause" -> paused.value = value
            "paused-for-cache" -> buffering.value = value
            "eof-reached" -> if (value) ended.value = true
        }
    }

    override fun eventProperty(property: String, value: String) {}

    override fun event(eventId: Int) {
        when (eventId) {
            MPVLib.MPV_EVENT_PLAYBACK_RESTART -> buffering.value = false
            MPVLib.MPV_EVENT_START_FILE -> { buffering.value = true; loading = false }
            MPVLib.MPV_EVENT_END_FILE -> if (!loading && duration.value <= 0.0 && !ended.value) failed.value = true
        }
    }
}
