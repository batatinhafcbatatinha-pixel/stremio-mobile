package io.github.batatinha.stremio.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import io.github.batatinha.stremio.R
import io.github.batatinha.stremio.core.Actions
import io.github.batatinha.stremio.core.Addon
import io.github.batatinha.stremio.core.AddonDetails
import io.github.batatinha.stremio.core.Core
import io.github.batatinha.stremio.core.RemoteAddons
import io.github.batatinha.stremio.store.DisabledAddons
import io.github.batatinha.stremio.store.LocalStore

/**
 * Addons, after the web app's screen: the installed ones (turn off keeps them
 * in the account, remove takes them out of it), Stremio's list of others, and
 * installing from an address.
 */
@Composable
fun AddonsScreen() {
    val installed by Core.flow<List<Addon>>("installed_addons").collectAsState()
    val remote by Core.flow<RemoteAddons>("remote_addons").collectAsState()
    var disabled by remember { mutableStateOf(DisabledAddons.list()) }
    val failing = remember { Core.failingAddons() }
    LaunchedEffect(Unit) {
        if (remote?.addons.isNullOrEmpty()) Core.send(Actions.loadRemoteAddons(), "remote_addons")
        LocalStore.changes.collect { if (it == DisabledAddons.KEY) disabled = DisabledAddons.list() }
    }
    var search by rememberSaveable { mutableStateOf("") }
    var removing by remember { mutableStateOf<Addon?>(null) }
    var adding by rememberSaveable { mutableStateOf(false) }
    fun matches(addon: Addon) = search.isBlank() || addon.name.contains(search.trim(), true) || addon.description.contains(search.trim(), true)
    val mine = installed.orEmpty().filter(::matches)
    val others = remember(remote, search) { remote?.addons.orEmpty().filter { !it.installed && matches(it) }.distinctBy { it.transportUrl } }
    LazyColumn(
        Modifier.fillMaxSize().statusBarsPadding(),
        contentPadding = PaddingValues(bottom = 24.dp),
    ) {
        item {
            Row(Modifier.fillMaxWidth().padding(end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                SectionTitle(stringResource(R.string.addons), Modifier.weight(1f))
                OutlinedButton(onClick = { adding = true }) { Text(stringResource(R.string.addon_install_link)) }
            }
        }
        item {
            OutlinedTextField(
                search, { search = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp), singleLine = true,
                label = { Text(stringResource(R.string.addons_search)) },
            )
        }
        item { SectionTitle(stringResource(R.string.addons_installed)) }
        items(mine, key = { "i" + it.transportUrl }) { addon ->
            val on = addon.transportUrl !in disabled
            AddonRow(addon, dim = !on, failing = on && addon.transportUrl in failing, note = when {
                addon.system -> stringResource(R.string.addon_system)
                on -> host(addon)
                else -> stringResource(R.string.addon_off, host(addon))
            }) {
                if (!addon.system) {
                    TextButton(onClick = { removing = addon }) { Text(stringResource(R.string.ext_remove)) }
                    Switch(on, { DisabledAddons.set(addon.transportUrl, !it) })
                }
            }
        }
        item { SectionTitle(stringResource(R.string.addons_discover)) }
        item {
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(remote?.types.orEmpty(), key = { it.request }) { type ->
                    FilterChip(type.selected, { Core.send(Actions.loadRemoteAddons(type.request), "remote_addons") }, label = {
                        Text(if (type.label == "all") stringResource(R.string.addons_all) else typeName(type.label))
                    })
                }
            }
        }
        if (others.isEmpty()) item {
            Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                if (remote == null || remote?.state == "loading" || remote?.state == "idle") CircularProgressIndicator(color = Accent)
                else Text(stringResource(R.string.not_found), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        items(others, key = { "r" + it.transportUrl }) { addon -> AddonRow(addon, note = host(addon)) { InstallButton(addon) } }
    }
    removing?.let { addon ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(stringResource(R.string.addon_remove_question, addon.name)) },
            text = { Text(stringResource(R.string.addon_remove_hint)) },
            confirmButton = {
                TextButton(onClick = {
                    Core.removeAddon(addon.transportUrl)
                    if (addon.transportUrl in disabled) DisabledAddons.set(addon.transportUrl, false)
                    removing = null
                }) { Text(stringResource(R.string.ext_remove)) }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (adding) AddByLink { adding = false }
}

private val Warning = Color(0xFFF5B942)

/** Where it runs. Never the whole address: it may carry a debrid key. */
private fun host(addon: Addon) = Uri.parse(addon.transportUrl).host.orEmpty()

@Composable
private fun AddonRow(addon: Addon, dim: Boolean = false, failing: Boolean = false, note: String, actions: @Composable () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // The initial shows until (or unless) the logo loads.
        Box(Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)).background(Surface2), contentAlignment = Alignment.Center) {
            // The letter shows through a logo with a clear background: one or the other.
            var drawn by remember(addon.logo) { mutableStateOf(false) }
            if (!drawn) Text(addon.name.take(1).uppercase(), color = muted)
            if (addon.logo != null) AsyncImage(addon.logo, null, Modifier.fillMaxSize(), onSuccess = { drawn = true }, alpha = if (dim) 0.4f else 1f, contentScale = ContentScale.Fit)
        }
        Column(Modifier.weight(1f)) {
            Text(addon.name, color = if (dim) muted else MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (failing) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.size(16.dp).background(Warning, CircleShape), contentAlignment = Alignment.Center) {
                    Text("!", color = Color.Black, fontSize = 11.sp, lineHeight = 11.sp, fontWeight = FontWeight.Bold)
                }
                Text(stringResource(R.string.addon_failing), color = Warning, style = MaterialTheme.typography.bodySmall)
            }
            if (addon.description.isNotBlank()) {
                Text(addon.description, color = muted, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Text(note, color = muted, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        actions()
    }
}

/** Install, or its settings page in the browser when it can't be used without them. */
@Composable
private fun InstallButton(addon: Addon, done: () -> Unit = {}) {
    val context = LocalContext.current
    if (addon.needsConfiguration) {
        TextButton(onClick = {
            val page = Uri.parse(addon.transportUrl.removeSuffix("manifest.json") + "configure")
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, page)) }
            done()
        }) { Text(stringResource(R.string.addon_configure)) }
    } else {
        TextButton(onClick = { Core.addAddon(addon.transportUrl); done() }) { Text(stringResource(R.string.ext_install)) }
    }
}

/** Reads the addon at the address, shows what it is, then installs it. */
@Composable
private fun AddByLink(close: () -> Unit) {
    var url by rememberSaveable { mutableStateOf("") }
    var asked by remember { mutableStateOf<String?>(null) }
    val details by Core.flow<AddonDetails>("addon_details").collectAsState()
    // The core keeps the address with https:// in place of stremio://.
    val found = details?.takeIf { asked != null && it.url == asked?.replaceFirst("stremio://", "https://") }
    val addon = found?.addon
    AlertDialog(
        onDismissRequest = close,
        title = { Text(addon?.name ?: stringResource(R.string.addon_install_link)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (addon != null) {
                    if (addon.description.isNotBlank()) Text(addon.description)
                    Text(host(addon), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                } else {
                    OutlinedTextField(url, { url = it.trim(); asked = null }, singleLine = true, label = { Text(stringResource(R.string.addon_link_hint)) })
                    if (asked != null && found?.state == "error") Text(stringResource(R.string.addon_link_failed), color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            if (addon != null) {
                if (addon.installed) TextButton(onClick = close) { Text(stringResource(R.string.addon_already)) } else InstallButton(addon, close)
            } else {
                TextButton(enabled = url.contains("://"), onClick = {
                    asked = url
                    Core.send(Actions.loadAddon(url), "addon_details")
                }) { Text(stringResource(R.string.load)) }
            }
        },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.cancel)) } },
    )
}
