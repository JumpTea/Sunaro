// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.world

import io.sunaro.app.core.store.SecretStore
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal enum class ProtocolSave { SAVED, INVALID, NEED_TLS, FAILED }

internal fun secureHook(raw: String): HttpUrl? {
    val input = raw.trim()
    if (input.isEmpty() || input.hasUnsafeTextChars() ||
        input.any { it.isWhitespace() || it == '\\' }) return null
    val url = try {
        (if ("://" in input) input else "https://$input").toHttpUrlOrNull()
    } catch (_: IllegalArgumentException) {
        null
    } ?: return null
    return url.takeIf {
        it.isHttps && it.username.isEmpty() && it.password.isEmpty() && it.fragment == null
    }
}

internal val MqttConfig.slot get() =
    if (alternateSlot) SecretStore.KEY_MQTT_PASSWORD + "_alt" else SecretStore.KEY_MQTT_PASSWORD
internal val WebhookConfig.slot get() =
    if (alternateSlot) SecretStore.KEY_WEBHOOK_TOKEN + "_alt" else SecretStore.KEY_WEBHOOK_TOKEN

internal fun MqttConfig.sameServer(old: MqttConfig) =
    host.equals(old.host, ignoreCase = true) && port == old.port && username == old.username && useTls == old.useTls

internal fun MqttConfig.checkConnection(hasPassword: Boolean): ProtocolSave {
    if (!useTls && (hasPassword || username.isNotEmpty())) return ProtocolSave.NEED_TLS
    if (port !in 1..65535 || host.isBlank() ||
        host.hasUnsafeTextChars() || host.any { it.isWhitespace() || it in "/@?#\\" } ||
        topicPrefix.trim('/').isEmpty() || topicPrefix.hasUnsafeTextChars() || topicPrefix.any { it in "#+" } ||
        username.hasUnsafeTextChars() ||
        (hasPassword && username.isBlank())) return ProtocolSave.INVALID
    return ProtocolSave.SAVED
}

/** Tokens are specific to the exact HTTPS endpoint, including its path and query. */
internal fun WebhookConfig.sameEndpoint(old: WebhookConfig): Boolean {
    val url = endpoints.singleOrNull()?.let { secureHook(it.url) } ?: return false
    return url == old.endpoints.singleOrNull()?.let { secureHook(it.url) }
}

internal fun validHookToken(value: String) = value.length <= 8192 && value.all { it in '!'..'~' }
