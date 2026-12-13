package io.github.batatinha.stremio.store

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

/**
 * The web app's localStorage on the phone: text values under the same keys
 * and in the same JSON ("lists.custom", "skip.marks", "discover.filters",
 * "stremioExtensions"...), so device sync can move them between the web, the
 * TV and here. [changes] tells which key changed (here or by sync).
 */
object LocalStore {
    private lateinit var prefs: SharedPreferences
    private val changed = MutableSharedFlow<String>(extraBufferCapacity = 64)
    val changes: SharedFlow<String> = changed

    /** Called for every local write (device sync marks the key as changed here). */
    @Volatile var onLocalWrite: ((String) -> Unit)? = null

    fun init(context: Context) {
        if (!::prefs.isInitialized) prefs = context.applicationContext.getSharedPreferences("local_store", Context.MODE_PRIVATE)
    }

    fun get(key: String): String? = if (::prefs.isInitialized) prefs.getString(key, null) else null

    fun set(key: String, value: String?, fromSync: Boolean = false) {
        if (!::prefs.isInitialized) return
        prefs.edit().apply { if (value == null) remove(key) else putString(key, value) }.apply()
        changed.tryEmit(key)
        if (!fromSync) onLocalWrite?.invoke(key)
    }
}
