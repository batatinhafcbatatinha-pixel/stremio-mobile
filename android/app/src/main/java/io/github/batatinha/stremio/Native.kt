package io.github.batatinha.stremio

/** Bridge to the Rust core (core/src/jni_api.rs). */
object Native {
    init {
        System.loadLibrary("stremio_mobile")
    }

    /** Serves the Web UI in [webDir]; returns the address to open, or "" on failure. */
    @JvmStatic external fun startServer(webDir: String, tv: Boolean): String

    /** The PC's streaming server (http://192.168.0.10:11470); false if the address is invalid. */
    @JvmStatic external fun setStreamingServer(url: String): Boolean

    /** Starts the streaming server on the phone: Node.js running [script]; "" or the error. */
    @JvmStatic external fun startStreamingServer(script: String, home: String, log: String): String

    /** A message from the Web UI -> JSON array of actions: observe, set, command, send, open, fullscreen, quit. */
    @JvmStatic external fun onWebMessage(message: String): String

    /** An mpv property change -> message for the Web UI, or "". [kind]: bool, long, double, string. */
    @JvmStatic external fun onMpvProperty(name: String, kind: String, value: String): String

    /** An mpv event -> JSON array of messages for the Web UI. */
    @JvmStatic external fun onMpvEvent(event: Int): String
}
