// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.live

import io.sunaro.app.core.store.SecretStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** This is an opt-in media account. Nothing here is exported in the settings backup. */
internal class LiveAccount(private val secrets: SecretStore) {
    class Profile(val endpoint: LiveEndpoint, val voice: String, val mode: LiveMode, val includeContext: Boolean = true) {
        override fun toString() = "Live profile"
    }

    fun current(): Profile? = decode(secrets.readFresh(SLOT))

    fun credential(profile: Profile): String? {
        val saved = secrets.readFresh(SLOT) ?: return null
        val actual = decode(saved) ?: return null
        if (profile.endpoint != actual.endpoint || profile.voice != actual.voice || profile.mode != actual.mode ||
            profile.includeContext != actual.includeContext) return null
        return saved.substringAfter('\n')
    }

    fun save(profile: Profile, key: String): Boolean {
        val endpoint = profile.endpoint
        val secret = key.trim().ifBlank {
            val stored = secrets.readFresh(SLOT)?.substringAfter('\n')
            endpoint.readKey(stored) ?: return false
        }
        val value = runCatching { encode(profile, secret) }.getOrNull() ?: return false
        return replace(value)
    }

    fun remove() = replace(null)

    private fun replace(value: String?): Boolean {
        if (!secrets.replaceSlot(SLOT, value)) return false
        revision.update { it + 1 }
        return true
    }

    companion object {
        private const val SLOT = "live_omni_account"
        private val revision = MutableStateFlow(0L)
        val changes = revision.asStateFlow()
        val voices = listOf("Tina", "longanlingxin")
        fun encode(profile: Profile, key: String): String {
            require(profile.voice in voices)
            val version = if (profile.includeContext) "v2 " else ""
            return version + profile.voice + " " + profile.mode.name + "\n" + profile.endpoint.bound(key)
        }

        fun decode(saved: String?): Profile? = runCatching {
            val header = saved?.substringBefore('\n') ?: return null
            val meta = header.removePrefix("v2 ")
            val voice = meta.substringBefore(' ').takeIf { it in voices } ?: return null
            val mode = LiveMode.valueOf(meta.substringAfter(' '))
            val binding = saved.substringAfter('\n')
            val host = binding.substringBefore('\n')
            val region = LiveRegion.entries.single { host.endsWith("." + it.location + ".maas.aliyuncs.com") }
            val endpoint = LiveEndpoint(host.substringBefore('.'), region)
            endpoint.readKey(binding) ?: return null
            Profile(endpoint, voice, mode, includeContext = header != meta)
        }.getOrNull()
    }
}
