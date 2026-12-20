// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.voice

import io.sunaro.app.core.store.SecretStore
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Keep the origin and its key in one encrypted value, including across failed settings saves. */
internal enum class VoiceChannel(val slot: String) {
    LISTEN(SecretStore.KEY_VOICE_ASR_API),
    SPEAK(SecretStore.KEY_VOICE_TTS_API);

    private fun vendor(config: VoiceConfig) = if (this == LISTEN) config.asrVendor else config.ttsVendor

    fun url(config: VoiceConfig): String {
        val raw = (if (this == LISTEN) config.asrEndpoint else config.ttsEndpoint).trim().trimEnd('/')
        return when (vendor(config)) {
            VoiceVendor.DEEPSEEK -> raw.ifBlank {
                if (this == LISTEN) VoiceConfig.DEFAULT_DEEPSEEK_ASR else VoiceConfig.DEFAULT_DEEPSEEK_TTS
            }
            VoiceVendor.OPENAI_COMPAT -> {
                val base = raw.ifBlank { VoiceEndpoints.OPENAI_V1 }
                if (VoiceEndpoints.isOfficialOpenAiBase(base)) {
                    if (this == LISTEN) base.ensureOfficialSuffix(VoiceEndpoints.OPENAI_ASR_SUFFIX)
                    else VoiceEndpoints.OPENAI_ORIGIN + VoiceEndpoints.OPENAI_REALTIME_PATH
                } else {
                    val suffix = if (this == LISTEN) "/audio/transcriptions" else "/audio/speech"
                    if (base.endsWith(suffix)) base else base + suffix
                }
            }
            VoiceVendor.SYSTEM_NATIVE -> ""
        }
    }

    private fun String.ensureOfficialSuffix(suffix: String): String {
        if (endsWith(suffix)) return this
        val url = toHttpUrlOrNull()
        val path = url?.encodedPath?.trimEnd('/')
        if (path == "/v1/audio/speech" || path == "/v1/realtime") {
            return VoiceEndpoints.OPENAI_V1 + suffix
        }
        return this + suffix
    }

    fun origin(config: VoiceConfig): String? = origin(url(config))

    private fun origin(raw: String): String? {
        val url = raw.toHttpUrlOrNull() ?: return null
        if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty() ||
            url.query != null || url.fragment != null) return null
        return url.newBuilder().encodedPath("/").build().toString()
    }

    private fun legacyOrigin(config: VoiceConfig): String? {
        if (config.boundVoiceKeys) return null
        // The system vendor preserves the last URL but must never itself use a cloud key.
        return if (vendor(config) == VoiceVendor.SYSTEM_NATIVE) {
            origin(if (this == LISTEN) config.asrEndpoint else config.ttsEndpoint)
        } else origin(config)
    }

    fun dedicated(config: VoiceConfig, stored: String?): String? {
        val expected = origin(config) ?: return null
        if (stored.isNullOrBlank()) return null
        val bound = if ('\n' in stored) stored.substringBefore('\n') else legacyOrigin(config)
        return stored.substringAfter('\n').takeIf { bound == expected && validKey(it) }
    }

    private fun validKey(value: String) = value.isNotEmpty() && value.all { it.code in 33..126 }

    fun valid(config: VoiceConfig, input: String): Boolean {
        if (vendor(config) == VoiceVendor.SYSTEM_NATIVE) return input.isBlank()
        return origin(config) != null && (input.isBlank() || validKey(input.trim()))
    }

    /** Null means leave the encrypted slot untouched. Never rebind an old key to a new service. */
    fun replacement(old: VoiceConfig, next: VoiceConfig, input: String, stored: String?): String? {
        if (input.isNotBlank()) {
            require(valid(next, input))
            return requireNotNull(origin(next)) + "\n" + input.trim()
        }
        if (stored.isNullOrBlank() || !validKey(stored)) return null
        return legacyOrigin(old)?.let { it + "\n" + stored }
    }
}
