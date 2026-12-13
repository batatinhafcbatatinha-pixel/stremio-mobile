package io.github.batatinha.stremio.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.github.batatinha.stremio.R
import io.github.batatinha.stremio.store.Extensions
import io.github.batatinha.stremio.store.LocalStore
import kotlinx.coroutines.launch

/** Ajustes › Extensões: on/off, remove, install from a link after approving its permissions. */
@Composable
fun ExtensionsSection() {
    val changes by LocalStore.changes.collectAsState(initial = "")
    val installed = remember(changes) { Extensions.list() }
    var asking by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<Extensions.Pending?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val permissionNames = mapOf(
        "player.read" to R.string.ext_perm_player_read, "player.control" to R.string.ext_perm_player_control,
        "metadata.read" to R.string.ext_perm_metadata_read, "ui.notify" to R.string.ext_perm_ui_notify,
        "ui.buttons" to R.string.ext_perm_ui_buttons, "subtitles.add" to R.string.ext_perm_subtitles_add, "network" to R.string.ext_perm_network,
    ).mapValues { stringResource(it.value) }
    Column(verticalArrangement = Arrangement.spacedBy(dp())) {
        Text(stringResource(R.string.extensions), style = MaterialTheme.typography.titleMedium)
        if (installed.isEmpty()) Text(stringResource(R.string.ext_from_other_devices), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        installed.forEach { e ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("${e.manifest.name} ${e.manifest.version}")
                    if (e.manifest.description.isNotEmpty()) Text(e.manifest.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(e.enabled, { Extensions.setEnabled(e.manifest.id, it) })
                TextButton(onClick = { Extensions.remove(e.manifest.id) }) { Text(stringResource(R.string.ext_remove)) }
            }
        }
        OutlinedButton(onClick = { asking = true; error = null }) { Text(stringResource(R.string.ext_install_link)) }
    }
    if (asking) {
        var url by remember { mutableStateOf("https://") }
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text(stringResource(R.string.ext_install_link)) },
            text = {
                Column {
                    OutlinedTextField(url, { url = it.trim() }, singleLine = true, label = { Text(stringResource(R.string.ext_link_hint)) })
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        runCatching { Extensions.prepare(url) }
                            .onSuccess { pending = it; asking = false }
                            .onFailure { error = it.message }
                    }
                }) { Text(stringResource(R.string.load)) }
            },
        )
    }
    pending?.let { p ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text("${p.manifest.name} ${p.manifest.version}") },
            text = {
                Text(p.manifest.permissions.joinToString("\n") { "• " + (permissionNames[it] ?: it) }.ifEmpty { stringResource(R.string.ext_perm_none) })
            },
            confirmButton = {
                TextButton(onClick = { Extensions.confirm(p); pending = null }) {
                    Text(stringResource(if (p.update) R.string.ext_update else R.string.ext_install))
                }
            },
            dismissButton = { TextButton(onClick = { pending = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

private fun dp() = androidx.compose.ui.unit.Dp(4f)
