package io.github.batatinha.stremio

import android.content.Context
import android.view.SurfaceHolder
import android.view.SurfaceView
import dev.jdtech.mpv.MPVLib

/**
 * mpv drawing into a SurfaceView under the (transparent) WebView, like the
 * Windows shell draws under WebView2. Property changes and events go to the
 * Rust core, which turns them into the Web UI's messages; [deliver] gets them.
 */
class Player(context: Context, private val deliver: (String) -> Unit) : SurfaceHolder.Callback, MPVLib.EventObserver {
    val view = SurfaceView(context)

    init {
        MPVLib.create(context.applicationContext)
        // The settings of mpv-android: mpv's own renderer on OpenGL ES, MediaCodec decoding.
        MPVLib.setOptionString("vo", "gpu")
        MPVLib.setOptionString("gpu-context", "android")
        MPVLib.setOptionString("opengl-es", "yes")
        MPVLib.setOptionString("hwdec", "mediacodec-copy")
        MPVLib.setOptionString("hwdec-codecs", "h264,hevc,mpeg4,mpeg2video,vp8,vp9,av1")
        MPVLib.setOptionString("ao", "audiotrack,opensles")
        MPVLib.setOptionString("tls-verify", "no")
        MPVLib.setOptionString("cache", "yes")
        MPVLib.setOptionString("demuxer-max-bytes", "64MiB")
        MPVLib.setOptionString("demuxer-max-back-bytes", "32MiB")
        MPVLib.setOptionString("idle", "yes")
        MPVLib.setOptionString("keep-open", "no")
        MPVLib.setOptionString("force-window", "no")
        MPVLib.setOptionString("input-default-bindings", "no")
        MPVLib.setOptionString("save-position-on-quit", "no")
        MPVLib.setOptionString("sub-ass", "yes")
        MPVLib.init()
        MPVLib.addObserver(this)
        view.holder.addCallback(this)
    }

    fun observe(name: String, format: Int) = MPVLib.observeProperty(name, format)

    fun set(name: String, value: String) = MPVLib.setPropertyString(name, value)

    fun command(args: Array<String>) = MPVLib.command(args)

    fun pause() = MPVLib.setPropertyBoolean("pause", true)

    fun destroy() {
        MPVLib.removeObserver(this)
        MPVLib.destroy()
    }

    // -- Surface --

    override fun surfaceCreated(holder: SurfaceHolder) {
        MPVLib.attachSurface(holder.surface)
        MPVLib.setOptionString("force-window", "yes")
        MPVLib.setPropertyString("vo", "gpu")
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        MPVLib.setPropertyString("android-surface-size", "${width}x$height")
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        MPVLib.setPropertyString("vo", "null")
        MPVLib.setOptionString("force-window", "no")
        MPVLib.detachSurface()
    }

    // -- mpv events (mpv's event thread) --

    private fun property(name: String, kind: String, value: String) {
        val message = Native.onMpvProperty(name, kind, value)
        if (message.isNotEmpty()) deliver(message)
    }

    override fun eventProperty(property: String) {}

    override fun eventProperty(property: String, value: Long) = property(property, "long", value.toString())

    override fun eventProperty(property: String, value: Double) = property(property, "double", value.toString())

    override fun eventProperty(property: String, value: Boolean) = property(property, "bool", value.toString())

    override fun eventProperty(property: String, value: String) = property(property, "string", value)

    override fun event(eventId: Int) {
        val messages = org.json.JSONArray(Native.onMpvEvent(eventId))
        for (i in 0 until messages.length()) deliver(messages.getString(i))
    }
}
