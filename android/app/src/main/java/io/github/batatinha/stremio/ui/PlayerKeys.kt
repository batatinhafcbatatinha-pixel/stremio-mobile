package io.github.batatinha.stremio.ui

import android.view.KeyEvent

/** Remote or keyboard keys for the open player: null while no player is on screen. */
object PlayerKeys {
    var handler: ((KeyEvent) -> Boolean)? = null

    private const val STEP = 10.0
    private const val MAX_STEP = 120.0

    // Encoders put a key frame at least this often: a picture farther away only stands in.
    private const val SAME_SHOT = 12.0

    /**
     * Where a seek to [target] lands: at the moment of the picture shown for it, a
     * key frame that may be seconds before. Not when that would undo the step:
     * the video was already past it ([origin]).
     */
    fun landing(target: Double, pictured: Double?, origin: Double): Double = when {
        pictured == null || kotlin.math.abs(target - pictured) > SAME_SHOT -> target
        target > origin && pictured <= origin -> target
        else -> pictured
    }

    /** Seconds the preview moves: 10 s a press, growing while the arrow is held. */
    fun step(repeat: Int): Double = (STEP * (1 + repeat / 8)).coerceAtMost(MAX_STEP)
}
