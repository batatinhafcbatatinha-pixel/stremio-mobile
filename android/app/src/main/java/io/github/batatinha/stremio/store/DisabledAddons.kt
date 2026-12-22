package io.github.batatinha.stremio.store

import io.github.batatinha.stremio.core.Actions
import io.github.batatinha.stremio.core.Core
import org.json.JSONArray

/**
 * Addons turned off: they stay in the account, but the app asks nothing of
 * them (core/src/app/env.rs). The TV keeps the same list under the same key,
 * so device sync carries it.
 */
object DisabledAddons {
    const val KEY = "addons.disabled"

    fun list(): Set<String> = runCatching {
        val saved = JSONArray(LocalStore.get(KEY) ?: "[]")
        List(saved.length()) { saved.getString(it) }.toSet()
    }.getOrDefault(emptySet())

    fun set(transportUrl: String, disabled: Boolean) {
        val next = if (disabled) list() + transportUrl else list() - transportUrl
        LocalStore.set(KEY, JSONArray(next.toList()).toString())
    }

    /** Tells the core, before it asks the addons for anything. */
    fun apply() = Core.setDisabledAddons(JSONArray(list().toList()).toString())

    /** The list changed, here or on another device: Home asks for its rows again. */
    fun changed() {
        apply()
        Core.send(Actions.unload(), "board")
        Core.send(Actions.loadBoard(), "board")
        Core.send(Actions.loadRange(0, 5), "board")
    }
}
