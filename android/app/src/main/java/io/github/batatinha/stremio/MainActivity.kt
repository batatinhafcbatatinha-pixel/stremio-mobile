package io.github.batatinha.stremio

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.UiModeManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import android.window.OnBackInvokedDispatcher
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The Web UI of the Stremio fork in a WebView, with mpv underneath for
 * playback. The Rust core serves the Web UI, forwards the streaming server
 * (the one on this phone, or Stremio on a PC) and speaks the Windows shell's
 * player protocol.
 */
class MainActivity : Activity() {
    private lateinit var web: WebView
    private lateinit var player: Player
    private val thumbnails = Thumbnails {
        (getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager).isActiveNetworkMetered
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        player = Player(this, ::deliver)
        web = WebView(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                    thumbnails.intercept(request) ?: super.shouldInterceptRequest(view, request)
            }
            addJavascriptInterface(Bridge(), "StremioAndroid")
        }
        WebView.setWebContentsDebuggingEnabled(applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0)

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val full = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        root.addView(player.view, full)
        root.addView(web, full)
        setContentView(root)
        hideSystemBars() // depois do setContentView: antes dele a janela ainda não tem DecorView

        registerBack()

        val entry = Native.startServer(webUiDir().absolutePath, isTv())
        if (entry.isEmpty()) {
            Toast.makeText(this, R.string.server_failed, Toast.LENGTH_LONG).show()
            return
        }
        // A new install uses the server on the phone; a PC chosen before stays.
        val saved = prefs().getString(KEY_SERVER, null) ?: LOCAL
        if (intent?.action == ACTION_SERVER) {
            askServer(saved) { web.loadUrl(entry) }
        } else {
            useServer(saved, { web.loadUrl(entry) }) { askServer(saved) { web.loadUrl(entry) } }
        }
    }

    /** Points the proxy at [server] (LOCAL: the phone's own) and then runs [then]. */
    private fun useServer(server: String, then: () -> Unit, failed: () -> Unit) {
        if (server != LOCAL) {
            if (Native.setStreamingServer(server)) {
                thumbnails.directServer = server
                then()
            } else {
                failed()
            }
            return
        }
        val error = startLocalServer()
        if (error.isNotEmpty() || !Native.setStreamingServer(LOCAL_URL)) {
            Toast.makeText(this, getString(R.string.local_server_failed, error), Toast.LENGTH_LONG).show()
            failed()
            return
        }
        thumbnails.directServer = LOCAL_URL
        // server.js takes a few seconds to listen: the Web UI asks it for its
        // settings as soon as it opens.
        Thread {
            waitForPort(LOCAL_PORT, 20_000)
            runOnUiThread(then)
        }.start()
    }

    /** Starts Node.js with server.js (once per process); "" or the error. */
    private fun startLocalServer(): String = runCatching {
        System.loadLibrary("node")
        val dir = File(filesDir, "streaming-server")
        val stamp = File(filesDir, "streaming-server.stamp")
        val version = packageManager.getPackageInfo(packageName, 0).lastUpdateTime.toString()
        if (!dir.isDirectory || !stamp.isFile || stamp.readText() != version) {
            dir.deleteRecursively()
            copyAssets("streaming-server", dir)
            stamp.writeText(version)
        }
        val home = File(filesDir, "streaming-server-home").apply { mkdirs() }
        val log = File(cacheDir, "streaming-server.log")
        if (log.length() > 2_000_000) log.delete()
        Native.startStreamingServer(File(dir, "bootstrap.js").absolutePath, home.absolutePath, log.absolutePath)
    }.getOrElse { it.message ?: it.toString() }

    private fun waitForPort(port: Int, timeoutMs: Long) {
        val until = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < until) {
            val open = runCatching {
                java.net.Socket().use { it.connect(java.net.InetSocketAddress("127.0.0.1", port), 500) }
            }.isSuccess
            if (open) return
            Thread.sleep(250)
        }
    }

    override fun onPause() {
        super.onPause()
        player.pause()
    }

    override fun onDestroy() {
        web.destroy()
        player.destroy()
        thumbnails.release()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    /** The menu key (TV remotes) changes the streaming server. */
    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            askServer(prefs().getString(KEY_SERVER, null)) { web.reload() }
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    // -- Web UI <-> Rust core <-> mpv --

    private inner class Bridge {
        /** Called by the Web UI (window.chrome.webview.postMessage), on a WebView thread. */
        @JavascriptInterface
        fun postMessage(message: String) {
            val actions = JSONArray(Native.onWebMessage(message))
            for (i in 0 until actions.length()) run(actions.getJSONObject(i))
        }
    }

    private fun run(action: JSONObject) {
        when (action.getString("op")) {
            "observe" -> player.observe(action.getString("name"), action.getInt("format"))
            "set" -> player.set(action.getString("name"), action.getString("value"))
            "command" -> {
                val args = action.getJSONArray("args")
                player.command(Array(args.length()) { args.getString(it) })
            }
            "send" -> deliver(action.getString("message"))
            "open" -> runOnUiThread {
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(action.getString("url")))) }
            }
            "quit" -> runOnUiThread { finish() }
        }
    }

    /** A message for the Web UI (any thread). */
    private fun deliver(message: String) {
        runOnUiThread {
            web.evaluateJavascript("window.__shellDeliver && window.__shellDeliver(${JSONObject.quote(message)})", null)
        }
    }

    // -- Setup --

    /** The Web UI from the APK's assets, copied once per install or update. */
    private fun webUiDir(): File {
        val dir = File(filesDir, "web")
        val stamp = File(filesDir, "web.stamp")
        val version = packageManager.getPackageInfo(packageName, 0).lastUpdateTime.toString()
        if (!dir.isDirectory || !stamp.isFile || stamp.readText() != version) {
            dir.deleteRecursively()
            copyAssets("web", dir)
            stamp.writeText(version)
        }
        return dir
    }

    private fun copyAssets(path: String, target: File) {
        val children = assets.list(path).orEmpty()
        if (children.isEmpty()) {
            target.parentFile?.mkdirs()
            assets.open(path).use { input -> target.outputStream().use { input.copyTo(it) } }
        } else {
            target.mkdirs()
            for (child in children) copyAssets("$path/$child", File(target, child))
        }
    }

    private fun isTv(): Boolean {
        val uiMode = getSystemService(Context.UI_MODE_SERVICE) as UiModeManager
        return uiMode.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
            packageManager.hasSystemFeature("android.software.leanback")
    }

    private fun prefs() = getSharedPreferences("stremio", Context.MODE_PRIVATE)

    /** Asks where the streaming server is: this phone, or Stremio open on a PC. */
    private fun askServer(current: String?, then: () -> Unit) {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText(current?.takeIf { it != LOCAL } ?: "http://192.168.0.")
            setSelection(text.length)
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.server_title)
            .setMessage(R.string.server_message)
            .setView(input)
            .setCancelable(current != null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                var url = input.text.toString().trim()
                if (!url.startsWith("http")) url = "http://$url"
                if (!Regex(":\\d+/?$").containsMatchIn(url)) url = url.trimEnd('/') + ":11470"
                if (Native.setStreamingServer(url)) {
                    prefs().edit().putString(KEY_SERVER, url).apply()
                    thumbnails.directServer = url
                    then()
                } else {
                    Toast.makeText(this, R.string.server_invalid, Toast.LENGTH_LONG).show()
                    askServer(current, then)
                }
            }
            .setNeutralButton(R.string.server_this_phone) { _, _ ->
                prefs().edit().putString(KEY_SERVER, LOCAL).apply()
                useServer(LOCAL, then) { askServer(current, then) }
            }
            .show()
    }

    // Back is the remote's Back key for the Web UI: an open menu or dialog
    // closes first, the player leaves on the next press, other screens go back.
    // Only on the home screen with nothing open does it close the app.
    private fun back() {
        web.evaluateJavascript(BACK_SCRIPT) { result ->
            if (result == "\"exit\"") finish()
        }
    }

    private fun registerBack() {
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) { back() }
        }
    }

    @Deprecated("Back before Android 13")
    override fun onBackPressed() {
        back()
    }

    private fun hideSystemBars() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let {
                it.hide(WindowInsets.Type.systemBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
        }
    }

    companion object {
        const val KEY_SERVER = "streamingServer"
        /** Saved as the server: the one running on this phone. */
        const val LOCAL = "local"
        const val LOCAL_PORT = 11470
        const val LOCAL_URL = "http://127.0.0.1:11470"
        const val ACTION_SERVER = "io.github.batatinha.stremio.SERVER"

        // "exit" on the home screen with no dialog open; otherwise sends the
        // remote Back key (XF86Back), which the Web UI handles like a TV remote.
        private val BACK_SCRIPT = """
            (function () {
                // The home screen, also with a query (#/?streamingServerUrl=...).
                var home = ['', '#', '#/'].indexOf(location.hash.split('?')[0]) !== -1;
                var dialog = Array.prototype.some.call(document.querySelectorAll('.modals-container'), function (c) { return c.childElementCount > 0; });
                if (home && !dialog) return 'exit';
                var target = document.activeElement || document.body;
                target.dispatchEvent(new KeyboardEvent('keydown', { key: 'XF86Back', bubbles: true, cancelable: true }));
                target.dispatchEvent(new KeyboardEvent('keyup', { key: 'XF86Back', bubbles: true, cancelable: true }));
                return 'handled';
            })();
        """.trimIndent()
    }
}
