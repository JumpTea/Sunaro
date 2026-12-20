// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.shell

import io.sunaro.app.core.world.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

internal suspend fun SunaroViewModel.saveMqtt(
    expected: MqttConfig, enabled: Boolean, host: String, port: Int,
    useTls: Boolean, user: String, password: String, prefix: String
): ProtocolSave = saveProtocol {
    val next = if (!enabled) expected.copy(enabled = false) else expected.copy(
        enabled = true, host = host.trim(), port = port, useTls = useTls,
        username = user.trim(), topicPrefix = prefix.trim().ifBlank { "sunaro" }
    )
    core.worldConfig.saveMqtt(
        expected, next, if (enabled) password else "", core.secrets::saveAccount, core.secrets::removeAccount
    )
}

internal suspend fun SunaroViewModel.saveWebhook(
    expected: WebhookConfig, enabled: Boolean, name: String, url: String, token: String
): ProtocolSave = saveProtocol {
    val next = if (!enabled) expected.copy(enabled = false) else {
        val hook = secureHook(url) ?: return@saveProtocol ProtocolSave.NEED_TLS
        expected.copy(enabled = true, endpoints = listOf(WebhookNodeSpec("primary", name, hook.toString())))
    }
    core.worldConfig.saveHook(
        expected, next, if (enabled) token.trim() else "", core.secrets::saveAccount, core.secrets::removeAccount
    )
}

private suspend fun SunaroViewModel.saveProtocol(block: () -> ProtocolSave): ProtocolSave =
    withContext(Dispatchers.IO + NonCancellable) {
        runCatching(block).getOrDefault(ProtocolSave.FAILED).also {
            if (it == ProtocolSave.SAVED) {
                core.conversation.invalidateHomeConfirmations()
                refreshWorldNodes()
            }
        }
    }
