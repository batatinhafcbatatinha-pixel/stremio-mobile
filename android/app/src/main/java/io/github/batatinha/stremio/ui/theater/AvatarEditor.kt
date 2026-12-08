package io.github.batatinha.stremio.ui.theater

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.batatinha.stremio.R
import io.github.batatinha.stremio.player.Avatar

private val SELECT = Color(0xFF6CBB2A)

/** "My avatar": put the party avatar together part by part (the web's AvatarEditor). */
@Composable
fun AvatarEditor(name: String, code: String?, portrait: Boolean, onSave: (String) -> Unit, onCancel: () -> Unit) {
    var indexes by remember { mutableStateOf(Avatar.decode(code, name)) }
    var part by remember { mutableIntStateOf(0) }
    val look = remember(indexes) { Avatar.look(indexes) }
    val labels = stringArrayResource(R.array.party_avatar_parts)
    fun change(position: Int, delta: Int) {
        val count = Avatar.choices(Avatar.PARTS[position]).size
        indexes = indexes.mapIndexed { at, index -> if (at == position) (index + delta + count) % count else index }
        part = position
    }
    BackHandler(onBack = onCancel)

    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f))
            .clickable(remember { MutableInteractionSource() }, indication = null, onClick = onCancel),
        contentAlignment = Alignment.Center,
    ) {
        val shape = RoundedCornerShape(20.dp)
        val editor = Modifier
            .fillMaxWidth(0.94f)
            .fillMaxHeight(if (portrait) 0.9f else 0.88f)
            .clip(shape)
            .background(Brush.radialGradient(listOf(Color(0xFF3A3E44), Color(0xFF1D1F23)), Offset(200f, 80f), 1400f))
            .border(1.dp, Color.White.copy(alpha = 0.08f), shape)
            .clickable(remember { MutableInteractionSource() }, indication = null) {}
            .padding(if (portrait) 12.dp else 16.dp)
        val stage: @Composable (Modifier) -> Unit = { modifier -> Stage(look, modifier) }
        val side: @Composable (Modifier) -> Unit = { modifier ->
            Column(modifier) {
                Text(stringResource(R.string.party_avatar), color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 8.dp))
                LazyColumn(Modifier.weight(1f)) {
                    itemsIndexed(Avatar.PARTS) { position, item ->
                        PartRow(
                            label = labels.getOrElse(position) { item.key },
                            index = indexes[position],
                            options = Avatar.choices(item),
                            color = item.colors != null,
                            selected = position == part,
                            onSelect = { part = position },
                            onChange = { change(position, it) },
                        )
                    }
                }
                Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    EditorButton(stringResource(R.string.party_avatar_random), false, Modifier.weight(1f)) { indexes = Avatar.random() }
                    EditorButton(stringResource(R.string.party_avatar_cancel), false, Modifier.weight(1f), onCancel)
                    EditorButton(stringResource(R.string.party_avatar_save), true, Modifier.weight(1f)) { onSave(Avatar.encode(indexes)) }
                }
            }
        }
        if (portrait) {
            Column(editor, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                stage(Modifier.fillMaxWidth().weight(0.34f))
                side(Modifier.fillMaxWidth().weight(0.66f))
            }
        } else {
            Row(editor, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                stage(Modifier.weight(1f).fillMaxHeight())
                side(Modifier.widthIn(max = 340.dp).fillMaxHeight())
            }
        }
    }
}

/** The avatar facing you, big, and from behind (as in the seats), small. */
@Composable
private fun Stage(look: Map<String, String>, modifier: Modifier) {
    BoxWithConstraints(
        modifier.clip(RoundedCornerShape(14.dp))
            .background(Brush.verticalGradient(listOf(Color(0xFF2C3036), Color(0xFF15171A)))),
    ) {
        Canvas(Modifier.fillMaxSize()) {
            drawRect(Brush.radialGradient(listOf(Color.White.copy(alpha = 0.14f), Color.Transparent), Offset(size.width / 2, size.height * 0.85f), size.width * 0.6f))
        }
        val frontH = maxHeight
        val frontW = minOf(maxWidth * 0.66f, frontH * (FIGURE_W / FIGURE_H))
        Canvas(
            Modifier.offset(maxWidth * 0.08f + (maxWidth * 0.66f - frontW) / 2, maxHeight * 0.06f).requiredSize(frontW, frontW * (FIGURE_H / FIGURE_W)),
        ) { avatarFigure(look, "calm") }
        val backH = maxHeight * 0.4f
        val backW = minOf(maxWidth * 0.26f, backH * (FIGURE_W / FIGURE_H))
        Canvas(
            Modifier.offset(maxWidth * 0.96f - backW, maxHeight * 0.94f - backW * (FIGURE_H / FIGURE_W))
                .requiredSize(backW, backW * (FIGURE_H / FIGURE_W)).graphicsLayer { alpha = 0.85f },
        ) { avatarFigure(look, null) }
    }
}

@Composable
private fun PartRow(
    label: String,
    index: Int,
    options: List<String>,
    color: Boolean,
    selected: Boolean,
    onSelect: () -> Unit,
    onChange: (Int) -> Unit,
) {
    val shape = RoundedCornerShape(10.dp)
    Row(
        Modifier.fillMaxWidth().padding(vertical = 1.dp).clip(shape)
            .then(
                if (selected) Modifier.background(Brush.horizontalGradient(listOf(SELECT.copy(alpha = 0.35f), SELECT.copy(alpha = 0.12f)))).border(2.dp, SELECT, shape)
                else Modifier,
            )
            .clickable(onClick = onSelect)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(label, Modifier.weight(1f), color = Color.White.copy(alpha = if (selected) 1f else 0.75f), fontSize = 15.sp, maxLines = 1)
        Arrow("‹") { onChange(-1) }
        Row(Modifier.width(72.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            if (color) {
                Box(Modifier.padding(end = 6.dp).size(16.dp).clip(CircleShape).background(hex(options[index])).border(2.dp, Color.White.copy(alpha = 0.35f), CircleShape))
            }
            Text("${index + 1}/${options.size}", color = Color.White.copy(alpha = if (selected) 1f else 0.6f), fontSize = 13.sp)
        }
        Arrow("›") { onChange(1) }
    }
}

@Composable
private fun Arrow(glyph: String, onClick: () -> Unit) {
    Box(
        Modifier.size(34.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.08f)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text(glyph, color = Color.White, fontSize = 22.sp) }
}

@Composable
private fun EditorButton(label: String, primary: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier.height(44.dp).clip(RoundedCornerShape(12.dp))
            .background(if (primary) SELECT else Color.White.copy(alpha = 0.1f))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text(label, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 15.sp) }
}
