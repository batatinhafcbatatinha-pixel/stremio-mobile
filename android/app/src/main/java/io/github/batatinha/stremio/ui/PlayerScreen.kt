package io.github.batatinha.stremio.ui

import android.app.Activity
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.view.SurfaceView
import android.view.WindowManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.border
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.geometry.Size
import io.github.batatinha.stremio.player.Avatar
import io.github.batatinha.stremio.ui.theater.AvatarEditor
import io.github.batatinha.stremio.ui.theater.TheaterOverlay
import io.github.batatinha.stremio.ui.theater.TheaterStage
import io.github.batatinha.stremio.ui.theater.theaterScreen
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import coil.compose.AsyncImage
import io.github.batatinha.stremio.R
import io.github.batatinha.stremio.core.Actions
import io.github.batatinha.stremio.core.Core
import io.github.batatinha.stremio.core.MetaDetails
import io.github.batatinha.stremio.core.PlayerState
import io.github.batatinha.stremio.core.Segment
import io.github.batatinha.stremio.player.SkipSegments
import io.github.batatinha.stremio.player.SubtitleGeneration
import io.github.batatinha.stremio.player.FramePreview
import io.github.batatinha.stremio.player.ThumbStore
import io.github.batatinha.stremio.player.AutoSubtitles
import io.github.batatinha.stremio.player.IntroEar
import io.github.batatinha.stremio.player.OwnWork
import io.github.batatinha.stremio.core.Subtitle
import io.github.batatinha.stremio.player.Xray
import io.github.batatinha.stremio.player.XrayVoices
import io.github.batatinha.stremio.player.Faces
import io.github.batatinha.stremio.player.WatchParty
import io.github.batatinha.stremio.player.Languages
import io.github.batatinha.stremio.player.Mpv
import io.github.batatinha.stremio.player.TrackMemory
import io.github.batatinha.stremio.streams.StreamQueue
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate

private val Scrim = Color.Black.copy(alpha = 0.55f)
private val Track = Color.White.copy(alpha = 0.28f)

private enum class Panel { Subtitles, Audio, Speed, Scaling, Party, Tech }

private const val SIDE_PANEL_WIDTH_DP = 320.0

/** Without credits data, "Next episode" shows in the last seconds. */
private const val NEXT_EPISODE_BEFORE_END_S = 40.0

/** A torrent served by the streaming server: (server/infohash)/file. */
private val TorrentUrl = Regex("""^(https?://[^/]+/[0-9a-fA-F]{40})/""")

/** How long a torrent may go without a single peer before the next source is tried. */
private const val DEAD_TORRENT_MS = 25_000L

/** Nor one whose peers sent less than this by then: a film that starts takes 10-25 s. */
private const val TRICKLE_MS = 45_000L
private const val TRICKLE_BYTES = 3_000_000.0

/** Over a torrent, the preview reads a frame only once the finger rests this long. */
private const val TORRENT_PREVIEW_REST_MS = 300L

/** A stall that starts this soon after a seek is logged as the seek's. */
private const val STALL_AFTER_SEEK_MS = 3_000L

/** The streaming server's numbers for a torrent ([base] is server/infohash), or null. */
private suspend fun torrentStats(base: String): org.json.JSONObject? =
    withContext(kotlinx.coroutines.Dispatchers.IO) {
        runCatching {
            val connection = java.net.URL("$base/stats.json").openConnection() as java.net.HttpURLConnection
            connection.connectTimeout = 2_000
            connection.readTimeout = 2_000
            try { org.json.JSONObject(connection.inputStream.bufferedReader().readText()) } finally { connection.disconnect() }
        }.getOrNull()
    }

private val Speeds = listOf(0.25, 0.5, 0.75, 1.0, 1.25, 1.5, 1.75, 2.0, 3.0)

private const val UNVERIFIED_PREFIX = "unverified-"
private const val UNVERIFIED_PER_LANGUAGE = 3
// The subtitles show as they are at once; those in sync replace them when ready.
private const val UNVERIFIED_AFTER_MS = 0L
// Film already in the player's buffer before a torrent is also read for its speech.
private const val SYNC_BUFFER_S = 10.0

@Composable
fun PlayerScreen(nav: Navigator) {
    val context = LocalContext.current
    val activity = context as Activity
    val state by Core.flow<PlayerState>("player").collectAsState()
    val meta by Core.flow<MetaDetails>("meta_details").collectAsState()
    val position by Mpv.position.collectAsState()
    val duration by Mpv.duration.collectAsState()
    val paused by Mpv.paused.collectAsState()
    val buffering by Mpv.buffering.collectAsState()
    val ended by Mpv.ended.collectAsState()

    // Mini player (Back) and picture-in-picture (Home while playing): video only.
    val mini by PlayerSession.mini
    val pip by PlayerSession.pip
    val bare = mini || pip
    val hidePreparation by rememberUpdatedState(bare)
    val small = mini && !pip
    fun minimize() {
        PlayerSession.mini.value = true
        nav.pop()
    }
    androidx.activity.compose.BackHandler(enabled = !bare) { minimize() }

    var controls by remember { mutableStateOf(true) }
    var lastTouch by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var panel by remember { mutableStateOf<Panel?>(null) }
    // Live TV: CH+/CH− (remote or buttons) tune the neighbouring channel.
    LaunchedEffect(Unit) {
        Lineup.steps.collect { step ->
            val next = Lineup.neighbour(state?.videoId, step) ?: return@collect
            nav.pop()
            if (nav.current is Route.Details) nav.pop()
            nav.push(Route.Details(next.type, next.id, next.id, autoplay = true))
        }
    }
    // A-B repeat: the two points in seconds (B null while only A is set).
    var abLoop by remember(state?.videoId) { mutableStateOf<Pair<Double, Double?>?>(null) }
    var seeking by remember { mutableStateOf(false) }
    var seekTo by remember { mutableDoubleStateOf(0.0) }
    var speed by remember { mutableDoubleStateOf(1.0) }
    var scaling by remember { mutableStateOf("fit") }
    var preparation by remember { mutableStateOf<String?>(null) }
    var skipPreparation by remember { mutableStateOf(false) }
    var resolving by remember { mutableStateOf(false) }
    var started by remember { mutableStateOf(false) }
    // "−10 s" / "+10 s" after a double tap, on that side, for a moment.
    var jump by remember { mutableStateOf<Pair<Boolean, Long>?>(null) }
    fun touched() { lastTouch = System.currentTimeMillis() }
    // Back closes an open side panel first (and keeps the watch party), then leaves the player.
    androidx.activity.compose.BackHandler(enabled = panel != null) { panel = null }
    // While the subtitle panel is open the video (and its subtitles) moves left of it, so the
    // line being synced stays readable instead of sitting under the panel.
    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    LaunchedEffect(panel == Panel.Subtitles, screenWidthDp) {
        val ratio = if (panel == Panel.Subtitles && screenWidthDp > 0) (SIDE_PANEL_WIDTH_DP / screenWidthDp).coerceAtMost(0.6) else 0.0
        Mpv.setRightMargin(ratio)
    }

    // Watch party theater (Xbox 360 party style): an option of the party, off by default as on the web.
    val partyStatus by WatchParty.status.collectAsState()
    val partyEmotes by WatchParty.emotes.collectAsState()
    val partyPeople by WatchParty.people.collectAsState()
    val partySelf by WatchParty.selfId.collectAsState()
    val partyProfile by Core.flow<io.github.batatinha.stremio.core.Profile>("ctx").collectAsState()
    var theaterOn by remember { mutableStateOf(Avatar.theater(context)) }
    var ownAvatar by remember { mutableStateOf(Avatar.saved(context)) }
    var wheelOpen by remember { mutableStateOf(false) }
    var editorOpen by remember { mutableStateOf(false) }
    val theater = theaterOn && partyStatus == WatchParty.Status.On && !bare
    val portrait = LocalConfiguration.current.orientation == Configuration.ORIENTATION_PORTRAIT
    LaunchedEffect(theater) { if (!theater) { wheelOpen = false; editorOpen = false } }
    androidx.activity.compose.BackHandler(enabled = wheelOpen && !editorOpen) { wheelOpen = false }

    // Playback lives as long as the player, full or mini; closing it stops everything.
    DisposableEffect(Unit) {
        Mpv.create(context)
        Faces.init(context)
        onDispose {
            WatchParty.leave()
            Mpv.stop()
            Core.send(Actions.unload(), "player")
            PlayerSession.mini.value = false
            PlayerSession.update(activity, open = false, paused = true, width = 0, height = 0)
        }
    }
    // Full screen, landscape, screen on; all undone on the way out or into the mini player.
    DisposableEffect(mini) {
        val window = activity.window
        val insets = WindowCompat.getInsetsController(window, window.decorView)
        // Kept now: `mini` reads the live state, which is already true by the time
        // this is undone on the way into the mini player.
        val full = !mini
        if (full) {
            insets.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            insets.hide(WindowInsetsCompat.Type.systemBars())
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        onDispose {
            if (full) {
                insets.show(WindowInsetsCompat.Type.systemBars())
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }
    }
    // The PiP window takes the video's shape and its play/pause button follows mpv.
    LaunchedEffect(paused, started) {
        val (w, h) = if (started) Mpv.videoSize() else 0 to 0
        PlayerSession.update(activity, open = true, paused = paused, width = w, height = h)
    }

    // Start once the core has resolved the stream's URL; resume where it was left.
    val url = state?.stream?.url
    LaunchedEffect(url) {
        if (url != null) {
            started = false
            speed = 1.0
            Mpv.stop()
            skipPreparation = false
            resolving = true
            try {
                val resolved = io.github.batatinha.stremio.player.PlaybackPreparation.resolve(
                    context, url, Core.view("streaming_server")?.optString("baseUrl"),
                    { skipPreparation || hidePreparation }, { preparation = it },
                )
                Mpv.load(resolved, (state?.timeOffset ?: 0L) / 1000.0)
            } finally { resolving = false }
        }
    }
    LaunchedEffect(buffering, duration, resolving) { if (!resolving && !buffering && duration > 0) started = true }

    if (preparation != null && !bare) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { skipPreparation = true },
            title = { Text(stringResource(R.string.prepare_title)) },
            text = { Text(preparation + "\n" + stringResource(R.string.prepare_peers)) },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = { skipPreparation = true }) { Text(stringResource(R.string.watch_now)) }
            },
        )
    }

    // Progress to the core (library "continue watching", trakt...), once a second.
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000)
            val d = Mpv.duration.value
            if (!resolving && d > 0 && !Mpv.buffering.value) {
                Core.send(Actions.timeChanged((Mpv.position.value * 1000).toLong(), (d * 1000).toLong()), "player")
            }
        }
    }
    LaunchedEffect(paused) { Core.send(Actions.pausedChanged(paused), "player") }
    // The core writes it down every 3 minutes, and when told that the film plays:
    // closed before that, it was not in "continue watching".
    LaunchedEffect(url, started, paused, buffering) {
        if (!started || paused || buffering) return@LaunchedEffect
        delay(10_000)
        Core.send(Actions.pausedChanged(false), "player")
    }
    // Subtitle and audio: the series' last choice, else pt-BR (then pt) subtitles.
    val trackCount by Mpv.tracks.collectAsState()
    val profile by Core.flow<io.github.batatinha.stremio.core.Profile>("ctx").collectAsState()
    // The account's subtitle size, height and colours, now and when they change.
    val subtitleStyle = profile?.subtitleStyle
    LaunchedEffect(subtitleStyle) { subtitleStyle?.let { Mpv.setSubtitleStyle(it) } }
    val service = WatchParty.service(context, profile?.streamingServerUrl)
    val seconds = duration.toInt()
    val sync = remember(url, seconds, state?.videoId) {
        if (url != null && seconds in 90..86400 && OwnWork.Subtitles.on(context))
            AutoSubtitles(java.io.File(context.cacheDir, "aligned"), url, (duration * 1000).toInt())
        else null
    }
    DisposableEffect(sync) { onDispose { sync?.close() } }
    val series = TrackMemory.seriesOf(state?.videoId)
    val raw = state?.subtitles.orEmpty()
    val torrentPlayback = url?.let { TorrentUrl.containsMatchIn(it) } == true
    fun preference(code: String?) = if (code == "por" || code == "pt") "pt-BR" else Languages.normalize(code)
    val subtitleOrder = listOfNotNull(preference(profile?.primarySub), preference(profile?.secondarySub)).distinct()
    var selectedLanguage by remember(url) { mutableStateOf<String?>(null) }
    val savedLanguage = remember(url, series) { TrackMemory.subtitle(context, series) }
    val syncOrder = selectedLanguage?.let { if (it == TrackMemory.OFF) emptyList() else listOf(it) } ?: when (val remembered = savedLanguage) {
        TrackMemory.OFF -> emptyList()
        null -> subtitleOrder
        else -> listOf(remembered) + subtitleOrder
    }
    var addonSubs by remember(url, sync) { mutableStateOf(emptyList<Subtitle>()) }
    // An unchecked subtitle picked on its own, to swap for a checked one of
    // the same language when it comes (unless the viewer chose another).
    var autoUnverified by remember(url) { mutableStateOf<Subtitle?>(null) }
    val unverifiedLabel = stringResource(R.string.subtitles_unverified)
    LaunchedEffect(sync, started, resolving, raw, service, url, syncOrder) {
        if (!started || resolving || url == null) return@LaunchedEffect
        delay(500)
        if (sync == null) {
            // Without a duration yet (a torrent still starting) this may be a
            // film, and the duration brings the verified list; only a stream
            // that never gets one is live: one unverified subtitle per language.
            if (seconds <= 0) delay(60_000)
            addonSubs = raw.distinctBy { Languages.normalize(it.lang) }
            return@LaunchedEffect
        }
        val audio = Mpv.trackList("audio").indexOfFirst { it.selected }
        val filename = state?.stream?.description?.lineSequence()?.firstOrNull {
            it.substringAfterLast('.').lowercase() in setOf("mp4", "avi", "mkv", "webm", "mov")
        }?.substringAfterLast('/')
        // Subtitles that fit the speech come already timed. The speech can take
        // minutes over a torrent (or never come): meanwhile, and for languages
        // where nothing fits, a few are offered as they are, marked unchecked.
        fun unverified(except: Set<String>) = raw
            .groupBy { Languages.normalize(it.lang) ?: it.lang }
            .filterKeys { it !in except }
            .values.flatMap { it.take(UNVERIFIED_PER_LANGUAGE) }
            .map { it.copy(id = UNVERIFIED_PREFIX + it.id, release = listOfNotNull(it.release, unverifiedLabel).joinToString(" · ")) }
        val fallback = launch {
            delay(UNVERIFIED_AFTER_MS)
            if (addonSubs.isEmpty()) addonSubs = unverified(emptySet())
        }
        while (true) {
            while (torrentPlayback && (Mpv.buffering.value || seeking || (paused && selectedLanguage == null))) delay(500)
            val picked = sync.select(raw, service, state?.videoId, filename, audio, syncOrder, { (Mpv.position.value * 1000).toLong() }) {
                !Mpv.buffering.value && (Mpv.cacheSeconds() ?: 0.0) >= SYNC_BUFFER_S
            }
            if (picked != null) {
                fallback.cancel()
                addonSubs = picked + unverified(picked.map { Languages.normalize(it.lang) ?: it.lang }.toSet())
                val auto = autoUnverified
                if (auto != null && Mpv.trackList("sub").firstOrNull { it.selected }?.file == auto.url) {
                    val lang = Languages.normalize(auto.lang)
                    picked.firstOrNull { Languages.normalize(it.lang) == lang }?.let {
                        autoUnverified = null
                        Mpv.addSubtitle(it.url, Languages.label(it.lang), it.lang)
                    }
                }
                break
            }
            if (sync.gaveUp) {
                fallback.cancel()
                addonSubs = unverified(emptySet())
                break
            }
            delay(AutoSubtitles.SAMPLE_RETRY_MS)
        }
    }
    var tracksPicked by remember(url) { mutableStateOf(false) }
    LaunchedEffect(url, started, trackCount, addonSubs.size, subtitleOrder) {
        if (!started || tracksPicked) return@LaunchedEffect
        TrackMemory.audio(context, series)?.let { lang ->
            Mpv.trackList("audio").firstOrNull { Languages.normalize(it.lang) == lang }?.let { Mpv.selectTrack("audio", it.id) }
        }
        val remembered = TrackMemory.subtitle(context, series)
        if (remembered == TrackMemory.OFF) { tracksPicked = true; return@LaunchedEffect }
        // Dubbed: the audio is already in Portuguese, no subtitles unless the series asked for them.
        val audioLang = Languages.normalize(Mpv.trackList("audio").firstOrNull { it.selected }?.lang)
        if (remembered == null && audioLang == subtitleOrder.firstOrNull() && audioLang != null) { tracksPicked = true; return@LaunchedEffect }
        val wanted = listOfNotNull(remembered) + subtitleOrder
        val embedded = Mpv.trackList("sub")
        for (lang in wanted) {
            embedded.firstOrNull { Languages.normalize(it.lang) == lang }?.let {
                Mpv.selectTrack("sub", it.id); tracksPicked = true; return@LaunchedEffect
            }
            addonSubs.firstOrNull { Languages.normalize(it.lang) == lang }?.let {
                if (it.id.startsWith(UNVERIFIED_PREFIX)) autoUnverified = it
                Mpv.addSubtitle(it.url, Languages.label(it.lang), it.lang); tracksPicked = true; return@LaunchedEffect
            }
        }
        // Addon subtitles may still be on their way; with them here and none matching, stop looking.
        if (addonSubs.isNotEmpty()) tracksPicked = true
    }

    // Recap / intro / credits: the core's (Stremio's API) or TheIntroDB's.
    val videoId = state?.videoId
    val coreSegments = state?.segments.orEmpty()
    var segments by remember(videoId) { mutableStateOf(emptyList<Segment>()) }
    var segmentsAsked by remember(videoId) { mutableStateOf(false) }
    // Marks made on this phone first; then the PC's service (which also finds
    // the intro by the audio); else the core's or TheIntroDB's.
    var marks by remember(videoId) { mutableStateOf(videoId?.let { SkipSegments.localMarks(it) }.orEmpty()) }
    LaunchedEffect(videoId, coreSegments, duration > 0, marks) {
        if (videoId == null || duration <= 0) { segments = SkipSegments.merge(marks, coreSegments); return@LaunchedEffect }
        val durationMs = (duration * 1000).toLong()
        if (service != null && SkipSegments.isEpisode(videoId)) {
            var asked = false
            repeat(MAX_SEGMENT_POLLS) {
                val remote = SkipSegments.fromService(service, videoId, durationMs, SubtitleGeneration.pcMediaUrl(url, service), !asked) ?: return@repeat
                asked = true
                segments = SkipSegments.merge(marks, remote.segments, coreSegments)
                if (!remote.busy) return@LaunchedEffect
                delay(20_000)
            }
            if (asked) return@LaunchedEffect
        }
        segments = SkipSegments.merge(marks, coreSegments.ifEmpty { SkipSegments.fromIntroDb(videoId, durationMs) })
        segmentsAsked = true
    }
    // Nobody knows the intro: the phone listens for it, along with the film.
    var heardIntro by remember(videoId, url) { mutableStateOf(emptyList<Segment>()) }
    val listenForIntro = started && !resolving && segmentsAsked && segments.none { it.type == "intro" } && duration > 0 &&
        SkipSegments.isEpisode(videoId) && OwnWork.Intro.on(context)
    LaunchedEffect(videoId, url, listenForIntro) {
        if (!listenForIntro || videoId == null || url == null || Mpv.position.value * 1000 > IntroEar.WITHIN_MS) return@LaunchedEffect
        val audio = Mpv.trackList("audio").indexOfFirst { it.selected }
        IntroEar.listen(
            context, url, torrentPlayback, audio, videoId, (duration * 1000).toLong(),
            position = { (Mpv.position.value * 1000).toLong() },
            roomy = { !Mpv.buffering.value && !seeking && (Mpv.cacheSeconds() ?: 0.0) >= SYNC_BUFFER_S },
        ) { heardIntro = listOf(it) }
    }
    // AI subtitles from the PC's service: an earlier job's come in at once.
    val aiScope = rememberCoroutineScope()
    val pcMedia = service?.let { SubtitleGeneration.pcMediaUrl(url, it) }
    val addAi: (String, String) -> Unit = { subUrl, lang -> Mpv.addSubtitle(subUrl, "IA · " + Languages.label(lang), lang) }
    LaunchedEffect(pcMedia) {
        SubtitleGeneration.available.value = false
        if (service != null && pcMedia != null) SubtitleGeneration.check(service, pcMedia, addAi)
    }
    val generateAi: (() -> Unit)? = if (service != null && pcMedia != null) ({
        aiScope.launch {
            SubtitleGeneration.generate(service, pcMedia, SubtitleGeneration.targets(subtitleOrder.firstOrNull(), java.util.Locale.getDefault().toLanguageTag()), state?.videoId, addAi)
        }
    }) else null
    // Stremio Extensions: what plays and the controls (each part only with its permission).
    val extMeta = meta?.meta
    DisposableEffect(Unit) {
        val bridge = object : io.github.batatinha.stremio.store.Extensions.Player {
            override fun state() = org.json.JSONObject().put("time", Mpv.position.value).put("duration", Mpv.duration.value).put("paused", Mpv.paused.value)
            override fun play() = Mpv.setPaused(false)
            override fun pause() = Mpv.setPaused(true)
            override fun seek(seconds: Double) = Mpv.seekTo(seconds)
            override fun meta(): org.json.JSONObject? {
                val m = Core.flow<MetaDetails>("meta_details").value?.meta ?: return null
                val vid = Core.flow<PlayerState>("player").value?.videoId
                val ep = vid?.let { Regex(":(\\d+):(\\d+)$").find(it) }
                return org.json.JSONObject().put("id", m.id).put("type", m.type).put("name", m.name).put("videoId", vid ?: org.json.JSONObject.NULL)
                    .put("season", ep?.groupValues?.get(1)?.toInt() ?: org.json.JSONObject.NULL).put("episode", ep?.groupValues?.get(2)?.toInt() ?: org.json.JSONObject.NULL)
            }
            override fun addSubtitle(url: String, lang: String, label: String) { Mpv.addSubtitle(url, label, lang) }
        }
        io.github.batatinha.stremio.store.Extensions.player = bridge
        onDispose { if (io.github.batatinha.stremio.store.Extensions.player === bridge) io.github.batatinha.stremio.store.Extensions.player = null }
    }
    LaunchedEffect(position.toInt()) {
        io.github.batatinha.stremio.store.Extensions.emit("player.time", org.json.JSONObject().put("time", position).put("duration", duration))
    }
    LaunchedEffect(paused) { io.github.batatinha.stremio.store.Extensions.emit("player.state", org.json.JSONObject().put("paused", paused)) }
    LaunchedEffect(ended) { if (ended) io.github.batatinha.stremio.store.Extensions.emit("player.ended", null) }
    LaunchedEffect(extMeta?.id, videoId) {
        if (extMeta != null) io.github.batatinha.stremio.store.Extensions.emit("meta.change", io.github.batatinha.stremio.store.Extensions.player?.meta())
    }
    val extensionButtons by io.github.batatinha.stremio.store.Extensions.buttons.collectAsState()
    // Marking the intro by hand: the first tap sets its start, the second its end.
    var introStart by remember(videoId) { mutableStateOf<Long?>(null) }
    val markScope = rememberCoroutineScope()
    val markIntro: () -> Unit = {
        val id = videoId
        val now = (Mpv.position.value * 1000).toLong()
        val start = introStart
        if (id != null) {
            if (start == null) introStart = now
            else {
                introStart = null
                if (now > start) markScope.launch {
                    IntroEar.mark(context, id, start, now)
                    SkipSegments.saveMark(id, "intro", start, now, service)
                    marks = SkipSegments.localMarks(id)
                }
            }
        }
    }
    val positionMs = (position * 1000).toLong()
    val skip = if (seeking) null else SkipSegments.skipAt(SkipSegments.merge(segments, heardIntro), positionMs)
    val hasNext = state?.hasNextStream == true && state?.nextVideo != null
    val nearEnd = duration > 0 && (SkipSegments.inCredits(segments, positionMs) || duration - position < NEXT_EPISODE_BEFORE_END_S)
    val playNext = {
        Core.playNextEpisode { error ->
            if (error.isNotEmpty()) android.util.Log.w("Player", "next episode: $error")
        }
    }
    LaunchedEffect(ended, resolving) {
        if (ended && !resolving) {
            Core.send(Actions.ended(), "player")
            // Binge: the next episode starts by itself, as in the official app.
            if (hasNext) playNext()
        }
    }

    // How fast the PC (or this phone) downloads: the "best combination" sort uses it.
    // Torrents: the streaming server's download speed. Links (debrid, HTTP):
    // how fast mpv fills its cache.
    LaunchedEffect(url, started) {
        if (url == null || !started) return@LaunchedEffect
        val torrent = TorrentUrl.find(url)
        io.github.batatinha.stremio.streams.NetworkSpeed.newSession()
        while (true) {
            delay(10_000)
            val speed = if (torrent != null) withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    val connection = java.net.URL("${torrent.groupValues[1]}/stats.json").openConnection() as java.net.HttpURLConnection
                    connection.connectTimeout = 3_000
                    connection.readTimeout = 3_000
                    try { org.json.JSONObject(connection.inputStream.bufferedReader().readText()).optDouble("downloadSpeed") } finally { connection.disconnect() }
                }.getOrNull()
            } else Mpv.cacheSpeed()
            if (speed != null && !speed.isNaN()) io.github.batatinha.stremio.streams.NetworkSpeed.record(context, speed)
        }
    }

    // A link (debrid, HTTP) stopped to load after it had started: the
    // connection does not keep up with this file, and the sort learns it. A
    // torrent that stops says nothing about the line, only about its seeders.
    LaunchedEffect(url, started, buffering) {
        if (url == null || !started || !buffering || TorrentUrl.find(url) != null) return@LaunchedEffect
        delay(1_500) // a seek's short wait is not a stall
        if (!Mpv.buffering.value) return@LaunchedEffect
        Mpv.bitrateMbps()?.let { io.github.batatinha.stremio.streams.NetworkSpeed.stalled(context, it) }
    }

    // While the video waits on the network: the download speed, peers and how
    // much of the wait is gathered, under the spinner. Every stall after the
    // start goes to the log (tag Player) with what could explain it, so a test
    // tells a slow swarm from a full Wi-Fi or a struggling decoder.
    var stallInfo by remember(url) { mutableStateOf<String?>(null) }
    val stalls = remember(url) { intArrayOf(0) }
    LaunchedEffect(url, buffering) {
        stallInfo = null
        if (url == null || !buffering) return@LaunchedEffect
        val torrent = TorrentUrl.find(url)?.groupValues?.get(1)
        val playing = started
        val began = android.os.SystemClock.uptimeMillis()
        val afterSeek = began - Mpv.lastSeekAt < STALL_AFTER_SEEK_MS
        if (playing) stalls[0]++
        var last = ""
        var logged = false
        try {
            while (true) {
                val stats = torrent?.let { torrentStats(it) }
                val speed = stats?.optDouble("downloadSpeed")?.takeIf { !it.isNaN() } ?: Mpv.cacheSpeed()
                val peers = stats?.optInt("peers")
                val percent = Mpv.bufferingPercent()
                stallInfo = listOfNotNull(
                    speed?.let { "%.1f MB/s".format(it / 1_000_000) },
                    peers?.let { "$it peers" },
                    percent?.takeIf { it in 1..100 }?.let { "$it%" },
                ).joinToString(" · ").ifEmpty { null }
                last = "speed=${speed?.let { "%.2f MB/s".format(it / 1_000_000) }} peers=$peers" +
                    " unchoked=${stats?.optInt("unchoked")} buffer=${Mpv.cacheSeconds()?.let { "%.1f s".format(it) }}" +
                    " hwdec=${Mpv.hwdec()}"
                if (playing && !logged) {
                    logged = true
                    android.util.Log.i(
                        "Player",
                        "stall #${stalls[0]}${if (afterSeek) " (seek)" else ""} at ${Mpv.position.value.toInt()} s: $last" +
                            " bitrate=${Mpv.bitrateMbps()?.let { "%.1f Mb/s".format(it) }}",
                    )
                }
                delay(1_000)
            }
        } finally {
            if (playing) android.util.Log.i(
                "Player",
                "stall #${stalls[0]} over after ${android.os.SystemClock.uptimeMillis() - began} ms: $last",
            )
        }
    }

    // A torrent nobody seeds: mpv would wait about a minute for it. The streaming
    // server says sooner (no peer and nothing downloaded after DEAD_TORRENT_MS).
    val noData = stringResource(R.string.source_no_data)
    LaunchedEffect(url, started, resolving) {
        val torrent = url?.let { TorrentUrl.find(it) } ?: return@LaunchedEffect
        if (started || resolving) return@LaunchedEffect
        val began = android.os.SystemClock.uptimeMillis()
        var last = began
        var received = 0.0
        while (true) {
            delay(1_000)
            val stats = torrentStats(torrent.groupValues[1])
            val now = android.os.SystemClock.uptimeMillis()
            // `downloaded` counts whole pieces only, and theirs are large.
            received = maxOf(received + (stats?.optDouble("downloadSpeed", 0.0) ?: 0.0) * (now - last) / 1000, stats?.optDouble("downloaded", 0.0) ?: 0.0)
            last = now
            if (received >= TRICKLE_BYTES) return@LaunchedEffect
            if (now - began >= DEAD_TORRENT_MS && stats != null && stats.optInt("peers") == 0 && received == 0.0) {
                android.util.Log.i("Player", "dead torrent: ${stats.optInt("swarmSize")} known peers, none connected")
                Mpv.failed.value = true
                return@LaunchedEffect
            }
            if (now - began >= TRICKLE_MS) {
                android.util.Log.i("Player", "torrent sent ${received.toLong()} bytes in ${(now - began) / 1000} s")
                if (StreamQueue.hasNext) Mpv.failed.value = true
                else android.widget.Toast.makeText(context, noData, android.widget.Toast.LENGTH_LONG).show()
                return@LaunchedEffect
            }
        }
    }

    // A source that does not open: on to the next one in the list the user saw.
    val failedToOpen by Mpv.failed.collectAsState()
    val tryingNext = stringResource(R.string.trying_next_stream)
    val noMore = stringResource(R.string.no_more_streams)
    LaunchedEffect(failedToOpen, resolving) {
        if (!failedToOpen || resolving) return@LaunchedEffect
        val next = StreamQueue.next()
        android.widget.Toast.makeText(context, if (next != null) tryingNext else noMore, android.widget.Toast.LENGTH_SHORT).show()
        if (next != null) Core.playStream(next.group, next.index) { error ->
            if (error.isNotEmpty()) android.util.Log.w("Player", "next stream: $error")
        }
    }

    // Remote or keyboard, as on the Samsung and LG apps: the arrows pause and move the
    // preview strip; OK plays from the chosen scene, Back returns to where it was.
    var scrubbing by remember { mutableStateOf(false) }
    var resumeAfterScrub by remember { mutableStateOf(false) }
    var controlsFocused by remember { mutableStateOf(false) }
    // Set further down, where the picture shown is known.
    val sceneSeek = remember { mutableStateOf({}) }
    val onKey by rememberUpdatedState { event: android.view.KeyEvent ->
        val code = event.keyCode
        val down = event.action == android.view.KeyEvent.ACTION_DOWN
        val arrow = when (code) {
            android.view.KeyEvent.KEYCODE_DPAD_LEFT, android.view.KeyEvent.KEYCODE_MEDIA_REWIND -> -1
            android.view.KeyEvent.KEYCODE_DPAD_RIGHT, android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> 1
            else -> 0
        }
        val ok = code == android.view.KeyEvent.KEYCODE_DPAD_CENTER || code == android.view.KeyEvent.KEYCODE_ENTER ||
            code == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER || code == android.view.KeyEvent.KEYCODE_SPACE
        val playPause = code == android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || code == android.view.KeyEvent.KEYCODE_MEDIA_PLAY
        val first = down && event.repeatCount == 0
        fun finish(seek: Boolean) {
            if (seek) sceneSeek.value()
            seeking = false
            scrubbing = false
            if (seek || resumeAfterScrub) Mpv.setPaused(false)
            touched()
        }
        when {
            bare || small || panel != null || wheelOpen || editorOpen || !started -> false
            scrubbing && (ok || playPause) -> { if (first) finish(seek = true); true }
            scrubbing && code == android.view.KeyEvent.KEYCODE_BACK -> { if (first) finish(seek = false); true }
            // On the buttons, the arrows walk them and OK presses one.
            arrow != 0 && (scrubbing || !controlsFocused) && duration > 0 -> {
                if (down) {
                    if (!scrubbing) {
                        resumeAfterScrub = !paused
                        seekTo = position
                        Mpv.setPaused(true)
                        scrubbing = true
                        seeking = true
                        controls = true
                    }
                    seekTo = (seekTo + arrow * PlayerKeys.step(event.repeatCount)).coerceIn(0.0, duration)
                    touched()
                }
                true
            }
            // The strip stays until OK or Back.
            scrubbing && (code == android.view.KeyEvent.KEYCODE_DPAD_UP || code == android.view.KeyEvent.KEYCODE_DPAD_DOWN) -> true
            playPause || (ok && !controlsFocused) -> {
                if (first) { Mpv.togglePause(); controls = true; touched() }
                true
            }
            !controls && (code == android.view.KeyEvent.KEYCODE_DPAD_UP || code == android.view.KeyEvent.KEYCODE_DPAD_DOWN) -> {
                if (first) { controls = true; touched() }
                true
            }
            else -> { if (down) touched(); false }
        }
    }
    DisposableEffect(Unit) {
        val handler: (android.view.KeyEvent) -> Boolean = { onKey(it) }
        PlayerKeys.handler = handler
        onDispose { if (PlayerKeys.handler === handler) PlayerKeys.handler = null }
    }
    // Another episode or file: its own bar, not the scene chosen in the last one.
    LaunchedEffect(url) { if (scrubbing) { scrubbing = false; seeking = false } }

    // Controls hide after 3.5 s without a touch (not while paused, seeking or in a menu).
    LaunchedEffect(controls, lastTouch, paused, seeking, panel) {
        if (controls && !paused && !seeking && panel == null) {
            delay(3500)
            controls = false
        }
    }
    LaunchedEffect(jump) {
        if (jump != null) {
            delay(650)
            jump = null
        }
    }

    // Frames for the seek bar, from the same URL mpv plays.
    val preview = remember(url) {
        url?.let {
            // Saved per title and file (debrid links change between sessions, the file does not).
            val file = it.substringBefore('?').substringAfterLast('/')
            FramePreview(it, ThumbStore.open(context, "${state?.videoId}|$file"), lean = TorrentUrl.containsMatchIn(it))
        }
    }
    val showScenes = remember(url) { OwnWork.Scenes.on(context) }
    LaunchedEffect(preview) {
        if (!showScenes) return@LaunchedEffect
        preview?.loadSaved()
        if (!torrentPlayback) preview?.warmUp()
    }
    DisposableEffect(preview) { onDispose { preview?.release() } }
    var frame by remember(preview) { mutableStateOf<FramePreview.Frame?>(null) }
    // On Wi-Fi, key frames across the whole video in the background, once playing.
    LaunchedEffect(preview, started) {
        if (preview == null || !started || torrentPlayback || !showScenes) return@LaunchedEffect
        val network = context.getSystemService(android.net.ConnectivityManager::class.java)
        if (network?.isActiveNetworkMetered == false) preview.prefetchGrid(Mpv.duration.value, Mpv.position.value)
    }
    LaunchedEffect(preview, seeking) {
        preview?.scrubbing = seeking
        // A torrent: frames still on their way when the finger lifts only take
        // bandwidth from the spot the film now plays from.
        if (!seeking && torrentPlayback) preview?.cancelReads()
    }
    // Under the finger at once: the nearest frame already decoded (never waits on the network).
    LaunchedEffect(preview) {
        if (preview == null || !showScenes) return@LaunchedEffect
        snapshotFlow { if (seeking) seekTo else null }.collect { at ->
            frame = if (at == null) null else preview.cached(at) ?: frame
        }
    }
    // The key frame where the finger is, one read at a time, always the latest position.
    LaunchedEffect(preview) {
        if (preview == null || !showScenes) return@LaunchedEffect
        snapshotFlow { if (seeking) seekTo else null }.conflate().collect { at ->
            if (at == null) return@collect
            // A torrent: only where the finger rests (each spot makes the swarm fetch other pieces).
            if (torrentPlayback) {
                delay(TORRENT_PREVIEW_REST_MS)
                if (!seeking || seekTo != at) return@collect
            }
            if (preview.scene(at) == null) preview.frame(at, exact = false)
            if (seeking) preview.cached(seekTo)?.let { frame = it }
        }
    }
    // The exact frame when the finger rests (not over a torrent: the key frame is enough there).
    LaunchedEffect(preview) {
        if (preview == null || torrentPlayback || !showScenes) return@LaunchedEffect
        snapshotFlow { if (seeking) seekTo else null }.collectLatest { at ->
            if (at == null) return@collectLatest
            delay(450)
            preview.frame(at, exact = true)?.let { if (seeking) frame = it }
        }
    }

    // The scenes either side (STRIP_STEP apart), as the web and TV strips show
    // them: only once the finger rests, after the frame under it. With the
    // remote, two on each side; the film is paused then, so a torrent can too.
    var sides by remember(preview) { mutableStateOf(NO_SIDES) }
    LaunchedEffect(preview) {
        if (preview == null || !showScenes) return@LaunchedEffect
        snapshotFlow { if (seeking) seekTo to scrubbing else null }.collectLatest { target ->
            val (at, remote) = target ?: run { sides = NO_SIDES; return@collectLatest }
            val spots = SIDE_STEPS.map { step ->
                (at + step * STRIP_STEP).takeIf { it >= 0 && (duration <= 0 || it < duration) && (remote || kotlin.math.abs(step) == 1) }
            }
            fun show() { sides = spots.map { spot -> spot?.let(preview::scene) } }
            show()
            if (torrentPlayback && !remote) return@collectLatest
            delay(700)
            // The scene in the middle goes first: this is after it, or while it is stuck.
            var waited = 0
            while (preview.scene(at) == null && waited < SIDES_WAIT_MS) { delay(100); waited += 100 }
            for (i in SIDE_ORDER) {
                val spot = spots[i] ?: continue
                if (preview.scene(spot) == null) preview.frame(spot, exact = false)
                show()
            }
        }
    }
    // OK, or the finger lifting, plays from the picture shown.
    val seekToScene = {
        val shown = if (showScenes) frame?.atSeconds else null
        Mpv.seekTo(PlayerKeys.landing(seekTo, shown, Mpv.position.value), keyframes = torrentPlayback)
    }

    androidx.compose.runtime.SideEffect { sceneSeek.value = seekToScene }

    // X-Ray: the cast and their faces come once the film has played a while, so
    // the first pause only has to look at the picture; or on a pause before that.
    val xray = remember(url) { OwnWork.Xray.on(context) }
    var castWanted by remember(videoId) { mutableStateOf(false) }
    LaunchedEffect(videoId, started, paused, seeking, buffering) {
        if (!xray || castWanted || !started || seeking || buffering) return@LaunchedEffect
        if (!paused) delay(XRAY_AHEAD_MS)
        castWanted = true
    }
    var cast by remember(videoId) { mutableStateOf<List<Xray.Member>?>(null) }
    LaunchedEffect(videoId, castWanted, service) {
        val id = videoId ?: return@LaunchedEffect
        if (!castWanted || cast != null) return@LaunchedEffect
        cast = Xray.cast(context, id, meta?.meta?.cast.orEmpty(), service)
    }
    // Who is on screen: the faces of the paused frame against the cast photos.
    var scene by remember(videoId) { mutableStateOf<List<Xray.Member>>(emptyList()) }
    // Animation has no faces: the characters named in the subtitle's last
    // minutes, with their voices (the Brazilian ones while a Portuguese audio plays).
    val animation = XrayVoices.isAnimation(meta?.meta?.genres.orEmpty())
    LaunchedEffect(cast, animation) { cast?.takeIf { !animation && it.isNotEmpty() }?.let { Faces.learn(it) } }
    val dubbed = remember(state?.stream, Mpv.tracks.collectAsState().value) {
        XrayVoices.isDubbed(Mpv.trackList("audio").firstOrNull { it.selected }?.lang, listOfNotNull(state?.stream?.name, state?.stream?.description).joinToString(" "))
    }
    var voices by remember(videoId, dubbed) { mutableStateOf<List<Xray.Member>?>(null) }
    LaunchedEffect(animation, cast, dubbed) {
        val members = cast ?: return@LaunchedEffect
        if (!animation) return@LaunchedEffect
        val m = meta?.meta
        voices = if (dubbed && m != null) XrayVoices.withDubbing(members, XrayVoices.dubbing(m.id, m.name, m.type)) else members
    }

    LaunchedEffect(paused, voices, if (paused) position.toInt() else null) {
        val list = voices
        if (!animation || !paused || list.isNullOrEmpty()) return@LaunchedEffect
        val subtitle = Mpv.trackList("sub").firstOrNull { it.selected }?.file ?: return@LaunchedEffect
        val cues = XrayVoices.subtitleText(subtitle)?.let(XrayVoices::parseCues).orEmpty()

        scene = XrayVoices.namedInScene(cues, Mpv.position.value, list.map { it.character }).map { list[it] }.take(MAX_SCENE)
    }
    LaunchedEffect(paused, cast, seeking, preview, if (paused) position.toInt() else null) {
        if (animation) return@LaunchedEffect
        scene = emptyList()
        val members = cast
        if (!paused || seeking || members.isNullOrEmpty()) return@LaunchedEffect
        delay(250) // the frame after a seek while paused
        // mpv draws straight to the screen (no copy, and no image encoder in this build):
        // the frame is decoded again, like the seek bar's.
        val at = Mpv.position.value
        val source = preview ?: return@LaunchedEffect
        // The shot's key frame first (a second or two); the exact frame only if no one was found there.
        val quick = source.still(at, exact = false)
        if (quick != null) scene = Faces.onScreen(quick, members).take(MAX_SCENE)
        if (scene.isEmpty()) {
            val exact = source.still(at, exact = true) ?: return@LaunchedEffect
            scene = Faces.onScreen(exact, members).take(MAX_SCENE)
        }
    }

    Box(
        (if (small) Modifier
            .fillMaxSize()
            .windowInsetsPadding(androidx.compose.foundation.layout.WindowInsets.safeDrawing)
            .wrapContentSize(Alignment.BottomEnd)
            .padding(end = 12.dp, bottom = 88.dp)
            .width(240.dp)
            .aspectRatio(16f / 9f)
            .shadow(12.dp, RoundedCornerShape(10.dp))
            .clip(RoundedCornerShape(10.dp))
        else Modifier.fillMaxSize())
            .background(Color.Black)
            .pointerInput(bare, small) {
                if (small) detectTapGestures(onTap = { nav.push(Route.Player) })
                else if (!bare) detectTapGestures(
                    onTap = {
                        if (panel != null) panel = null else controls = !controls
                        touched()
                    },
                    onDoubleTap = { offset ->
                        val back = offset.x < size.width / 2
                        Mpv.seekBy(if (back) -10.0 else 10.0)
                        jump = back to System.nanoTime()
                        touched()
                    },
                )
            },
    ) {
        if (theater) TheaterStage(portrait)
        AndroidView(
            factory = { SurfaceView(it).apply { holder.addCallback(Mpv.surfaceCallback) } },
            // In the theater the film shrinks to the screen between the curtains.
            modifier = if (!theater) Modifier.fillMaxSize() else Modifier.layout { measurable, constraints ->
                val screen = theaterScreen(Size(constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat()), portrait, density)
                val placeable = measurable.measure(Constraints.fixed(screen.width.toInt(), screen.height.toInt()))
                layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(screen.left.toInt(), screen.top.toInt()) }
            },
        )
        if (theater) {
            TheaterOverlay(
                portrait = portrait,
                people = partyPeople,
                selfId = partySelf,
                emotes = partyEmotes,
                ownAvatar = ownAvatar,
                showHints = !controls && panel == null,
                wheelOpen = wheelOpen,
                onWheel = { wheelOpen = it; touched() },
                onEmote = { WatchParty.sendEmote(it) },
                onAvatar = { editorOpen = true },
            )
        }

        if (small) MiniOverlay(
            paused = paused,
            loading = buffering || url == null,
            progress = if (duration > 0) (position / duration).toFloat() else 0f,
            onPlayPause = { Mpv.togglePause() },
            onClose = { PlayerSession.mini.value = false },
        )
        if (!bare) {
        // Until the first frame: the title's backdrop, as the official app does.
        AnimatedVisibility(!started, enter = fadeIn(), exit = fadeOut()) {
            Box(Modifier.fillMaxSize()) {
                val backdrop = meta?.meta?.background ?: meta?.meta?.poster
                if (backdrop != null) {
                    AsyncImage(backdrop, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                }
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)))
                val logo = meta?.meta?.logo
                if (logo != null) {
                    AsyncImage(logo, null, Modifier.align(Alignment.Center).widthIn(max = 280.dp).height(110.dp), contentScale = ContentScale.Fit)
                }
            }
        }
        if (buffering || url == null) {
            CircularProgressIndicator(
                Modifier.align(Alignment.Center).size(52.dp),
                color = Color.White, strokeWidth = 3.dp, trackColor = Color.White.copy(alpha = 0.15f),
            )
            stallInfo?.let { info ->
                Text(
                    info,
                    Modifier
                        .align(Alignment.Center)
                        .padding(top = 104.dp)
                        .clip(RoundedCornerShape(50))
                        .background(Scrim)
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    color = Color.White, fontSize = 13.sp,
                )
            }
        }

        jump?.let { (back, _) ->
            Text(
                if (back) "−10 s" else "+10 s",
                Modifier
                    .align(if (back) Alignment.CenterStart else Alignment.CenterEnd)
                    .padding(horizontal = 72.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Scrim)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                color = Color.White, fontWeight = FontWeight.SemiBold,
            )
        }

        // Skip and next episode: on screen even with the controls hidden,
        // above the bar when they show.
        val action: Pair<String, () -> Unit>? = when {
            skip != null -> stringResource(if (skip.first == "recap") R.string.skip_recap else R.string.skip_intro) to {
                Mpv.seekTo(skip.second / 1000.0)
                touched()
            }
            hasNext && nearEnd && !seeking -> stringResource(R.string.next_episode) to { playNext() }
            else -> null
        }
        AnimatedVisibility(
            action != null && panel == null,
            enter = fadeIn(), exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomEnd).padding(end = 28.dp, bottom = if (controls) 132.dp else 36.dp),
        ) {
            var last by remember { mutableStateOf(action) }
            if (action != null) last = action
            last?.let { (label, onClick) -> SkipButton(label, onClick) }
        }

        AnimatedVisibility(controls && panel == null, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.fillMaxSize().onFocusChanged { controlsFocused = it.hasFocus }) {
            Controls(
                title = state?.title.orEmpty(),
                position = if (seeking) seekTo else position,
                duration = duration,
                speed = speed,
                paused = paused,
                loading = buffering || url == null,
                frame = frame,
                sides = sides.takeIf { showScenes },
                scrubbing = scrubbing,
                onBack = { minimize() },
                onPip = if (PlayerSession.supported(context)) ({ PlayerSession.enter(activity, force = true) }) else null,
                onRotate = {
                    val landscape = activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
                    activity.requestedOrientation = if (landscape) ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                    else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    touched()
                },
                onPlayPause = {
                    if (scrubbing) { seekToScene(); seeking = false; scrubbing = false; Mpv.setPaused(false) } else Mpv.togglePause()
                    touched()
                },
                onJump = { Mpv.seekBy(it); touched() },
                onSeekStart = {
                    if (scrubbing) { scrubbing = false; if (resumeAfterScrub) Mpv.setPaused(false) }
                    seeking = true; seekTo = it; touched()
                },
                onSeekMove = { seekTo = it; touched() },
                // A torrent fetches less before the picture comes back from the key frame.
                onSeekEnd = { seekToScene(); seeking = false; touched() },
                onPanel = { panel = it; controls = false; touched() },
                onChannel = if (Lineup.contains(state?.videoId)) ({ step: Int -> Lineup.steps.tryEmit(step) }) else null,
                extensionButtons = extensionButtons,
            )
        }

        // Watch party: everyone's reactions float up on the right (the theater shows them over the seats).
        if (partyStatus == WatchParty.Status.On && !theater) {
            Column(
                Modifier.align(Alignment.CenterEnd).padding(end = 28.dp),
                horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                partyEmotes.forEach { e -> EmoteBubble(e) }
            }
        }

        // X-Ray, as streaming apps show it on pause: who is on screen.
        AnimatedVisibility(
            controls && paused && !seeking && panel == null && scene.isNotEmpty(),
            enter = fadeIn(), exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopStart).padding(start = 28.dp, top = 72.dp),
        ) {
            XrayOverlay(scene)
        }

        AnimatedVisibility(
            panel != null,
            enter = slideInHorizontally { it } + fadeIn(),
            exit = slideOutHorizontally { it } + fadeOut(),
            modifier = Modifier.align(Alignment.CenterEnd),
        ) {
            when (panel) {
                Panel.Subtitles, Panel.Audio -> TrackPanel(if (panel == Panel.Subtitles) "sub" else "audio", state, addonSubs, { tracksPicked = true }, generateAi, subtitleOrder, { selectedLanguage = it }) { panel = null }
                Panel.Speed -> {
                    val normal = stringResource(R.string.speed_normal)
                    SidePanel(stringResource(R.string.speed)) {
                        item { AbRepeatRow(abLoop) { abLoop = it } }
                        item { FrameStepRow() }
                        if (SkipSegments.isEpisode(state?.videoId)) item {
                            OptionRow(stringResource(if (introStart == null) R.string.mark_intro else R.string.mark_intro_end), introStart != null) { markIntro() }
                        }
                        items(Speeds.size) { i ->
                            val value = Speeds[i]
                            OptionRow(if (value == 1.0) normal else "${formatSpeed(value)}×", value == speed) {
                                speed = value; Mpv.setSpeed(speed); panel = null
                            }
                        }
                    }
                }
                Panel.Tech -> TechPanel()
                Panel.Scaling -> {
                    val modes = listOf("fit" to R.string.scale_fit, "fill" to R.string.scale_fill, "stretch" to R.string.scale_stretch)
                    val labels = modes.map { stringResource(it.second) }
                    OptionPanel(stringResource(R.string.video_scaling), modes.mapIndexed { i, m -> labels[i] to (m.first == scaling) }) { i ->
                        scaling = modes[i].first; Mpv.setScaling(scaling); panel = null
                    }
                }
                Panel.Party -> PartyPanel(
                    meta?.meta, videoId, theaterOn,
                    onTheater = { theaterOn = it; Avatar.setTheater(context, it) },
                    onAvatar = { panel = null; editorOpen = true },
                )
                null -> {}
            }
        }

        if (editorOpen) {
            val selfName = partyPeople.firstOrNull { it.id == partySelf }?.name
                ?: partyProfile?.email?.substringBefore('@')?.takeIf { it.isNotBlank() } ?: stringResource(R.string.party_guest)
            AvatarEditor(
                selfName, ownAvatar, portrait,
                onSave = { code ->
                    Avatar.save(context, code)
                    ownAvatar = code
                    WatchParty.sendAvatar(code)
                    editorOpen = false
                },
                onCancel = { editorOpen = false },
            )
        }
        }
    }
}

@Composable
private fun Controls(
    title: String,
    position: Double,
    duration: Double,
    speed: Double,
    paused: Boolean,
    loading: Boolean,
    frame: FramePreview.Frame?,
    /** The scenes before and after, in order; null: the strip is off, only the time. */
    sides: List<FramePreview.Frame?>?,
    scrubbing: Boolean,
    onBack: () -> Unit,
    onPip: (() -> Unit)?,
    onRotate: () -> Unit,
    onPlayPause: () -> Unit,
    onJump: (Double) -> Unit,
    onSeekStart: (Double) -> Unit,
    onSeekMove: (Double) -> Unit,
    onSeekEnd: () -> Unit,
    onPanel: (Panel) -> Unit,
    onChannel: ((Int) -> Unit)? = null,
    extensionButtons: List<io.github.batatinha.stremio.store.Extensions.Button> = emptyList(),
) {
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val side = if (landscape) 28.dp else 12.dp
    Box(Modifier.fillMaxSize()) {
        // Shade only where the controls are, so the picture stays clear.
        Box(Modifier.fillMaxWidth().height(120.dp).background(Brush.verticalGradient(listOf(Scrim, Color.Transparent))))
        Box(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(170.dp)
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.7f)))),
        )

        Row(Modifier.fillMaxWidth().padding(horizontal = side - 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconSpot(PlayerIcons.Back, onBack, label = stringResource(R.string.back))
            Text(
                title, Modifier.weight(1f).padding(start = 4.dp, end = 12.dp),
                color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (onPip != null) IconSpot(PlayerIcons.Pip, onPip, label = stringResource(R.string.a11y_pip))
            if (onChannel != null) {
                IconSpot(PlayerIcons.ChannelDown, { onChannel(-1) }, label = stringResource(R.string.channel_previous))
                IconSpot(PlayerIcons.ChannelUp, { onChannel(1) }, label = stringResource(R.string.channel_next))
            }
            IconSpot(PlayerIcons.Info, { onPanel(Panel.Tech) }, label = stringResource(R.string.tech_details))
            LabeledAction(PlayerIcons.Rotate, stringResource(R.string.rotate_screen), onClick = onRotate)
        }

        Row(
            Modifier.align(Alignment.Center),
            horizontalArrangement = Arrangement.spacedBy(if (landscape) 96.dp else 48.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconSpot(PlayerIcons.Rewind, { onJump(-10.0) }, 40.dp, stringResource(R.string.a11y_rewind))
            Box(Modifier.size(76.dp), contentAlignment = Alignment.Center) {
                if (!loading) IconSpot(if (paused) PlayerIcons.Play else PlayerIcons.Pause, onPlayPause, 52.dp, stringResource(if (paused) R.string.a11y_play else R.string.a11y_pause))
            }
            IconSpot(PlayerIcons.Forward, { onJump(10.0) }, 40.dp, stringResource(R.string.a11y_forward))
        }

        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = side, vertical = 10.dp)) {
            // To the second: the position moves many times in one.
            if (duration > 0 && onChannel == null) EndsAt(
                ((duration - position).coerceAtLeast(0.0) / speed.coerceAtLeast(0.1)).toLong() * 1000,
                Color.White.copy(alpha = 0.7f), Modifier.align(Alignment.End),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                TimeText(position)
                SeekBar(
                    position, duration, frame, sides, scrubbing,
                    Modifier.weight(1f).padding(horizontal = 14.dp),
                    onSeekStart, onSeekMove, onSeekEnd,
                )
                TimeText(duration)
            }
            Row(
                Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(if (landscape) 28.dp else 6.dp, Alignment.CenterHorizontally),
            ) {
                // In portrait the five don't fit side by side: each takes an equal share, label under the icon.
                val each = if (landscape) Modifier else Modifier.weight(1f)
                LabeledAction(PlayerIcons.Subtitles, stringResource(R.string.subtitles), each, stacked = !landscape) { onPanel(Panel.Subtitles) }
                LabeledAction(PlayerIcons.Audio, stringResource(R.string.audio), each, stacked = !landscape) { onPanel(Panel.Audio) }
                LabeledAction(PlayerIcons.Speed, stringResource(R.string.speed), each, stacked = !landscape) { onPanel(Panel.Speed) }
                LabeledAction(PlayerIcons.Scale, stringResource(R.string.video_scaling), each, stacked = !landscape) { onPanel(Panel.Scaling) }
                LabeledAction(PlayerIcons.Party, stringResource(R.string.party), each, stacked = !landscape) { onPanel(Panel.Party) }
            }
            // Buttons that extensions put in the player.
            if (extensionButtons.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
                extensionButtons.forEach { b ->
                    Text(
                        b.label,
                        Modifier.clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.14f))
                            .clickable { io.github.batatinha.stremio.store.Extensions.click(b.key) }
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                        color = Color.White, fontSize = 13.sp,
                    )
                }
            }
        }
    }
}

/**
 * A thin bar with a round thumb. Dragging (or a tap) previews the time: the
 * frame there floats above the thumb, and the video seeks on release.
 */
@Composable
private fun SeekBar(
    position: Double,
    duration: Double,
    frame: FramePreview.Frame?,
    /** The scenes before and after, in order; null: the strip is off, only the time. */
    sides: List<FramePreview.Frame?>?,
    scrubbing: Boolean,
    modifier: Modifier,
    onStart: (Double) -> Unit,
    onMove: (Double) -> Unit,
    onEnd: () -> Unit,
) {
    var touching by remember { mutableStateOf(false) }
    val active = touching || scrubbing
    val thumb by animateDpAsState(if (active) 18.dp else 13.dp, label = "thumb")
    val fraction = if (duration > 0) (position / duration).toFloat().coerceIn(0f, 1f) else 0f
    val start by rememberUpdatedState(onStart)
    val move by rememberUpdatedState(onMove)
    val end by rememberUpdatedState(onEnd)
    // Tall enough for a thumb anywhere on it, not only on the dot.
    BoxWithConstraints(modifier.height(44.dp)) {
        val widthPx = constraints.maxWidth.toFloat()
        fun at(x: Float) = (x / widthPx).coerceIn(0f, 1f) * duration
        Canvas(
            Modifier.fillMaxSize().pointerInput(duration) {
                if (duration <= 0) return@pointerInput
                // The preview opens on touch, anywhere on the bar, and follows the finger;
                // the video seeks when it lifts (the web player's scrub, for a finger).
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    touching = true
                    start(at(down.position.x))
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) { change.consume(); break }
                        if (change.positionChanged()) {
                            change.consume()
                            move(at(change.position.x))
                        }
                    }
                    touching = false
                    end()
                }
            },
        ) {
            val y = size.height / 2
            val stroke = (if (active) 5.dp else 3.dp).toPx()
            drawLine(Track, Offset(0f, y), Offset(size.width, y), stroke, StrokeCap.Round)
            drawLine(Accent, Offset(0f, y), Offset(size.width * fraction, y), stroke, StrokeCap.Round)
            drawCircle(Accent, thumb.toPx() / 2, Offset(size.width * fraction, y))
        }
        if (active) {
            val density = LocalDensity.current
            val strip = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
            // Two scenes on each side with the remote; the finger, closer to the screen, gets one.
            val each = if (sides == null || !strip) 0 else if (scrubbing) 2 else 1
            val boxWidth = 176.dp + (SIDE_WIDTH + 8.dp) * (each * 2)
            val x = with(density) { (widthPx * fraction).toDp() } - boxWidth / 2
            val maxX = with(density) { widthPx.toDp() } - boxWidth
            Column(
                // Taller than the bar: measured unbounded, its bottom just above the bar.
                Modifier
                    .wrapContentHeight(Alignment.Bottom, unbounded = true)
                    .offset(x = x.coerceIn(0.dp, maxX.coerceAtLeast(0.dp)), y = (-44).dp)
                    .width(boxWidth),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Always there while the finger is down: the frame when it has come,
                // a dark frame until then (the nearest one ready is shown meanwhile).
                if (sides != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                sides.subList(2 - each, 2).forEach { SideFrame(it) }
                Box(
                    Modifier.width(176.dp).height(99.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF15151C))
                        .border(1.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(8.dp)),
                ) {
                    val bitmap = frame?.bitmap
                    if (bitmap != null) {
                        Image(bitmap.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    }
                }
                sides.subList(2, 2 + each).forEach { SideFrame(it) }
                }
                Text(
                    time(position),
                    Modifier.padding(top = 6.dp).clip(RoundedCornerShape(50)).background(Scrim).padding(horizontal = 10.dp, vertical = 2.dp),
                    color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

private const val STRIP_STEP = 10.0
private val SIDE_STEPS = listOf(-2, -1, 1, 2)
// Ahead first, then behind: which of SIDE_STEPS is fetched when.
private val SIDE_ORDER = listOf(2, 1, 3, 0)
private const val SIDES_WAIT_MS = 5_000
private val NO_SIDES = List<FramePreview.Frame?>(4) { null }
private const val XRAY_AHEAD_MS = 20_000L
private const val MAX_SEGMENT_POLLS = 30
private val SIDE_WIDTH = 112.dp

/** A scene beside the one under the finger, dimmer and smaller. */
@Composable
private fun SideFrame(frame: FramePreview.Frame?) {
    Box(
        Modifier.width(SIDE_WIDTH).height(63.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(Color(0xFF15151C).copy(alpha = 0.8f)),
    ) {
        frame?.bitmap?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize().alpha(0.75f), contentScale = ContentScale.Crop) }
    }
}

/** Only who is on screen (recognised by face), at most [MAX_SCENE]; never the whole cast. */
@Composable
private fun XrayOverlay(scene: List<Xray.Member>) {
    // On a dark card: over a bright scene the names and characters stayed unreadable.
    Column(
        Modifier.widthIn(max = 340.dp).clip(RoundedCornerShape(12.dp)).background(Scrim).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("X-Ray", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        scene.forEach { CastRow(it) }
    }
}

@Composable
private fun CastRow(member: Xray.Member) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(width = 48.dp, height = 60.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xFF2A2A33)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                member.actor.split(' ').filter { it.isNotEmpty() }.take(2).joinToString("") { it.take(1) }.uppercase(),
                color = Color.White.copy(alpha = 0.6f), fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
            )
            if (member.photo != null) {
                AsyncImage(member.photo, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }
        }
        Column(Modifier.padding(start = 12.dp)) {
            Text(member.actor, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            member.character?.let {
                Text(it, color = Color.White.copy(alpha = 0.65f), fontSize = 14.sp, maxLines = 1)
            }
            member.dubber?.let {
                Text(stringResource(R.string.xray_dubbed_by, it), color = Accent, fontSize = 13.sp, maxLines = 1)
            }
        }
    }
}

private const val MAX_SCENE = 4

private val EmoteIcons = mapOf(
    "funny" to "😂", "love" to "😍", "wow" to "😮", "scared" to "😱",
    "sad" to "😢", "angry" to "😠", "bored" to "🥱", "clap" to "👏",
)

@Composable
private fun EmoteBubble(e: WatchParty.Emote) {
    Row(
        Modifier.clip(RoundedCornerShape(50)).background(Scrim).padding(start = 8.dp, end = 14.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(EmoteIcons[e.emote] ?: "•", fontSize = 26.sp)
        Text(e.name, Modifier.padding(start = 8.dp), color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** Watch together: the PC service's address, create or join a room, invite, react, leave. */
@Composable
private fun PartyPanel(
    meta: io.github.batatinha.stremio.core.Meta?,
    videoId: String?,
    theater: Boolean,
    onTheater: (Boolean) -> Unit,
    onAvatar: () -> Unit,
) {
    val context = LocalContext.current
    val status by WatchParty.status.collectAsState()
    val room by WatchParty.room.collectAsState()
    val people by WatchParty.people.collectAsState()
    val profile by Core.flow<io.github.batatinha.stremio.core.Profile>("ctx").collectAsState()
    var service by remember { mutableStateOf(WatchParty.service(context, profile?.streamingServerUrl).orEmpty()) }
    var code by remember { mutableStateOf("") }
    val guest = stringResource(R.string.party_guest)
    fun start(roomCode: String) {
        WatchParty.rememberService(context, service)
        val name = profile?.email?.substringBefore('@')?.takeIf { it.isNotBlank() } ?: guest
        val media = listOfNotNull("#/detail", meta?.type, meta?.id, videoId).joinToString("/")
        WatchParty.join(service.trim().trimEnd('/'), roomCode, name, media, Avatar.saved(context))
    }
    SidePanel(stringResource(R.string.party_title)) {
        if (room == null) {
            item {
                PartyField(service, stringResource(R.string.party_service), stringResource(R.string.party_service_hint)) { service = it }
            }
            item {
                PartyButton(stringResource(R.string.party_create), enabled = service.startsWith("http")) { start(WatchParty.newRoomCode()) }
            }
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        PartyField(code, stringResource(R.string.party_code), "ABC123") { code = it.uppercase().take(32) }
                    }
                    PartyButton(stringResource(R.string.party_join), enabled = service.startsWith("http") && WatchParty.validRoom(code), fill = false) {
                        start(code)
                    }
                }
            }
        } else {
            item {
                Text(
                    room.orEmpty(), Modifier.padding(start = 12.dp, top = 4.dp),
                    color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Bold, letterSpacing = 4.sp,
                )
            }
            item {
                val text = when (status) {
                    WatchParty.Status.Connecting -> stringResource(R.string.party_connecting)
                    WatchParty.Status.Error -> stringResource(R.string.party_error)
                    else -> null
                }
                text?.let { Text(it, Modifier.padding(start = 12.dp, top = 4.dp, end = 8.dp), color = Color.White.copy(alpha = 0.7f), fontSize = 13.sp) }
            }
            item {
                val inviteText = stringResource(
                    R.string.party_invite_text, room.orEmpty(),
                    if (meta != null) WatchParty.inviteLink(service.trimEnd('/'), meta.type, meta.id, videoId, room.orEmpty()) else "",
                )
                PartyButton(stringResource(R.string.party_invite)) {
                    val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(android.content.Intent.EXTRA_TEXT, inviteText)
                    context.startActivity(android.content.Intent.createChooser(send, null))
                }
            }
            if (status == WatchParty.Status.On) {
                item { PanelHeading(stringResource(R.string.party_reactions)) }
                item {
                    Row(Modifier.padding(horizontal = 6.dp)) {
                        WatchParty.EMOTES.take(4).forEach { e -> EmoteKey(e) }
                    }
                    Row(Modifier.padding(horizontal = 6.dp)) {
                        WatchParty.EMOTES.drop(4).forEach { e -> EmoteKey(e) }
                    }
                }
                item { PanelHeading(stringResource(R.string.party_people)) }
                items(people) { person ->
                    Text(person.name, Modifier.padding(horizontal = 12.dp, vertical = 6.dp), color = Color.White, fontSize = 15.sp)
                }
            }
            item { OptionRow(stringResource(R.string.party_leave), selected = false) { WatchParty.leave() } }
        }
        // The theater: avatars in cinema seats instead of reactions on the side.
        item { PanelHeading(stringResource(R.string.party_theater)) }
        item {
            OptionRow(stringResource(R.string.party_theater_on), selected = theater) { onTheater(!theater) }
        }
        item {
            OptionRow(stringResource(R.string.party_avatar), selected = false, onClick = onAvatar)
        }
    }
}

@Composable
private fun EmoteKey(emote: String) {
    Box(
        Modifier.size(54.dp).clip(CircleShape).clickable { WatchParty.sendEmote(emote) },
        contentAlignment = Alignment.Center,
    ) { Text(EmoteIcons[emote] ?: "•", fontSize = 28.sp) }
}

@Composable
private fun PartyField(value: String, label: String, hint: String, onChange: (String) -> Unit) {
    androidx.compose.material3.OutlinedTextField(
        value, onChange,
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
        label = { Text(label) },
        placeholder = { Text(hint, color = Color.White.copy(alpha = 0.35f)) },
        singleLine = true,
        colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
            focusedTextColor = Color.White, unfocusedTextColor = Color.White,
            focusedBorderColor = Accent, unfocusedBorderColor = Color.White.copy(alpha = 0.25f),
            focusedLabelColor = Accent, unfocusedLabelColor = Color.White.copy(alpha = 0.6f), cursorColor = Accent,
        ),
    )
}

@Composable
private fun PartyButton(label: String, enabled: Boolean = true, fill: Boolean = true, onClick: () -> Unit) {
    Box(
        Modifier
            .then(if (fill) Modifier.fillMaxWidth() else Modifier)
            .padding(horizontal = 8.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(50))
            .background(if (enabled) Accent else Color.White.copy(alpha = 0.12f))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 11.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (enabled) Color.White else Color.White.copy(alpha = 0.5f), fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
    }
}

/** A light pill, as streaming apps show "Skip intro". */
@Composable
private fun SkipButton(label: String, onClick: () -> Unit) {
    Row(
        Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Color.White.copy(alpha = 0.94f))
            .clickable(onClick = onClick)
            .padding(start = 18.dp, end = 14.dp, top = 11.dp, bottom = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(label, color = Color(0xFF0F0E17), fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Icon(PlayerIcons.Next, null, tint = Color(0xFF0F0E17), modifier = Modifier.size(18.dp))
    }
}

@Composable
private fun TimeText(seconds: Double) {
    Text(time(seconds), color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium)
}

@Composable
private fun IconSpot(icon: ImageVector, onClick: () -> Unit, size: Dp = 26.dp, label: String? = null) {
    Box(
        Modifier
            .size(size + 20.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        // Named for TalkBack: the bare icons were read as unlabelled buttons.
        Icon(icon, label, tint = Color.White, modifier = Modifier.size(size))
    }
}

@Composable
private fun LabeledAction(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    stacked: Boolean = false,
    onClick: () -> Unit,
) {
    if (stacked) {
        Column(
            modifier
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = onClick)
                .padding(horizontal = 2.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(icon, null, tint = Color.White, modifier = Modifier.size(21.dp))
            Text(label, color = Color.White, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        return
    }
    Row(
        modifier
            .clip(RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(icon, null, tint = Color.White, modifier = Modifier.size(21.dp))
        Text(label, color = Color.White, fontSize = 15.sp, maxLines = 1)
    }
}

/** A panel over the right edge; a tap outside it (on the video) closes it. */
@Composable
private fun SidePanel(title: String, content: LazyListScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxHeight()
            .width(SIDE_PANEL_WIDTH_DP.dp)
            .background(Brush.horizontalGradient(listOf(Color.Transparent, Surface1.copy(alpha = 0.96f)), endX = 90f))
            .clickable(remember { MutableInteractionSource() }, indication = null) {}
            .padding(start = 28.dp, end = 12.dp, top = 20.dp),
    ) {
        Text(
            title, Modifier.padding(start = 12.dp, bottom = 8.dp),
            color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
        )
        LazyColumn(content = content)
    }
}

@Composable
private fun OptionRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) Color.White.copy(alpha = 0.08f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label, Modifier.weight(1f),
            color = if (selected) Color.White else Color.White.copy(alpha = 0.78f),
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        if (selected) Box(Modifier.size(7.dp).clip(CircleShape).background(Accent))
    }
}

@Composable
private fun OptionPanel(title: String, options: List<Pair<String, Boolean>>, onPick: (Int) -> Unit) {
    SidePanel(title) {
        items(options.size) { i -> OptionRow(options[i].first, options[i].second) { onPick(i) } }
    }
}

private fun trackLabel(track: io.github.batatinha.stremio.player.Track): String =
    listOfNotNull(
        track.lang?.let { Languages.label(it) },
        track.title?.takeIf { it.isNotBlank() && !it.equals(track.lang?.let(Languages::label), ignoreCase = true) },
    ).joinToString(" · ").ifEmpty { "#${track.id}" }

/** A subtitle the menu lists: its language, who offers it, its own name if any. */
private class SubRow(val key: String, val provider: String, val name: String?, val selected: Boolean, val pick: () -> Unit)

/**
 * Audio; or subtitles in two steps, like the TV and Web players: languages
 * first (Brazil's and Portugal's Portuguese apart), then the subtitles of one
 * language grouped by provider. It opens on the language playing, else the
 * one the person watches with when there are subtitles in it.
 */
@Composable
private fun TrackPanel(type: String, state: PlayerState?, options: List<Subtitle>, onPick: () -> Unit, onGenerateAi: (() -> Unit)?, subtitleOrder: List<String>, onLanguage: (String) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val series = TrackMemory.seriesOf(state?.videoId)
    val trackCount by Mpv.tracks.collectAsState()
    val tracks = remember(type, trackCount) { Mpv.trackList(type) }
    val selected = tracks.firstOrNull { it.selected }
    val isSub = type == "sub"
    var askUrl by remember { mutableStateOf(false) }
    val pickFile = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) onPick()
        if (uri != null) loadSubtitleFile(context, uri)?.let { Mpv.addSubtitle(it, uri.lastPathSegment ?: "file") }
        onClose()
    }
    val pick = { track: io.github.batatinha.stremio.player.Track? ->
        if (isSub) onPick()
        Mpv.selectTrack(type, track?.id)
        val lang = track?.lang?.let(Languages::normalize)
        if (isSub) {
            onLanguage(lang ?: TrackMemory.OFF)
            TrackMemory.saveSubtitle(context, series, lang ?: if (track == null) TrackMemory.OFF else null)
        }
        else TrackMemory.saveAudio(context, series, lang)
        onClose()
    }

    if (!isSub) {
        SidePanel(stringResource(R.string.audio)) {
            items(tracks, key = { "t${it.id}" }) { track ->
                OptionRow(trackLabel(track), track.selected) { pick(track) }
            }
        }
        return
    }

    val inFile = stringResource(R.string.subtitles_in_file)
    val loaded = stringResource(R.string.subtitles_loaded)
    val fromAddons = stringResource(R.string.addon_subtitles)
    val otherLanguage = stringResource(R.string.subtitles_other_language)
    val keyOf = { lang: String? -> Languages.normalize(lang) ?: "und" }
    val nameOf = { key: String -> if (key == "und") otherLanguage else Languages.label(key) }
    val rows = remember(options, tracks) {
        val urls = options.map { it.url }.toSet()
        tracks.filterNot { it.external }.map { track ->
            SubRow(keyOf(track.lang), inFile, track.title?.takeIf { it.isNotBlank() }, track.selected) { pick(track) }
        } + options.map { sub ->
            val loadedTrack = tracks.firstOrNull { it.file == sub.url }
            SubRow(keyOf(sub.lang), sub.origin.ifBlank { fromAddons }, sub.release, loadedTrack?.selected == true) {
                onPick()
                // Timed already: a delay set for another subtitle would put it off.
                Mpv.setSubtitleDelay(0.0)
                if (loadedTrack != null) Mpv.selectTrack("sub", loadedTrack.id)
                else Mpv.addSubtitle(sub.url, Languages.label(sub.lang), sub.lang)
                Languages.normalize(sub.lang)?.let(onLanguage)
                TrackMemory.saveSubtitle(context, series, Languages.normalize(sub.lang))
                onClose()
            }
        } + tracks.filter { it.external && it.file !in urls }.map { track ->
            SubRow(keyOf(track.lang), loaded, track.title?.takeIf { it.isNotBlank() }, track.selected) { pick(track) }
        }
    }
    val playing = rows.firstOrNull { it.selected }?.key
    val preferred = TrackMemory.subtitle(context, series)?.takeIf { it != TrackMemory.OFF } ?: subtitleOrder.firstOrNull().orEmpty()
    val languages = remember(rows, playing, subtitleOrder) {
        val order = listOf(playing) + subtitleOrder
        rows.groupBy { it.key }.entries.sortedWith(compareBy(
            { order.indexOf(it.key).let { i -> if (i < 0) order.size + (if (it.key == "und") 1 else 0) else i } },
            { nameOf(it.key) },
        ))
    }
    var language by remember { mutableStateOf(playing ?: preferred.takeIf { key -> rows.any { it.key == key } }) }
    val shown = language?.let { key -> rows.filter { it.key == key } }.orEmpty()

    SidePanel(stringResource(R.string.subtitles) + (language?.let { " · " + nameOf(it) } ?: "")) {
        item { SubtitleDelay() }
        if (language == null || shown.isEmpty()) {
            item { OptionRow(stringResource(R.string.off), selected == null) { pick(null) } }
            items(languages, key = { "l${it.key}" }) { (key, items) ->
                val count = if (items.size == 1) stringResource(R.string.subtitles_count_one)
                else stringResource(R.string.subtitles_count, items.size)
                OptionRow("${nameOf(key)}  ·  $count", key == playing) { language = key; onLanguage(key) }
            }
            item { PanelHeading(stringResource(R.string.more)) }
            item { OptionRow(stringResource(R.string.subtitle_from_file), false) { pickFile.launch(arrayOf("*/*")) } }
            item { OptionRow(stringResource(R.string.subtitle_from_link), false) { askUrl = true } }
            if (onGenerateAi != null) item { AiSubtitlesRow(onGenerateAi) }
        } else {
            item { OptionRow("‹ " + stringResource(R.string.subtitles_languages), false) { language = null } }
            shown.groupBy { it.provider }.forEach { (provider, items) ->
                item { PanelHeading(provider) }
                items.forEachIndexed { index, row ->
                    item { OptionRow(row.name ?: "${nameOf(row.key)} ${index + 1}", row.selected) { row.pick() } }
                }
            }
        }
    }
    if (askUrl) {
        var link by remember { mutableStateOf("") }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { askUrl = false },
            title = { Text(stringResource(R.string.subtitle_from_link)) },
            text = {
                androidx.compose.material3.OutlinedTextField(
                    link, { link = it.trim() }, singleLine = true, placeholder = { Text("https://….srt") },
                )
            },
            confirmButton = {
                androidx.compose.material3.TextButton(
                    enabled = link.startsWith("http"),
                    onClick = { onPick(); Mpv.addSubtitle(link, link.substringAfterLast('/')); askUrl = false; onClose() },
                ) { Text(stringResource(R.string.load)) }
            },
            dismissButton = { androidx.compose.material3.TextButton(onClick = { askUrl = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun PanelHeading(text: String) {
    Text(
        text.uppercase(), Modifier.padding(start = 12.dp, top = 14.dp, bottom = 4.dp),
        color = Color.White.copy(alpha = 0.5f), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp,
    )
}

/** − 0.0 s +, in 100 ms steps; a long press on the value resets it. */
@Composable
private fun SubtitleDelay() {
    var delay by remember { mutableDoubleStateOf(Mpv.subtitleDelay()) }
    fun set(value: Double) {
        delay = Math.round(value * 10) / 10.0
        Mpv.setSubtitleDelay(delay)
    }
    Row(
        Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(R.string.subtitle_delay), Modifier.weight(1f), color = Color.White.copy(alpha = 0.78f))
        StepButton("−") { set(delay - 0.1) }
        Text(
            "%+.1f s".format(delay).replace("+0.0", "0.0"),
            Modifier.width(64.dp).clickable { set(0.0) },
            color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        StepButton("+") { set(delay + 0.1) }
    }
}

/** "Gerar legenda com IA" and how the PC's job is going. */
@Composable
private fun AiSubtitlesRow(onGenerate: () -> Unit) {
    val available by SubtitleGeneration.available.collectAsState()
    val job by SubtitleGeneration.job.collectAsState()
    if (!available) return
    val busy = job?.status == "queued" || job?.status == "running"
    val label = when {
        busy -> stringResource(R.string.ai_subtitles_progress, job?.progress ?: 0)
        job?.status == "failed" -> stringResource(R.string.ai_subtitles_failed)
        job?.status == "done" -> stringResource(R.string.ai_subtitles_done)
        else -> stringResource(R.string.ai_subtitles)
    }
    OptionRow(label, busy) { if (!busy) onGenerate() }
}

/** "Repetir A-B": a tap sets A, then B (mpv loops between them), then clears. */
@Composable
private fun AbRepeatRow(loop: Pair<Double, Double?>?, onChange: (Pair<Double, Double?>?) -> Unit) {
    val now = Mpv.position.collectAsState().value
    val value = when {
        loop == null -> stringResource(R.string.ab_set_a)
        loop.second == null -> "A ${time(loop.first)} → …"
        else -> "${time(loop.first)} → ${time(loop.second!!)}"
    }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable {
            val next = when {
                loop == null -> now to null
                loop.second == null && now - loop.first >= 0.5 -> loop.first to now
                else -> null
            }
            Mpv.setAbLoop(next?.first, next?.second)
            onChange(next)
        }.padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(R.string.ab_repeat), Modifier.weight(1f), color = Color.White.copy(alpha = 0.78f))
        Text(value, color = if (loop != null) Accent else Color.White.copy(alpha = 0.6f), fontSize = 14.sp)
    }
}

/** "Quadro a quadro": one frame back or forward (mpv pauses on it). */
@Composable
private fun FrameStepRow() {
    Row(
        Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(R.string.frame_step), Modifier.weight(1f), color = Color.White.copy(alpha = 0.78f))
        StepButton("‹") { Mpv.frameStep(back = true) }
        Box(Modifier.width(8.dp))
        StepButton("›") { Mpv.frameStep(back = false) }
    }
}

/** Resolution, codecs, HDR, decoder, bitrate, dropped frames and buffer, refreshed every second. */
@Composable
private fun TechPanel() {
    var rows by remember { mutableStateOf(Mpv.techInfo()) }
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(1000)
            rows = Mpv.techInfo()
        }
    }
    val labels = mapOf(
        "resolution" to R.string.tech_resolution, "video" to R.string.tech_video, "fps" to R.string.tech_fps,
        "hdr" to R.string.tech_hdr, "pixel" to R.string.tech_pixel, "decoder" to R.string.tech_decoder,
        "audio" to R.string.audio, "bitrate" to R.string.tech_bitrate, "now" to R.string.tech_bitrate_now,
        "dropped" to R.string.tech_dropped, "buffer" to R.string.tech_buffer, "download" to R.string.tech_download,
    )
    SidePanel(stringResource(R.string.tech_details)) {
        items(rows.size) { i ->
            val (key, value) = rows[i]
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 7.dp)) {
                Text(labels[key]?.let { stringResource(it) } ?: key, color = Color.White.copy(alpha = 0.6f), fontSize = 14.sp)
                // A long codec name wraps on its side, it does not squeeze the label.
                Text(value, Modifier.weight(1f).padding(start = 12.dp), color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium, textAlign = androidx.compose.ui.text.style.TextAlign.End)
            }
        }
    }
}

@Composable
private fun StepButton(label: String, onClick: () -> Unit) {
    Box(
        Modifier.size(40.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.1f)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text(label, color = Color.White, fontSize = 20.sp) }
}

/** Copies a picked subtitle file where mpv can open it; its path, or null. */
private fun loadSubtitleFile(context: android.content.Context, uri: android.net.Uri): String? = runCatching {
    val dir = java.io.File(context.cacheDir, "subtitles").apply { mkdirs() }
    val name = (uri.lastPathSegment ?: "subtitle").substringAfterLast('/').replace(Regex("[^\\w.\\-]"), "_")
    val file = java.io.File(dir, name.ifEmpty { "subtitle.srt" })
    context.contentResolver.openInputStream(uri)!!.use { input -> file.outputStream().use { input.copyTo(it) } }
    file.absolutePath
}.getOrNull()

private fun formatSpeed(speed: Double) =
    if (speed == speed.toLong().toDouble()) speed.toLong().toString() else speed.toString().trimEnd('0')

private fun time(seconds: Double): String {
    val s = seconds.toLong().coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%02d:%02d".format(s / 60, s % 60)
}

/** The mini player's buttons: play/pause, close, and how far along it is. Tap elsewhere opens it. */
@Composable
private fun BoxScope.MiniOverlay(paused: Boolean, loading: Boolean, progress: Float, onPlayPause: () -> Unit, onClose: () -> Unit) {
    Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.25f)))
    if (loading) {
        CircularProgressIndicator(
            Modifier.align(Alignment.Center).size(28.dp),
            color = Color.White, strokeWidth = 2.dp, trackColor = Color.White.copy(alpha = 0.15f),
        )
    } else {
        Box(Modifier.align(Alignment.Center)) {
            IconSpot(if (paused) PlayerIcons.Play else PlayerIcons.Pause, onPlayPause, size = 28.dp, label = stringResource(if (paused) R.string.a11y_play else R.string.a11y_pause))
        }
    }
    Box(Modifier.align(Alignment.TopEnd)) { IconSpot(PlayerIcons.Close, onClose, size = 18.dp, label = stringResource(R.string.a11y_close)) }
    Box(
        Modifier.align(Alignment.BottomStart).fillMaxWidth(progress.coerceIn(0f, 1f)).height(3.dp).background(Accent),
    )
}
