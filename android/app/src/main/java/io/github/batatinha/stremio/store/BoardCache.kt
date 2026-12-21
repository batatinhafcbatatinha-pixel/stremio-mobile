package io.github.batatinha.stremio.store

import android.content.Context
import io.github.batatinha.stremio.core.CatalogRow
import io.github.batatinha.stremio.core.Catalogs
import io.github.batatinha.stremio.core.Preview
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The Home rows as they were last shown, kept in a file: on the next start
 * they are on screen at once (posters come from Coil's disk cache) while
 * the core asks the addons again, and each row is swapped for the fresh one
 * as it arrives. Not synced (unlike LocalStore): it is only a cache.
 */
object BoardCache {
    private const val FILE = "board-rows.json"
    private const val MAX_ROWS = 12
    private const val MAX_ITEMS = 20

    private fun file(context: Context) = File(context.filesDir, FILE)

    /** The saved rows, or null when there are none (first start, unreadable file). */
    suspend fun load(context: Context): Catalogs? = withContext(Dispatchers.IO) {
        runCatching {
            val rows = JSONArray(file(context).readText())
            Catalogs(List(rows.length()) { i ->
                val row = rows.getJSONObject(i)
                val items = row.getJSONArray("items")
                CatalogRow(
                    row.getString("key"), row.getString("title"), row.getString("type"), "ready",
                    List(items.length()) { j ->
                        val p = items.getJSONObject(j)
                        Preview(
                            p.getString("id"), p.getString("type"), p.getString("name"),
                            if (p.isNull("poster")) null else p.optString("poster"), p.optString("shape", "poster"),
                        )
                    },
                )
            }).takeIf { it.rows.isNotEmpty() }
        }.getOrNull()
    }

    /** Saves the rows that have items (the first [MAX_ROWS], [MAX_ITEMS] each). */
    suspend fun save(context: Context, board: Catalogs) {
        withContext(Dispatchers.IO) { write(context, board) }
    }

    private fun write(context: Context, board: Catalogs) {
        val rows = JSONArray()
        board.rows.filter { it.items.isNotEmpty() }.take(MAX_ROWS).forEach { row ->
            val items = JSONArray()
            row.items.take(MAX_ITEMS).forEach { p ->
                items.put(
                    JSONObject().put("id", p.id).put("type", p.type).put("name", p.name)
                        .put("poster", p.poster ?: JSONObject.NULL).put("shape", p.shape),
                )
            }
            rows.put(JSONObject().put("key", row.key).put("title", row.title).put("type", row.type).put("items", items))
        }
        if (rows.length() == 0) return
        runCatching {
            val target = file(context)
            val temp = File(target.parentFile, "$FILE.tmp")
            temp.writeText(rows.toString())
            temp.renameTo(target)
        }
    }

    /**
     * What Home draws: the live rows, where a row still loading (or not asked
     * for yet) shows its saved items; before the core has any row, the saved
     * ones.
     */
    fun merge(live: List<CatalogRow>, saved: List<CatalogRow>): List<CatalogRow> {
        if (saved.isEmpty()) return live
        if (live.isEmpty()) return saved
        val byKey = saved.associateBy { it.key }
        return live.map { row ->
            if (row.items.isEmpty() && (row.state == "idle" || row.state == "loading")) {
                byKey[row.key]?.let { row.copy(items = it.items) } ?: row
            } else row
        }
    }
}
