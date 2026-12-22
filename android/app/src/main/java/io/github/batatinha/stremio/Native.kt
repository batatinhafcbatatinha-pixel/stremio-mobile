package io.github.batatinha.stremio

/** The streaming server half of the Rust library (core/src/jni_api.rs, node.rs). */
object Native {
    init {
        System.loadLibrary("stremio_mobile")
    }

    /** Starts the streaming server on the phone: Node.js running [script]; "" or the error. */
    @JvmStatic external fun startStreamingServer(script: String, home: String, log: String): String

    /** Where people speak in mono [samples] at [rate], in 20 ms bins (core/src/voice.rs); null on failure. */
    @JvmStatic external fun speech(samples: FloatArray, rate: Int): BooleanArray?

    /** The speech as a subtitle sure of its place gives it, or "" (JSON: core/src/jni_api.rs). */
    @JvmStatic external fun anchor(input: String): String
}
