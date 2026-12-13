package io.github.batatinha.stremio.player

import android.content.Context
import java.util.Locale

/** An audio or subtitle track of the playing file, as mpv lists it. */
data class Track(val id: Int, val lang: String?, val title: String?, val selected: Boolean, val external: Boolean, val file: String? = null)

/**
 * Language codes as addons and files write them ("pob", "pt-br", "por",
 * "eng"...), the order subtitles are picked in, and the choice remembered
 * per series.
 */
object Languages {
    /** pt-BR first: what the user watches with. */
    val subtitleOrder = listOf("pt-BR", "pt")

    /** A comparable code: "pt-BR", "pt", "en"... */
    fun normalize(code: String?): String? {
        val c = code?.trim()?.lowercase()?.replace('_', '-')?.takeIf { it.isNotEmpty() } ?: return null
        return when (c) {
            "pob", "pt-br", "ptbr", "pb", "pt-bra", "brazilian", "portuguese (brazil)" -> "pt-BR"
            "por", "pt", "pt-pt", "portuguese" -> "pt"
            else -> {
                val base = c.substringBefore('-')
                if (base.length == 3) runCatching { iso3ToIso2[base] }.getOrNull() ?: base else base
            }
        }
    }

    /** "Português (Brasil)", "English"... in the phone's language; the code when unknown. */
    fun label(code: String?): String {
        val normalized = normalize(code) ?: return "?"
        // Brazil's and Portugal's Portuguese are different languages here.
        val locale = Locale.forLanguageTag(if (normalized == "pt") "pt-PT" else normalized)
        val name = locale.getDisplayName(Locale.getDefault())
        return if (name.isBlank() || name.equals(normalized, ignoreCase = true)) code!!.uppercase()
        else name.replaceFirstChar { it.titlecase(Locale.getDefault()) }
    }

    private val iso3ToIso2: Map<String, String> by lazy {
        Locale.getISOLanguages().associateBy { runCatching { Locale(it).isO3Language }.getOrDefault(it) } +
            // Bibliographic codes some releases use.
            mapOf("ger" to "de", "fre" to "fr", "dut" to "nl", "chi" to "zh", "cze" to "cs", "gre" to "el", "rum" to "ro", "per" to "fa")
    }
}

/** The audio and subtitle language chosen for a series, so the next episode starts with them. */
object TrackMemory {
    const val OFF = "off"
    private const val PREFS = "tracks"

    /** The series' id for an episode id ("tt0903747:1:2" → "tt0903747"); null for movies. */
    fun seriesOf(videoId: String?): String? = videoId?.takeIf { ':' in it }?.substringBefore(':')

    fun subtitle(context: Context, series: String?): String? =
        series?.let { prefs(context).getString("sub:$it", null) }

    fun audio(context: Context, series: String?): String? =
        series?.let { prefs(context).getString("audio:$it", null) }

    fun saveSubtitle(context: Context, series: String?, lang: String?) =
        save(context, series?.let { "sub:$it" }, lang)

    fun saveAudio(context: Context, series: String?, lang: String?) =
        save(context, series?.let { "audio:$it" }, lang)

    private fun save(context: Context, key: String?, value: String?) {
        if (key == null) return
        prefs(context).edit().apply { if (value == null) remove(key) else putString(key, value) }.apply()
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
