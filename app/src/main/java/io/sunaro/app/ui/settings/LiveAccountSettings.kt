// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.core.live.LiveAccount
import io.sunaro.app.core.live.LiveMode
import io.sunaro.app.core.live.LiveRegion
import io.sunaro.app.core.live.LiveEndpoint
import io.sunaro.app.ui.shell.SunaroViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable private fun LiveRegion.label() =
    stringResource(if (this == LiveRegion.BEIJING) R.string.live_region_bj else R.string.live_region_sg)

@Composable internal fun LiveMode.title() = stringResource(when (this) {
    LiveMode.SMART -> R.string.live_mode_smart
    LiveMode.FULL -> R.string.live_mode_full
    LiveMode.HALF -> R.string.live_mode_half
})

@Composable internal fun LiveAccountSettings(vm: SunaroViewModel) {
    val account = remember(vm) { LiveAccount(vm.core.secrets) }
    var edit by remember { mutableStateOf(false) }
    val profile by produceState<LiveAccount.Profile?>(null, edit) {
        value = withContext(Dispatchers.IO) { account.current() }
    }
    ListItem(
        headlineContent = { Text(stringResource(R.string.live_service)) },
        supportingContent = {
            val value = profile
            Text(if (value == null) stringResource(R.string.live_service_pick)
                else stringResource(R.string.live_service_summary, value.endpoint.region.label(), value.mode.title()))
        },
        trailingContent = {
            TextButton(onClick = { edit = true }) { Text(stringResource(R.string.live_account_change)) }
        },
        colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent)
    )
    if (edit) LiveAccountDialog(vm) { edit = false }
}

@Composable internal fun LiveAccountDialog(vm: SunaroViewModel, onFinished: (Boolean) -> Unit) {
    val account = remember(vm) { LiveAccount(vm.core.secrets) }
    val scope = rememberCoroutineScope()
    var loaded by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    var previous by remember { mutableStateOf<LiveAccount.Profile?>(null) }
    var workspace by remember { mutableStateOf("") }
    var region by remember { mutableStateOf(LiveRegion.BEIJING) }
    var mode by remember { mutableStateOf(LiveMode.SMART) }
    var includeContext by remember { mutableStateOf(true) }
    var voice by remember { mutableStateOf(LiveAccount.voices.first()) }
    // Never restore a key into a text field, a saved state handle or a backup.
    var secret by remember { mutableStateOf("") }
    LaunchedEffect(account) {
        previous = withContext(Dispatchers.IO) { account.current() }
        previous?.let {
            workspace = it.endpoint.workspace
            region = it.endpoint.region
            voice = it.voice
            mode = it.mode
            includeContext = it.includeContext
        }
        loaded = true
    }
    val endpoint = remember(workspace, region) {
        runCatching { LiveEndpoint(workspace.trim(), region) }.getOrNull()
    }
    val keep = endpoint != null && previous?.endpoint == endpoint
    fun finish(saved: Boolean) {
        secret = ""
        onFinished(saved)
    }
    fun store(clear: Boolean) {
        if (saving) return
        saving = true
        val input = secret
        val profile = endpoint?.let { LiveAccount.Profile(it, voice, mode, includeContext) }
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                if (clear) account.remove() else profile != null && account.save(profile, input)
            }
            saving = false
            if (ok) {
                finish(!clear)
            } else error = true
        }
    }
    AlertDialog(
        onDismissRequest = { if (!saving) finish(false) },
        title = { Text(stringResource(R.string.live_service)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Qwen3.8 Omni Flash Realtime", style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.live_service_notice), style = MaterialTheme.typography.bodySmall)
                if (!loaded) LinearProgressIndicator()
                else {
                    Options(LiveRegion.entries, region, { it.label() }) { region = it; secret = "" }
                    OutlinedTextField(workspace, { workspace = it.trim().lowercase(); secret = "" },
                        Modifier.fillMaxWidth(), enabled = !saving, singleLine = true,
                        label = { Text(stringResource(R.string.live_workspace)) })
                    OutlinedTextField(secret, { secret = it }, Modifier.fillMaxWidth(),
                        enabled = !saving, singleLine = true, visualTransformation = PasswordVisualTransformation(),
                        label = { Text(stringResource(R.string.live_secret)) },
                        supportingText = if (keep) ({ Text(stringResource(R.string.live_unchanged)) }) else null)
                    Text(stringResource(R.string.live_voice_name))
                    Options(LiveAccount.voices, voice, { it }) { voice = it }
                    Text(stringResource(R.string.live_voice_mode))
                    Options(LiveMode.entries, mode, { it.title() }) { mode = it }
                    Text(stringResource(R.string.live_voice_mode_hint), style = MaterialTheme.typography.bodySmall)
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .toggleable(includeContext, enabled = !saving, role = Role.Switch) { includeContext = it },
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.live_context), Modifier.weight(1f).padding(end = 12.dp),
                            style = MaterialTheme.typography.bodyMedium)
                        Switch(checked = includeContext, onCheckedChange = null, enabled = !saving)
                    }
                    if (previous != null) TextButton(enabled = !saving, onClick = { store(true) }) {
                        Text(stringResource(R.string.live_account_forget), color = MaterialTheme.colorScheme.error)
                    }
                    if (error) Text(stringResource(R.string.live_account_error), color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(enabled = loaded && !saving && endpoint != null && (keep || secret.isNotBlank()),
                onClick = { store(false) }) { Text(stringResource(R.string.live_account_save)) }
        },
        dismissButton = {
            TextButton(enabled = !saving, onClick = { finish(false) }) { Text(stringResource(R.string.live_account_cancel)) }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun <T> Options(items: List<T>, selected: T, label: @Composable (T) -> String, set: (T) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items.forEach { item ->
            FilterChip(selected == item, onClick = { if (selected != item) set(item) }, label = { Text(label(item)) })
        }
    }
}
