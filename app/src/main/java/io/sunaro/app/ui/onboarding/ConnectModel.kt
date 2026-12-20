// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.onboarding

import android.content.Intent
import androidx.core.net.toUri
import io.sunaro.app.ui.panels.HairlineDivider
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.sunaro.app.ui.theme.SunaroIcons
import io.sunaro.app.ui.theme.SunaroSpace
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.core.brain.DeepSeekAccount
import io.sunaro.app.core.brain.ApiChange
import io.sunaro.app.core.brain.VisionTarget
import kotlinx.coroutines.launch
import androidx.compose.ui.text.input.PasswordVisualTransformation

@Composable
internal fun ModelPrompt(vm: SunaroViewModel, close: () -> Unit) {
    val signedIn by vm.core.deepSeekChat.signedIn.collectAsStateWithLifecycle()
    val mode by vm.brainMode.collectAsStateWithLifecycle()
    val accountState by vm.core.deepSeekChat.session.state.collectAsStateWithLifecycle()
    val whale by vm.whaleReady.collectAsStateWithLifecycle()
    val dedicated = vm.core.conversation.whale
    val connected = if (dedicated) whale else signedIn || mode == io.sunaro.app.core.brain.BrainMode.CLOUD
    fun finish() {
        vm.core.deepSeekChat.session.cancel()
        close()
    }
    AlertDialog(onDismissRequest = ::finish,
        title = { Text(stringResource(R.string.setup_model)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(SunaroSpace.md)) {
                if (!connected) Text(stringResource(if (dedicated) R.string.whale_login_hint else R.string.setup_prompt))
                ConnectModel(vm)
            }
        },
        confirmButton = {
            ModelButton(stringResource(if (connected) R.string.setup_done else R.string.setup_later),
                if (connected) SunaroIcons.Check else SunaroIcons.Back, primary = connected,
                enabled = !accountState.working, onClick = ::finish)
        })
}

@Composable
internal fun ConnectModel(vm: SunaroViewModel) {
    var key by remember { mutableStateOf("") }
    var result by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var useApi by rememberSaveable { mutableStateOf(false) }
    var resourcesOpen by rememberSaveable { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val status by vm.core.deepSeekChat.session.state.collectAsStateWithLifecycle()
    DeepSeekSignIn(vm)
    HairlineDivider()
    ModelDisclosure(stringResource(R.string.seek_more_api), SunaroIcons.Settings, useApi, enabled = !busy && !status.working) {
        focus.clearFocus()
        useApi = it
    }
    if (!useApi) return
    OutlinedTextField(key, { key = it.trim(); result = "" }, Modifier.fillMaxWidth(), singleLine = true, enabled = !busy,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
        visualTransformation = PasswordVisualTransformation(), label = { Text(stringResource(R.string.setup_key)) })
    Text(stringResource(R.string.ds_api_note), style = MaterialTheme.typography.bodySmall)
    ModelButton(stringResource(if (busy) R.string.setup_testing else R.string.setup_save), SunaroIcons.Check,
        enabled = key.isNotBlank() && !busy && !status.working) {
        focus.clearFocus()
        busy = true
        scope.launch {
            try {
                val saved = vm.saveBrain(DeepSeekAccount.ENDPOINT, VisionTarget.FLASH, key)
                result = if (saved == ApiChange.OK) {
                    key = ""
                    vm.core.brain.testCloudConnection().message
                } else context.getString(saved.message())
            } finally { busy = false }
        }
    }
    if (result.isNotBlank()) Text(result, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    ModelDisclosure(stringResource(R.string.seek_link_tools), SunaroIcons.Link, resourcesOpen) { resourcesOpen = it }
    if (resourcesOpen) DeepSeekLinks(vm)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DeepSeekLinks(vm: SunaroViewModel) {
    val context = LocalContext.current
    val settings by vm.settings.collectAsStateWithLifecycle()
    val mode by vm.brainMode.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val failed = stringResource(R.string.setup_failed)
    var balance by remember(settings.brain, mode) { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    fun open(path: String) {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, "https://platform.deepseek.com/$path".toUri())) }
            .onFailure { android.widget.Toast.makeText(context, failed, android.widget.Toast.LENGTH_SHORT).show() }
    }
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        listOf(R.string.setup_signup to "", R.string.setup_api to "api_keys", R.string.setup_pay to "top_up",
            R.string.setup_usage to "usage").forEach { (label, path) ->
            FilledTonalButton({ open(path) }) {
                Text(stringResource(label), style = MaterialTheme.typography.labelLarge)
            }
        }
    }
    if (DeepSeekAccount.official(settings.brain.endpoint) && mode == io.sunaro.app.core.brain.BrainMode.CLOUD) {
        FilledTonalButton(onClick = {
            busy = true
            scope.launch {
                try { balance = DeepSeekAccount.balance(vm.core.secrets) { vm.core.settings.current().brain } }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { balance = failed }
                finally { busy = false }
            }
        }, enabled = !busy) { Text(stringResource(R.string.setup_balance)) }
        if (balance.isNotEmpty()) Text(balance)
    }
}
