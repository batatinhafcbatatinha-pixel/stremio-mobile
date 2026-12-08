package io.github.batatinha.stremio.player

import android.content.Context

/**
 * Party avatars, the web app's PartyTheater/avatarModel.js: every part a
 * person can choose, a default from the name, and a short "look code" that
 * travels with the party so every screen (TV, PC, phone) draws the same
 * avatar. Same hash, same weights, same code: keep it in step with the web.
 */
object Avatar {
    class Part(val key: String, val options: List<String>? = null, val colors: String? = null)

    val COLORS = mapOf(
        "skin" to listOf("#f9e0cc", "#f5d2b8", "#eec09c", "#e8b48f", "#d9a077", "#cf9670", "#b47b55", "#a8704d", "#8a5a3c", "#7c4f35", "#5a3726", "#3e261a"),
        "hair" to listOf("#161616", "#2a1c13", "#3c2414", "#4a2e1b", "#7b4a26", "#93401f", "#b8803f", "#e0c07e", "#f1e3c2", "#8d9196", "#d9d9d9", "#d0457f", "#3f6fd8", "#2fa66a", "#7a4fd0"),
        "eyes" to listOf("#2b1a10", "#4a2c1a", "#6b4a22", "#7a6a2a", "#3f6f9a", "#4f7a45", "#6b7a86"),
        "cloth" to listOf("#1f1f22", "#3d4147", "#8d9196", "#e6e2da", "#20304f", "#3a5f9e", "#2f7f8c", "#3b7d58", "#6c7a2c", "#c08a2a", "#d4682a", "#a33b3b", "#7a1f2e", "#d46a8c", "#5d4a8f", "#6b4a33"),
    )

    /** Every part, in look-code order. */
    val PARTS = listOf(
        Part("face", listOf("oval", "round", "square", "heart", "long")),
        Part("skin", colors = "skin"),
        Part("build", listOf("slim", "medium", "broad")),
        Part("neck", listOf("short", "medium", "long")),
        Part("hairStyle", listOf("short", "swept", "spiky", "curly", "afro", "buzz", "bald", "mohawk", "bob", "long", "wavy", "ponytail", "pigtails", "bun", "braids")),
        Part("hair", colors = "hair"),
        Part("eyeShape", listOf("almond", "round", "narrow")),
        Part("eyes", colors = "eyes"),
        Part("brows", listOf("soft", "thick", "thin", "arched")),
        Part("nose", listOf("button", "round", "pointed", "wide")),
        Part("mouth", listOf("soft", "full", "thin")),
        Part("facialHair", listOf("none", "stubble", "mustache", "goatee", "beard")),
        Part("top", listOf("tee", "vneck", "hoodie", "zip", "leather", "shirt", "sweater", "turtleneck", "tank", "blouse", "varsity", "overalls", "jersey")),
        Part("pattern", listOf("plain", "stripes", "raglan", "logo")),
        Part("shirt", colors = "cloth"),
        Part("accent", colors = "cloth"),
        Part("glasses", listOf("none", "round", "square", "sun")),
        Part("hat", listOf("none", "beanie", "cap", "backcap", "headband", "headphones")),
        Part("earrings", listOf("none", "studs", "hoops")),
    )

    fun choices(part: Part): List<String> = part.colors?.let { COLORS.getValue(it) } ?: part.options!!

    // Defaults lean to everyday looks; rarer parts still show up now and then.
    private val WEIGHTS = mapOf(
        "hair" to intArrayOf(6, 6, 5, 5, 4, 3, 3, 3, 1, 2, 1, 1, 1, 1, 1),
        "facialHair" to intArrayOf(10, 2, 1, 1, 2),
        "glasses" to intArrayOf(10, 2, 2, 1),
        "hat" to intArrayOf(12, 2, 1, 1, 1, 1),
        "earrings" to intArrayOf(6, 2, 1),
        "pattern" to intArrayOf(6, 2, 2, 1),
    )

    /** Stable number from a name (JS: value * 31 + code point, unsigned 32 bits). */
    private fun hash(text: String): Long {
        var value = 0L
        text.codePoints().forEach { value = (value * 31 + it) and 0xffffffffL }
        return value
    }

    /** A different, well-mixed number per part of the same name (Math.imul arithmetic). */
    private fun mixed(value: Long, salt: Int): Long {
        var r = value.toInt() xor ((salt + 1) * 0x9e3779b1.toInt())
        r = (r xor (r ushr 16)) * 0x45d9f3b
        r = (r xor (r ushr 16)) * 0x45d9f3b
        return (r xor (r ushr 16)).toLong() and 0xffffffffL
    }

    private fun weighted(number: Long, weights: IntArray): Int {
        var rest = number % weights.sum()
        return weights.indexOfFirst { rest -= it; rest < 0 }
    }

    fun defaultIndexes(name: String): List<Int> {
        val value = hash(name)
        return PARTS.mapIndexed { salt, part ->
            val number = mixed(value, salt)
            WEIGHTS[part.key]?.let { weighted(number, it) } ?: (number % choices(part).size).toInt()
        }
    }

    /** Look code: one base-36 digit per part. */
    fun encode(indexes: List<Int>): String = indexes.joinToString("") { it.toString(36) }

    /** Unknown or bad digits fall back to the name's default, so older and newer apps understand each other. */
    fun decode(code: String?, name: String): List<Int> {
        val fallback = defaultIndexes(name)
        val text = code.orEmpty()
        return PARTS.mapIndexed { position, part ->
            val index = text.getOrNull(position)?.digitToIntOrNull(36)
            if (index != null && index < choices(part).size) index else fallback[position]
        }
    }

    fun look(indexes: List<Int>): Map<String, String> = PARTS.mapIndexed { i, part -> part.key to choices(part)[indexes[i]] }.toMap()

    fun look(name: String, code: String?): Map<String, String> = look(decode(code, name))

    fun random(): List<Int> = PARTS.map { choices(it).indices.random() }

    // This person's chosen look, kept on the device.
    private fun prefs(context: Context) = context.getSharedPreferences("party", Context.MODE_PRIVATE)

    fun saved(context: Context): String? =
        prefs(context).getString("avatar", null)?.takeIf { Regex("^[0-9a-z]{1,40}$").matches(it) }

    fun save(context: Context, code: String) = prefs(context).edit().putString("avatar", code).apply()

    /** The theater is an option of the watch party, off by default (as on the web). */
    fun theater(context: Context): Boolean = prefs(context).getBoolean("theater", false)

    fun setTheater(context: Context, on: Boolean) = prefs(context).edit().putBoolean("theater", on).apply()
}
