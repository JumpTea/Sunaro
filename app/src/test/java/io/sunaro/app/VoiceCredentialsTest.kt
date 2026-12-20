// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.voice.VoiceChannel
import io.sunaro.app.core.voice.VoiceConfig
import io.sunaro.app.core.voice.VoiceVendor
import org.junit.Assert.*
import org.junit.Test

class VoiceCredentialsTest {
    private val legacy = VoiceConfig()
    private val changed = legacy.copy(
        asrVendor = VoiceVendor.OPENAI_COMPAT, asrEndpoint = "https://voice.example.invalid/v1",
        ttsVendor = VoiceVendor.OPENAI_COMPAT, ttsEndpoint = "https://voice.example.invalid/v1",
        boundVoiceKeys = true
    )

    @Test fun migrationLocksEachExistingSecretToItsOriginalService() {
        for (channel in VoiceChannel.entries) {
            assertEquals("fixture", channel.dedicated(legacy, "fixture"))
            val bound = requireNotNull(channel.replacement(legacy, changed, "", "fixture"))
            assertNull(channel.dedicated(changed, bound))
            assertNull(channel.dedicated(changed, "fixture"))
            assertEquals("fixture", channel.dedicated(legacy.copy(boundVoiceKeys = true), bound))
            assertNull(channel.replacement(changed, legacy, "", bound))
        }
    }

    @Test fun newKeyCannotFollowRedirectedConfigurationOrInflightOldDestination() {
        for (channel in VoiceChannel.entries) {
            val stored = channel.replacement(legacy, changed, "new", "fixture")
            assertNull(channel.dedicated(legacy, stored))
            assertEquals("new", channel.dedicated(changed, stored))
            val same = "https://VOICE.example.invalid:443/other"
            assertEquals("new", channel.dedicated(changed.copy(asrEndpoint = same, ttsEndpoint = same), stored))
            val port = "https://voice.example.invalid:8443"
            assertNull(channel.dedicated(changed.copy(asrEndpoint = port, ttsEndpoint = port), stored))
        }
    }

    @Test fun unsafeOrSystemDestinationsNeverGetKeys() {
        for (channel in VoiceChannel.entries) {
            for (url in listOf("http://voice.example.invalid", "https://id@voice.example.invalid",
                "https://voice.example.invalid/?x=1", "https://voice.example.invalid/#fragment")) {
                val invalid = legacy.copy(asrEndpoint = url, ttsEndpoint = url)
                assertFalse(channel.valid(invalid, "fixture"))
                assertNull(channel.dedicated(invalid, "fixture"))
            }
            val system = legacy.copy(asrVendor = VoiceVendor.SYSTEM_NATIVE, ttsVendor = VoiceVendor.SYSTEM_NATIVE)
            assertTrue(channel.valid(system, ""))
            assertFalse(channel.valid(system, "fixture"))
            assertNull(channel.dedicated(system, "fixture"))
            assertFalse(channel.valid(legacy, "bad\nheader"))
            val stored = channel.replacement(system, changed, "", "fixture")
            assertNull(channel.dedicated(changed, stored))
            assertEquals("fixture", channel.dedicated(legacy, stored))
        }
    }
}
