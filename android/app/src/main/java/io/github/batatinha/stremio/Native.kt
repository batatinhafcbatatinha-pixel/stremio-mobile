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

    /** Listens for an episode's intro (core/src/intro.rs): a handle for the calls below, 0 on failure. */
    @JvmStatic external fun introOpen(theme: IntArray?, other: IntArray?): Long

    /** The next mono samples; [from, length, sure] in hashes of 64 ms when an intro is heard, else null. */
    @JvmStatic external fun introHear(ear: Long, samples: FloatArray, rate: Int, last: Boolean): IntArray?

    /** The fingerprint of what was heard so far. */
    @JvmStatic external fun introPrint(ear: Long): IntArray?

    @JvmStatic external fun introClose(ear: Long)
}
