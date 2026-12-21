// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.brain

import io.sunaro.app.core.CoreSettings
import io.sunaro.app.core.store.CoreHttp
import io.sunaro.app.core.store.SecretStore
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private fun secureApiEndpoint(raw: String): Boolean {
    if (raw.isEmpty() || raw.any { it.isISOControl() || it.isWhitespace() }) return false
    val address = raw.toHttpUrlOrNull() ?: return false
    return address.isHttps && address.username.isEmpty() && address.password.isEmpty() &&
        address.query == null && address.fragment == null
}

/** Settings and encrypted keys live in separate stores. A read spanning edits fails closed. */
internal fun apiCredentials(
    primary: () -> BrainConfig,
    vision: (() -> BrainConfig)?,
    read: (String) -> String?
): Pair<BrainConfig, String> {
    val main = primary()
    val camera = vision?.invoke()
    val destination = if (camera == null) main else main.copy(
        endpoint = camera.endpoint.ifBlank { main.endpoint },
        model = camera.model.ifBlank { main.model }
    )
    if (!secureApiEndpoint(destination.endpoint)) return destination to ""
    val dedicated = if (camera != null) read(SecretStore.KEY_VISION_API).orEmpty() else ""
    val key = dedicated.ifBlank {
        if (camera == null || CoreHttp.sameSecureOrigin(main.endpoint, destination.endpoint)) {
            read(SecretStore.KEY_BRAIN_API).orEmpty()
        } else ""
    }
    if (main != primary() || camera != vision?.invoke()) return destination to ""
    return destination to key
}

internal enum class ApiChange {
    OK, INVALID, KEY_CONFLICT, VISION_CONFLICT, SAVE_FAILED;

    companion object {
        /** A key with no explicit vision address follows the primary model's origin as well. */
        fun inspect(current: CoreSettings, next: BrainConfig, savedKey: Boolean, visionKey: Boolean): ApiChange {
            if (!secureApiEndpoint(next.endpoint) || next.model.isBlank()) return INVALID
            if (!CoreHttp.sameSecureOrigin(current.brain.endpoint, next.endpoint)) {
                if (savedKey) return KEY_CONFLICT
                if (visionKey && current.visionBrain.endpoint.isBlank()) return VISION_CONFLICT
            }
            return OK
        }
    }
}
