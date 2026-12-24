package io.github.batatinha.stremio.store

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Updates the app from its latest release on GitHub: downloads the APK for this
 * device, checks it against the release's SHA256SUMS.txt and hands it to
 * Android's installer, which asks the person. Only when they press the button.
 */
object Updates {
    sealed interface State {
        data object Idle : State
        data object Checking : State
        data object Latest : State
        data class Available(val version: String) : State
        data class Downloading(val percent: Int) : State
        /** Android is asking the person, or installing. */
        data object Installing : State
        data class Failed(val reason: Reason) : State
    }

    enum class Reason { Network, NoPackage, Corrupt, OtherKey, Install }

    private class Problem(val reason: Reason) : Exception()

    val state = MutableStateFlow<State>(State.Idle)
    private var release: JSONObject? = null

    fun installed(context: Context): String =
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()

    /** "0.10.0" is newer than "0.9.1". */
    fun newer(candidate: String, current: String): Boolean {
        fun parts(v: String) = v.trim().removePrefix("v").substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        val a = parts(candidate)
        val b = parts(current)
        for (i in 0 until maxOf(a.size, b.size)) {
            val d = a.getOrElse(i) { 0 } - b.getOrElse(i) { 0 }
            if (d != 0) return d > 0
        }
        return false
    }

    suspend fun check(context: Context) = attempt {
        state.value = State.Checking
        val latest = JSONObject(open(LATEST) { it.inputStream.bufferedReader().readText() })
        release = latest
        val version = latest.getString("tag_name").removePrefix("v")
        state.value = if (newer(version, installed(context))) State.Available(version) else State.Latest
    }

    suspend fun install(context: Context) = attempt {
        val files = release?.getJSONArray("assets") ?: throw Problem(Reason.NoPackage)
        val assets = (0 until files.length()).map { files.getJSONObject(it) }
        fun url(match: (String) -> Boolean) = assets.firstOrNull { match(it.getString("name")) }
        val abi = Build.SUPPORTED_ABIS.firstOrNull { abi -> url { it.endsWith("-$abi.apk") } != null }
        val apk = url { it.endsWith("-$abi.apk") } ?: throw Problem(Reason.NoPackage)
        val sums = url { it == "SHA256SUMS.txt" } ?: throw Problem(Reason.NoPackage)
        val expected = open(sums.getString("browser_download_url")) { it.inputStream.bufferedReader().readLines() }
            .firstOrNull { it.trim().endsWith(apk.getString("name")) }?.substringBefore(' ') ?: throw Problem(Reason.Corrupt)
        send(context.applicationContext, apk.getString("browser_download_url"), apk.getLong("size"), expected)
    }

    private suspend fun attempt(work: () -> Unit) = withContext(Dispatchers.IO) {
        try {
            work()
        } catch (e: Problem) {
            state.value = State.Failed(e.reason)
        } catch (e: IOException) {
            Log.w(TAG, "update", e)
            state.value = State.Failed(Reason.Network)
        } catch (e: Exception) {
            Log.w(TAG, "update", e)
            state.value = State.Failed(Reason.Install)
        }
    }

    /** Straight into the installer's session: no copy of the APK left on the device. */
    private fun send(context: Context, url: String, size: Long, sha256: String) {
        state.value = State.Downloading(0)
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(context.packageName)
        params.setSize(size)
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                val digest = MessageDigest.getInstance("SHA-256")
                open(url) { connection ->
                    connection.inputStream.use { input ->
                        session.openWrite("app.apk", 0, size).use { output ->
                            val buffer = ByteArray(128 * 1024)
                            var done = 0L
                            while (true) {
                                val n = input.read(buffer)
                                if (n < 0) break
                                output.write(buffer, 0, n)
                                digest.update(buffer, 0, n)
                                done += n
                                state.value = State.Downloading((done * 100 / size.coerceAtLeast(1)).toInt().coerceAtMost(100))
                            }
                            session.fsync(output)
                        }
                    }
                }
                if (digest.digest().joinToString("") { "%02x".format(it) } != sha256.lowercase()) throw Problem(Reason.Corrupt)
                listen(context)
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                val answer = PendingIntent.getBroadcast(context, id, Intent(ANSWER).setPackage(context.packageName), flags)
                state.value = State.Installing
                session.commit(answer.intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(id) }
            throw e
        }
    }

    private var listening = false

    @Synchronized
    private fun listen(context: Context) {
        if (listening) return
        listening = true
        ContextCompat.registerReceiver(context, object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                    PackageInstaller.STATUS_PENDING_USER_ACTION ->
                        IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                            ?.let { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    PackageInstaller.STATUS_SUCCESS -> state.value = State.Latest
                    PackageInstaller.STATUS_FAILURE_ABORTED -> state.value = State.Idle
                    else -> {
                        Log.w(TAG, "install $status: ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
                        // Built with another key (a PC's debug one): Android refuses to replace it.
                        val conflict = status == PackageInstaller.STATUS_FAILURE_CONFLICT || status == PackageInstaller.STATUS_FAILURE_INCOMPATIBLE
                        state.value = State.Failed(if (conflict) Reason.OtherKey else Reason.Install)
                    }
                }
            }
        }, IntentFilter(ANSWER), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    private fun <T> open(url: String, read: (HttpURLConnection) -> T): T {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            if (connection.responseCode != 200) throw IOException("HTTP ${connection.responseCode}")
            return read(connection)
        } finally {
            connection.disconnect()
        }
    }

    private const val TAG = "StremioUpdates"
    private const val ANSWER = "io.github.batatinha.stremio.UPDATE"
    private const val LATEST = "https://api.github.com/repos/batatinhafcbatatinha-pixel/stremio-mobile/releases/latest"
}
