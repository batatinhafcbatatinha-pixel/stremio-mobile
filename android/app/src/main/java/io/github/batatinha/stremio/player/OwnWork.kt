package io.github.batatinha.stremio.player

import android.content.Context

/** What the app works out by itself from the video, each with its switch in Settings (on unless turned off). */
enum class OwnWork(private val key: String) {
    Scenes("own.scenes"),
    Xray("own.xray"),
    Subtitles("own.subtitles"),
    Intro("own.intro");

    fun on(context: Context): Boolean = PlaybackPreparation.preferences(context).getBoolean(key, true)

    fun set(context: Context, on: Boolean) = PlaybackPreparation.preferences(context).edit().putBoolean(key, on).apply()
}
