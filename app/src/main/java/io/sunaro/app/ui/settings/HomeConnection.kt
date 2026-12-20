// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.world.*
import io.sunaro.app.ui.panels.PillButton
import io.sunaro.app.ui.panels.SettingsGroupCard
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.shell.saveHomeAssistant
import io.sunaro.app.ui.shell.disconnectHome
import io.sunaro.app.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

@Composable
internal fun HomeConnection(vm: SunaroViewModel) {
    val cfg by vm.worldConfig.collectAsStateWithLifecycle()
    val nodes by vm.worldNodes.collectAsStateWithLifecycle()
    val discovery by vm.discovery.collectAsStateWithLifecycle()
    val home = cfg.homeAssistant
    var replacing by remember(home) { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val type = MaterialTheme.typography
    SettingsGroupCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(SunaroSpace.md)) {
            LifeGlyph(SunaroIcons.Home)
            Text(stringResource(R.string.ha_setup_title), style = type.titleLarge)
        }
        if (!home.enabled || replacing) {
            if (replacing) Text(stringResource(R.string.ha_change_hint), style = type.bodyMedium)
            FindHome(vm) { replacing = false }
            if (replacing) PillButton(stringResource(R.string.setup_cancel), { replacing = false }, haptic = true)
        } else {
            val count = nodes.count { it.protocol == WorldProtocol.HOME_ASSISTANT }
            Text(when {
                discovery.loading -> stringResource(R.string.house_check)
                WorldProtocol.HOME_ASSISTANT in discovery.failures -> discovery.homeAssistantMessage().orEmpty()
                count == 0 -> stringResource(R.string.ha_devices_none)
                else -> stringResource(R.string.ha_connected, count)
            }, style = type.bodyMedium)
            var manage by remember { mutableStateOf(false) }
            PillButton(stringResource(R.string.ha_manage), { manage = !manage }, haptic = true)
            if (manage) {
                Text(home.baseUrl, style = type.bodyMedium, color = lensSecondary())
                PillButton(stringResource(R.string.ha_change), { replacing = true }, haptic = true)
                Text(stringResource(R.string.ha_token_end), style = type.bodySmall)
                PillButton(stringResource(R.string.ha_disconnect), {
                    removing = true
                    scope.launch {
                        try { failed = !vm.disconnectHome(home) } finally { removing = false }
                    }
                }, enabled = !removing, haptic = true)
                if (failed) Text(stringResource(R.string.ha_save_failed), color = MaterialTheme.colorScheme.error)
            }
        }
    }
    if (home.enabled && !replacing) {
        DefaultLight(vm, nodes, cfg.defaultLamp, discovery.loading)
    }
}

@Composable
private fun FindHome(vm: SunaroViewModel, done: () -> Unit) {
    val context = LocalContext.current
    var scanning by remember { mutableStateOf(false) }
    var addresses by remember { mutableStateOf(listOf<String>()) }
    var note by remember { mutableIntStateOf(0) }
    var manual by remember { mutableStateOf(false) }
    var input by remember { mutableStateOf("") }
    var chosen by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { scanning = false }
    LaunchedEffect(scanning) {
        if (!scanning) return@LaunchedEffect
        var plain = false
        addresses = emptyList()
        note = 0
        try {
            withTimeoutOrNull(8000) {
                nearbyHomes(context).collect { result ->
                    plain = plain || result.plain
                    addresses = (addresses + result.addresses).distinct()
                }
            }
            if (addresses.isEmpty()) note = if (plain) R.string.ha_scan_plain else R.string.ha_scan_empty
            scanning = false
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            note = R.string.ha_scan_error
            scanning = false
        }
    }
    if (chosen == null) {
        Text(stringResource(R.string.ha_setup_info), style = MaterialTheme.typography.bodyMedium, color = lensSecondary())
        PillButton(stringResource(if (scanning) R.string.ha_scan_active else R.string.ha_scan_start), {
            scanning = !scanning
            manual = false
        }, Modifier.fillMaxWidth(), emphasized = true, haptic = true)
        if (scanning) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (note != 0) Text(stringResource(note), style = MaterialTheme.typography.bodyMedium)
        addresses.forEach { address ->
            OutlinedButton({ scanning = false; chosen = address }, Modifier.fillMaxWidth()) {
                Text(address, color = lensAccent())
            }
        }
        PillButton(stringResource(R.string.ha_manual), {
            scanning = false
            manual = !manual
        }, haptic = true)
        if (manual) {
            val secure = secureHomeAddress(input)
            OutlinedTextField(input, { input = it.take(1024) }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text(stringResource(R.string.hint_ha_url)) }, shape = SunaroRadius.Md)
            if (secure == null && input.isNotBlank()) {
                Text(stringResource(R.string.ha_invalid), color = MaterialTheme.colorScheme.error)
            }
            PillButton(stringResource(R.string.setup_confirm), { chosen = secure },
                enabled = secure != null, haptic = true)
        }
        return
    }
    val address = chosen ?: return
    val scope = rememberCoroutineScope()
    var guide by remember { mutableStateOf(false) }
    var token by remember(address) { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var issue by remember(address) { mutableStateOf<DiscoveryIssue?>(null) }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { visible = false }
    Text(stringResource(R.string.ha_selected), style = MaterialTheme.typography.titleMedium)
    Text(address, style = MaterialTheme.typography.bodyLarge)
    var manualToken by remember(address) { mutableStateOf(false) }
    if (!manualToken) {
        HomeBrowserLogin(vm, address, done, { manualToken = true }, { chosen = null })
        return
    }
    Text(stringResource(R.string.ha_access_hint), style = MaterialTheme.typography.bodySmall, color = lensSecondary())
    PillButton(stringResource(R.string.ha_token_guide), { guide = !guide }, haptic = true)
    if (guide) Text(stringResource(R.string.ha_token_steps), style = MaterialTheme.typography.bodyMedium)
    OutlinedTextField(token, { token = it; failed = false; issue = null }, Modifier.fillMaxWidth(), singleLine = true, enabled = !busy,
        label = { Text(stringResource(R.string.hint_ha_token)) }, shape = SunaroRadius.Md,
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        trailingIcon = {
            TextButton({ visible = !visible }) {
                Text(stringResource(if (visible) R.string.ha_token_hide else R.string.ha_token_show))
            }
        })
    if (failed) Text(stringResource(R.string.ha_save_failed), color = MaterialTheme.colorScheme.error)
    issue?.let {
        val state = DiscoveryState(failures = mapOf(WorldProtocol.HOME_ASSISTANT to it))
        Text(state.homeAssistantMessage().orEmpty(), color = MaterialTheme.colorScheme.error)
    }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    PillButton(stringResource(R.string.ha_connect_now), {
        if (busy) return@PillButton
        busy = true
        visible = false
        failed = false
        issue = null
        scope.launch {
            try {
                failed = !vm.saveHomeAssistant(address, token)
                if (!failed) { token = ""; done() }
            } catch (failure: DiscoveryFailure) {
                issue = failure.issue
            } finally { busy = false }
        }
    }, Modifier.fillMaxWidth(), enabled = !busy && token.trim().isNotBlank() && token.trim().none { it <= ' ' },
        emphasized = true, haptic = true)
    PillButton(stringResource(R.string.setup_back), { token = ""; manualToken = false }, enabled = !busy, haptic = true)
}

@Composable
private fun DefaultLight(vm: SunaroViewModel, nodes: List<PhysicalNode>, saved: DefaultLamp?, loading: Boolean) {
    var picking by remember(saved) { mutableStateOf(false) }
    val candidates = remember(nodes) { nodes.filter { it.eligibleForDefault(nodes) } }
    SettingsGroupCard {
        Text(stringResource(R.string.lamp_default_hint), style = MaterialTheme.typography.bodyMedium)
        if (saved != null) {
            Text(stringResource(R.string.lamp_default_name, saved.name), style = MaterialTheme.typography.titleMedium)
            PillButton(stringResource(R.string.lamp_default_remove), { vm.chooseDefaultLamp(null) }, haptic = true)
        }
        PillButton(stringResource(R.string.lamp_default_pick), { picking = !picking },
            enabled = !loading, emphasized = saved == null, haptic = true)
        if (picking) {
            if (candidates.isEmpty()) Text(stringResource(R.string.lamp_default_missing))
            else Text(stringResource(R.string.lamp_default_choose))
            var limit by remember { mutableIntStateOf(8) }
            candidates.take(limit).forEach { lamp ->
                PillButton(lamp.name, { vm.chooseDefaultLamp(lamp) }, Modifier.fillMaxWidth(), enabled = !loading, haptic = true)
            }
            if (candidates.size > limit) PillButton(stringResource(R.string.house_more_lights), { limit += 8 })
        }
    }
}
