package io.github.batatinha.stremio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import io.github.batatinha.stremio.core.Actions
import io.github.batatinha.stremio.core.Core
import io.github.batatinha.stremio.ui.App
import io.github.batatinha.stremio.ui.PlayerSession
import io.github.batatinha.stremio.player.Mpv
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Posters: Coil's defaults (disk cache included), with the memory cache at
 * 15 % of the app's heap instead of 25 %: the Home screen sat at 281-411 MB,
 * most of it decoded posters. Once per process (a new loader would drop the
 * cache on every rotation).
 */
private var imageLoaderSet = false

private fun setImageLoaderOnce(context: Context) {
    if (imageLoaderSet) return
    imageLoaderSet = true
    val app = context.applicationContext
    coil.Coil.setImageLoader(object : coil.ImageLoaderFactory {
        override fun newImageLoader(): coil.ImageLoader = coil.ImageLoader.Builder(app)
            .memoryCache { coil.memory.MemoryCache.Builder(app).maxSizePercent(0.15).build() }
            .build()
    })
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The interface is always dark: light bar icons and a dark scrim behind the
        // three-button bar, whatever the phone's own theme (auto drew dark icons on it).
        enableEdgeToEdge(
            statusBarStyle = androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        io.github.batatinha.stremio.store.LocalStore.init(this)
        io.github.batatinha.stremio.store.DisabledAddons.apply()
        setImageLoaderOnce(this)
        startCore()
        setContent { App() }
        androidx.core.content.ContextCompat.registerReceiver(
            this, pipButtons, IntentFilter(PlayerSession.ACTION), androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        addOnPictureInPictureModeChangedListener { info ->
            PlayerSession.pip.value = info.isInPictureInPictureMode
            // Closed with its X (not expanded back to the app): stop the sound.
            if (!info.isInPictureInPictureMode && !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
                Mpv.setPaused(true)
            }
        }
    }

    // CH+/CH− on a TV remote: the next or previous channel of Live TV's row.
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        val step = when (event.keyCode) {
            android.view.KeyEvent.KEYCODE_CHANNEL_UP -> 1
            android.view.KeyEvent.KEYCODE_CHANNEL_DOWN -> -1
            else -> 0
        }
        if (step != 0) {
            if (event.action == android.view.KeyEvent.ACTION_DOWN) io.github.batatinha.stremio.ui.Lineup.steps.tryEmit(step)
            return true
        }
        // The player's own keys (arrows, OK, Back while choosing a scene).
        if (io.github.batatinha.stremio.ui.PlayerKeys.handler?.invoke(event) == true) return true
        return super.dispatchKeyEvent(event)
    }

    // Device sync pulls only while the app is on screen (see DeviceSync.visible).
    override fun onStart() {
        super.onStart()
        io.github.batatinha.stremio.store.DeviceSync.visible.value = true
    }

    override fun onStop() {
        io.github.batatinha.stremio.store.DeviceSync.visible.value = false
        super.onStop()
    }

    override fun onDestroy() {
        unregisterReceiver(pipButtons)
        super.onDestroy()
    }

    /** Android before 12 has no auto-enter: Home while playing goes to PiP here. */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S) PlayerSession.enter(this)
    }

    private val pipButtons = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            PlayerSession.command(intent.getIntExtra(PlayerSession.EXTRA, 0))
        }
    }

    private fun startCore() {
        if (started) return
        started = true
        // The server starts once the first screen is up, not alongside it.
        window.decorView.postDelayed({ ServerService.start(this) }, SERVER_DELAY_MS)
        val dir = File(filesDir, "core").absolutePath
        Thread({
            val error = Core.start(dir)
            if (error.isNotEmpty()) android.util.Log.e("Core", "start: $error")
            // The streaming server takes a few seconds, over a minute on a slow
            // device; tell the core where it answers, so torrents get their URL.
            val port = waitForServer(SERVER_WAIT_MS) ?: return@Thread
            pointCoreAt(port)
            Core.send(Actions.reloadStreamingServer(), "streaming_server")
        }, "core-start").start()
    }

    /**
     * The port of this app's server: it stays off the official app's 11470 and
     * writes the one it got (bootstrap.js), so both apps can be installed.
     */
    private fun waitForServer(timeoutMs: Long): Int? {
        val file = File(filesDir, "streaming-server-home/port")
        val until = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < until) {
            val port = runCatching { file.readText().trim().toInt() }.getOrNull()
            val open = port != null &&
                runCatching { Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 500) } }.isSuccess
            if (open) return port
            Thread.sleep(250)
        }
        return null
    }

    /** Moves the core's server address to [port], unless it points at a PC. */
    private fun pointCoreAt(port: Int) {
        val settings = Core.view("ctx")?.optJSONObject("settingsAll") ?: return
        val current = runCatching { java.net.URI(settings.optString("streamingServerUrl")) }.getOrNull()
        val local = current == null || current.host in setOf("127.0.0.1", "localhost")
        if (!local || current?.port == port) return
        settings.put("streamingServerUrl", "http://127.0.0.1:$port/")
        Core.send(Actions.updateSettings(settings), "ctx")
    }

    companion object {
        @Volatile private var started = false
        private const val SERVER_DELAY_MS = 1500L
        private const val SERVER_WAIT_MS = 300_000L
    }
}
