package io.github.batatinha.stremio.ui.theater

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.PathParser

/**
 * Just enough SVG to draw the web app's party art (PartyTheater/ in stremio-web) with
 * the same path data: fills and strokes, solid or gradient, in the drawing's
 * own units. Gradients are per shape (objectBoundingBox), as in SVG.
 */
internal sealed interface Paint
internal data class Solid(val color: Color) : Paint
internal data class Radial(val stops: List<Pair<Float, Color>>, val cx: Float = 0.5f, val cy: Float = 0.5f, val r: Float = 0.5f) : Paint
internal data class Linear(val stops: List<Pair<Float, Color>>, val vertical: Boolean = false) : Paint

internal fun hex(value: String): Color = Color(android.graphics.Color.parseColor(value))

private fun rgb(value: String) = intArrayOf(1, 3, 5).map { value.substring(it, it + 2).toInt(16) }

/** The web's mix(): a color moved towards another. */
internal fun mix(color: String, target: String, amount: Double): String {
    val from = rgb(color)
    val to = rgb(target)
    return "#" + from.indices.joinToString("") { i ->
        "%02x".format(Math.round(from[i] + (to[i] - from[i]) * amount).toInt())
    }
}

internal fun light(color: String, amount: Double) = mix(color, "#ffffff", amount)
internal fun dark(color: String, amount: Double) = mix(color, "#000000", amount)
internal fun brightness(color: String) = rgb(color).sum() / 765.0

private val parsed = HashMap<String, Path>()

/** Parsed once: most of the art is constant path data. */
internal fun svgPath(d: String): Path = synchronized(parsed) {
    parsed.getOrPut(d) { PathParser().parsePathString(d).toPath() }
}

internal class Svg(val scope: DrawScope) {
    private fun brush(paint: Paint, bounds: Rect): Brush {
        val box = if (bounds.width < 1f || bounds.height < 1f) bounds.inflate(1f) else bounds
        return when (paint) {
            is Solid -> SolidColor(paint.color)
            is Radial -> Brush.radialGradient(
                *paint.stops.toTypedArray(),
                center = Offset(box.left + box.width * paint.cx, box.top + box.height * paint.cy),
                radius = paint.r * (box.width + box.height) / 2f,
            )
            is Linear -> if (paint.vertical) Brush.verticalGradient(*paint.stops.toTypedArray(), startY = box.top, endY = box.bottom)
            else Brush.horizontalGradient(*paint.stops.toTypedArray(), startX = box.left, endX = box.right)
        }
    }

    fun fill(path: Path, paint: Paint, alpha: Float = 1f) {
        scope.drawPath(path, brush(paint, path.getBounds()), alpha)
    }

    fun stroke(path: Path, paint: Paint, width: Float, alpha: Float = 1f, cap: StrokeCap = StrokeCap.Butt, join: StrokeJoin = StrokeJoin.Miter) {
        scope.drawPath(path, brush(paint, path.getBounds()), alpha, Stroke(width, cap = cap, join = join))
    }

    fun path(d: String, paint: Paint, alpha: Float = 1f) = fill(svgPath(d), paint, alpha)
    fun path(d: String, color: String, alpha: Float = 1f) = path(d, Solid(hex(color)), alpha)

    fun line(d: String, color: String, width: Float, alpha: Float = 1f, round: Boolean = false, join: StrokeJoin = StrokeJoin.Miter) =
        stroke(svgPath(d), Solid(hex(color)), width, alpha, if (round) StrokeCap.Round else StrokeCap.Butt, join)

    fun line(d: String, paint: Paint, width: Float, alpha: Float = 1f, round: Boolean = false) =
        stroke(svgPath(d), paint, width, alpha, if (round) StrokeCap.Round else StrokeCap.Butt)

    fun ellipsePath(cx: Float, cy: Float, rx: Float, ry: Float) = Path().apply { addOval(Rect(cx - rx, cy - ry, cx + rx, cy + ry)) }

    fun ellipse(cx: Float, cy: Float, rx: Float, ry: Float, paint: Paint, alpha: Float = 1f) = fill(ellipsePath(cx, cy, rx, ry), paint, alpha)
    fun ellipse(cx: Float, cy: Float, rx: Float, ry: Float, color: String, alpha: Float = 1f) = ellipse(cx, cy, rx, ry, Solid(hex(color)), alpha)
    fun circle(cx: Float, cy: Float, r: Float, paint: Paint, alpha: Float = 1f) = ellipse(cx, cy, r, r, paint, alpha)
    fun circle(cx: Float, cy: Float, r: Float, color: String, alpha: Float = 1f) = ellipse(cx, cy, r, r, color, alpha)

    fun ring(cx: Float, cy: Float, rx: Float, ry: Float, color: String, width: Float, alpha: Float = 1f) =
        stroke(ellipsePath(cx, cy, rx, ry), Solid(hex(color)), width, alpha)

    fun rectPath(x: Float, y: Float, w: Float, h: Float, r: Float) =
        Path().apply { addRoundRect(RoundRect(Rect(x, y, x + w, y + h), CornerRadius(r, r))) }

    fun rect(x: Float, y: Float, w: Float, h: Float, r: Float, paint: Paint, alpha: Float = 1f) = fill(rectPath(x, y, w, h, r), paint, alpha)
    fun rect(x: Float, y: Float, w: Float, h: Float, r: Float, color: String, alpha: Float = 1f) = rect(x, y, w, h, r, Solid(hex(color)), alpha)

    inline fun translate(x: Float, y: Float, block: Svg.() -> Unit) = scope.translate(x, y) { this@Svg.block() }

    inline fun rotate(degrees: Float, px: Float, py: Float, block: Svg.() -> Unit) =
        scope.rotate(degrees, Offset(px, py)) { this@Svg.block() }

    inline fun clip(d: String, block: Svg.() -> Unit) = scope.clipPath(svgPath(d)) { this@Svg.block() }
}
