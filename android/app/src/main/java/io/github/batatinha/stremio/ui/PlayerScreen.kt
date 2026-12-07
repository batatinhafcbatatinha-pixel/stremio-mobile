package io.github.batatinha.stremio.ui

import android.app.Activity
import android.content.pm.ActivityInfo
import android.view.SurfaceView
import android.view.WindowManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import io.github.batatinha.stremio.R
import io.github.batatinha.stremio.core.Actions
import io.github.batatinha.stremio.core.Core
import io.github.batatinha.stremio.core.PlayerState
import io.github.batatinha.stremio.player.Mpv
import kotlinx.coroutines.delay

@Composable
fun PlayerScreen(nav: Navigator) {
    val context = LocalContext.current
    val activity = context as Activity
    val state by Core.flow<PlayerState>("player").collectAsState()
    val position by Mpv.position.collectAsState()
    val duration by Mpv.duration.collectAsState()
    val paused by Mpv.paused.collectAsState()
    val buffering by Mpv.buffering.collectAsState()
    val ended by Mpv.ended.collectAsState()
    var controls by remember { mutableStateOf(true) }
    var lastTouch by remember { mutableStateOf(System.currentTimeMillis()) }
    var tracksOf by remember { mutableStateOf<String?>(null) }
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }

    // Full screen, landscape, screen on; all undone on the way out.
    DisposableEffect(Unit) {
        Mpv.create(context)
        val window = activity.window
        val insets = WindowCompat.getInsetsController(window, window.decorView)
        insets.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        insets.hide(WindowInsetsCompat.Type.systemBars())
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        onDispose {
            Mpv.stop()
            Core.send(Actions.unload(), "player")
            insets.show(WindowInsetsCompat.Type.systemBars())
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    // Start once the core has resolved the stream's URL; resume where it was left.
    val url = state?.stream?.url
    LaunchedEffect(url) {
        if (url != null) Mpv.load(url, (state?.timeOffset ?: 0L) / 1000.0)
    }

    // Progress to the core (library "continue watching", trakt...), once a second.
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000)
            val d = Mpv.duration.value
            if (d > 0 && !Mpv.buffering.value) {
                Core.send(Actions.timeChanged((Mpv.position.value * 1000).toLong(), (d * 1000).toLong()), "player")
            }
        }
    }
    LaunchedEffect(paused) { Core.send(Actions.pausedChanged(paused), "player") }
    LaunchedEffect(ended) { if (ended) Core.send(Actions.ended(), "player") }

    // Controls hide after 3 s without a touch (not while paused).
    LaunchedEffect(controls, lastTouch, paused) {
        if (controls && !paused) {
            delay(3000)
            controls = false
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { controls = !controls; lastTouch = System.currentTimeMillis() },
                    onDoubleTap = { offset ->
                        Mpv.seekBy(if (offset.x < size.width / 2) -10.0 else 10.0)
                        lastTouch = System.currentTimeMillis()
                    },
                )
            },
    ) {
        AndroidView(
            factory = { SurfaceView(it).apply { holder.addCallback(Mpv.surfaceCallback) } },
            modifier = Modifier.fillMaxSize(),
        )
        if (buffering || url == null) {
            CircularProgressIndicator(Modifier.align(Alignment.Center), color = Accent)
        }
        AnimatedVisibility(controls, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f))) {
                Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { nav.pop() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null, tint = Color.White) }
                    Text(state?.title ?: "", color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
                IconButton(
                    onClick = { Mpv.togglePause(); lastTouch = System.currentTimeMillis() },
                    modifier = Modifier.align(Alignment.Center).size(72.dp),
                ) {
                    if (paused) Icon(Icons.Filled.PlayArrow, null, tint = Color.White, modifier = Modifier.size(56.dp))
                    else Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        repeat(2) { Box(Modifier.size(width = 9.dp, height = 36.dp).clip(RoundedCornerShape(2.dp)).background(Color.White)) }
                    }
                }
                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(time(if (dragging) dragValue.toDouble() else position), color = Color.White, style = MaterialTheme.typography.labelMedium)
                        Slider(
                            value = if (dragging) dragValue else position.toFloat().coerceIn(0f, duration.toFloat().coerceAtLeast(1f)),
                            onValueChange = { dragging = true; dragValue = it; lastTouch = System.currentTimeMillis() },
                            onValueChangeFinished = { Mpv.seekTo(dragValue.toDouble()); dragging = false },
                            valueRange = 0f..duration.toFloat().coerceAtLeast(1f),
                            modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
                            colors = SliderDefaults.colors(thumbColor = Accent, activeTrackColor = Accent),
                        )
                        Text(time(duration), color = Color.White, style = MaterialTheme.typography.labelMedium)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { tracksOf = "sub" }) { Text(stringResource(R.string.subtitles), color = Color.White) }
                        TextButton(onClick = { tracksOf = "audio" }) { Text(stringResource(R.string.audio), color = Color.White) }
                    }
                }
            }
        }
        tracksOf?.let { type -> TrackPicker(type, state) { tracksOf = null } }
    }
}

@Composable
private fun TrackPicker(type: String, state: PlayerState?, onClose: () -> Unit) {
    val trackCount by Mpv.tracks.collectAsState()
    val (tracks, selected) = remember(type, trackCount) { Mpv.tracks(type) }
    val addonSubs = if (type == "sub") state?.subtitles.orEmpty() else emptyList()
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f)).clickable(onClick = onClose)) {
        LazyColumn(
            Modifier.align(Alignment.CenterEnd).padding(16.dp).fillMaxWidth(0.4f)
                .clip(RoundedCornerShape(16.dp)).background(Surface1),
        ) {
            if (type == "sub") item {
                TrackRow(stringResource(R.string.off), selected == null) { Mpv.selectTrack(type, null); onClose() }
            }
            items(tracks) { (id, label) ->
                TrackRow(label, id == selected) { Mpv.selectTrack(type, id); onClose() }
            }
            items(addonSubs) { sub ->
                TrackRow("${sub.lang.uppercase()} · addon", false) { Mpv.addSubtitle(sub.url, sub.lang); onClose() }
            }
        }
    }
}

@Composable
private fun TrackRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        label,
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 14.dp),
        color = if (selected) Accent else Color.White,
        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
    )
}

private fun time(seconds: Double): String {
    val s = seconds.toLong().coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}
