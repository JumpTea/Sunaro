// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core

import io.sunaro.app.core.brain.BrainConfig
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.core.voice.VoiceConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable

@Serializable
data class TranscriptConfig(
    val enabled: Boolean = false,
    val treeUri: String = "",
    val cloudTranscribe: Boolean = false,
    val model: String = "whisper-1"
)

@Serializable
data class NotificationFilterConfig(
    val blockOtpCodes: Boolean = true,
    val collapseBurstWindowSec: Int = 15,
    val mutedPackages: Set<String> = emptySet()
)

@Serializable
enum class DeferralPermission { UNDECIDED, ALLOWED, DECLINED }

@Serializable
data class CoreSettings(
    val letters: io.sunaro.app.core.letters.LetterAccess = io.sunaro.app.core.letters.LetterAccess(),
    val persona: io.sunaro.app.core.brain.HomePersona = io.sunaro.app.core.brain.HomePersona.SOLANO,
    val showAdvancedTiers: Boolean = false,
    val l2Enabled: Boolean = false,
    val globalComfortOverlay: Boolean = false,
    val access: AccessOptions = AccessOptions(),
    val modelHintSeen: Boolean = false,
    // null until the first Live disclosure. Only an explicit selection enables capture.
    val saveLiveMedia: Boolean? = null,
    val backgroundDigestEnabled: Boolean = false,
    val digestIntervalMin: Int = 30,
    val streamReply: Boolean = false,
    val usageSeconds: Long = 0L,
    val dshGoHintDismissed: Boolean = false,
    val dshGoPackage: String = "",
    val transcript: TranscriptConfig = TranscriptConfig(),
    val brain: BrainConfig = BrainConfig(),
    val visionBrain: BrainConfig = BrainConfig(),
    val dreamingEnabled: Boolean = false,
    val memoryDeferral: DeferralPermission = DeferralPermission.UNDECIDED,
    val dreamIntervalHours: Int = 12,
    val hapticsEnabled: Boolean = true,
    val notifFilter: NotificationFilterConfig = NotificationFilterConfig(),
    val voice: VoiceConfig = VoiceConfig(smartDuplex = true)
)

// Apply the everyday preferences together. Device, sharing and provider grants stay independent.
internal fun CoreSettings.withIntelligence(level: Int) = copy(
    letters = letters.withInitiative(level),
    streamReply = level >= 1,
    voice = voice.copy(smartDuplex = level >= 1, quickReply = level == 2, fullDuplex = level == 2,
        preferAccount = level == 2 || voice.preferAccount)
)

// Account-specific consent cannot carry over when another account is connected.
internal fun CoreSettings.resetAccountUses(): CoreSettings {
    // Default installs keep the first-connection default; an actual model or third-tier use is revoked.
    val hadModelUse = letters.destination.isNotEmpty() || letters.independentChat ||
        letters.reflectSince > 0 || letters.cloudSince > 0 || letters.initiativeLevel == 2
    val cleared = letters.offline().let { if (hadModelUse) it.copy(useConnectedModel = false) else it }
    return copy(
        letters = cleared,
        voice = voice.copy(accountVoice = false),
        access = access.withAccountDream(false).copy(accountVision = false)
    )
}

class CoreSettingsRepository(private val store: JsonStore) {
    private val lock = Any()
    private val _settings = MutableStateFlow(
        store.readOrDefault(STORE_NAME, CoreSettings.serializer()) { CoreSettings() }
    )
    val settings: StateFlow<CoreSettings> = _settings.asStateFlow()

    fun current(): CoreSettings = _settings.value

    fun update(transform: (CoreSettings) -> CoreSettings) = synchronized(lock) {
        val before = _settings.value
        val candidate = transform(before)
        val next = if (before.brain != candidate.brain)
            candidate.copy(letters = candidate.letters.offline().copy(useConnectedModel = false))
        else candidate
        if (!store.write(STORE_NAME, CoreSettings.serializer(), next)) return@synchronized false
        _settings.value = next
        true
    }

    companion object {
        private const val STORE_NAME = "core_settings"
    }
}
