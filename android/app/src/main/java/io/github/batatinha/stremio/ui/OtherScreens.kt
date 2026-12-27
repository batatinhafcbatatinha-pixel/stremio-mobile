package io.github.batatinha.stremio.ui

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.github.batatinha.stremio.R
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import io.github.batatinha.stremio.core.Actions
import io.github.batatinha.stremio.core.AuthLink
import io.github.batatinha.stremio.core.Catalogs
import io.github.batatinha.stremio.core.Core
import io.github.batatinha.stremio.core.Library
import io.github.batatinha.stremio.core.Profile
import io.github.batatinha.stremio.core.StreamingServerState
import io.github.batatinha.stremio.store.Updates
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun SearchScreen(nav: Navigator) {
    var query by rememberSaveable { mutableStateOf("") }
    val results by Core.flow<Catalogs>("search").collectAsState()
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    // Search as you type, after a short pause. Keyed on the trimmed text: a space
    // typed or removed at the end does not ask every addon again.
    val term = query.trim()
    LaunchedEffect(term) {
        if (term.length >= 2) {
            delay(400)
            Core.send(Actions.search(term), "search")
            Core.send(Actions.loadRange(0, 30), "search")
        }
    }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        OutlinedTextField(
            value = query, onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            placeholder = { Text(stringResource(R.string.search_hint)) },
            leadingIcon = { Icon(Icons.Filled.Search, null) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            // The keyboard covered half of the results.
            keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
        )
        if (term.length >= 2) {
            LazyColumn(contentPadding = PaddingValues(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(results?.rows.orEmpty().filter { it.items.isNotEmpty() }, key = { it.key }) { row ->
                    PreviewRow(row.title, row.items) { p -> nav.push(Route.Details(p.type, p.id, p.id.takeIf { p.type == "movie" })) }
                }
            }
        }
    }
}

@Composable
fun LibraryScreen(nav: Navigator) {
    LaunchedEffect(Unit) { Core.send(Actions.loadLibrary(), "library") }
    val library by Core.flow<Library>("library").collectAsState()
    val items = library?.items.orEmpty()
    val profile by Core.flow<Profile>("ctx").collectAsState()
    val guest = profile != null && profile?.email == null
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        SectionTitle(stringResource(R.string.tab_library))
        // Without an account the core keeps the library on this phone only.
        if (items.isEmpty()) {
            Text(stringResource(if (guest) R.string.library_empty else R.string.library_empty_account), Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else if (guest) {
            Text(stringResource(R.string.library_guest_local), Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(110.dp),
            contentPadding = PaddingValues(16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) { ListRows(nav) }
            items(items, key = { it.id }, contentType = { "poster" }) { item ->
                Poster(item.poster, item.name, 110.dp, progress = item.progress) {
                    nav.push(Route.Details(item.type, item.id, item.id.takeIf { item.type == "movie" }))
                }
            }
        }
    }
}

/** "Log in with QR code": approve the code in a browser where Stremio is logged in. */
@Composable
private fun LinkLogin() {
    var open by rememberSaveable { mutableStateOf(false) }
    if (!open) {
        OutlinedButton(onClick = { open = true; Core.send(Actions.loadLink(), "auth_link") }) {
            Text(stringResource(R.string.login_qr))
        }
        return
    }
    val link by Core.flow<AuthLink>("auth_link").collectAsState()
    // Ask every 3 s whether the code was approved; then log in with the key.
    LaunchedEffect(link?.code) {
        if (link?.code == null) return@LaunchedEffect
        while (true) {
            delay(3000)
            Core.send(Actions.readLink(), "auth_link")
        }
    }
    LaunchedEffect(link?.authKey) {
        link?.authKey?.let { Core.send(Actions.loginWithToken(it)) }
    }
    val qr = remember(link?.qrcode) {
        link?.qrcode?.let { data ->
            runCatching {
                val bytes = Base64.decode(data.substringAfter("base64,"), Base64.DEFAULT)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
            }.getOrNull()
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.login_qr_hint), color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (qr != null) {
            Image(qr, null, Modifier.size(180.dp).background(Color.White).padding(8.dp), filterQuality = FilterQuality.None)
        }
        link?.code?.let { Text(it, style = MaterialTheme.typography.headlineMedium, color = Accent) }
        link?.link?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
fun SettingsScreen(nav: Navigator) {
    val profile by Core.flow<Profile>("ctx").collectAsState()
    val server by Core.flow<StreamingServerState>("streaming_server").collectAsState()
    val context = androidx.compose.ui.platform.LocalContext.current
    val playback = remember { io.github.batatinha.stremio.player.PlaybackPreparation.preferences(context) }
    var prepare by remember { mutableStateOf(playback.getBoolean("prepare", false)) }
    var width by remember { mutableStateOf(playback.getString("width", "original") ?: "original") }
    var serverAddress by rememberSaveable { mutableStateOf("") }
    var serverError by remember { mutableStateOf(false) }
    LaunchedEffect(profile?.streamingServerUrl) { serverAddress = profile?.streamingServerUrl.orEmpty() }
    var email by rememberSaveable { mutableStateOf("") }
    var password by rememberSaveable { mutableStateOf("") }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).statusBarsPadding().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.tab_settings), style = MaterialTheme.typography.headlineSmall)
        androidx.compose.foundation.layout.Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { nav.push(Route.Addons) }) { Text(stringResource(R.string.addons)) }
            OutlinedButton(onClick = { nav.push(Route.Stats) }) { Text(stringResource(R.string.stats_title)) }
        }
        ThemePicker()
        ExtensionsSection()
        val user = profile?.email
        if (user != null) {
            Text(stringResource(R.string.logged_in_as, user))
            OutlinedButton(onClick = { Core.send(Actions.logout()) }) { Text(stringResource(R.string.logout)) }
        } else {
            Text(stringResource(R.string.login_hint), color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(
                email, { email = it }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text(stringResource(R.string.email)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
            )
            OutlinedTextField(
                password, { password = it }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text(stringResource(R.string.password)) },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { Core.send(Actions.login(email.trim(), password)) }),
            )
            Button(
                onClick = { Core.send(Actions.login(email.trim(), password)) },
                enabled = email.isNotBlank() && password.isNotEmpty(),
                colors = ButtonDefaults.buttonColors(containerColor = Accent),
            ) { Text(stringResource(R.string.login)) }
            LinkLogin()
        }
        Text(stringResource(R.string.playback), style = MaterialTheme.typography.titleMedium)
        OutlinedButton(onClick = {
            prepare = !prepare
            playback.edit().putBoolean("prepare", prepare).apply()
        }) { Text(stringResource(if (prepare) R.string.prepare_on else R.string.prepare_off)) }
        Text(stringResource(R.string.prepare_hint), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        listOf(
            io.github.batatinha.stremio.player.OwnWork.Subtitles to R.string.own_subtitles,
            io.github.batatinha.stremio.player.OwnWork.Scenes to R.string.own_scenes,
            io.github.batatinha.stremio.player.OwnWork.Xray to R.string.own_xray,
            io.github.batatinha.stremio.player.OwnWork.Intro to R.string.own_intro,
        ).forEach { (work, label) ->
            var on by remember { mutableStateOf(work.on(context)) }
            androidx.compose.foundation.layout.Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(label), Modifier.weight(1f))
                androidx.compose.material3.Switch(on, { on = it; work.set(context, it) })
            }
        }
        val widths = listOf("original", "auto", "3840", "1920", "1280")
        val labels = listOf(stringResource(R.string.resolution_original), stringResource(R.string.resolution_auto), "4K", "1080p", "720p")
        OutlinedButton(onClick = {
            width = widths[(widths.indexOf(width) + 1) % widths.size]
            playback.edit().putString("width", width).apply()
        }) { Text(stringResource(R.string.max_resolution, labels[widths.indexOf(width).coerceAtLeast(0)])) }
        // Anime4K: sharper animation on the GPU (the phone's own modes, lighter than the PC's).
        var anime4k by remember { mutableStateOf(io.github.batatinha.stremio.player.Mpv.anime4KMode(context)) }
        val anime4kLabels = listOf(R.string.anime4k_off, R.string.anime4k_a, R.string.anime4k_b, R.string.anime4k_c).map { stringResource(it) }
        OutlinedButton(onClick = {
            val modes = io.github.batatinha.stremio.player.Mpv.ANIME4K_MODES
            anime4k = modes[(modes.indexOf(anime4k) + 1) % modes.size]
            io.github.batatinha.stremio.player.Mpv.setAnime4K(context, anime4k)
        }) { Text(stringResource(R.string.anime4k_setting, anime4kLabels[io.github.batatinha.stremio.player.Mpv.ANIME4K_MODES.indexOf(anime4k).coerceAtLeast(0)])) }
        var sharpness by remember { mutableStateOf(io.github.batatinha.stremio.player.Mpv.sharpness(context)) }
        val sharpnessLabels = listOf(R.string.sharpness_off, R.string.sharpness_light, R.string.sharpness_medium, R.string.sharpness_strong).map { stringResource(it) }
        OutlinedButton(onClick = {
            val levels = io.github.batatinha.stremio.player.Mpv.SHARPNESS_LEVELS
            sharpness = levels[(levels.indexOf(sharpness) + 1) % levels.size]
            io.github.batatinha.stremio.player.Mpv.setSharpness(context, sharpness)
        }) { Text(stringResource(R.string.sharpness_setting, sharpnessLabels[io.github.batatinha.stremio.player.Mpv.SHARPNESS_LEVELS.indexOf(sharpness).coerceAtLeast(0)])) }
        Text(stringResource(R.string.max_resolution_hint), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(
            serverAddress, { serverAddress = it; serverError = false }, Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.server_address)) }, singleLine = true, isError = serverError,
        )
        OutlinedButton(onClick = {
            val address = serverAddress.trim()
            val uri = runCatching { java.net.URI(address) }.getOrNull()
            if (uri?.scheme !in listOf("http", "https") || uri?.host.isNullOrBlank()) {
                serverError = true
            } else {
                Core.view("ctx")?.optJSONObject("settingsAll")?.let {
                    it.put("streamingServerUrl", address)
                    Core.send(Actions.updateSettings(it), "ctx")
                }
            }
        }) { Text(stringResource(R.string.save_server)) }
        SubtitleStyleSection(profile?.subtitleStyle ?: io.github.batatinha.stremio.core.SubtitleStyle())
        Text(stringResource(R.string.streaming_server), style = MaterialTheme.typography.titleMedium)
        Text(
            if (server?.baseUrl != null) stringResource(R.string.server_online, server?.baseUrl ?: "")
            else stringResource(R.string.server_offline),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (server?.ready == true) {
            val current = server?.cacheBytes
            val sizes = listOf(0L, 256L, 512L, 1024L, 2048L, 5120L, 10240L).map { it * 1048576L }
            val label = when (current) {
                null -> "∞"
                0L -> "0"
                else -> "${current / 1048576L} MiB"
            }
            var choosingCache by rememberSaveable { mutableStateOf(false) }
            androidx.compose.foundation.layout.Box {
                OutlinedButton(onClick = { choosingCache = true }) { Text("Cache · $label") }
                DropdownMenu(expanded = choosingCache, onDismissRequest = { choosingCache = false }) {
                    sizes.forEach { bytes ->
                        DropdownMenuItem(
                            text = { Text("${bytes / 1048576L} MiB") },
                            onClick = {
                                choosingCache = false
                                Core.view("streaming_server")?.optJSONObject("settings")?.let {
                                    Core.send(Actions.updateCache(it, bytes), "streaming_server")
                                }
                            }
                        )
                    }
                }
            }
        }
        OutlinedButton(onClick = { Core.send(Actions.reloadStreamingServer(), "streaming_server") }) {
            Text(stringResource(R.string.reload))
        }
        UpdateSection()
    }
}

/** The installed version, and the latest release from GitHub over it. */
@Composable
private fun UpdateSection() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val state by Updates.state.collectAsState()
    val now = state
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Text(stringResource(R.string.app_version, remember { Updates.installed(context) }), style = MaterialTheme.typography.titleMedium)
    when (now) {
        is Updates.State.Downloading -> Text(stringResource(R.string.update_downloading, now.percent), color = muted)
        Updates.State.Installing -> Text(stringResource(R.string.update_installing), color = muted)
        Updates.State.Latest -> Text(stringResource(R.string.update_latest), color = muted)
        is Updates.State.Failed -> Text(
            stringResource(
                when (now.reason) {
                    Updates.Reason.Network -> R.string.update_failed_network
                    Updates.Reason.NoPackage -> R.string.update_failed_package
                    Updates.Reason.Corrupt -> R.string.update_failed_corrupt
                    Updates.Reason.OtherKey -> R.string.update_failed_key
                    Updates.Reason.Install -> R.string.update_failed_install
                }
            ),
            color = MaterialTheme.colorScheme.error,
        )
        else -> Unit
    }
    if (now is Updates.State.Available) {
        Button(onClick = { scope.launch { Updates.install(context) } }, colors = ButtonDefaults.buttonColors(containerColor = Accent)) {
            Text(stringResource(R.string.update_to, now.version))
        }
    } else {
        val busy = now is Updates.State.Checking || now is Updates.State.Downloading || now is Updates.State.Installing
        OutlinedButton(onClick = { scope.launch { Updates.check(context) } }, enabled = !busy) {
            Text(stringResource(if (now is Updates.State.Checking) R.string.update_checking else R.string.update_check))
        }
    }
}

/** Saves one of the account's settings (UpdateSettings takes the whole object). */
private fun saveSetting(key: String, value: Any) {
    Core.view("ctx")?.optJSONObject("settingsAll")?.let {
        it.put(key, value)
        Core.send(Actions.updateSettings(it), "ctx")
    }
}

/** The next of [options] after [current] (colours compared without case or a missing alpha). */
private fun <T> nextOf(options: List<T>, current: T, same: (T, T) -> Boolean = { a, b -> a == b }): T =
    options[(options.indexOfFirst { same(it, current) } + 1) % options.size]

private fun sameColor(a: String, b: String): Boolean {
    fun full(c: String) = c.trim().uppercase().let { if (it.length == 7) it + "FF" else it }
    return full(a) == full(b)
}

/** Subtitle size, height and colours: the account's, so the TV and web follow. */
@Composable
private fun SubtitleStyleSection(style: io.github.batatinha.stremio.core.SubtitleStyle) {
    Text(stringResource(R.string.subtitles_style), style = MaterialTheme.typography.titleMedium)
    SubtitlePreview(style)
    val sizes = listOf(75, 100, 125, 150, 175, 200, 250)
    OutlinedButton(onClick = { saveSetting("subtitlesSize", nextOf(sizes, style.size)) }) {
        Text(stringResource(R.string.subtitles_size_setting, style.size))
    }
    val offsets = listOf(0, 5, 10, 15, 20, 25, 30, 40, 50)
    OutlinedButton(onClick = { saveSetting("subtitlesOffset", nextOf(offsets, style.offset)) }) {
        Text(stringResource(R.string.subtitles_offset_setting, style.offset))
    }
    val text = listOf("#FFFFFFFF" to R.string.color_white, "#FFFF00FF" to R.string.color_yellow, "#00FFFFFF" to R.string.color_cyan,
        "#00FF00FF" to R.string.color_green, "#FF8800FF" to R.string.color_orange, "#000000FF" to R.string.color_black)
    val background = listOf("#00000000" to R.string.color_none, "#00000080" to R.string.color_black_translucent,
        "#000000FF" to R.string.color_black, "#FFFFFF80" to R.string.color_white_translucent)
    val outline = listOf("#000000FF" to R.string.color_black, "#00000000" to R.string.color_none, "#FFFFFFFF" to R.string.color_white)
    listOf(
        Triple("subtitlesTextColor", R.string.subtitles_text_color, text to style.text),
        Triple("subtitlesBackgroundColor", R.string.subtitles_background_color, background to style.background),
        Triple("subtitlesOutlineColor", R.string.subtitles_outline_color, outline to style.outline),
    ).forEach { (key, title, choice) ->
        val (options, current) = choice
        val label = options.firstOrNull { sameColor(it.first, current) }?.second ?: R.string.color_custom
        OutlinedButton(onClick = { saveSetting(key, nextOf(options.map { it.first }, current, ::sameColor)) }) {
            Text(stringResource(title) + ": " + stringResource(label))
        }
    }
}

/** "#RRGGBBAA" (or "#RRGGBB") to a Compose colour; null when unreadable. */
private fun composeColor(value: String): Color? {
    val hex = value.trim().removePrefix("#")
    val rgba = when (hex.length) { 8 -> hex; 6 -> hex + "FF"; else -> return null }
    val n = rgba.toLongOrNull(16) ?: return null
    return Color(((n shr 24) and 0xFF).toInt(), ((n shr 16) and 0xFF).toInt(), ((n shr 8) and 0xFF).toInt(), (n and 0xFF).toInt())
}

/**
 * A small 16:9 scene with a line of subtitles drawn as the player will: size,
 * height and colours follow the settings as they change. Text only, no image
 * to load.
 */
@Composable
private fun SubtitlePreview(style: io.github.batatinha.stremio.core.SubtitleStyle) {
    val text = composeColor(style.text) ?: Color.White
    val background = composeColor(style.background) ?: Color.Transparent
    val outline = composeColor(style.outline) ?: Color.Black
    val boxed = background.alpha > 0f
    androidx.compose.foundation.layout.BoxWithConstraints(
        Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp))
            .background(Brush.verticalGradient(listOf(Color(0xFF6B8FB5), Color(0xFFC9B48A), Color(0xFF4E5B3A)))),
    ) {
        // mpv's default text is about 1/20 of the picture's height at 100%.
        val fontSize = with(androidx.compose.ui.platform.LocalDensity.current) { (maxHeight * 0.05f * style.size / 100f).toSp() }
        Text(
            stringResource(R.string.subtitles_preview_line),
            Modifier.align(Alignment.BottomCenter)
                .padding(bottom = maxHeight * (style.offset.coerceIn(0, 100) / 100f))
                .background(if (boxed) background else Color.Transparent)
                .padding(horizontal = 4.dp),
            color = text,
            fontSize = fontSize,
            textAlign = TextAlign.Center,
            style = androidx.compose.ui.text.TextStyle(
                shadow = if (boxed || outline.alpha == 0f) null else Shadow(outline, Offset(1.5f, 1.5f), 3f),
            ),
        )
    }
}

