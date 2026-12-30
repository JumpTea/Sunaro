// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core

import io.sunaro.app.core.brain.BrainConfig
import io.sunaro.app.core.letters.LetterTarget
import io.sunaro.app.core.letters.RoutineAuthority
import io.sunaro.app.core.letters.RoutineScheduler
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.core.voice.VoiceConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

internal fun clampDigestIntervalMin(value: Int): Int = value.coerceIn(15, 1440)
internal fun clampDreamIntervalHours(value: Int): Int = value.coerceIn(1, 168)
internal fun clampUsageSeconds(value: Long): Long = value.coerceAtLeast(0L)
internal fun clampBurstWindowSec(value: Int): Int = value.coerceIn(0, 120)

internal object DigestIntervalSerializer : KSerializer<Int> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("io.sunaro.app.core.DigestIntervalMin", PrimitiveKind.INT)
    override fun serialize(encoder: Encoder, value: Int) = encoder.encodeInt(clampDigestIntervalMin(value))
    override fun deserialize(decoder: Decoder): Int = clampDigestIntervalMin(decoder.decodeInt())
}

internal object DreamIntervalSerializer : KSerializer<Int> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("io.sunaro.app.core.DreamIntervalHours", PrimitiveKind.INT)
    override fun serialize(encoder: Encoder, value: Int) = encoder.encodeInt(clampDreamIntervalHours(value))
    override fun deserialize(decoder: Decoder): Int = clampDreamIntervalHours(decoder.decodeInt())
}

internal object UsageSecondsSerializer : KSerializer<Long> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("io.sunaro.app.core.UsageSeconds", PrimitiveKind.LONG)
    override fun serialize(encoder: Encoder, value: Long) = encoder.encodeLong(clampUsageSeconds(value))
    override fun deserialize(decoder: Decoder): Long = clampUsageSeconds(decoder.decodeLong())
}

internal object BurstWindowSerializer : KSerializer<Int> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("io.sunaro.app.core.CollapseBurstWindowSec", PrimitiveKind.INT)
    override fun serialize(encoder: Encoder, value: Int) = encoder.encodeInt(clampBurstWindowSec(value))
    override fun deserialize(decoder: Decoder): Int = clampBurstWindowSec(decoder.decodeInt())
}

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
    @Serializable(with = BurstWindowSerializer::class)
    val collapseBurstWindowSec: Int = 15,
    val mutedPackages: Set<String> = emptySet()
)

@Serializable
data class CoreSettings(
    val letters: io.sunaro.app.core.letters.LetterAccess = io.sunaro.app.core.letters.LetterAccess(),
    val cardId: String = "",
    val persona: io.sunaro.app.core.brain.HomePersona = io.sunaro.app.core.brain.HomePersona.DEFAULT,
    val showAdvancedTiers: Boolean = false,
    val l2Enabled: Boolean = false,
    val globalComfortOverlay: Boolean = false,
    val access: AccessOptions = AccessOptions(),
    val modelHintSeen: Boolean = false,
    // Only an explicit choice in Settings enables media capture.
    val saveLiveMedia: Boolean? = null,
    val backgroundDigestEnabled: Boolean = false,
    @Serializable(with = DigestIntervalSerializer::class)
    val digestIntervalMin: Int = 30,
    val streamReply: Boolean = false,
    @Serializable(with = UsageSecondsSerializer::class)
    val usageSeconds: Long = 0L,
    val dshGoHintDismissed: Boolean = false,
    val dshGoPackage: String = "",
    val transcript: TranscriptConfig = TranscriptConfig(),
    val brain: BrainConfig = BrainConfig(),
    val visionBrain: BrainConfig = BrainConfig(),
    val dreamingEnabled: Boolean = false,
    @Serializable(with = DreamIntervalSerializer::class)
    val dreamIntervalHours: Int = 12,
    val hapticsEnabled: Boolean = true,
    val notifFilter: NotificationFilterConfig = NotificationFilterConfig(),
    val voice: VoiceConfig = VoiceConfig(smartDuplex = true),
    val preferHomeApi: Boolean = false,
    val dynamicIslandEnabled: Boolean = true,
    val globalFloatingOrbEnabled: Boolean = false,
    val floatingOrbEdgeSnap: Boolean = true,
    val floatingOrbIdleOpacity: Float = 0.72f
)

internal fun CoreSettings.sanitized(): CoreSettings = copy(
    floatingOrbIdleOpacity = if (floatingOrbIdleOpacity.isFinite()) floatingOrbIdleOpacity.coerceIn(0.35f, 1f) else 0.72f,
    digestIntervalMin = clampDigestIntervalMin(digestIntervalMin),
    usageSeconds = clampUsageSeconds(usageSeconds),
    dreamIntervalHours = clampDreamIntervalHours(dreamIntervalHours),
    notifFilter = notifFilter.copy(
        collapseBurstWindowSec = clampBurstWindowSec(notifFilter.collapseBurstWindowSec)
    )
)

// Apply the everyday preferences together. Device, sharing and provider grants stay independent.
internal fun CoreSettings.withIntelligence(level: Int): CoreSettings {
    val safeLevel = level.coerceIn(0, 2)
    return copy(
        letters = letters.withInitiative(safeLevel),
        streamReply = safeLevel >= 1,
        voice = voice.copy(smartDuplex = safeLevel >= 1, quickReply = safeLevel == 2,
            fullDuplex = safeLevel == 2, preferAccount = safeLevel == 2 || voice.preferAccount)
    )
}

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
    internal val routineAuthority = RoutineAuthority(store)
    private var routineScheduler: RoutineScheduler? = null
    internal var briefings: io.sunaro.app.core.letters.LocalBriefings? = null

    internal fun bindRoutineScheduler(scheduler: RoutineScheduler) = synchronized(lock) {
        scheduler.bind(this)
        routineScheduler = scheduler
    }

    private val _settings = MutableStateFlow(
        store.readOrDefault(STORE_NAME, CoreSettings.serializer()) { CoreSettings() }.sanitized()
    )
    val settings: StateFlow<CoreSettings> = _settings.asStateFlow()

    fun current(): CoreSettings = _settings.value

    fun update(transform: (CoreSettings) -> CoreSettings) = synchronized(lock) {
        val before = _settings.value
        val candidate = transform(before)
        // Nim routes to its signed-in account independently of the Home API selector.
        // Never transfer an existing API grant to another endpoint or model.
        val destination = before.letters.destination
        val changedModel = (before.brain.endpoint != candidate.brain.endpoint || before.brain.model != candidate.brain.model) &&
            destination.isNotEmpty() && destination != LetterTarget.ACCOUNT && destination != LetterTarget.api(candidate.brain)?.id
        val next = (if (changedModel)
            candidate.copy(letters = candidate.letters.offline().copy(useConnectedModel = false))
        else candidate).sanitized()
        val old = before.letters
        val access = next.letters
        val reset = changedModel || old.initiativeLevel != access.initiativeLevel ||
            old.destination != access.destination || old.cloudSince != access.cloudSince ||
            old.enabled != access.enabled || old.independentChat != access.independentChat ||
            old.useConnectedModel != access.useConnectedModel

        // A StateFlow collector can miss a complete 2 -> 0 -> 2 transition. Serialize each
        // consent boundary with the final routine commit, including persistence and publication.
        routineAuthority.locked {
            if (reset && !routineAuthority.invalidateAll() && access.initiativeLevel == 2 &&
                access.destination.isNotBlank() && access.cloudSince > 0L) {
                // Allow going offline or downgrading even if the authority store is damaged.
                // Restoring write access must wait for durable invalidation of the old grants.
                return@locked false
            }
            if (!store.write(STORE_NAME, CoreSettings.serializer(), next)) return@locked false
            _settings.value = next
            if (reset) routineScheduler?.accessChanged(access)
            if (old.initiativeLevel != access.initiativeLevel) briefings?.reconcile(boundary = true)
            true
        }
    }

    companion object {
        private const val STORE_NAME = "core_settings"
    }
}
