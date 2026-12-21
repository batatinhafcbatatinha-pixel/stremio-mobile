package io.github.batatinha.stremio.ui

import android.content.res.Configuration
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import io.github.batatinha.stremio.core.Preview

val PosterShape = RoundedCornerShape(10.dp)

/** A poster's width: smaller in landscape, where the screen is short and rows would barely fit. */
@Composable
fun posterWidth(): Dp =
    if (LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE) 100.dp else 120.dp

/** A poster: the image request is remembered by Coil and sized to the cell, never full size. */
@Composable
fun Poster(
    url: String?,
    title: String,
    width: Dp,
    shape: String = "poster",
    progress: Float? = null,
    onClick: () -> Unit,
) {
    val ratio = when (shape) {
        "landscape" -> 16f / 9f
        "square" -> 1f
        else -> 2f / 3f
    }
    Column(Modifier.width(width)) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(ratio)
                .clip(PosterShape)
                .background(Surface2)
                .clickable(onClick = onClick),
        ) {
            if (url == null) {
                Text(
                    title, Modifier.align(Alignment.Center).padding(8.dp),
                    style = MaterialTheme.typography.labelMedium, maxLines = 3,
                )
            } else {
                AsyncImage(
                    // No crossfade: during a fling every poster drew twice for 150 ms.
                    model = ImageRequest.Builder(LocalContext.current).data(url).build(),
                    contentDescription = title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            if (progress != null && progress > 0f) {
                LinearProgressIndicator(
                    progress = { progress.coerceIn(0f, 1f) },
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(8.dp).height(3.dp).clip(RoundedCornerShape(2.dp)),
                    color = Accent,
                    trackColor = Color.White.copy(alpha = 0.25f),
                    drawStopIndicator = {},
                )
            }
        }
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text, modifier.padding(horizontal = 16.dp, vertical = 10.dp),
        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold, fontSize = 18.sp),
        maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
}

@Composable
fun PreviewRow(title: String, items: List<Preview>, onOpen: (Preview) -> Unit) {
    Column {
        SectionTitle(title)
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(items, key = { it.type + it.id }, contentType = { "poster" }) { item ->
                Poster(item.poster, item.name, if (item.shape == "landscape") posterWidth() * 11 / 6 else posterWidth(), item.shape) { onOpen(item) }
            }
        }
    }
}

@Composable
fun LoadingRow(title: String) {
    Column {
        SectionTitle(title)
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            repeat(4) {
                Box(Modifier.width(posterWidth()).aspectRatio(2f / 3f).clip(PosterShape).background(Surface2))
            }
        }
    }
}
