package io.github.batatinha.stremio.ui

import android.text.format.DateFormat
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.sp
import io.github.batatinha.stremio.R
import kotlinx.coroutines.delay
import java.util.Date

/** "Ends at 22:47", with [remaining] milliseconds left and playing from now. */
@Composable
fun EndsAt(remaining: Long, color: Color, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val format = remember(context) { DateFormat.getTimeFormat(context) }
    // While paused nothing else changes, and the end moves on.
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(remaining) {
        while (true) {
            now = System.currentTimeMillis()
            delay(10_000)
        }
    }
    Text(stringResource(R.string.ends_at, format.format(Date(now + remaining))), modifier, color = color, fontSize = 13.sp)
}
