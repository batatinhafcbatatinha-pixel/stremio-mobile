package io.github.batatinha.stremio.ui

import android.app.Activity
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build
import android.util.Rational
import androidx.compose.runtime.mutableStateOf
import io.github.batatinha.stremio.R
import io.github.batatinha.stremio.player.Mpv

/**
 * The player outlives its screen: Back shrinks it to a mini player over the
 * app ([mini]), and leaving the app while it plays puts it in the system's
 * picture-in-picture window ([pip]).
 */
object PlayerSession {
    /** Playing in the corner while the rest of the app is used. */
    val mini = mutableStateOf(false)

    /** The activity is in the picture-in-picture window. */
    val pip = mutableStateOf(false)

    /** The player is on screen (full or mini) and playing: Home takes it to PiP. */
    @Volatile var pipReady = false
        private set
    private var aspect = Rational(16, 9)

    const val ACTION = "io.github.batatinha.stremio.PIP"
    const val EXTRA = "command"
    const val PLAY_PAUSE = 1
    const val BACK = 2
    const val FORWARD = 3

    fun supported(context: Context) =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    /** Keeps the PiP window's shape, buttons and auto-enter in step with the player. */
    fun update(activity: Activity, open: Boolean, paused: Boolean, width: Int, height: Int) {
        pipReady = open && !paused
        if (width > 0 && height > 0) {
            // Android refuses anything wider than 2.39:1 or taller than 1:2.39.
            val ratio = (width.toFloat() / height).coerceIn(0.42f, 2.39f)
            aspect = Rational((ratio * 1000).toInt(), 1000)
        }
        if (!supported(activity)) return
        runCatching { activity.setPictureInPictureParams(params(activity, paused)) }
            .onFailure { android.util.Log.w("Player", "pip params: $it") }
    }

    /** From the player's button ([force]), or Home on Android before 12, which has no auto-enter. */
    fun enter(activity: Activity, force: Boolean = false) {
        if (!(pipReady || force) || !supported(activity)) return
        runCatching { activity.enterPictureInPictureMode(params(activity, Mpv.paused.value)) }
            .onFailure { android.util.Log.w("Player", "pip: $it") }
    }

    /** What the PiP window's buttons send (MainActivity receives it). */
    fun command(command: Int) {
        when (command) {
            PLAY_PAUSE -> Mpv.togglePause()
            BACK -> Mpv.seekBy(-10.0)
            FORWARD -> Mpv.seekBy(10.0)
        }
    }

    private fun params(activity: Activity, paused: Boolean): PictureInPictureParams {
        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(aspect)
            .setActions(
                listOf(
                    action(activity, BACK, android.R.drawable.ic_media_rew, R.string.pip_back),
                    if (paused) action(activity, PLAY_PAUSE, android.R.drawable.ic_media_play, R.string.pip_play)
                    else action(activity, PLAY_PAUSE, android.R.drawable.ic_media_pause, R.string.pip_pause),
                    action(activity, FORWARD, android.R.drawable.ic_media_ff, R.string.pip_forward),
                ),
            )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(pipReady).setSeamlessResizeEnabled(true)
        }
        return builder.build()
    }

    private fun action(context: Context, command: Int, icon: Int, label: Int): RemoteAction {
        val intent = Intent(ACTION).setPackage(context.packageName).putExtra(EXTRA, command)
        val pending = PendingIntent.getBroadcast(context, command, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val text = context.getString(label)
        return RemoteAction(Icon.createWithResource(context, icon), text, text, pending)
    }
}
