package io.github.batatinha.stremio.ui.theater

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import io.github.batatinha.stremio.R
import io.github.batatinha.stremio.player.Avatar
import io.github.batatinha.stremio.player.WatchParty
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The watch party as a movie theater, Xbox 360 party style: the web app's
 * PartyTheater (src/routes/Player/PartyTheater), same art and rules. The
 * film on a screen between velvet curtains, the party seen from behind in
 * two staggered rows of seats, reactions turning the avatar to the camera.
 */

val STAGE_COLOR = Color(0xFF070304)
private val CURTAIN = Color(0xFF8E0B1D)
private const val SEAT = "#a5122a"
private val SELECT = Color(0xFF6CBB2A)
private const val SEATS = 8

/** Where the film goes, as the web's `.player-container.theater .video-layer`. */
fun theaterScreen(size: Size, portrait: Boolean, density: Float): Rect = if (portrait) {
    val height = size.width * 0.506f
    val top = max(size.height * 0.13f, size.height * 0.64f - height - 32f * density)
    Rect(size.width * 0.05f, top, size.width * 0.95f, top + height)
} else {
    Rect(size.width * 0.155f, size.height * 0.07f, size.width * 0.845f, size.height * 0.69f)
}

/** Behind the film: the stage and the screen's black matte. */
@Composable
fun TheaterStage(portrait: Boolean) {
    Canvas(Modifier.fillMaxSize()) {
        drawRect(STAGE_COLOR)
        val screen = theaterScreen(size, portrait, density)
        val matte = size.width * 0.006f
        // Faint light around the screen, then the matte.
        drawRect(
            Brush.radialGradient(listOf(Color(0x12A0B4FF), Color.Transparent), screen.center, screen.width * 0.62f),
            screen.topLeft - Offset(screen.width * 0.1f, screen.height * 0.1f), Size(screen.width * 1.2f, screen.height * 1.2f),
        )
        drawRect(Color(0x0DFFFFFF), screen.topLeft - Offset(matte * 1.2f, matte * 1.2f), Size(screen.width + matte * 2.4f, screen.height + matte * 2.4f))
        drawRect(Color(0xFF050505), screen.topLeft - Offset(matte, matte), Size(screen.width + matte * 2, screen.height + matte * 2))
        drawRect(Color.Black, screen.topLeft, screen.size)
    }
}

/** Seats from left to right: you in the middle, the others around you in join order. */
private fun seatPeople(people: List<WatchParty.Person>, selfId: Int?): Pair<List<WatchParty.Person?>, Int> {
    val self = people.firstOrNull { it.id == selfId }
    val others = people.filter { it !== self }
    val shown = (if (self != null) listOf(self) + others else others).take(SEATS)
    val row = MutableList<WatchParty.Person?>(SEATS) { null }
    val middle = (SEATS - 1) / 2
    val order = mutableListOf(middle)
    var step = 1
    while (order.size < SEATS) {
        if (middle + step < SEATS) order += middle + step
        if (middle - step >= 0 && order.size < SEATS) order += middle - step
        step++
    }
    shown.forEachIndexed { index, person -> row[order[index]] = person }
    return row to max(0, people.size - shown.size)
}

/** Over the film: curtains, the audience, reactions, and the corner buttons. */
@Composable
fun TheaterOverlay(
    portrait: Boolean,
    people: List<WatchParty.Person>,
    selfId: Int?,
    emotes: List<WatchParty.Emote>,
    ownAvatar: String?,
    showHints: Boolean,
    wheelOpen: Boolean,
    onWheel: (Boolean) -> Unit,
    onEmote: (String) -> Unit,
    onAvatar: () -> Unit,
) {
    val names = stringArrayResource(R.array.party_emote_names)
    val (row, hidden) = remember(people, selfId) { seatPeople(people, selfId) }
    val emoteOf = emotes.associateBy { it.id }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val w = maxWidth
        val h = maxHeight
        val u = if (portrait) w * 0.19f else min(w * 0.086f, h * 0.155f)
        Canvas(Modifier.fillMaxSize()) { curtains(portrait) }

        // Back row first, so the front row is drawn over it.
        val order = row.indices.sortedBy { it % 2 }
        for (index in order) {
            val person = row[index]
            val front = index % 2 == 1
            val column = index / 2
            val centerX = if (portrait) w / 2 + u * ((column - 1.5f) * 1.1f) + u * (if (front) 0.25f else -0.25f)
            else w / 2 + u * ((index - 3.5f) * 1.02f)
            val bottom = if (portrait) u * (if (front) 0.15f else 1.55f) else u * (if (front) -0.32f else 0.3f)
            val placeW = u * 1.2f
            val placeH = u * 1.7f
            val emote = person?.let { emoteOf[it.id] }
            Place(
                person = person,
                self = person != null && person.id == selfId,
                code = if (person != null && person.id == selfId && ownAvatar != null) ownAvatar else person?.avatar,
                emote = emote,
                label = emote?.let { names.getOrNull(WatchParty.EMOTES.indexOf(it.emote)) }.orEmpty(),
                back = !front,
                u = u,
                modifier = Modifier
                    .offset(centerX - placeW / 2, h - bottom - placeH)
                    .requiredSize(placeW, placeH),
            )
        }
        if (hidden > 0) {
            Text(
                "+$hidden", Modifier.align(Alignment.BottomEnd).padding(end = if (portrait) w * 0.04f else w * 0.5f - u * 4.6f, bottom = if (portrait) u * 3.4f else u * 0.9f),
                color = Color.White.copy(alpha = 0.7f), fontSize = 18.sp, fontWeight = FontWeight.Bold,
            )
        }
        // The floor's shade in front of the first row.
        Box(Modifier.align(Alignment.BottomCenter).size(w, h * 0.14f).background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.6f)))))

        if (showHints && !wheelOpen) {
            val hintBottom = if (portrait) u * 3.55f else h * 0.24f
            Row(
                Modifier.align(Alignment.BottomStart)
                    .padding(start = if (portrait) w * 0.05f else w * 0.03f, bottom = hintBottom)
                    .clip(RoundedCornerShape(50))
                    .clickable { onWheel(true) }
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    Modifier.size(24.dp).clip(CircleShape)
                        .background(Brush.radialGradient(listOf(Color(0xFFFFE680), Color(0xFFE0B400)), Offset(28f, 20f), 60f)),
                    contentAlignment = Alignment.Center,
                ) { Text("Y", color = Color(0xFF3A3000), fontWeight = FontWeight.Bold, fontSize = 13.sp) }
                Text(stringResource(R.string.party_reactions), color = Color.White.copy(alpha = 0.7f), fontSize = 15.sp)
            }
            Text(
                stringResource(R.string.party_avatar),
                Modifier.align(Alignment.BottomEnd)
                    .padding(end = if (portrait) w * 0.05f else w * 0.03f, bottom = hintBottom)
                    .clip(RoundedCornerShape(50))
                    .border(1.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(50))
                    .clickable(onClick = onAvatar)
                    .padding(horizontal = 14.dp, vertical = 7.dp),
                color = Color.White.copy(alpha = 0.7f), fontSize = 15.sp,
            )
        }

        if (wheelOpen) {
            // A tap anywhere else closes the wheel.
            Box(Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, indication = null) { onWheel(false) })
            val size = if (portrait) min(w * 0.52f, h * 0.3f) else maxOf(min(w * 0.15f, h * 0.27f), 150.dp)
            val wheelModifier = if (portrait) Modifier.align(Alignment.BottomCenter).padding(bottom = u * 3.3f)
            else Modifier.align(Alignment.BottomStart).padding(start = w * 0.17f, bottom = h * 0.16f)
            EmoteWheel(size, names, wheelModifier) { emote -> onEmote(emote); onWheel(false) }
        }
    }
}

// ---- the room ----

private fun DrawScope.curtains(portrait: Boolean) {
    val width = size.width * if (portrait) 0.04f else 0.15f
    val fold = size.width * 0.031f
    for (left in listOf(true, false)) {
        val x0 = if (left) 0f else size.width - width
        drawRect(CURTAIN, Offset(x0, 0f), Size(width, size.height))
        // Velvet folds.
        var x = x0
        while (x < x0 + width) {
            drawRect(
                Brush.horizontalGradient(
                    0f to Color.Black.copy(alpha = 0.62f), 0.26f to Color.Black.copy(alpha = 0.18f), 0.47f to Color.White.copy(alpha = 0.16f),
                    0.61f to Color.White.copy(alpha = 0.04f), 0.8f to Color.Black.copy(alpha = 0.3f), 1f to Color.Black.copy(alpha = 0.62f),
                    startX = x, endX = x + fold,
                ),
                Offset(x, 0f), Size(minOf(fold, x0 + width - x), size.height),
            )
            x += fold
        }
        drawRect(
            Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.6f), 0.22f to Color.Transparent, 0.62f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.8f)),
            Offset(x0, 0f), Size(width, size.height),
        )
        // Its shadow on the stage.
        val shadow = size.width * 0.03f
        val sx = if (left) x0 + width else x0 - shadow
        drawRect(
            Brush.horizontalGradient(
                if (left) listOf(Color.Black.copy(alpha = 0.7f), Color.Transparent) else listOf(Color.Transparent, Color.Black.copy(alpha = 0.7f)),
                startX = sx, endX = sx + shadow,
            ),
            Offset(sx, 0f), Size(shadow, size.height),
        )
    }
    // Valance across the top.
    val valance = size.height * 0.045f
    drawRect(CURTAIN, Offset.Zero, Size(size.width, valance))
    val pleat = size.width * 0.024f
    var x = 0f
    while (x < size.width) {
        drawRect(
            Brush.horizontalGradient(0f to Color.Black.copy(alpha = 0.35f), 0.5f to Color.White.copy(alpha = 0.08f), 1f to Color.Black.copy(alpha = 0.35f), startX = x, endX = x + pleat),
            Offset(x, 0f), Size(pleat, valance),
        )
        x += pleat
    }
    drawRect(
        Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.75f), 0.7f to Color.Black.copy(alpha = 0.35f), 1f to Color.Black.copy(alpha = 0.85f), endY = valance),
        Offset.Zero, Size(size.width, valance),
    )
    drawRect(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.6f), Color.Transparent), startY = valance, endY = valance * 1.6f), Offset(0f, valance), Size(size.width, valance * 0.6f))
    // Light from the screen falling on the audience (not on the film itself).
    val spill = Rect(size.width * 0.1f, size.height * 0.5f, size.width * 0.9f, size.height)
    val screen = theaterScreen(size, portrait, density)
    clipRect(screen.left, screen.top, screen.right, screen.bottom, ClipOp.Difference) {
        drawRect(
            Brush.radialGradient(listOf(Color(0x1ABECDFF), Color.Transparent), Offset(spill.center.x, spill.top + spill.height * 0.55f), spill.width * 0.48f),
            spill.topLeft, spill.size,
        )
    }
    // Little red floor lights along the aisles.
    if (!portrait) {
        val dot = size.width * 0.015f
        for (left in listOf(true, false)) {
            val count = (size.width * 0.13f / dot).toInt()
            for (i in 0 until count) {
                val along = i * dot + dot / 2
                val angle = Math.toRadians(13.0)
                val x0 = if (left) size.width * 0.015f + along * cos(angle).toFloat() else size.width * 0.985f - along * cos(angle).toFloat()
                val y0 = size.height * 0.975f - along * sin(angle).toFloat()
                drawCircle(Brush.radialGradient(listOf(Color(0xFFFF3B30), Color(0x59FF281E), Color.Transparent), Offset(x0, y0), dot * 0.4f), dot * 0.4f, Offset(x0, y0), alpha = 0.85f)
            }
        }
    }
}

/** The seat's back hides the body below the shoulders; armrests both sides (drawing box 120 × 100, stretched). */
private fun DrawScope.seat(self: Boolean) {
    scale(size.width / 120f, size.height / 100f, Offset.Zero) {
        val s = Svg(this)
        val back = "M13 104L13 26C13 9 26 3 60 3C94 3 107 9 107 26L107 104Z"
        val shine = Linear(listOf(0f to Color.White.copy(alpha = 0.22f), 0.18f to Color.White.copy(alpha = 0f), 1f to Color.Black.copy(alpha = 0.6f)), vertical = true)
        val cylinder = Linear(listOf(0f to Color.Black.copy(alpha = 0.5f), 0.35f to Color.White.copy(alpha = 0.1f), 0.6f to Color.White.copy(alpha = 0f), 1f to Color.Black.copy(alpha = 0.55f)))
        s.path(back, SEAT)
        s.path(back, shine)
        s.path(back, cylinder, 0.7f)
        s.line("M40 18V100M60 15V100M80 18V100", "#000000", 1.4f, 0.22f)
        s.line("M17 24C18 11 30 7 60 7C90 7 102 11 103 24", "#ffffff", 1.6f, 0.22f, round = true)
        for (x in listOf(0f, 106f)) {
            s.rect(x, 54f, 14f, 50f, 4f, SEAT)
            s.rect(x, 54f, 14f, 50f, 4f, shine)
        }
        for (x in listOf(-1f, 105f)) {
            s.rect(x, 51f, 16f, 7f, 3.5f, "#d9cfbf")
            s.stroke(s.rectPath(x, 51f, 16f, 7f, 3.5f), Solid(Color.Black.copy(alpha = 0.35f)), 0.8f)
        }
        if (self) {
            val mark = Solid(Color.White.copy(alpha = 0.78f))
            s.circle(57f, 40f, 6f, mark)
            s.path("M46 60C46 50 51 47 57 47C63 47 68 50 68 60Z", mark)
            s.path("M70 37l2.4 4.9l5.4 0.8l-3.9 3.8l0.9 5.4l-4.8-2.6l-4.8 2.6l0.9-5.4l-3.9-3.8l5.4-0.8z", mark)
        }
    }
}

// ---- someone in a seat ----

/** Up and down by keyframes: 0 → peak at `at` → 0, eased. */
private fun pulse(f: Float, at: Float): Float {
    val p = if (f < at) f / at else 1 - (f - at) / (1 - at)
    return ((1 - cos(PI * p)) / 2).toFloat()
}

/** The web's shake: 0 → −1 at 25 % → +1 at 75 % → 0, linear. */
private fun shake(f: Float) = when {
    f < 0.25f -> -f / 0.25f
    f < 0.75f -> -1 + 2 * (f - 0.25f) / 0.5f
    else -> 1 - (f - 0.75f) / 0.25f
}

/** `count` runs of `period` ms, then still. */
private fun cycle(t: Long, period: Int, count: Int): Float? = if (t >= period.toLong() * count) null else (t % period) / period.toFloat()

/** Back and forth between 0 and 1 (CSS "alternate", ease-in-out). */
private fun wave(t: Long, period: Int): Float {
    val phase = (t % (period * 2)) / period.toFloat()
    val p = if (phase <= 1) phase else 2 - phase
    return ((1 - cos(PI * p)) / 2).toFloat()
}

private class Motion(val dx: Float = 0f, val dy: Float = 0f, val turn: Float = 0f)

private fun motion(emote: String?, t: Long): Motion = when (emote) {
    "funny" -> Motion(dy = cycle(t, 500, 6)?.let { -0.07f * pulse(it, 0.5f) } ?: 0f)
    "clap" -> Motion(dy = cycle(t, 600, 4)?.let { -0.07f * pulse(it, 0.5f) } ?: 0f)
    "wow" -> Motion(dy = cycle(t, 600, 2)?.let { -0.14f * pulse(it, 0.35f) } ?: 0f)
    "scared" -> Motion(dx = cycle(t, 120, 14)?.let { 0.03f * shake(it) } ?: 0f)
    "angry" -> Motion(dx = cycle(t, 180, 8)?.let { 0.03f * shake(it) } ?: 0f)
    "love" -> Motion(turn = cycle(t, 900, 3)?.let { 5f * shake(it) } ?: 0f)
    "sad" -> Motion(dy = 0.04f)
    "bored" -> Motion(dy = 0.03f)
    else -> Motion()
}

/** Arm angles (resting target, wave amplitude, wave period) as in the web's styles.less. */
private class Arms(val left: Float, val right: Float, val leftWave: Float = 0f, val rightWave: Float = 0f, val period: Int = 0)

private fun arms(emote: String?) = when (emote) {
    "funny" -> Arms(150f, -150f, 14f, -14f, 250)
    "love" -> Arms(118f, -118f)
    "wow" -> Arms(168f, -168f)
    "scared" -> Arms(148f, -148f)
    "angry" -> Arms(165f, 0f, 22f, 0f, 180)
    "clap" -> Arms(122f, -122f, -16f, 16f, 160)
    else -> Arms(0f, 0f)
}

@Composable
private fun Place(
    person: WatchParty.Person?,
    self: Boolean,
    code: String?,
    emote: WatchParty.Emote?,
    label: String,
    back: Boolean,
    u: Dp,
    modifier: Modifier,
) {
    var t by remember(emote) { mutableLongStateOf(0L) }
    LaunchedEffect(emote) {
        if (emote == null) return@LaunchedEffect
        val start = withFrameMillis { it }
        while (true) withFrameMillis { t = it - start }
    }
    val name = emote?.emote
    val arms = arms(name)
    val left by animateFloatAsState(arms.left, tween(300), label = "left")
    val right by animateFloatAsState(arms.right, tween(300), label = "right")
    val headTurn by animateFloatAsState(when (name) { "love" -> -6f; "sad" -> 7f; "bored" -> -14f; else -> 0f }, tween(300), label = "head")
    val headDrop by animateFloatAsState(if (name == "sad") 8f else 0f, tween(300), label = "drop")
    val waving = if (arms.period > 0) wave(t, arms.period) else 0f
    val pose = Pose(left + arms.leftWave * waving, right + arms.rightWave * waving, headTurn, headDrop)
    val move = motion(name, t)

    Box(modifier.graphicsLayer {
        if (back) {
            scaleX = 0.86f; scaleY = 0.86f
            transformOrigin = TransformOrigin(0.5f, 1f)
        }
    }) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val avatarW = maxWidth * 0.78f
            val avatarH = avatarW * (FIGURE_H / FIGURE_W)
            if (person != null) {
                val look = remember(person.name, code) { Avatar.look(person.name, code) }
                Box(
                    Modifier
                        .offset(maxWidth * 0.11f, maxHeight * 0.55f - avatarH)
                        .requiredSize(avatarW, avatarH)
                        .graphicsLayer {
                            translationX = move.dx * size.width
                            translationY = move.dy * size.height
                            rotationZ = move.turn
                            transformOrigin = TransformOrigin(0.5f, 1f)
                        },
                ) {
                    Canvas(Modifier.fillMaxSize().dimmed(back)) { avatarFigure(look, name, pose) }
                    if (emote != null) Pop(emote.emote, if (self) label else "${person.name} · $label", t, u, avatarH)
                }
            }
            Canvas(
                Modifier.offset(0.dp, maxHeight * 0.45f).requiredSize(maxWidth, maxHeight * 0.55f).dimmed(back),
            ) { seat(self) }
        }
    }
}

/** The back row sits in the dark (the web's brightness(0.72)). */
private fun Modifier.dimmed(on: Boolean) = if (!on) this else this
    .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
    .drawWithContent {
        drawContent()
        drawRect(Color.Black.copy(alpha = 0.28f), blendMode = BlendMode.SrcAtop)
    }

/** The reaction rising above the head (pop-rise, 3.5 s). */
@Composable
private fun Pop(emote: String, who: String, t: Long, u: Dp, avatarH: Dp) {
    val f = (t / 3500f).coerceIn(0f, 1f)
    val (alpha, rise, grow) = when {
        f < 0.1f -> Triple(f / 0.1f, 0.3f * (1 - f / 0.1f), 0.5f + 0.58f * (f / 0.1f))
        f < 0.16f -> Triple(1f, 0f, 1.08f - 0.08f * ((f - 0.1f) / 0.06f))
        f < 0.8f -> Triple(1f, -0.12f * ((f - 0.16f) / 0.64f), 1f)
        else -> Triple(1 - (f - 0.8f) / 0.2f, -0.12f - 0.16f * ((f - 0.8f) / 0.2f), 1f)
    }
    val density = LocalDensity.current
    Column(
        Modifier
            .layoutAbove(avatarH * 0.96f)
            .graphicsLayer {
                this.alpha = alpha
                translationY = rise * size.height
                scaleX = grow; scaleY = grow
                transformOrigin = TransformOrigin(0.5f, 1f)
            },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Canvas(Modifier.size(u * 0.5f)) {
            drawCircle(Color.Black.copy(alpha = 0.35f), size.minDimension / 2 * 0.92f, center + Offset(0f, with(density) { 3.dp.toPx() }))
            emoteIcon(emote, Color(0xFFDFE2E5), Color(0xFF33363A))
        }
        Text(
            who, Modifier.padding(top = 3.dp), maxLines = 1, softWrap = false,
            style = TextStyle(
                color = Color.White.copy(alpha = 0.85f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                shadow = Shadow(Color.Black.copy(alpha = 0.9f), Offset(0f, 1f), 4f),
            ),
        )
    }
}

/** Centered over the parent, its bottom `gap` above the parent's bottom; free to be wider than the parent. */
private fun Modifier.layoutAbove(gap: Dp) = this.then(
    Modifier.layout { measurable, constraints ->
        val placeable = measurable.measure(androidx.compose.ui.unit.Constraints(maxWidth = constraints.maxWidth * 4, maxHeight = constraints.maxHeight))
        layout(constraints.maxWidth, constraints.maxHeight) {
            placeable.place((constraints.maxWidth - placeable.width) / 2, constraints.maxHeight - gap.roundToPx() - placeable.height)
        }
    },
)

// ---- reactions ----

/** Small round flat face, as on the wheel and above someone who reacted (100 × 100). */
internal fun DrawScope.emoteIcon(emote: String, face: Color, feature: Color) {
    scale(size.width / 100f, size.height / 100f, Offset.Zero) {
        drawCircle(face, 44f, Offset(50f, 50f))
        translate(0f, -6f) {
            val s = Svg(this)
            val f = Solid(feature)
            fun stroke(d: String) = s.stroke(svgPath(d), f, 6f, cap = androidx.compose.ui.graphics.StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round)
            val happy = emote == "funny" || emote == "clap"
            when {
                happy -> stroke("M31 56q7-8 14 0M55 56q7-8 14 0")
                emote == "love" -> s.path("M38 62l-7-7a4 4 0 0 1 7-5a4 4 0 0 1 7 5zM62 62l-7-7a4 4 0 0 1 7-5a4 4 0 0 1 7 5z", f)
                emote == "bored" -> {
                    s.ellipse(38f, 57f, 6f, 6f, f); s.ellipse(62f, 57f, 6f, 6f, f)
                    stroke("M31 56h14M55 56h14")
                }
                else -> {
                    val ry = if (emote == "wow" || emote == "scared") 8.5f else 7f
                    s.ellipse(38f, 56f, 6f, ry, f); s.ellipse(62f, 56f, 6f, ry, f)
                }
            }
            when (emote) {
                "angry" -> stroke("M29 44l15 5M71 44l-15 5")
                "sad" -> stroke("M30 48l14-5M70 48l-14-5")
                "wow", "scared" -> stroke("M30 42q8-5 15 0M55 42q7-5 15 0")
            }
            when {
                happy -> s.path("M38 70h24q0 13-12 13q-12 0-12-13z", f)
                emote == "love" -> stroke("M40 72q10 8 20 0")
                emote == "wow" -> s.ellipse(50f, 76f, 5f, 7f, f)
                emote == "scared" -> stroke("M39 77l4-3l4 3l3-3l4 3l4-3l4 3")
                emote == "sad" || emote == "angry" -> stroke("M41 79q9-7 18 0")
                else -> stroke("M42 76h16")
            }
            if (emote == "sad") s.path("M66 63q-3 6 0 9q3-3 0-9z", "#7cc7ff")
        }
    }
}

/** The wheel of reactions, as on the Xbox: tap one. */
@Composable
private fun EmoteWheel(diameter: Dp, names: Array<String>, modifier: Modifier, onPick: (String) -> Unit) {
    var selected by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val count = WatchParty.EMOTES.size
    Box(
        modifier
            .size(diameter)
            .graphicsLayer { shadowElevation = 24f; shape = CircleShape; clip = true }
            .background(Brush.radialGradient(listOf(Color(0xFF4A4E52), Color(0xFF2A2D30), Color(0xFF1C1E20))))
            .border(diameter / 14 * 0.28f, Color(0xFF575B60), CircleShape)
            .pointerInput(Unit) {
                // Slide a finger around to pick, lift to send; or just tap one.
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull() ?: continue
                        val c = Offset(this.size.width / 2f, this.size.height / 2f)
                        val d = change.position - c
                        if (d.getDistance() > this.size.width * 0.2f) {
                            val angle = Math.toDegrees(kotlin.math.atan2(d.y.toDouble(), d.x.toDouble())) + 90.0
                            selected = (((angle / 360.0 * count).roundToInt() % count) + count) % count
                            if (!change.pressed && change.previousPressed) onPick(WatchParty.EMOTES[selected])
                        }
                        change.consume()
                    }
                }
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            // Thin dividers between the slots.
            for (i in 0 until count) {
                val a = (i + 0.5) / count * 2 * PI - PI / 2
                drawLine(Color.Black.copy(alpha = 0.5f), center, center + Offset((cos(a) * size.width / 2).toFloat(), (sin(a) * size.width / 2).toFloat()), 1.5f)
            }
        }
        WatchParty.EMOTES.forEachIndexed { index, emote ->
            val angle = index.toDouble() / count * 2 * PI - PI / 2
            val slot = diameter * 0.21f
            val on = index == selected
            Box(
                Modifier
                    .offset(diameter / 2 + diameter * (0.37f * cos(angle).toFloat()) - slot / 2, diameter / 2 + diameter * (0.37f * sin(angle).toFloat()) - slot / 2)
                    .size(slot)
                    .graphicsLayer { val k = if (on) 1.22f else 1f; scaleX = k; scaleY = k }
                    .clip(CircleShape)
                    .background(
                        if (on) Brush.radialGradient(listOf(Color(0xFF9BE35A), SELECT, Color(0xFF4C8D18)))
                        else Brush.linearGradient(listOf(Color.Transparent, Color.Transparent)),
                    ),
            ) {
                Canvas(Modifier.fillMaxSize()) {
                    emoteIcon(emote, if (on) Color(0xFFE6F6D6) else Color(0xFF9DA2A7), if (on) Color(0xFF2B5410) else Color(0xFF33363A))
                }
            }
        }
        Box(
            Modifier.align(Alignment.Center).size(diameter * 0.46f).clip(CircleShape)
                .background(Brush.radialGradient(listOf(Color(0xFF2F3236), Color(0xFF17191B))))
                .border(1.dp, Color(0xFF3E4246), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                names.getOrElse(selected) { "" }.lowercase(), color = Color.White, fontWeight = FontWeight.Bold,
                fontSize = (diameter.value / 12).sp, maxLines = 2, lineHeight = (diameter.value / 11).sp,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
    }
}

