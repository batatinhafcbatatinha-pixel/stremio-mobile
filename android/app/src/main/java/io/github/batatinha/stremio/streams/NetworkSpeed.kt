package io.github.batatinha.stremio.streams

import android.content.Context

/**
 * The internet speed of the machine that downloads (the streaming server's),
 * learnt from playback like the TV and Web apps: the fastest download seen in
 * a session, kept as a slow average over sessions. A torrent rarely uses the
 * whole line, so a faster session raises it at once and a slower one lowers
 * it gently. The "best combination" sort uses it.
 */
object NetworkSpeed {
    /** Before any playback: a common home connection. */
    const val DEFAULT_MBPS = 30.0
    private const val PREFS = "network"
    private const val KEY = "speedMbps"
    private var sessionStart: Double? = null
    private var started = false
    private var sessionPeak = 0.0
    // Set when a film stopped to load: this session's speed is below it.
    private var sessionCeiling = Double.MAX_VALUE

    fun mbps(context: Context): Double =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getFloat(KEY, 0f).toDouble().takeIf { it > 0 } ?: DEFAULT_MBPS

    /** From the streaming server's statistics (torrents) or mpv's reading speed (links). */
    @Synchronized fun record(context: Context, bytesPerSecond: Double) {
        if (bytesPerSecond <= 0) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!started) {
            sessionStart = prefs.getFloat(KEY, 0f).toDouble().takeIf { it > 0 }
            started = true
        }
        val mbps = minOf(bytesPerSecond * 8 / 1_000_000, sessionCeiling)
        if (mbps <= sessionPeak) return
        sessionPeak = mbps
        val value = sessionStart?.let { maxOf(mbps, it * 0.85 + mbps * 0.15) } ?: mbps
        prefs.edit().putFloat(KEY, value.toFloat()).apply()
    }

    /**
     * Playback stopped to load a file of [bitrateMbps]: whatever the peaks
     * said, the connection does not keep up with it, so the estimate drops
     * below it at once (the sort then prefers lighter files).
     */
    @Synchronized fun stalled(context: Context, bitrateMbps: Double) {
        if (bitrateMbps <= 0) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val ceiling = bitrateMbps * 0.9
        sessionCeiling = minOf(sessionCeiling, ceiling)
        sessionPeak = minOf(sessionPeak, sessionCeiling)
        val current = prefs.getFloat(KEY, 0f).toDouble().takeIf { it > 0 } ?: DEFAULT_MBPS
        if (current > ceiling) prefs.edit().putFloat(KEY, ceiling.toFloat()).apply()
    }

    /** A new film: peaks and ceilings start again. */
    @Synchronized fun newSession() {
        started = false
        sessionPeak = 0.0
        sessionCeiling = Double.MAX_VALUE
    }
}
