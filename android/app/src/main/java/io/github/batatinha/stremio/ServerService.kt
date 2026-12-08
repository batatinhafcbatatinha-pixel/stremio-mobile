package io.github.batatinha.stremio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.Process
import java.io.File

/**
 * The streaming server (Node.js + server.js) in its own process, ":server",
 * like the official app: if Node misbehaves the screens keep running, and the
 * foreground notification keeps Android from killing a download mid-film.
 */
class ServerService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundCompat()
        if (!started) {
            started = true
            Thread({
                // Node and the threads it starts (they inherit this) yield to
                // the screens: its startup used to stutter the first scroll.
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                start()
            }, "streaming-server").start()
        }
        return START_STICKY
    }

    private fun start() {
        val error = runCatching {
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
            File(home, "port").delete()
            val log = File(cacheDir, "streaming-server.log")
            if (log.length() > 2_000_000) log.delete()
            Native.startStreamingServer(File(dir, "bootstrap.js").absolutePath, home.absolutePath, log.absolutePath)
        }.getOrElse { it.message ?: it.toString() }
        if (error.isNotEmpty()) android.util.Log.e("StremioServer", error)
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

    private fun startForegroundCompat() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.server_channel), NotificationManager.IMPORTANCE_MIN)
        )
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_play)
            .setContentTitle(getString(R.string.server_running))
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(ID, notification)
        }
    }

    companion object {
        private const val CHANNEL = "server"
        private const val ID = 11470
        @Volatile private var started = false

        fun start(context: Context) {
            context.startForegroundService(Intent(context, ServerService::class.java))
        }
    }
}
