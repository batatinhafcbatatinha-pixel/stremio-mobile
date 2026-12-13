package io.github.batatinha.stremio.player

import io.github.batatinha.stremio.store.LocalStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.text.Normalizer
import java.util.concurrent.TimeUnit

/**
 * X-Ray in animation, as in the web and TV apps: no faces, so the characters
 * named in the subtitle's last minutes, with who voices them, and while a
 * Portuguese audio plays, the Brazilian voices and the characters' dub names
 * (from the Dublagem Wiki, matched by the original voice's name).
 */
object XrayVoices {
    private const val WIKI_API = "https://dublagem.fandom.com/api.php"
    private const val CACHE_PREFIX = "xray.dub."
    private const val CACHE_MS = 7L * 86_400_000
    private val client = OkHttpClient.Builder().callTimeout(10, TimeUnit.SECONDS).build()

    data class Role(val character: String, val original: String?, val dubber: String)
    data class Cue(val start: Double, val end: Double, val text: String)

    fun isAnimation(genres: List<String>) = genres.any { Regex("^(animation|anima[cç][aã]o)$", RegexOption.IGNORE_CASE).matches(it.trim()) }

    /** The audio heard is Portuguese: the track's language, or the source says it is dubbed. */
    fun isDubbed(audioLang: String?, streamText: String?): Boolean {
        val lang = audioLang?.lowercase()
        if (lang != null && (lang.startsWith("pt") || lang == "por" || lang == "pob")) return true
        val text = streamText ?: return false
        return Regex("\\bdublad[oa]\\b|\\bpt[-_. ]?br\\b|portugu[eê]s|🇧🇷", RegexOption.IGNORE_CASE).containsMatchIn(text) &&
            !Regex("\\blegendad[oa]\\b", RegexOption.IGNORE_CASE).containsMatchIn(text)
    }

    // --- subtitle cues and the names in them ---

    private fun timeOf(value: String): Double? {
        val m = Regex("(?:(\\d+):)?(\\d{1,2}):(\\d{2})[,.](\\d{1,3})").find(value) ?: return null
        val (h, mi, s, ms) = m.destructured
        return (h.ifEmpty { "0" }.toInt() * 3600 + mi.toInt() * 60 + s.toInt()) + ms.padEnd(3, '0').toInt() / 1000.0
    }

    fun parseCues(source: String): List<Cue> = source.replace("\r\n", "\n").replace('\r', '\n').split(Regex("\n{2,}")).mapNotNull { block ->
        val lines = block.split('\n')
        val timing = lines.indexOfFirst { "-->" in it }
        if (timing < 0) return@mapNotNull null
        val parts = lines[timing].split("-->")
        val start = timeOf(parts[0]) ?: return@mapNotNull null
        val end = timeOf(parts.getOrElse(1) { "" }) ?: return@mapNotNull null
        val text = lines.drop(timing + 1).joinToString(" ").replace(Regex("<[^>]*>"), "").replace(Regex("\\{[^}]*\\}"), "").trim()
        if (text.isEmpty()) null else Cue(start, end, text)
    }

    private val notNames = setOf(
        "the", "and", "mr", "mrs", "ms", "miss", "dr", "doctor", "agent", "officer", "detective", "captain", "sir", "lady", "lord",
        "young", "old", "little", "big", "self", "himself", "herself", "themselves", "voice", "narrator", "uncredited", "jr", "sr",
        "man", "woman", "boy", "girl", "guy", "kid", "mom", "dad", "father", "mother", "brother", "sister", "king", "queen",
    )

    fun nameWords(character: String): List<String> = character.split(Regex("[\\s\"'“”‘’()/,.-]+"))
        .filter { it.length >= 3 && it.first().isUpperCase() && it.lowercase() !in notNames }.distinct()

    /** Indexes of the characters named in the last [window] seconds before [time], most recent first. */
    fun namedInScene(cues: List<Cue>, time: Double, characters: List<String?>, window: Double = 180.0): List<Int> {
        val recent = cues.filter { it.start <= time && it.end >= time - window }
        if (recent.isEmpty()) return emptyList()
        val lastSeen = HashMap<Int, Double>()
        characters.forEachIndexed { index, character ->
            val words = character?.let(::nameWords).orEmpty()
            if (words.isEmpty()) return@forEachIndexed
            val pattern = Regex("(^|[^\\p{L}])(${words.joinToString("|") { Regex.escape(it) }})(?![\\p{L}])")
            recent.forEach { cue -> if (pattern.containsMatchIn(cue.text)) lastSeen[index] = maxOf(lastSeen[index] ?: 0.0, cue.start) }
        }
        return lastSeen.entries.sortedByDescending { it.value }.map { it.key }
    }

    // --- the Dublagem Wiki's table ---

    private fun splitTop(text: String, separator: String): List<String> {
        val parts = mutableListOf<String>()
        var depth = 0
        var start = 0
        var i = 0
        while (i < text.length) {
            val pair = text.substring(i, minOf(i + 2, text.length))
            when {
                pair == "[[" || pair == "{{" -> { depth++; i++ }
                (pair == "]]" || pair == "}}") && depth > 0 -> { depth--; i++ }
                depth == 0 && text.startsWith(separator, i) -> { parts += text.substring(start, i); start = i + separator.length; i += separator.length - 1 }
            }
            i++
        }
        parts += text.substring(start)
        return parts
    }

    private data class Cell(val rowspan: Int, var text: String)

    private fun splitCell(cell: String): Cell {
        val parts = splitTop(cell, "|")
        if (parts.size > 1 && "=" in parts[0] && !Regex("\\[\\[|\\{\\{").containsMatchIn(parts[0])) {
            val rowspan = Regex("rowspan\\s*=\\s*\"?(\\d+)", RegexOption.IGNORE_CASE).find(parts[0])?.groupValues?.get(1)?.toIntOrNull() ?: 1
            return Cell(rowspan.coerceAtLeast(1), parts.drop(1).joinToString("|"))
        }
        return Cell(1, cell)
    }

    fun plainText(markup: String): String = markup
        .replace(Regex("<ref[^>]*/>", RegexOption.IGNORE_CASE), "")
        .replace(Regex("<ref[^>]*>[\\s\\S]*?</ref>", RegexOption.IGNORE_CASE), "")
        .replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), " / ")
        .replace(Regex("\\[\\[(?:Arquivo|File|Imagem|Image):[^\\]]*\\]\\]", RegexOption.IGNORE_CASE), "")
        .replace(Regex("\\[\\[([^\\]|]*)\\|([^\\]]*)\\]\\]"), "$2")
        .replace(Regex("\\[\\[([^\\]]*)\\]\\]"), "$1")
        .replace(Regex("\\{\\{\\s*w\\s*\\|([^}|]*)(?:\\|[^}]*)?\\}\\}", RegexOption.IGNORE_CASE), "$1")
        .replace(Regex("\\{\\{[^}]*\\}\\}"), "")
        .replace(Regex("<[^>]+>"), "")
        .replace(Regex("'''?"), "")
        .replace("&nbsp;", " ")
        .replace(Regex("\\s+"), " ")
        .replace(Regex("^[\\s/]+|[\\s/]+$"), "")
        .trim()

    private val empty = Regex("^(?:-|—|–|\\?|n/a|desconhecido)?$", RegexOption.IGNORE_CASE)

    /** The first table with a "Dublador(es)" column, merged cells (rowspan) filled in. */
    fun parseDubbingTable(wikitext: String): List<Role> {
        val tables = wikitext.split(Regex("^\\{\\|", RegexOption.MULTILINE)).drop(1).map { it.split(Regex("^\\|\\}", RegexOption.MULTILINE))[0] }
        for (table in tables) {
            var header = listOf<String>()
            val rows = mutableListOf<List<String>>()
            var current: MutableList<Cell>? = null
            val pending = HashMap<Int, Cell>()
            val remaining = HashMap<Int, Int>()
            fun flush() {
                val cells = current ?: return
                val row = mutableListOf<String>()
                var column = 0
                fun fillPending() {
                    while ((remaining[column] ?: 0) > 0) {
                        row += pending.getValue(column).text
                        remaining[column] = remaining.getValue(column) - 1
                        column++
                    }
                }
                for (cell in cells) {
                    fillPending()
                    row += cell.text
                    if (cell.rowspan > 1) { pending[column] = cell; remaining[column] = cell.rowspan - 1 } else remaining.remove(column)
                    column++
                }
                fillPending()
                if (cells.isNotEmpty()) rows += row
                current = null
            }
            for (raw in table.split('\n')) {
                val line = raw.trim()
                when {
                    line.startsWith("|-") -> { flush(); current = mutableListOf() }
                    line.startsWith("!") -> header = header + splitTop(line.substring(1), "!!").map { plainText(splitCell(it).text) }
                    line.startsWith("|") && !line.startsWith("|+") -> {
                        if (current == null) current = mutableListOf()
                        current!!.addAll(splitTop(line.substring(1), "||").map(::splitCell))
                    }
                    current?.isNotEmpty() == true && line.isNotEmpty() -> current!!.last().text += " $line"
                }
            }
            flush()
            val characterColumn = header.indexOfFirst { Regex("personage", RegexOption.IGNORE_CASE).containsMatchIn(it) }
            val dubberColumn = header.indexOfFirst { Regex("dublad", RegexOption.IGNORE_CASE).containsMatchIn(it) }
            val originalColumn = header.indexOfFirst { Regex("origina", RegexOption.IGNORE_CASE).containsMatchIn(it) }
            if (characterColumn < 0 || dubberColumn < 0) continue
            val roles = rows.map { row ->
                val original = if (originalColumn < 0) null else plainText(row.getOrElse(originalColumn) { "" }).takeUnless { empty.matches(it) }
                Role(plainText(row.getOrElse(characterColumn) { "" }), original, plainText(row.getOrElse(dubberColumn) { "" }))
            }.filter { !empty.matches(it.character) && !empty.matches(it.dubber) }.distinctBy { "${it.character}|${it.dubber}" }
            if (roles.isNotEmpty()) return roles
        }
        return emptyList()
    }

    fun sameName(a: String?, b: String?): Boolean {
        fun norm(s: String) = Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{M}"), "").lowercase().replace(Regex("[^a-z0-9]+"), " ").trim()
        return a != null && b != null && norm(a).isNotEmpty() && norm(a) == norm(b)
    }

    /** The cast with each one's Brazilian voice and dub name; characters the cast lacks come from the table. */
    fun withDubbing(cast: List<Xray.Member>, roles: List<Role>): List<Xray.Member> {
        val used = HashSet<Role>()
        val dubbed = cast.map { member ->
            val role = roles.firstOrNull { it !in used && sameName(it.original, member.actor) } ?: return@map member
            used += role
            member.copy(character = role.character, dubber = role.dubber)
        }
        return dubbed + roles.filter { it !in used }.map { Xray.Member(it.original ?: it.dubber, it.character, null, false, if (it.original != null) it.dubber else null) }
    }

    // --- network ---

    private fun json(url: String, accept: String? = null): JSONObject? = runCatching {
        val request = Request.Builder().url(url).apply { if (accept != null) header("Accept", accept) }.build()
        client.newCall(request).execute().use { if (it.isSuccessful) JSONObject(it.body?.string() ?: "{}") else null }
    }.getOrNull()

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    private fun portugueseName(imdbId: String): String? {
        val query = """SELECT ?label WHERE { ?item wdt:P345 "${imdbId.replace(Regex("[^a-z0-9]", RegexOption.IGNORE_CASE), "")}" . ?item rdfs:label ?label . FILTER(LANG(?label) = "pt-br" || LANG(?label) = "pt") }"""
        val rows = json("https://query.wikidata.org/sparql?format=json&query=${enc(query)}", "application/sparql-results+json")
            ?.optJSONObject("results")?.optJSONArray("bindings") ?: return null
        val labels = (0 until rows.length()).mapNotNull { rows.optJSONObject(it)?.optJSONObject("label") }
        return (labels.firstOrNull { it.optString("xml:lang") == "pt-br" } ?: labels.firstOrNull())?.optString("value")
    }

    private fun pageRoles(page: String): List<Role> =
        json("$WIKI_API?action=parse&page=${enc(page)}&prop=wikitext&redirects=1&format=json")
            ?.optJSONObject("parse")?.optJSONObject("wikitext")?.optString("*")?.let(::parseDubbingTable).orEmpty()

    private fun searchTitles(name: String): List<String> {
        val results = json("$WIKI_API?action=query&list=search&srsearch=${enc(name)}&srlimit=5&format=json")?.optJSONObject("query")?.optJSONArray("search") ?: return emptyList()
        return (0 until results.length()).mapNotNull { results.optJSONObject(it)?.optString("title") }
    }

    private fun findRoles(imdbId: String, name: String, type: String): List<Role> {
        val names = listOfNotNull(portugueseName(imdbId), name).filter { it.isNotEmpty() }.distinct()
        val kind = if (type == "series") "série" else "filme"
        for (page in names.flatMap { listOf(it, "$it ($kind)") }) pageRoles(page).takeIf { it.isNotEmpty() }?.let { return it }
        // Only pages named like the title: a wrong page would show someone else's voices.
        for (value in names) {
            for (title in searchTitles(value).filter { sameName(it.replace(Regex("\\s*\\([^)]*\\)$"), ""), value) }) {
                pageRoles(title).takeIf { it.isNotEmpty() }?.let { return it }
            }
        }
        return emptyList()
    }

    suspend fun dubbing(imdbId: String, name: String, type: String): List<Role> = withContext(Dispatchers.IO) {
        if (!Regex("^tt\\d+$").matches(imdbId)) return@withContext emptyList()
        runCatching { JSONObject(LocalStore.get(CACHE_PREFIX + imdbId) ?: "") }.getOrNull()?.let { cached ->
            if (System.currentTimeMillis() - cached.optLong("at") < CACHE_MS) {
                val roles = cached.optJSONArray("roles") ?: JSONArray()
                return@withContext (0 until roles.length()).mapNotNull { i ->
                    roles.optJSONObject(i)?.let { Role(it.optString("character"), it.optString("original").takeIf { o -> o.isNotEmpty() && o != "null" }, it.optString("dubber")) }
                }
            }
        }
        val roles = findRoles(imdbId, name, type)
        LocalStore.set(CACHE_PREFIX + imdbId, JSONObject().put("at", System.currentTimeMillis()).put("roles", JSONArray(roles.map {
            JSONObject().put("character", it.character).put("original", it.original ?: JSONObject.NULL).put("dubber", it.dubber)
        })).toString())
        roles
    }

    /** The subtitle's text: a link, or a file mpv loaded from disk. */
    suspend fun subtitleText(location: String): String? = withContext(Dispatchers.IO) {
        runCatching {
            if (location.startsWith("http")) client.newCall(Request.Builder().url(location).build()).execute().use { it.body?.string() }
            else java.io.File(location).takeIf { it.length() < 3_000_000 }?.readText()
        }.getOrNull()
    }
}
