package io.github.batatinha.stremio.player

/**
 * Where to listen in a torrent, the TV player's rule (subtitleSync/tvSpeech.js):
 * stretches of 30 s after the point being watched, which the player downloads
 * anyway, where the subtitles have dialogue. In a quiet part of a film several
 * in a row say nothing about the timing.
 */
internal object SpeechStretches {
    private const val MS = SpeechSampler.WINDOW_MS
    private const val MAX = 12
    // Films open with logos and music: nobody speaks yet.
    private const val OPENING_MS = 120_000
    private const val AHEAD = 80
    // Neither silence nor talk without a pause lines up.
    private val TALK = 0.25..0.85
    private const val PAL = 25 / 23.976

    /** Starts (ms), in order; [subtitles]: when each one's captions are on screen. */
    fun pick(positionMs: Long, duration: Int, subtitles: List<List<LongRange>>): List<Int> {
        val from = maxOf(OPENING_MS.toLong(), positionMs).coerceIn(0L, maxOf(0L, duration.toLong() - MAX * MS)).toInt()
        val all = (0 until AHEAD).map { from + it * MS }.filter { it + MS <= duration }
        // The same film at 24 and at 25 fps has subtitles minutes apart late in
        // it. Which speed this file has is not known yet: each has its say.
        val ends = subtitles.map { it.lastOrNull()?.last ?: 0L }
        val groups = subtitles.indices
            .groupBy { i -> ends.any { kotlin.math.abs(it - ends[i] * PAL) < 10_000 } }
            .values.map { group -> group.map { subtitles[it] } }
        fun talks(captions: List<LongRange>, at: Int): Boolean {
            val covered = captions.sumOf { maxOf(0L, minOf(it.last, at.toLong() + MS) - maxOf(it.first, at.toLong())) }
            return covered.toDouble() / MS in TALK
        }
        val talk = if (groups.isEmpty()) emptyList() else all.filter { at ->
            groups.all { group -> group.count { talks(it, at) } * 2 > group.size }
        }
        return (if (talk.size < 4) all else talk).take(MAX)
    }
}
