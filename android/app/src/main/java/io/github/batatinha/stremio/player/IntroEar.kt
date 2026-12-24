package io.github.batatinha.stremio.player

import android.content.Context
import android.util.Base64
import android.util.Log
import io.github.batatinha.stremio.Native
import io.github.batatinha.stremio.core.Segment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * The intro of an episode nobody marked in the databases, found by its sound:
 * the theme of the season once the phone knows it, else what the episode has
 * in common with another one played before (core/src/intro.rs). Same method,
 * and the same memory of the last seasons, as the TV app's src/intro.
 */
object IntroEar {
    private const val TAG = "StremioSkip"
    private const val HASH_MS = 64.0
    /** Intros are in the first 10 minutes. */
    const val WITHIN_MS = 600_000L
    // How far ahead of the picture it listens: the film itself comes first.
    private const val LEAD_MS = 180_000L
    // A fingerprint shorter than two minutes is not worth comparing.
    private const val LEAST = (120_000 / HASH_MS).toInt()
    // Between the lengths of two copies of an episode.
    private const val SAME_FILE_MS = 2_000L
    private const val SEASONS = 8
    private const val MAX_FAILURES = 4
    private const val SHORTEST_MARK = 80
    private val episodeId = Regex("""^(tt\d+:\d+):(\d+)$""")

    private class Season(var theme: IntArray?, var heardEpisode: String?, var heard: IntArray?, val found: JSONObject)

    /** The episode being listened to, for an intro marked by hand meanwhile. */
    private class Listening(val videoId: String, val durationMs: Long, val season: Season) {
        var print = IntArray(0)
    }

    @Volatile private var listening: Listening? = null

    /**
     * Listens along with the film; [onIntro] may come more than once: a longer
     * one replaces a jingle. [roomy]: the film can spare the connection now.
     */
    suspend fun listen(
        context: Context, url: String, lean: Boolean, audio: Int, videoId: String, durationMs: Long,
        position: () -> Long, roomy: () -> Boolean, onIntro: (Segment) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val (_, number) = episodeId.find(videoId)?.destructured ?: return@withContext
        val season = read(context, videoId)
        season.found.optJSONObject(number)?.let {
            if (abs(it.optLong("duration") - durationMs) < SAME_FILE_MS) {
                onIntro(Segment("intro", it.getLong("start"), it.getLong("end")))
                return@withContext
            }
        }
        val ear = Native.introOpen(season.theme, season.heard.takeIf { season.heardEpisode != number })
        if (ear == 0L) return@withContext
        val now = Listening(videoId, durationMs, season)
        listening = now
        try {
            HttpSource(url, lean).use { source ->
                val end = minOf(WITHIN_MS, durationMs)
                var start = 0
                var failures = 0
                while (start + SpeechSampler.WINDOW_MS <= end) {
                    while (start > position() + LEAD_MS || !roomy()) delay(1_000)
                    val (sound, rate) = try {
                        SpeechSampler.sound(source, start, audio)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Throwable) {
                        Log.w(TAG, "intro at ${start / 1000}s: $error")
                        if (++failures >= MAX_FAILURES) return@withContext
                        delay(5_000)
                        continue
                    }
                    start += SpeechSampler.WINDOW_MS
                    val found = Native.introHear(ear, sound, rate, start + SpeechSampler.WINDOW_MS > end)
                    now.print = Native.introPrint(ear) ?: now.print
                    if (found != null) {
                        val from = (found[0] * HASH_MS).roundToLong()
                        val segment = Segment("intro", from, from + (found[1] * HASH_MS).roundToLong())
                        Log.i(TAG, "intro heard: ${segment.start / 1000}s to ${segment.end / 1000}s")
                        learn(context, now, found[0], found[1], segment)
                        onIntro(segment)
                        if (found[2] == 1) return@withContext
                    }
                }
            }
        } finally {
            Native.introClose(ear)
            listening = null
            // Kept for the next episode, unless this one gave its intro away.
            val before = season.heard
            if (!season.found.has(number) && now.print.size >= LEAST &&
                (before == null || season.heardEpisode != number || before.size < now.print.size)
            ) {
                season.heard = now.print
                season.heardEpisode = number
                save(context, videoId, season)
            }
        }
    }

    /** An intro marked by hand teaches the theme for the other episodes. */
    fun mark(context: Context, videoId: String, startMs: Long, endMs: Long) {
        val now = listening?.takeIf { it.videoId == videoId } ?: return
        val from = (startMs / HASH_MS).roundToInt()
        val length = ((endMs - startMs) / HASH_MS).roundToInt()
        if (length > SHORTEST_MARK && from + length <= now.print.size) learn(context, now, from, length, Segment("intro", startMs, endMs))
    }

    private fun learn(context: Context, now: Listening, from: Int, length: Int, segment: Segment) {
        val season = now.season
        season.theme = now.print.copyOfRange(from.coerceAtMost(now.print.size), (from + length).coerceAtMost(now.print.size))
        season.heard = null
        season.heardEpisode = null
        season.found.put(
            now.videoId.substringAfterLast(':'),
            JSONObject().put("start", segment.start).put("end", segment.end).put("duration", now.durationMs),
        )
        save(context, now.videoId, season)
    }

    // --- the last seasons listened to: about 50 KB each while the theme is unknown ---

    private fun prefs(context: Context) = context.getSharedPreferences("intro_seasons", Context.MODE_PRIVATE)

    private fun key(videoId: String) = videoId.substringBeforeLast(':')

    private fun read(context: Context, videoId: String): Season {
        val saved = runCatching { JSONObject(prefs(context).getString(key(videoId), null) ?: "{}") }.getOrElse { JSONObject() }
        fun print(name: String) = saved.optString(name).takeIf { it.isNotEmpty() }?.let { runCatching { unpack(it) }.getOrNull() }
        return Season(print("theme"), saved.optString("episode").ifEmpty { null }, print("heard"), saved.optJSONObject("found") ?: JSONObject())
    }

    @Synchronized
    private fun save(context: Context, videoId: String, season: Season) {
        val value = JSONObject().put("at", System.currentTimeMillis()).put("found", season.found)
        season.theme?.let { value.put("theme", pack(it)) }
        season.heard?.let { value.put("heard", pack(it)).put("episode", season.heardEpisode) }
        val prefs = prefs(context)
        val edit = prefs.edit().putString(key(videoId), value.toString())
        prefs.all.filterKeys { it != key(videoId) }
            .mapValues { runCatching { JSONObject(it.value as String).optLong("at") }.getOrDefault(0L) }
            .entries.sortedByDescending { it.value }.drop(SEASONS - 1).forEach { edit.remove(it.key) }
        edit.apply()
    }

    private fun pack(print: IntArray): String {
        val bytes = ByteBuffer.allocate(print.size * 4)
        bytes.asIntBuffer().put(print)
        return Base64.encodeToString(bytes.array(), Base64.NO_WRAP)
    }

    private fun unpack(text: String): IntArray {
        val bytes = Base64.decode(text, Base64.NO_WRAP)
        return IntArray(bytes.size / 4).also { ByteBuffer.wrap(bytes).asIntBuffer().get(it) }
    }
}
