package io.github.batatinha.stremio.ui.theater

import android.graphics.Typeface
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb

/**
 * A party member as a toy-like console avatar (big smooth head, small
 * rounded body, tube arms with round fists, simple face, solid hair): the web
 * app's PartyTheater/AvatarFigure.js, same shapes and colors. Seen from
 * behind while watching; turned to the camera with a face when reacting.
 * Drawing box: 200 × 260, head around (100, 98).
 */
internal class Pose(
    val leftArm: Float = 0f,
    val rightArm: Float = 0f,
    val headTurn: Float = 0f,
    val headDrop: Float = 0f,
)

internal const val FIGURE_W = 200f
internal const val FIGURE_H = 260f

/** Draws the figure filling this scope (aspect 200:260). `emote` turns it to the camera; "calm" is a resting face. */
internal fun DrawScope.avatarFigure(look: Map<String, String>, emote: String?, pose: Pose = Pose()) {
    scale(size.width / FIGURE_W, size.height / FIGURE_H, pivot = androidx.compose.ui.geometry.Offset.Zero) {
        Figure(Svg(this), look, emote, pose).draw()
    }
}

private val FACES = mapOf(
    "oval" to "M100 36C135 36 157 62 156 100C155 130 134 158 100 160C66 158 45 130 44 100C43 62 65 36 100 36Z",
    "round" to "M100 38C138 38 159 64 159 100C159 136 134 160 100 160C66 160 41 136 41 100C41 64 62 38 100 38Z",
    "square" to "M100 36C136 36 156 58 156 96C156 120 153 140 141 152C129 160 114 162 100 162C86 162 71 160 59 152C47 140 44 120 44 96C44 58 64 36 100 36Z",
    "heart" to "M100 36C139 36 159 60 157 94C155 124 128 156 100 163C72 156 45 124 43 94C41 60 61 36 100 36Z",
    "long" to "M100 30C134 30 152 56 152 96C152 132 132 164 100 167C68 164 48 132 48 96C48 56 66 30 100 30Z",
)

private class Build(val shoulders: Float, val neck: Float, val arm: Float)

// Small toy body under a big head: half the torso width, neck and arm.
private val BUILDS = mapOf("slim" to Build(38f, 18f, 16f), "medium" to Build(46f, 22f, 18f), "broad" to Build(54f, 26f, 21f))
private val NECKS = mapOf("short" to 8f, "medium" to 0f, "long" to -9f)

private const val BACK_CAP = "M40 100C38 52 64 30 100 30C136 30 162 52 160 100C160 124 152 142 140 152C126 145 74 145 60 152C48 142 40 124 40 100Z"
private const val SPIKY_CAP = "M40 104C40 74 46 58 56 48L48 24L72 38L80 12L98 32L112 8L122 34L146 20L142 46C154 58 160 78 160 104C160 126 152 142 140 152C126 145 74 145 60 152C48 142 40 126 40 104Z"
private const val LONG_BACK = "M36 98C34 50 62 26 100 26C138 26 166 50 164 98C166 150 170 196 176 232C150 246 50 246 24 232C30 196 34 150 36 98Z"
private const val WAVY_BACK = "M36 98C34 50 62 26 100 26C138 26 166 50 164 98C172 130 160 152 170 180C180 205 166 220 176 238C150 250 50 250 24 238C34 220 20 205 30 180C40 152 28 130 36 98Z"
private const val BOB_BACK = "M34 100C32 50 62 26 100 26C138 26 168 50 166 100C168 128 166 150 160 162C130 170 70 170 40 162C34 150 32 128 34 100Z"
private val CURLS = listOf(56 to 60, 74 to 42, 100 to 34, 126 to 42, 144 to 60, 156 to 82, 44 to 82, 40 to 106, 160 to 106, 46 to 130, 154 to 130, 62 to 148, 84 to 154, 116 to 154, 138 to 148, 72 to 70, 100 to 62, 128 to 70, 80 to 98, 120 to 98, 100 to 92, 76 to 124, 124 to 124, 100 to 124)
private val AFRO_TEXTURE = listOf(60 to 40, 100 to 24, 140 to 40, 44 to 80, 156 to 80, 50 to 124, 150 to 124, 80 to 60, 120 to 60, 100 to 96, 76 to 108, 124 to 108, 100 to 140)

private const val BACK_STRANDS = "M100 40C92 70 86 108 84 142M100 40C108 70 114 108 116 142M100 40C78 58 60 88 54 122M100 40C122 58 140 88 146 122M100 40C88 62 74 100 70 146M100 40C112 62 126 100 130 146"
private const val LONG_STRANDS = "M100 34C90 80 86 160 84 236M100 34C110 80 114 160 116 236M100 34C74 60 56 130 50 232M100 34C126 60 144 130 150 232M100 34C82 76 68 160 66 236M100 34C118 76 132 160 134 236"
private const val MOHAWK_BACK = "M86 22Q100 6 114 22L113 150Q100 156 87 150Z"

private const val SWEPT_FRINGE = "M40 104C34 50 64 26 100 26C138 26 168 52 160 104C156 82 144 68 128 62C116 76 90 84 62 76C52 84 44 94 40 104Z"
private const val SHORT_FRINGE = "M41 102C38 52 64 28 100 28C136 28 162 52 159 102C154 80 142 66 120 62Q100 70 80 62C58 66 46 80 41 102Z"
private const val PULLED_BACK = "M42 98C40 54 66 30 100 30C134 30 160 54 158 98C150 70 128 56 100 56C72 56 50 70 42 98Z"
private const val SPIKY_FRINGE = "M40 104C40 74 46 58 56 48L48 24L72 38L80 12L98 32L112 8L122 34L146 20L142 46C154 58 160 78 160 104C152 80 136 66 116 64C100 74 80 72 64 66C52 76 44 90 40 104Z"
private const val CENTER_PART = "M38 108C34 52 64 28 100 28C136 28 166 52 162 108C156 80 140 62 106 56C104 50 100 44 100 44C98 50 96 54 94 56C60 62 44 80 38 108Z"
private const val SIDE_PANELS = "M38 100C34 150 30 196 26 232L58 232C54 190 54 140 56 104ZM162 100C166 150 170 196 174 232L142 232C146 190 146 140 144 104Z"

private val LASH_HAIR = setOf("long", "wavy", "bob", "ponytail", "pigtails", "bun", "braids")
private const val MUSTACHE = "M84 132Q92 124 100 129Q108 124 116 132Q108 135 100 132Q92 135 84 132Z"
private const val INK = "#1c1513"
private const val EYE_Y = 106f
private const val CROWN = "M40 92C40 48 66 28 100 28C134 28 160 48 160 92Z"
private val PATTERNED = setOf("tee", "vneck", "sweater", "tank", "hoodie", "jersey")
private val SHORT_SLEEVES = setOf("tee", "vneck", "jersey")

// A rounded barrel with sloped shoulders.
private fun bodyPath(width: Float) =
    "M${96 - width} 262C${96 - width} 214 ${96 - width} 184 ${100 - width * 0.55f} 173Q100 164 ${100 + width * 0.55f} 173C${104 + width} 184 ${104 + width} 214 ${104 + width} 262Z"

private fun clothPaint(color: String) = Linear(
    listOf(0f to hex(dark(color, 0.22)), 0.32f to hex(light(color, 0.14)), 0.62f to hex(color), 1f to hex(dark(color, 0.28))),
)

private class Figure(val s: Svg, val look: Map<String, String>, val emote: String?, val pose: Pose) {
    val turned = emote != null
    fun l(key: String) = look.getValue(key)
    val skin = l("skin")
    val hair = l("hair")
    val shirt = l("shirt")
    // Second clothing color; when it equals the first, a lighter or darker shade.
    val accent = if (l("accent") == shirt) (if (brightness(shirt) > 0.5) dark(shirt, 0.4) else light(shirt, 0.45)) else l("accent")
    val build = BUILDS[l("build")] ?: BUILDS.getValue("medium")
    // The head sits low, chin on the shoulders, as on a toy.
    val lift = (NECKS[l("neck")] ?: 0f) + 10f

    val skinPaint = Radial(listOf(0f to hex(light(skin, 0.2)), 0.55f to hex(skin), 1f to hex(dark(skin, 0.16))), 0.38f, 0.32f, 0.78f)
    val hairPaint = Radial(listOf(0f to hex(light(hair, 0.34)), 0.45f to hex(hair), 1f to hex(dark(hair, 0.3))), 0.4f, 0.22f, 0.85f)
    val clothPaint = clothPaint(shirt)
    val accentPaint = clothPaint(accent)
    val neckPaint = Linear(listOf(0f to hex(dark(skin, 0.38)), 0.6f to hex(dark(skin, 0.1))), vertical = true)
    val blushPaint = Radial(listOf(0f to Color(0x40FF6B7D), 1f to Color(0x00FF6B7D)))

    fun paintOf(name: String) = when (name) {
        "skin" -> skinPaint
        "accent" -> accentPaint
        else -> clothPaint
    }

    fun draw() = with(s) {
        path("M${100 - build.neck / 2} ${140 + lift}H${100 + build.neck / 2}V184Q100 194 ${100 - build.neck / 2} 184Z", neckPaint)
        top()
        val sleeve = when {
            l("top") == "tank" -> "skin"
            l("top") == "varsity" || l("top") == "overalls" || l("pattern") == "raglan" -> "accent"
            else -> "cloth"
        }
        val armX = build.shoulders + build.arm / 2 - 1
        val short = l("top") in SHORT_SLEEVES && sleeve == "cloth"
        arm(-1, 100 - armX, paintOf(sleeve), sleeve == "skin", short, pose.leftArm)
        arm(1, 100 + armX, paintOf(sleeve), sleeve == "skin", short, pose.rightArm)
        translate(0f, lift + pose.headDrop) {
            rotate(pose.headTurn, 100f, 168f) { head() }
        }
    }

    // ---- head ----

    fun head() = with(s) {
        if (turned) hairBehind()
        ellipse(45f, 110f, 9f, 13f, skinPaint)
        ellipse(155f, 110f, 9f, 13f, skinPaint)
        line("M43 104Q39 110 45 116M157 104Q161 110 155 116", dark(skin, 0.22), 2f, round = true)
        path(FACES[l("face")] ?: FACES.getValue("oval"), skinPaint)
        if (turned) {
            ellipse(70f, 130f, 14f, 9f, blushPaint)
            ellipse(130f, 130f, 14f, 9f, blushPaint)
            facialHair()
            eye(78f, -1)
            eye(122f, 1)
            brows()
            nose()
            mouth()
            if (emote == "sad") {
                path("M124 118Q118 130 124 134Q130 130 124 118Z", "#8fd3ff")
                line("M124 118Q118 130 124 134Q130 130 124 118Z", "#4aa3e0", 1f)
            }
            glasses()
            hairFront()
        } else {
            hairBack()
            if (l("glasses") != "none") line("M34 100L54 102M166 100L146 102", "#1b1b1b", 3.5f, round = true)
        }
        earrings()
        hat()
        // Light from the screen catching the top of the head.
        line("M64 48Q100 26 136 48", "#ffffff", 6f, 0.16f, round = true)
    }

    // Solid, sculpted hair: only faint grooves, like a molded toy, no strands.
    fun strands(d: String, strand: String) = with(s) {
        line(d, strand, 3f, 0.14f, round = true)
    }

    fun curls(list: List<Pair<Int, Int>>, strand: String) = with(s) {
        list.forEach { (x, y) ->
            circle(x.toFloat(), y.toFloat(), 17f, hairPaint)
            ring(x.toFloat(), y.toFloat(), 17f, 17f, strand, 1.5f, 0.15f)
        }
    }

    fun hairBack() = with(s) {
        val strand = dark(hair, 0.4)
        when (l("hairStyle")) {
            "long" -> { path(LONG_BACK, hairPaint); strands(LONG_STRANDS, strand) }
            "wavy" -> { path(WAVY_BACK, hairPaint); strands("M100 34C88 90 100 150 84 236M100 34C112 90 100 150 116 236M100 34C70 70 70 150 52 232M100 34C130 70 130 150 148 232", strand) }
            "bob" -> { path(BOB_BACK, hairPaint); strands("M100 34C94 80 92 130 92 162M100 34C106 80 108 130 108 162M100 34C76 60 62 110 60 160M100 34C124 60 138 110 140 160", strand) }
            "spiky" -> { path(SPIKY_CAP, hairPaint); strands(BACK_STRANDS, strand) }
            "curly" -> { ellipse(100f, 96f, 58f, 62f, hairPaint); curls(CURLS, strand) }
            "afro" -> {
                circle(100f, 86f, 72f, hairPaint)
                AFRO_TEXTURE.forEach { (x, y) -> ring(x.toFloat(), y.toFloat(), 14f, 14f, strand, 2f, 0.12f) }
            }
            "buzz" -> path(BACK_CAP, hairPaint, 0.6f)
            "bald" -> line("M66 52Q100 34 134 52", "#ffffff", 5f, 0.3f, round = true)
            "mohawk" -> { path(BACK_CAP, hairPaint, 0.3f); path(MOHAWK_BACK, hairPaint); strands("M100 20V148M93 24V146M107 24V146", strand) }
            "ponytail" -> {
                path("M86 140C70 178 78 222 100 244C122 222 130 178 114 140Z", hairPaint)
                strands("M100 146C94 176 94 210 100 238M100 146C106 176 106 210 100 238", strand)
                path(BACK_CAP, hairPaint)
                strands(BACK_STRANDS, strand)
                rect(88f, 136f, 24f, 11f, 5.5f, "#c8324a")
            }
            "braids" -> {
                listOf(150, 166, 182, 198, 214, 230).forEachIndexed { index, y ->
                    val cx = 100f + if (index % 2 == 1) 2f else -2f
                    ellipse(cx, y.toFloat(), 13f - index, 10f, hairPaint)
                    ring(cx, y.toFloat(), 13f - index, 10f, strand, 1f, 0.18f)
                }
                path(BACK_CAP, hairPaint)
                line("M100 32V146M80 36C82 80 86 120 90 146M120 36C118 80 114 120 110 146M62 50C66 90 74 124 82 148M138 50C134 90 126 124 118 148", strand, 2.4f, 0.18f)
            }
            "pigtails" -> {
                path(BACK_CAP, hairPaint)
                line("M100 32V146", strand, 2f, 0.18f)
                strands(BACK_STRANDS, strand)
                circle(38f, 78f, 24f, hairPaint)
                circle(162f, 78f, 24f, hairPaint)
                circle(50f, 92f, 6f, "#e0a020")
                circle(150f, 92f, 6f, "#e0a020")
            }
            "bun" -> {
                path(BACK_CAP, hairPaint)
                strands(BACK_STRANDS, strand)
                circle(100f, 36f, 27f, hairPaint)
                line("M84 30C92 18 110 18 116 30M80 42C92 52 110 52 120 40", strand, 2.2f, 0.18f)
            }
            else -> { path(BACK_CAP, hairPaint); strands(BACK_STRANDS, strand) }
        }
    }

    fun hairBehind() = with(s) {
        when (l("hairStyle")) {
            "long" -> path(LONG_BACK, hairPaint)
            "wavy" -> path(WAVY_BACK, hairPaint)
            "bob" -> path(BOB_BACK, hairPaint)
            "afro" -> circle(100f, 86f, 72f, hairPaint)
            "curly" -> ellipse(100f, 92f, 62f, 60f, hairPaint)
            else -> {}
        }
    }

    fun hairFront() = with(s) {
        val strand = dark(hair, 0.35)
        fun lines(d: String) = line(d, strand, 2f, 0.18f, round = true)
        when (l("hairStyle")) {
            "long" -> { path(SIDE_PANELS, hairPaint); path(CENTER_PART, hairPaint); lines("M100 46C80 56 60 74 50 100M100 46C120 56 140 74 150 100") }
            "wavy" -> {
                path("M38 100C30 130 44 150 34 178C26 200 40 216 30 234L60 234C66 214 52 200 60 178C66 154 52 130 56 104ZM162 100C170 130 156 150 166 178C174 200 160 216 170 234L140 234C134 214 148 200 140 178C134 154 148 130 144 104Z", hairPaint)
                path(CENTER_PART, hairPaint)
            }
            "bob" -> {
                path("M38 96C36 124 38 146 44 162L64 160C56 140 54 118 56 100ZM162 96C164 124 162 146 156 162L136 160C144 140 146 118 144 100Z", hairPaint)
                path("M38 104C36 50 64 26 100 26C136 26 164 50 162 104L160 82Q100 72 40 82Z", hairPaint)
                lines("M60 78V40M80 76V32M100 74V28M120 76V32M140 78V40")
            }
            "spiky" -> { path(SPIKY_FRINGE, hairPaint); lines("M80 20C84 40 86 56 84 68M112 14C112 36 110 54 108 68") }
            "curly" -> curls(CURLS.filter { it.second < 75 } + listOf(44 to 92, 156 to 92, 86 to 52, 114 to 52), strand)
            "afro" -> path("M40 100C30 40 70 18 100 18C130 18 170 40 160 100C154 76 132 62 100 62C68 62 46 76 40 100Z", hairPaint)
            "buzz" -> path(PULLED_BACK, hairPaint, 0.6f)
            "bald" -> line("M70 50Q100 36 130 50", "#ffffff", 5f, 0.3f, round = true)
            "mohawk" -> { path(PULLED_BACK, hairPaint, 0.3f); path("M86 50L80 12Q100 -4 120 12L114 50Q100 44 86 50Z", hairPaint); lines("M100 4V46") }
            "pigtails" -> { circle(38f, 78f, 24f, hairPaint); circle(162f, 78f, 24f, hairPaint); path(CENTER_PART, hairPaint) }
            "bun" -> { circle(100f, 30f, 27f, hairPaint); path(PULLED_BACK, hairPaint); lines("M100 34C84 40 66 54 56 76M100 34C116 40 134 54 144 76") }
            "ponytail", "braids" -> { path(PULLED_BACK, hairPaint); lines("M100 34V56M84 36C76 44 66 56 58 74M116 36C124 44 134 56 142 74") }
            "short" -> { path(SHORT_FRINGE, hairPaint); lines("M70 40C76 50 80 58 80 64M100 32V68M130 40C124 50 120 58 120 64") }
            else -> { path(SWEPT_FRINGE, hairPaint); lines("M128 64C118 50 98 40 70 42M120 70C108 58 90 52 66 56") }
        }
    }

    // ---- face ----

    // Simple toy-avatar features: wide outlined eyes, short brows, a tiny
    // nose and a small mouth, all in the middle of a big face.

    fun eye(x: Float, side: Int) = with(s) {
        val lashes = l("hairStyle") in LASH_HAIR || l("earrings") != "none"
        val y = EYE_Y
        if (emote == "funny" || emote == "clap") {
            line("M${x - 9} ${y + 2}Q$x ${y - 8} ${x + 9} ${y + 2}", INK, 3.6f, round = true)
            return@with
        }
        if (emote == "love") {
            val heart = "M$x ${y + 9}l-10-10a6 6 0 0 1 10-8a6 6 0 0 1 10 8z"
            path(heart, "#e8344e")
            line(heart, "#a3122b", 1.5f)
            return@with
        }
        val wide = emote == "wow" || emote == "scared"
        val narrow = l("eyeShape") == "narrow" && !wide
        val rx = if (narrow) 10f else 8.5f
        val ry = when {
            wide -> 12f
            narrow -> 5.5f
            l("eyeShape") == "round" -> 10.5f
            else -> 8.5f
        }
        val iris = if (emote == "scared") 3.5f else minOf(rx, ry) * 0.8f
        val lid = when (emote) { "bored" -> y - 1; "sad" -> y - ry * 0.45f; else -> null }
        val droop = if (emote == "sad") side * 2f else 0f
        val tilt = if (l("eyeShape") == "almond" && !wide) side * -8f else 0f
        rotate(tilt, x, y) {
            ellipse(x, y, rx, ry, "#ffffff")
            circle(x, y + 0.5f, iris, l("eyes"))
            circle(x, y + 0.5f, iris * 0.5f, "#0f0a08")
            circle(x - iris * 0.35f, y - iris * 0.4f, iris * 0.32f, "#ffffff")
            ring(x, y, rx, ry, INK, 1.6f)
            if (lid != null) {
                path("M${x - rx - 2} ${lid - droop}L${x + rx + 2} ${lid + droop}V${y - ry - 3}H${x - rx - 2}Z", skin)
                line("M${x - rx - 1} ${lid - droop}L${x + rx + 1} ${lid + droop}", INK, 2.6f, round = true)
            } else {
                line("M${x - rx - 0.5f} ${y}A${rx + 0.5f} ${ry + 0.5f} 0 0 1 ${x + rx + 0.5f} $y", INK, 3.2f, round = true)
            }
            if (lashes) line("M${x + side * rx} ${y - ry * 0.35f}l${side * 5} -4", INK, 2.4f, round = true)
        }
    }

    fun brows() = with(s) {
        val width = when (l("brows")) { "thick" -> 6.5f; "thin" -> 2.6f; "arched" -> 4f; else -> 4.5f }
        val rest = if (l("brows") == "arched") "M69 91Q77 81 88 86M112 86Q123 81 131 91" else "M70 89Q79 85 88 87M112 87Q121 85 130 89"
        val shape = when (emote) {
            "angry" -> "M70 84L88 92M130 84L112 92"
            "sad" -> "M70 91L88 84M130 91L112 84"
            "scared" -> "M70 85Q79 78 88 83M112 83Q121 78 130 85"
            "wow" -> "M70 81Q79 74 88 79M112 79Q121 74 130 81"
            else -> rest
        }
        val color = if (l("hairStyle") == "bald") dark(skin, 0.55) else dark(hair, 0.25)
        line(shape, color, width, round = true)
    }

    fun nose() = with(s) {
        val shadow = dark(skin, 0.32)
        when (l("nose")) {
            "round" -> {
                ellipse(100f, 121f, 7f, 6f, dark(skin, 0.1))
                line("M94 124Q100 128 106 124", shadow, 2.2f, round = true)
            }
            "pointed" -> stroke(svgPath("M101 110L104 122Q100 125 97 123"), Solid(hex(shadow)), 2.4f, cap = androidx.compose.ui.graphics.StrokeCap.Round, join = StrokeJoin.Round)
            "wide" -> line("M92 122Q95 118 98 121M108 122Q105 118 102 121M93 124Q100 128 107 124", shadow, 2.2f, round = true)
            else -> {
                ellipse(100f, 121f, 5f, 4f, dark(skin, 0.08))
                line("M96 123Q100 126 104 123", shadow, 2.2f, round = true)
            }
        }
    }

    fun mouth() = with(s) {
        when (emote) {
            "funny", "clap" -> {
                path("M86 134Q100 136 114 134Q112 152 100 153Q88 152 86 134Z", "#5c1a20")
                path("M87 135Q100 137 113 135L112 140Q100 141 88 140Z", "#ffffff")
                ellipse(100f, 148f, 7f, 4f, "#e06a74")
            }
            "love" -> line("M89 136Q100 145 111 136", "#7a2a2e", 3.2f, round = true)
            "wow" -> ellipse(100f, 141f, 6f, 8f, "#5c1a20")
            "scared" -> {
                path("M88 136H112V144H88Z", "#ffffff")
                stroke(svgPath("M88 136H112V144H88Z"), Solid(hex("#5c1a20")), 2.6f, join = StrokeJoin.Round)
                line("M94 136V144M100 136V144M106 136V144", "#9a9a9a", 1.3f)
            }
            "sad", "angry" -> line("M89 144Q100 135 111 144", "#7a2a2e", 3.2f, round = true)
            "bored" -> line("M92 140H108", "#7a2a2e", 3.2f, round = true)
            else -> when (l("mouth")) {
                "full" -> {
                    path("M88 137Q95 132 100 135Q105 132 112 137Q100 140 88 137Z", "#b04a55")
                    path("M88 137Q100 149 112 137Q100 142 88 137Z", "#cc6470")
                    line("M89 137Q100 141 111 137", "#5e1d24", 1.8f, round = true)
                }
                "thin" -> line("M90 138Q100 143 110 137", "#6e2228", 2.6f, round = true)
                else -> {
                    path("M89 136Q100 145 111 136Q100 140 89 136Z", "#c4545e")
                    line("M89 136Q100 141 111 136", "#5e1d24", 2.2f, round = true)
                }
            }
        }
    }

    fun facialHair() = with(s) {
        val fill = dark(hair, 0.1)
        when (l("facialHair")) {
            "stubble" -> path("M50 116C54 146 76 162 100 164C124 162 146 146 150 116C142 140 122 152 100 152C78 152 58 140 50 116ZM82 136Q100 128 118 136Q100 140 82 136Z", fill, 0.28f)
            "mustache" -> path(MUSTACHE, fill)
            "goatee" -> { path(MUSTACHE, fill); path("M90 148Q100 164 110 148Q100 153 90 148Z", fill) }
            "beard" -> { path("M46 108C48 140 72 168 100 170C128 168 152 140 154 108C150 128 136 146 120 150Q100 156 80 150C64 146 50 128 46 108Z", fill); path(MUSTACHE, fill) }
            else -> {}
        }
    }

    fun glasses() = with(s) {
        when (l("glasses")) {
            "round" -> {
                ring(78f, 104f, 15f, 15f, "#3a2a1a", 3f)
                ring(122f, 104f, 15f, 15f, "#3a2a1a", 3f)
                line("M93 102Q100 97 107 102M63 100L46 98M137 100L154 98", "#3a2a1a", 3f)
            }
            "sun" -> {
                path("M60 92H96Q98 116 80 118Q62 116 60 92ZM104 92H140Q138 116 120 118Q102 116 104 92Z", "#111111", 0.92f)
                line("M66 98L74 96M110 98L118 96", "#ffffff", 3f, 0.5f, round = true)
                line("M60 92H140M60 94L46 96M140 94L154 96", "#111111", 3.5f)
            }
            "square" -> {
                stroke(rectPath(62f, 92f, 32f, 26f, 7f), Solid(hex("#1b1b1b")), 3.5f)
                stroke(rectPath(106f, 92f, 32f, 26f, 7f), Solid(hex("#1b1b1b")), 3.5f)
                line("M94 102Q100 98 106 102M62 100L46 98M138 100L154 98", "#1b1b1b", 3.5f)
            }
            else -> {}
        }
    }

    fun earrings() = with(s) {
        when (l("earrings")) {
            "studs" -> { circle(44f, 124f, 3.5f, "#f0cd5c"); circle(156f, 124f, 3.5f, "#f0cd5c") }
            "hoops" -> { ring(44f, 132f, 8f, 8f, "#e6c04f", 2.6f); ring(156f, 132f, 8f, 8f, "#e6c04f", 2.6f) }
            else -> {}
        }
    }

    fun hat() = with(s) {
        val color = accent
        fun capFront() {
            path(CROWN, color)
            line("M100 30V90", "#000000", 2f, 0.2f)
            path("M34 92Q100 74 166 92Q168 106 100 104Q32 106 34 92Z", dark(color, 0.25))
        }
        fun capBack() {
            path(CROWN, color)
            line("M100 30V78", "#000000", 2f, 0.2f)
            path("M86 92Q100 72 114 92Z", dark(color, 0.55))
            line("M84 88H116", dark(color, 0.3), 4f)
        }
        when (l("hat")) {
            "beanie" -> {
                path(CROWN, light(color, 0.1))
                path("M38 84H162V100Q100 108 38 100Z", dark(color, 0.15))
                line("M60 86V100M76 86V102M92 86V104M108 86V104M124 86V102M140 86V100", "#000000", 2f, 0.2f)
                circle(100f, 26f, 10f, "#f2f2f2")
            }
            "cap" -> if (turned) capFront() else capBack()
            "backcap" -> if (turned) capBack() else capFront()
            "headband" -> path("M40 82Q100 62 160 82L160 96Q100 76 40 96Z", color)
            "headphones" -> {
                line("M38 104C34 40 70 18 100 18C130 18 166 40 162 104", "#262626", 8f)
                ellipse(40f, 110f, 12f, 20f, "#2a2a2a"); ring(40f, 110f, 12f, 20f, color, 3f)
                ellipse(160f, 110f, 12f, 20f, "#2a2a2a"); ring(160f, 110f, 12f, 20f, color, 3f)
            }
            else -> {}
        }
    }

    // ---- clothes ----

    fun top() = with(s) {
        val width = build.shoulders
        if (l("top") == "tank") {
            path(bodyPath(width), skinPaint)
            val neckline = if (turned) "Q100 214" else "Q100 196"
            path("M${116 - width} 262V196Q${118 - width} 184 ${128 - width} 186$neckline ${72 + width} 186Q${82 + width} 184 ${84 + width} 196V262Z", clothPaint)
        } else {
            path(bodyPath(width), if (l("top") == "overalls") accentPaint else clothPaint)
        }
        if (l("top") in PATTERNED) {
            if (l("pattern") == "stripes") clip(bodyPath(width)) { line("M10 214H190M10 236H190M10 258H190", accent, 9f, 0.9f) }
            else if (l("pattern") == "logo" && turned) {
                circle(128f, 214f, 11f, accent)
                path("M128 206l2.4 5l5.4 0.6l-4 3.8l1 5.4l-4.8-2.6l-4.8 2.6l1-5.4l-4-3.8l5.4-0.6z", shirt)
            }
        }
        topDetails()
    }

    fun topDetails() = with(s) {
        val width = build.shoulders
        val shade = dark(shirt, 0.35)
        fun crew() = line("M80 183Q100 194 120 183", if (l("pattern") == "raglan") accent else shade, 5f)
        when (l("top")) {
            "vneck" -> if (turned) {
                path("M82 180L100 208L118 180", neckPaint)
                stroke(svgPath("M82 180L100 208L118 180"), Solid(hex(shade)), 3f, join = StrokeJoin.Round)
            } else crew()
            "hoodie" -> if (turned) {
                line("M70 182Q100 214 130 182", shade, 5f)
                line("M90 200V232M110 200V232", light(accent, 0.3), 3f, round = true)
                path("M70 236Q100 232 130 236V258Q100 254 70 258Z", shade, 0.35f)
            } else {
                path("M54 198C52 170 74 158 100 158C126 158 148 170 146 198C134 218 66 218 54 198Z", shade)
                path("M62 194C64 174 80 166 100 166C120 166 136 174 138 194C126 208 74 208 62 194Z", clothPaint, 0.9f)
                line("M70 196C84 206 116 206 130 196", "#000000", 3f, 0.25f)
            }
            "zip" -> {
                path("M78 174L82 192Q100 198 118 192L122 174Q100 182 78 174Z", shade)
                if (turned) line("M100 194V262", "#d8d8d8", 3f)
                line("M${100 - width + 14} 212V262M${100 + width - 14} 212V262", accent, 5f)
            }
            "leather" -> if (turned) {
                path("M84 180L100 262L116 180Q100 190 84 180Z", "#f0f0f0")
                path("M80 178L96 222L86 230ZM120 178L104 222L114 230Z", shade)
                line("M110 200L96 262", "#cfcfcf", 2.5f)
                line("M56 214Q66 206 78 210M144 214Q134 206 122 210", "#ffffff", 3f, 0.25f)
            } else {
                path("M72 178Q100 194 128 178L132 192Q100 208 68 192Z", shade)
                line("M60 220Q100 212 140 220", "#ffffff", 4f, 0.18f)
            }
            "shirt" -> if (turned) {
                path("M80 178L90 200L100 186ZM120 178L110 200L100 186Z", light(shirt, 0.3))
                line("M80 178L90 200L100 186ZM120 178L110 200L100 186Z", shade, 1.5f)
                line("M100 188V262", shade, 1.5f)
                listOf(204f, 222f, 240f, 258f).forEach { circle(100f, it, 2.5f, light(shirt, 0.5)) }
            } else {
                path("M76 178Q100 192 124 178L126 188Q100 200 74 188Z", light(shirt, 0.25))
                line("M76 178Q100 192 124 178L126 188Q100 200 74 188Z", shade, 1.5f)
            }
            "sweater" -> {
                line("M78 182Q100 198 122 182", shade, 9f)
                clip(bodyPath(width)) { line("M50 214V262M70 206V262M90 202V262M110 202V262M130 206V262M150 214V262", "#000000", 3f, 0.1f) }
                line("M${98 - width} 252H${102 + width}", shade, 7f)
            }
            "turtleneck" -> {
                rect(100 - build.neck / 2 - 5, 150f, build.neck + 10, 42f, 12f, clothPaint)
                val a = 100 - build.neck / 2
                val b = 100 + build.neck / 2
                line("M$a 160H${b}M$a 170H${b}M$a 180H$b", "#000000", 2f, 0.15f)
            }
            "blouse" -> {
                val d = "M84 180Q74 198 98 196Q100 188 100 184ZM116 180Q126 198 102 196Q100 188 100 184Z"
                path(d, light(accent, 0.5))
                line(d, dark(accent, 0.2), 1.5f)
                if (turned) line("M100 196V262", shade, 1.5f, 0.6f)
            }
            "varsity" -> {
                line("M78 182Q100 196 122 182", accent, 8f)
                line("M78 182Q100 196 122 182", shirt, 2.5f)
                if (turned) {
                    circle(128f, 214f, 13f, accent)
                    path("M128 205l2.6 5.4l5.8 0.7l-4.3 4l1.1 5.8l-5.2-2.8l-5.2 2.8l1.1-5.8l-4.3-4l5.8-0.7z", shirt)
                } else line("M${98 - width} 254H${102 + width}", accent, 6f)
            }
            "jersey" -> {
                line("M80 182L100 200L120 182", accent, 5f)
                val number = (look.values.joinToString("").sumOf { it.code } % 98) + 1
                val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    color = hex(accent).toArgb()
                    textAlign = android.graphics.Paint.Align.CENTER
                    textSize = if (turned) 22f else 44f
                    typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                }
                scope.drawContext.canvas.nativeCanvas.drawText(number.toString(), 100f, if (turned) 228f else 248f, paint)
            }
            "overalls" -> if (turned) {
                path("M70 212H130V262H70Z", clothPaint)
                line("M${100 - width + 26} 186L76 214M${100 + width - 26} 186L124 214", clothPaint, 11f, round = true)
                circle(77f, 216f, 3.5f, "#e0c050")
                circle(123f, 216f, 3.5f, "#e0c050")
                line("M88 228H112V244H88Z", shade, 2f)
            } else line("M${100 - width + 26} 186L128 262M${100 + width - 26} 186L72 262", clothPaint, 11f, round = true)
            else -> crew()
        }
    }

    // A plain tube with a round fist, like a toy's.
    fun arm(side: Int, x: Float, sleeve: Paint, bare: Boolean, short: Boolean, angle: Float) = with(s) {
        rotate(angle, x, 182f) {
            rect(x - build.arm / 2, 174f, build.arm, 72f, build.arm / 2, if (bare || short) skinPaint else sleeve)
            if (short) rect(x - build.arm / 2 - 1, 174f, build.arm + 2, 34f, (build.arm + 2) / 2, sleeve)
            circle(x, 248f, build.arm * 0.62f, skinPaint)
            circle(x - side * 2, 244f, build.arm * 0.2f, "#ffffff", 0.25f)
        }
    }
}
