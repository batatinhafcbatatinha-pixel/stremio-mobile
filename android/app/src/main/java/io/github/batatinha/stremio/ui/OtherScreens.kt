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
import kotlinx.coroutines.delay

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
        OutlinedButton(onClick = { nav.push(Route.Stats) }) { Text(stringResource(R.string.stats_title)) }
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
        Text(stringResource(R.string.streaming_server), style = MaterialTheme.typography.titleMedium)
        Text(
            if (server?.baseUrl != null) stringResource(R.string.server_online, server?.baseUrl ?: "")
            else stringResource(R.string.server_offline),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(onClick = { Core.send(Actions.reloadStreamingServer(), "streaming_server") }) {
            Text(stringResource(R.string.reload))
        }
    }
}
