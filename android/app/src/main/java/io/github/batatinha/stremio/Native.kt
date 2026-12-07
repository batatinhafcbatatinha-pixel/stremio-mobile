package io.github.batatinha.stremio

/** The streaming server half of the Rust library (core/src/jni_api.rs, node.rs). */
object Native {
    init {
        System.loadLibrary("stremio_mobile")
    }

    /** Starts the streaming server on the phone: Node.js running [script]; "" or the error. */
    @JvmStatic external fun startStreamingServer(script: String, home: String, log: String): String
}
