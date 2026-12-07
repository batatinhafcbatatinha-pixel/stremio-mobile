package io.github.batatinha.stremio

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import io.github.batatinha.stremio.core.Actions
import io.github.batatinha.stremio.core.Core
import io.github.batatinha.stremio.ui.App
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        startCore()
        setContent { App() }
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
            // The streaming server takes a few seconds; tell the core when it answers,
            // so torrents get their URL.
            if (waitForPort(11470, 30_000)) Core.send(Actions.reloadStreamingServer(), "streaming_server")
        }, "core-start").start()
    }

    private fun waitForPort(port: Int, timeoutMs: Long): Boolean {
        val until = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < until) {
            val open = runCatching { Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 500) } }.isSuccess
            if (open) return true
            Thread.sleep(250)
        }
        return false
    }

    companion object {
        @Volatile private var started = false
        private const val SERVER_DELAY_MS = 1500L
    }
}
