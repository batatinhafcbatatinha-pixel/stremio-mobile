package io.github.batatinha.stremio.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import io.github.batatinha.stremio.R
import io.github.batatinha.stremio.store.LocalStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.time.LocalDate
import java.util.concurrent.TimeUnit

/**
 * Themes, as in the web and TV apps: Stremio's six (@stremio/themes, same
 * colours), the fork's own (Cinema, AMOLED, Shinobi, Vila da Folha, Código)
 * and themes from a link (stremio-web docs/temas.md). The chosen id is the
 * account's `interfaceTheme`, so the phone follows what was picked on the
 * TV or the PC, and the other way round. Colours only: the animated scenes
 * stay on the bigger screens.
 */
data class Palette(
    val id: String, val name: String, val light: Boolean,
    val background: Color, val secondary: Color, val modal: Color,
    val accent: Color, val onAccent: Color, val text: Color, val muted: Color,
    /** Only the seasonal themes (Christmas, New Year…) have these. */
    val season: Season? = null, val lights: Int? = null,
)

object Themes {
    private const val LINKS_KEY = "themes.links"
    private val client = OkHttpClient.Builder().callTimeout(10, TimeUnit.SECONDS).build()

    /** The app's own look (before themes): the default. */
    val DEFAULT = Palette("stremio-tv", "Stremio Fork", false, Color(0xFF0F0E17), Color(0xFF22213A), Color(0xFF161523), Color(0xFF7B5BF5), Color.White, Color.White, Color(0xFFB8B6C8))

    private fun stremio(id: String, name: String, bg: Long, sec: Long, modal: Long, accent: Long, onAccent: Long = 0xFFF9F9F9, text: Long = 0xFFF9F9F9, muted: Long = 0xFFCAC4D0, light: Boolean = false) =
        Palette(id, name, light, Color(bg), Color(sec), Color(modal), Color(accent), Color(onAccent), Color(text), Color(muted))

    private val base = listOf(
        stremio("blueberry", "Blueberry", 0xFF0C0B11, 0xFF1A173E, 0xFF0F0D20, 0xFF7B5BF5),
        stremio("lime", "Lime", 0xFF020302, 0xFF101200, 0xFF151713, 0xFFD1F600, onAccent = 0xFF0C0C0C),
        stremio("night", "Night", 0xFF0C0B11, 0xFF1D1B25, 0xFF100F16, 0xFF7B5BF5),
        stremio("ocean", "Ocean", 0xFF040E1C, 0xFF1E324B, 0xFF08101D, 0xFF5B7FF5),
        stremio("paper", "Paper", 0xFFBDBDBD, 0xFFF7F4F4, 0xFFE8E8E8, 0xFF7B5BF5, text = 0xFF161616, muted = 0xFF232323, light = true),
        stremio("vulcano", "Vulcano", 0xFF080302, 0xFF200808, 0xFF1D0908, 0xFFBB3D24),
    )

    private val fork = listOf(
        stremio("cinema", "Cinema", 0xFF0B0406, 0xFF2B0710, 0xFF16070B, 0xFFC8102E),
        stremio("amoled", "AMOLED", 0xFF000000, 0xFF000000, 0xFF0A0A0A, 0xFF7B5BF5),
        stremio("shinobi", "Shinobi", 0xFF060D1A, 0xFF10264A, 0xFF0B1830, 0xFFF57C00, onAccent = 0xFF140A00),
        stremio("vila-da-folha", "Vila da Folha", 0xFF0A1A2E, 0xFF1D3B5C, 0xFF0E2036, 0xFFF57C00, onAccent = 0xFF140A00),
        stremio("codigo", "Código", 0xFF000000, 0xFF001A0A, 0xFF000D05, 0xFF00C853, onAccent = 0xFF001A0A, text = 0xFFC8FFD9, muted = 0xFF5FD38A),
    )

    /** Stremio's seasonal themes (@stremio/themes). */
    private val seasonal = listOf(
        stremio("christmas", "Christmas", 0xFF051314, 0xFF0D3730, 0xFF0C2623, 0xFFFFD38A, onAccent = 0xFF23190C, text = 0xFFFFF9EB, muted = 0xFFC5D8CD)
            .copy(season = Season(1125, 1228), lights = R.drawable.season_christmas),
        stremio("newyear", "New Year", 0xFF060B1B, 0xFF142246, 0xFF101933, 0xFFF8D598, onAccent = 0xFF0D1328, text = 0xFFFFFBF3, muted = 0xFFC4D1ED)
            .copy(season = Season(1229, 105), lights = R.drawable.season_newyear),
        stremio("valentine", "Valentine's Day", 0xFF130C1A, 0xFF2D1729, 0xFF241423, 0xFFFFB9B6, onAccent = 0xFF300C21, text = 0xFFFFF7F5, muted = 0xFFE0C7D4)
            .copy(season = Season(201, 215), lights = R.drawable.season_valentine),
        stremio("easter", "Easter", 0xFF100D20, 0xFF231937, 0xFF1E1630, 0xFF9BE8CC, onAccent = 0xFF11242B, text = 0xFFFFF9F6, muted = 0xFFD2CAE2)
            .copy(season = Season(-7, 1, easter = true), lights = R.drawable.season_easter),
        stremio("solstice", "Solstice", 0xFF0B1126, 0xFF1B203F, 0xFF161C37, 0xFFFFCF78, onAccent = 0xFF241822, text = 0xFFFFFAEF, muted = 0xFFC9CFE8)
            .copy(season = Season(614, 628), lights = R.drawable.season_solstice),
        stremio("halloween", "Halloween", 0xFF100C1E, 0xFF251937, 0xFF1F162F, 0xFFFFBA68, onAccent = 0xFF26131C, text = 0xFFFFF8EF, muted = 0xFFD1C3E4)
            .copy(season = Season(1015, 1102), lights = R.drawable.season_halloween),
    )

    val BUILT_IN = listOf(DEFAULT) + base + fork + seasonal

    /** The themes to choose from: a seasonal one only in its season, or while in use. */
    fun choices(date: LocalDate = LocalDate.now()) = BUILT_IN.filter { it.season == null || it.id == current.id || it.season.covers(date) }

    /** With no theme chosen: the one in season, or the app's own look. */
    private fun automatic(date: LocalDate = LocalDate.now()) = seasonal.firstOrNull { it.season?.covers(date) == true } ?: DEFAULT

    /** The palette in use; the screens read it while drawing, so a change repaints them. */
    var current by mutableStateOf(automatic())
        private set

    fun isLink(id: String?) = id != null && Regex("^https?://", RegexOption.IGNORE_CASE).containsMatchIn(id)

    /** Follows the account's `interfaceTheme` (null: the season's, or the default). */
    suspend fun follow(id: String?) {
        if (id == null) { current = automatic(); return }
        if (id == current.id) return
        current = BUILT_IN.firstOrNull { it.id == id } ?: (if (isLink(id)) linked(id) else null) ?: return
    }

    // --- themes from a link (docs/temas.md) ---

    /** "#rgb", "#rrggbb(aa)", "rgb(r g b)" / "rgb(r, g, b)" / "rgba(...)". */
    fun parseColor(value: String?): Color? {
        val text = value?.trim()?.lowercase() ?: return null
        Regex("^#([0-9a-f]{3,8})$").find(text)?.let { m ->
            val h = m.groupValues[1].let { if (it.length == 3) it.map { c -> "$c$c" }.joinToString("") else it }
            val rgb = h.substring(0, 6).toLong(16)
            val alpha = if (h.length == 8) h.substring(6, 8).toInt(16) else 255
            return Color((alpha.toLong() shl 24) or rgb)
        }
        Regex("^rgba?\\(([^)]*)\\)$").find(text)?.let { m ->
            val parts = m.groupValues[1].split(Regex("[\\s,/]+")).filter { it.isNotEmpty() }
            if (parts.size < 3) return null
            val (r, g, b) = parts.take(3).map { it.toFloatOrNull()?.coerceIn(0f, 255f) ?: return null }
            val a = parts.getOrNull(3)?.let { if (it.endsWith("%")) it.dropLast(1).toFloatOrNull()?.div(100f) else it.toFloatOrNull() } ?: 1f
            return Color(r / 255f, g / 255f, b / 255f, a.coerceIn(0f, 1f))
        }
        return when (text) { "black" -> Color.Black; "white" -> Color.White; else -> null }
    }

    fun fromSpec(id: String, spec: JSONObject): Palette? {
        val colors = spec.optJSONObject("colors") ?: spec.optJSONObject("variables") ?: return null
        val b = BUILT_IN.firstOrNull { it.id == spec.optString("base") } ?: base.first { it.id == "night" }
        fun c(name: String, fallback: Color) = parseColor(colors.optString(name).takeIf { it.isNotEmpty() }) ?: fallback
        return Palette(
            id, spec.optString("name").ifEmpty { "Tema" }, spec.optString("scheme") == "light",
            c("background-color-primary", b.background), c("background-color-secondary", b.secondary), c("modal-background-color", b.modal),
            c("accent-background-color", b.accent), c("accent-foreground-color", b.onAccent),
            c("foreground-color-primary", b.text), c("foreground-color-secondary", b.muted),
        )
    }

    /** A theme from a link: fetched once, then kept (key "themes.links"). */
    suspend fun linked(url: String): Palette? {
        val cached = runCatching { JSONObject(LocalStore.get(LINKS_KEY) ?: "{}").optJSONObject(url) }.getOrNull()
        cached?.let { fromSpec(url, it) }?.let { return it }
        val spec = withContext(Dispatchers.IO) {
            runCatching { client.newCall(Request.Builder().url(url).build()).execute().use { if (it.isSuccessful) JSONObject(it.body?.string() ?: "{}") else null } }.getOrNull()
        } ?: return null
        val palette = fromSpec(url, spec) ?: return null
        val links = runCatching { JSONObject(LocalStore.get(LINKS_KEY) ?: "{}") }.getOrElse { JSONObject() }
        LocalStore.set(LINKS_KEY, links.put(url, spec).toString())
        return palette
    }

    // The containers too (dialogs, menus, sheets): unset, they are Material's own purple-grey.
    fun scheme(p: Palette): ColorScheme = if (p.light) lightColorScheme(
        primary = p.accent, onPrimary = p.onAccent, background = p.background, onBackground = p.text,
        surface = p.modal, onSurface = p.text, surfaceVariant = p.secondary, onSurfaceVariant = p.muted,
        secondaryContainer = p.accent.copy(alpha = 0.25f), onSecondaryContainer = p.text,
        surfaceContainer = p.modal, surfaceContainerLow = p.modal, surfaceContainerHigh = p.modal, surfaceContainerHighest = p.secondary,
    ) else darkColorScheme(
        primary = p.accent, onPrimary = p.onAccent, background = p.background, onBackground = p.text,
        surface = p.modal, onSurface = p.text, surfaceVariant = p.secondary, onSurfaceVariant = p.muted,
        secondaryContainer = p.accent.copy(alpha = 0.25f), onSecondaryContainer = p.text,
        surfaceContainer = p.modal, surfaceContainerLow = p.modal, surfaceContainerHigh = p.modal, surfaceContainerHighest = p.secondary,
    )
}

/** Saves the theme to the account (interfaceTheme): every device follows it. */
fun chooseTheme(id: String?) {
    val settings = io.github.batatinha.stremio.core.Core.view("ctx")?.optJSONObject("settingsAll") ?: return
    settings.put("interfaceTheme", id ?: JSONObject.NULL)
    io.github.batatinha.stremio.core.Core.send(io.github.batatinha.stremio.core.Actions.updateSettings(settings), "ctx")
}

@androidx.compose.runtime.Composable
fun ThemePicker() {
    var open by androidx.compose.runtime.remember { mutableStateOf(false) }
    var link by androidx.compose.runtime.remember { mutableStateOf(false) }
    androidx.compose.foundation.layout.Box {
        androidx.compose.material3.OutlinedButton(onClick = { open = true }) {
            androidx.compose.material3.Text(androidx.compose.ui.res.stringResource(io.github.batatinha.stremio.R.string.theme_setting, Themes.current.name))
        }
        androidx.compose.material3.DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            Themes.choices().forEach { p ->
                androidx.compose.material3.DropdownMenuItem(
                    text = { androidx.compose.material3.Text(p.name) },
                    onClick = { open = false; chooseTheme(p.id) },
                )
            }
            androidx.compose.material3.DropdownMenuItem(
                text = { androidx.compose.material3.Text(androidx.compose.ui.res.stringResource(io.github.batatinha.stremio.R.string.theme_link)) },
                onClick = { open = false; link = true },
            )
        }
    }
    if (link) {
        var url by androidx.compose.runtime.remember { mutableStateOf("https://") }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { link = false },
            title = { androidx.compose.material3.Text(androidx.compose.ui.res.stringResource(io.github.batatinha.stremio.R.string.theme_link)) },
            text = { androidx.compose.material3.OutlinedTextField(url, { url = it.trim() }, singleLine = true) },
            confirmButton = {
                androidx.compose.material3.TextButton(enabled = Themes.isLink(url), onClick = { link = false; chooseTheme(url) }) {
                    androidx.compose.material3.Text(androidx.compose.ui.res.stringResource(io.github.batatinha.stremio.R.string.load))
                }
            },
        )
    }
}
