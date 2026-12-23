package io.github.batatinha.stremio.player

import java.util.Locale
import kotlin.math.*

/**
 * Unattended subtitle timing from sampled speech windows, the same rule as
 * the TV and Web players (subtitleSync/consensus.js).
 *
 * Each window votes for the shift that best lines the captions up with the
 * speech in it. A subtitle is accepted only when several windows agree on the
 * same shift: windows of an unrelated subtitle (another film, another episode)
 * peak at random shifts and never agree. Groups of agreeing windows at
 * different shifts, in time order, are releases with a different cut: each
 * group keeps its own shift and the cut goes to the longest pause between
 * them. The frame rate conversion is the scale under which most windows agree.
 */
class SubtitleAlignment(private val duration: Int, private val windows: List<Window>) {
    /** Speech of one window in 20 ms bins, from [start] ms of the video. */
    class Window(val start: Int, val speech: BooleanArray)
    data class Result(val score: Double, val offset: Int, val cuts: Int, val vtt: String)
    private data class Cue(val start: Double, val end: Double, val text: String)
    private class Vote(val shift: Int, val correlation: Double, val time: Int, val end: Int)
    private class Group(var shift: Int, val votes: MutableList<Vote>)
    private class Timing(val scale: Double, val score: Double, val groups: List<Triple<Int, Int, Int>>)

    private class Speech(window: Window) {
        val n = window.speech.size
        val prefix = DoubleArray(n + 1).also { p -> for (i in 0 until n) p[i + 1] = p[i] + if (window.speech[i]) 1 else 0 }
        val voice = prefix[n]
    }

    private val speeches = windows.map(::Speech)

    private fun correlationAt(starts: IntArray, ends: IntArray, s: Speech, shift: Int): Double {
        var both = 0.0
        var caption = 0.0
        for (i in starts.indices) {
            var from = starts[i] + shift
            var to = ends[i] + shift
            if (to <= 0 || from >= s.n) continue
            if (from < 0) from = 0
            if (to > s.n) to = s.n
            both += s.prefix[to] - s.prefix[from]
            caption += (to - from).toDouble()
        }
        val n = s.n.toDouble()
        if (caption > n) caption = n
        val denominator = sqrt(s.voice * caption * (n - s.voice) * (n - caption))
        return if (denominator > 0) (both * n - s.voice * caption) / denominator else 0.0
    }

    private fun vote(cues: List<Cue>, scale: Double, w: Int): Vote? {
        val window = windows[w]
        val s = speeches[w]
        if (s.voice < s.n * 0.05 || s.voice > s.n * 0.95) return null
        val range = RANGE_MS / BIN
        val origin = window.start / BIN.toDouble()
        val starts = ArrayList<Int>()
        val ends = ArrayList<Int>()
        for (cue in cues) {
            val start = cue.start * scale / BIN - origin
            val end = cue.end * scale / BIN - origin
            if (end + range > 0 && start - range < s.n) {
                starts.add(start.roundToInt())
                ends.add(end.roundToInt())
            }
        }
        if (starts.isEmpty()) return null
        val a = starts.toIntArray()
        val b = ends.toIntArray()
        val step = COARSE_MS / BIN
        val coarseShifts = ArrayList<Int>()
        val coarseValues = ArrayList<Double>()
        var best = Double.NEGATIVE_INFINITY
        var bestShift = 0
        var shift = -range
        while (shift <= range) {
            val value = correlationAt(a, b, s, shift)
            coarseShifts.add(shift)
            coarseValues.add(value)
            if (value > best) { best = value; bestShift = shift }
            shift += step
        }
        val center = bestShift
        for (fine in center - step + 1 until center + step) {
            val value = correlationAt(a, b, s, fine)
            if (value > best) { best = value; bestShift = fine }
        }
        var second = 0.0
        val exclusion = 2000 / BIN
        for (i in coarseShifts.indices) {
            if (abs(coarseShifts[i] - bestShift) > exclusion && coarseValues[i] > second) second = coarseValues[i]
        }
        if (best < MIN_CORRELATION || best - second < MIN_MARGIN) return null
        return Vote(bestShift * BIN, best, window.start, window.start + window.speech.size * BIN)
    }

    private fun group(votes: List<Vote>): List<Group> {
        val groups = ArrayList<Group>()
        for (vote in votes) {
            val last = groups.lastOrNull()
            if (last != null && abs(vote.shift - last.shift) <= AGREE_MS) {
                last.votes.add(vote)
                last.shift = last.votes.map { it.shift }.sorted()[last.votes.size / 2]
            } else groups.add(Group(vote.shift, mutableListOf(vote)))
        }
        // A lone vote agreeing with nobody is noise; it may split a group in two.
        val merged = ArrayList<Group>()
        for (g in groups.filter { it.votes.size >= 2 }) {
            val last = merged.lastOrNull()
            if (last != null && abs(last.shift - g.shift) <= AGREE_MS) last.votes.addAll(g.votes)
            else merged.add(Group(g.shift, g.votes.toMutableList()))
        }
        return merged
    }

    private fun solve(cues: List<Cue>): Timing? {
        var bestScale = 1.0
        var bestGroups: List<Group> = emptyList()
        var bestSupport = 0
        var bestQuality = 0.0
        var bestMerit = Int.MIN_VALUE
        // A few minutes in a row cannot tell 24 from 23.976 fps (0.2 s in 3
        // minutes): there the frame rate stays unless another fits clearly better.
        val lead = if (windows.last().start - windows.first().start < 600_000) 1.03 else 1.0
        for (scale in SCALES) {
            val votes = windows.indices.mapNotNull { vote(cues, scale, it) }
            val groups = group(votes)
            val support = groups.sumOf { it.votes.size }
            val quality = groups.sumOf { g -> g.votes.sumOf { it.correlation } }
            // A wrong scale shows up as a slow drift that groups into many cuts.
            val merit = support - CUT_COST * max(0, groups.size - 1)
            if (merit > bestMerit || (merit == bestMerit && quality > bestQuality * lead)) {
                bestScale = scale; bestGroups = groups; bestSupport = support; bestQuality = quality; bestMerit = merit
            }
        }
        if (bestSupport < max(MIN_VOTES, ceil(windows.size * MIN_SHARE).toInt())) return null
        return Timing(bestScale, bestQuality / windows.size,
            bestGroups.map { Triple(it.shift, it.votes.first().time, it.votes.last().end) })
    }

    private fun apply(cues: List<Cue>, timing: Timing): List<Cue> {
        val placed = cues.map { Cue(it.start * timing.scale, it.end * timing.scale, it.text) }
        val groups = timing.groups
        val shiftOf = IntArray(placed.size) { groups[0].first }
        var index = 0
        for (g in 1 until groups.size) {
            val (leftShift, _, leftTo) = groups[g - 1]
            val (rightShift, rightFrom, _) = groups[g]
            while (index < placed.size && placed[index].start + leftShift < leftTo) index++
            val first = index
            var last = index
            while (last < placed.size && placed[last].start + rightShift < rightFrom) last++
            var cut = first
            var longest = -1.0
            for (i in max(first, 1)..min(last, placed.size - 1)) {
                val pause = placed[i].start - placed[i - 1].end
                if (pause > longest) { longest = pause; cut = i }
            }
            for (i in cut until placed.size) shiftOf[i] = rightShift
            index = max(cut, last)
        }
        val result = ArrayList<Cue>()
        var lastEnd = Double.NEGATIVE_INFINITY
        placed.forEachIndexed { i, cue ->
            val start = cue.start + shiftOf[i]
            val end = cue.end + shiftOf[i]
            if (end <= 0 || start < lastEnd - 500) return@forEachIndexed
            result.add(Cue(max(0.0, start), end, cue.text))
            lastEnd = end
        }
        return result
    }

    private fun stamp(ms: Double): String {
        val t = ms.roundToLong()
        return String.format(Locale.US, "%02d:%02d:%02d.%03d", t / 3600000, t / 60000 % 60, t / 1000 % 60, t % 1000)
    }

    /** The subtitle moved into place, or null when the windows do not agree (another film or episode). */
    fun evaluate(text: String): Result? {
        val cues = parse(text)
        if (cues.size !in 10..20000 || windows.isEmpty()) return null
        val timing = solve(cues) ?: return null
        val placed = apply(cues, timing)
        if (placed.count { it.start > duration } >= 3) return null
        return Result(timing.score, timing.groups[0].first, timing.groups.size - 1, buildString {
            append("WEBVTT\n\n")
            for (cue in placed) if (cue.start < duration) {
                append(stamp(cue.start)).append(" --> ").append(stamp(min(duration.toDouble(), cue.end)))
                append('\n').append(cue.text).append("\n\n")
            }
        })
    }

    /**
     * For little speech: the same against a subtitle already in place, which the
     * other [texts] confirm (core/src/anchor.rs); null when none is sure yet.
     */
    fun anchored(texts: List<String>): SubtitleAlignment? {
        val input = org.json.JSONObject()
            .put("duration", duration)
            .put("subtitles", org.json.JSONArray(texts.map { text ->
                org.json.JSONArray(parse(text).flatMap { listOf(it.start.toLong(), it.end.toLong()) })
            }))
            .put("windows", org.json.JSONArray(windows.map(::toJson)))
        val found = io.github.batatinha.stremio.Native.anchor(input.toString())
        return if (found.isEmpty()) null else SubtitleAlignment(duration, fromJson(org.json.JSONArray(found)))
    }

    companion object {
        const val BIN = 20

        private val time = Regex("""(?:(\d{1,2}):)?(\d\d):(\d\d)[,.](\d{1,3})""")
        private fun millis(m: MatchResult): Int {
            val g = m.groupValues
            return ((g[1].toIntOrNull() ?: 0) * 3600 + g[2].toInt() * 60 + g[3].toInt()) * 1000 +
                g[4].padEnd(3, '0').toInt()
        }

        private fun parse(text: String): List<Cue> =
            text.replace("\r", "").split(Regex("\n[ \t]*\n")).mapNotNull { block ->
                val lines = block.lines()
                val index = lines.indexOfFirst { "-->" in it }
                if (index < 0) return@mapNotNull null
                val times = time.findAll(lines[index]).take(2).map(::millis).toList()
                val body = lines.drop(index + 1).joinToString("\n").trim()
                if (times.size == 2 && times[1] > times[0] && body.isNotEmpty()) Cue(times[0].toDouble(), times[1].toDouble(), body) else null
            }.sortedBy { it.start }

        /** When its captions are on screen (ms), in order. */
        fun spans(text: String): List<LongRange> = parse(text).map { it.start.toLong()..it.end.toLong() }

        /** Subgen's format: { start, bins, runs: [[from, to]] }. */
        fun fromJson(list: org.json.JSONArray): List<Window> = List(list.length()) { i ->
            val w = list.getJSONObject(i)
            val speech = BooleanArray(w.optInt("bins"))
            val runs = w.optJSONArray("runs")
            if (runs != null) for (r in 0 until runs.length()) {
                val run = runs.getJSONArray(r)
                val from = run.getInt(0).coerceIn(0, speech.size)
                val to = run.getInt(1).coerceIn(0, speech.size)
                if (to > from) speech.fill(true, from, to)
            }
            Window(w.getInt("start"), speech)
        }.filter { it.speech.isNotEmpty() }

        private fun toJson(window: Window): org.json.JSONObject {
            val runs = org.json.JSONArray()
            var from = -1
            for (i in 0..window.speech.size) {
                val on = i < window.speech.size && window.speech[i]
                if (on && from < 0) from = i
                else if (!on && from >= 0) {
                    runs.put(org.json.JSONArray(listOf(from, i)))
                    from = -1
                }
            }
            return org.json.JSONObject().put("start", window.start).put("bins", window.speech.size).put("runs", runs)
        }

        private val SCALES = doubleArrayOf(1.0, 25 / 23.976, 23.976 / 25, 24 / 23.976, 23.976 / 24, 25.0 / 24, 24.0 / 25)
        private const val RANGE_MS = 150000
        private const val COARSE_MS = 200
        private const val MIN_CORRELATION = 0.3
        private const val MIN_MARGIN = 0.1
        private const val AGREE_MS = 1000
        private const val CUT_COST = 2
        private const val MIN_VOTES = 3
        private const val MIN_SHARE = 0.3
    }
}
