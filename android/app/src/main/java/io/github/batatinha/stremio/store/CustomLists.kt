package io.github.batatinha.stremio.store

import org.json.JSONArray
import org.json.JSONObject

/**
 * Personal lists, as in the web and TV apps (key "lists.custom", same JSON):
 * favourites, watch again, abandoned. "Abandoned" and "watch again" exclude
 * each other; abandoned titles leave Continue watching and the recommendations.
 */
object CustomLists {
    const val KEY = "lists.custom"
    val LISTS = listOf("favorites", "rewatch", "abandoned")

    data class Entry(val id: String, val type: String, val name: String, val poster: String?, val addedAt: Long)

    fun load(): Map<String, List<Entry>> {
        val root = runCatching { JSONObject(LocalStore.get(KEY) ?: "{}") }.getOrElse { JSONObject() }
        return LISTS.associateWith { list ->
            val array = root.optJSONArray(list) ?: JSONArray()
            (0 until array.length()).mapNotNull { i ->
                val o = array.optJSONObject(i) ?: return@mapNotNull null
                val id = o.optString("id").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                Entry(id, o.optString("type"), o.optString("name"), o.optString("poster").takeIf { it.isNotEmpty() && it != "null" }, o.optLong("addedAt"))
            }
        }
    }

    private fun save(lists: Map<String, List<Entry>>) {
        val root = JSONObject()
        lists.forEach { (list, entries) ->
            root.put(list, JSONArray().apply {
                entries.forEach { e ->
                    put(JSONObject().put("id", e.id).put("type", e.type).put("name", e.name).put("poster", e.poster ?: JSONObject.NULL).put("addedAt", e.addedAt))
                }
            })
        }
        LocalStore.set(KEY, root.toString())
    }

    fun contains(list: String, id: String) = load()[list].orEmpty().any { it.id == id }

    fun toggle(list: String, id: String, type: String, name: String, poster: String?) {
        val lists = load().toMutableMap()
        val current = lists[list].orEmpty()
        if (current.any { it.id == id }) {
            lists[list] = current.filter { it.id != id }
        } else {
            lists[list] = listOf(Entry(id, type, name, poster, System.currentTimeMillis())) + current
            val opposite = when (list) { "abandoned" -> "rewatch"; "rewatch" -> "abandoned"; else -> null }
            if (opposite != null) lists[opposite] = lists[opposite].orEmpty().filter { it.id != id }
        }
        save(lists)
    }

    fun abandonedIds(): Set<String> = load()["abandoned"].orEmpty().map { it.id }.toSet()
}
