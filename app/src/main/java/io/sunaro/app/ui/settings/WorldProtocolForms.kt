// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import io.sunaro.app.core.world.ProtocolSave
import io.sunaro.app.ui.shell.saveMqtt
import io.sunaro.app.ui.shell.saveWebhook
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import io.sunaro.app.R
import io.sunaro.app.core.world.WorldConfig
import io.sunaro.app.ui.panels.PillButton
import io.sunaro.app.ui.panels.ToggleRow
import io.sunaro.app.ui.shell.SunaroViewModel

@Composable
internal fun MqttForm(worldCfg: WorldConfig, vm: SunaroViewModel) {
    var mqEnabled by remember(worldCfg.mqtt.enabled) { mutableStateOf(worldCfg.mqtt.enabled) }
    var mqHost by remember(worldCfg.mqtt.host) { mutableStateOf(worldCfg.mqtt.host) }
    var mqPort by remember(worldCfg.mqtt.port) { mutableStateOf(worldCfg.mqtt.port.toString()) }
    var mqPrefix by remember(worldCfg.mqtt.topicPrefix) { mutableStateOf(worldCfg.mqtt.topicPrefix) }
    var mqUser by remember(worldCfg.mqtt.username) { mutableStateOf(worldCfg.mqtt.username) }
    var mqTls by remember(worldCfg.mqtt.useTls) { mutableStateOf(worldCfg.mqtt.useTls) }
    var mqPass by remember(worldCfg.mqtt.connection) { mutableStateOf("") }
    var showPass by remember(worldCfg.mqtt.connection) { mutableStateOf(false) }
    fun forgetPassword() {
        mqPass = ""
        showPass = false
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { showPass = false }

    ToggleRow(
        label = stringResource(R.string.toggle_mqtt_enable),
        checked = mqEnabled,
        onCheckedChange = { forgetPassword(); mqEnabled = it }
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = mqHost,
            onValueChange = { if (it != mqHost) forgetPassword(); mqHost = it },
            placeholder = { Text(stringResource(R.string.hint_mqtt_host)) },
            singleLine = true,
            modifier = Modifier.weight(1.6f)
        )
        OutlinedTextField(
            value = mqPort,
            onValueChange = { if (it != mqPort) forgetPassword(); mqPort = it },
            placeholder = { Text(stringResource(R.string.hint_mqtt_port)) },
            singleLine = true,
            modifier = Modifier.weight(0.8f)
        )
    }
    OutlinedTextField(
        value = mqPrefix,
        onValueChange = { mqPrefix = it },
        placeholder = { Text(stringResource(R.string.hint_mqtt_prefix)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = mqUser,
            onValueChange = { if (it != mqUser) forgetPassword(); mqUser = it },
            placeholder = { Text(stringResource(R.string.hint_mqtt_user)) },
            singleLine = true,
            modifier = Modifier.weight(1f)
        )
        OutlinedTextField(
            value = mqPass,
            onValueChange = { mqPass = it },
            placeholder = { Text(stringResource(R.string.hint_mqtt_pass)) },
            visualTransformation = if (showPass) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                TextButton(onClick = { showPass = !showPass }) {
                    Text(stringResource(if (showPass) R.string.ha_token_hide else R.string.ha_token_show), style = MaterialTheme.typography.labelSmall)
                }
            },
            singleLine = true,
            modifier = Modifier.weight(1f)
        )
    }
    ToggleRow(
        label = stringResource(R.string.toggle_mqtt_tls),
        checked = mqTls,
        onCheckedChange = { forgetPassword(); mqTls = it }
    )
    SaveConnection(R.string.action_save_mqtt, R.string.mqtt_safety, R.string.mqtt_tls_needed) {
        val port = mqPort.trim().toIntOrNull()
        if (port == null || port !in 1..65535) ProtocolSave.INVALID
        else vm.saveMqtt(worldCfg.mqtt, mqEnabled, mqHost, port, mqTls, mqUser, mqPass, mqPrefix)
            .also { if (it == ProtocolSave.SAVED) forgetPassword() }
    }
}

@Composable
internal fun WebhookForm(worldCfg: WorldConfig, vm: SunaroViewModel) {
    val first = worldCfg.webhook.endpoints.firstOrNull()
    var whEnabled by remember(worldCfg.webhook.enabled) { mutableStateOf(worldCfg.webhook.enabled) }
    var whName by remember(first?.name) { mutableStateOf(first?.name.orEmpty()) }
    var whUrl by remember(first?.url) { mutableStateOf(first?.url.orEmpty()) }
    var whToken by remember(worldCfg.webhook.connection) { mutableStateOf("") }
    var showToken by remember(worldCfg.webhook.connection) { mutableStateOf(false) }
    fun forgetToken() {
        whToken = ""
        showToken = false
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { showToken = false }

    ToggleRow(
        label = stringResource(R.string.toggle_webhook_enable),
        checked = whEnabled,
        onCheckedChange = { forgetToken(); whEnabled = it }
    )
    OutlinedTextField(
        value = whName,
        onValueChange = { whName = it },
        placeholder = { Text(stringResource(R.string.hint_webhook_name)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
    OutlinedTextField(
        value = whUrl,
        onValueChange = { if (it != whUrl) forgetToken(); whUrl = it },
        placeholder = { Text(stringResource(R.string.hint_webhook_url)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
    OutlinedTextField(
        value = whToken,
        onValueChange = { whToken = it },
        placeholder = { Text(stringResource(R.string.hint_webhook_token)) },
        visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
        trailingIcon = {
            TextButton(onClick = { showToken = !showToken }) {
                Text(stringResource(if (showToken) R.string.ha_token_hide else R.string.ha_token_show), style = MaterialTheme.typography.labelSmall)
            }
        },
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
    val defaultName = stringResource(R.string.hook_default)
    SaveConnection(R.string.action_save_webhook, R.string.hook_safety, R.string.hook_tls_needed) {
        vm.saveWebhook(worldCfg.webhook, whEnabled, whName.trim().ifEmpty { defaultName }, whUrl.trim(), whToken)
            .also { if (it == ProtocolSave.SAVED) forgetToken() }
    }
}

@Composable
private fun SaveConnection(label: Int, hint: Int, tls: Int, save: suspend () -> ProtocolSave) {
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf(false) }
    var state by remember { mutableStateOf<ProtocolSave?>(null) }
    Text(stringResource(hint), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    PillButton(text = stringResource(label), enabled = !pending, emphasized = true,
        modifier = Modifier.fillMaxWidth(), onClick = {
            if (pending) return@PillButton
            pending = true
            scope.launch {
                try {
                    state = save()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    state = ProtocolSave.FAILED
                } finally {
                    pending = false
                }
            }
        })
    state?.let { result ->
        val message = when (result) {
            ProtocolSave.SAVED -> R.string.msg_world_saved
            ProtocolSave.INVALID -> R.string.connection_invalid
            ProtocolSave.NEED_TLS -> tls
            ProtocolSave.FAILED -> R.string.connection_failed
        }
        Text(stringResource(message), style = MaterialTheme.typography.bodyMedium,
            color = if (result == ProtocolSave.SAVED) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.error)
    }
}
