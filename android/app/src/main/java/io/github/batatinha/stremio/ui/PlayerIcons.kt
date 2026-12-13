package io.github.batatinha.stremio.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** The player's line icons (24-unit grid, 1.8 stroke), in the official app's outline style. */
object PlayerIcons {
    private fun icon(name: String, stroke: String? = null, fill: String? = null): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            if (fill != null) addPath(addPathNodes(fill), fill = SolidColor(Color.White))
            if (stroke != null) addPath(
                addPathNodes(stroke),
                stroke = SolidColor(Color.White),
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }.build()

    val Back = icon("back", stroke = "M15 5L8 12L15 19")
    val Play = icon("play", fill = "M7.5 4.8C7.5 4.0 8.4 3.5 9.1 4.0L19.4 11.2C20.0 11.6 20.0 12.4 19.4 12.8L9.1 20.0C8.4 20.5 7.5 20.0 7.5 19.2Z")
    val Pause = icon("pause", fill = "M6.5 4.5h3.2c.4 0 .8.4.8.8v13.4c0 .4-.4.8-.8.8H6.5c-.4 0-.8-.4-.8-.8V5.3c0-.4.4-.8.8-.8ZM14.3 4.5h3.2c.4 0 .8.4.8.8v13.4c0 .4-.4.8-.8.8h-3.2c-.4 0-.8-.4-.8-.8V5.3c0-.4.4-.8.8-.8Z")
    val Rewind = icon("rewind", stroke = "M11.5 6.5L5 12L11.5 17.5ZM20 6.5L13.5 12L20 17.5Z")
    val Forward = icon("forward", stroke = "M12.5 6.5L19 12L12.5 17.5ZM4 6.5L10.5 12L4 17.5Z")
    val Rotate = icon("rotate", stroke = "M19.5 12a7.5 7.5 0 0 1-12.8 5.3M4.5 12a7.5 7.5 0 0 1 12.8-5.3M17.5 3.5v3.3h-3.3M6.5 20.5v-3.3h3.3")
    val Subtitles = icon("subtitles", stroke = "M4.5 5.5h15a1.5 1.5 0 0 1 1.5 1.5v10a1.5 1.5 0 0 1-1.5 1.5h-15A1.5 1.5 0 0 1 3 17V7a1.5 1.5 0 0 1 1.5-1.5ZM7 12.5h3.5M13 12.5h4M7 15.5h6M15.5 15.5H17")
    val Audio = icon("audio", stroke = "M4 10.5v3M8 7.5v9M12 4.5v15M16 7.5v9M20 10.5v3")
    val Speed = icon("speed", stroke = "M4.2 17.5a8.5 8.5 0 1 1 15.6 0M12 15.5l4-4.5")
    val Scale = icon("scale", stroke = "M14 4h6v6M20 4l-6.5 6.5M10 20H4v-6M4 20l6.5-6.5")
    val Party = icon("party", stroke = "M9 11a3.2 3.2 0 1 0 0-6.4A3.2 3.2 0 0 0 9 11ZM3 19.5c.6-3.2 3-5 6-5s5.4 1.8 6 5M16 4.8a3.2 3.2 0 0 1 0 6.2M18 14.8c1.7.6 2.8 2.2 3.1 4.7")
    val Close = icon("close", stroke = "M6 6L18 18M18 6L6 18")
    val Pip = icon("pip", stroke = "M4.5 5.5h15a1.5 1.5 0 0 1 1.5 1.5v10a1.5 1.5 0 0 1-1.5 1.5h-15A1.5 1.5 0 0 1 3 17V7a1.5 1.5 0 0 1 1.5-1.5ZM12.5 12h5.5v4h-5.5Z")
    val Info = icon("info", stroke = "M12 21a9 9 0 1 0 0-18a9 9 0 0 0 0 18ZM12 11v5.5M12 7.6v.1")
    val Compass = icon("compass", stroke = "M12 21a9 9 0 1 0 0-18a9 9 0 0 0 0 18ZM15.6 8.4l-2.1 5.1-5.1 2.1 2.1-5.1Z")
    val ChannelUp = icon("channel-up", stroke = "M6 15l6-6 6 6")
    val ChannelDown = icon("channel-down", stroke = "M6 9l6 6 6-6")
    val Next = icon("next", stroke = "M6 6l9 6-9 6ZM18.5 6v12")
}
