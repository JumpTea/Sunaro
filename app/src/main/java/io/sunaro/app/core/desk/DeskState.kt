// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.desk

import android.content.Context
import android.content.Intent
import io.sunaro.app.core.brain.BrainMode
import io.sunaro.app.core.brain.Mood
import io.sunaro.app.core.bus.Signal
import io.sunaro.app.core.bus.Topics
import io.sunaro.app.core.digest.Digest
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable

@Serializable
data class DeskSnapshot(
    val batteryPct: Int = -1,
    val tempC: Double = 0.0,
    val charging: Boolean = false,
    val mood: String = Mood.CALM.key,
    val brainMode: String = BrainMode.MIMIC.name,
    val digestHeadline: String = "",
    val digestBullets: List<String> = emptyList(),
    val reflexCount: Int = 0,
    val updatedAt: Long = System.currentTimeMillis()
)

object DeskLaunchContract {
    // Pending intents must survive a change of launcher alias.
    fun mainIntent(context: Context) = Intent(Intent.ACTION_MAIN)
        .setClassName(context, "io.sunaro.app.ui.MainActivity")
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    const val ACTION_INFO_CENTER = "io.sunaro.app.action.INFO_CENTER"
    const val EXTRA_OPEN_TARGET = "io.sunaro.extra.OPEN_TARGET"
    const val TARGET_LETTERS = "letters"
    const val TARGET_INFO_CENTER = "info_center"
}

interface SurfacePublisher {
    suspend fun publish(snapshot: DeskSnapshot)
}

private fun safeBatteryPercent(raw: Double?, fallback: Int): Int {
    val safeFallback = fallback.coerceIn(-1, 100)
    if (raw == null || !raw.isFinite() || raw < 0.0 || raw > 100.0) return safeFallback
    return raw.toInt().coerceIn(0, 100)
}

private fun safeTemperature(raw: Double?, fallback: Double): Double {
    val safeFallback = if (fallback.isFinite()) fallback else 0.0
    return if (raw != null && raw.isFinite()) raw else safeFallback
}

private fun safeCharging(battery: Signal?, fallback: Boolean): Boolean {
    if (battery == null) return fallback
    val raw = battery.values["charging"] ?: 0.0
    return if (raw.isFinite()) raw > 0.5 else fallback
}

private fun sanitizeStored(snapshot: DeskSnapshot): DeskSnapshot = snapshot.copy(
    batteryPct = snapshot.batteryPct.coerceIn(-1, 100),
    tempC = if (snapshot.tempC.isFinite()) snapshot.tempC else 0.0
)

private fun buildSnapshot(
    previous: DeskSnapshot,
    battery: Signal?,
    mood: Mood,
    brainMode: BrainMode,
    digest: Digest,
    reflexCount: Int
): DeskSnapshot = DeskSnapshot(
    batteryPct = safeBatteryPercent(battery?.values?.get("level"), previous.batteryPct),
    tempC = safeTemperature(battery?.values?.get("tempC"), previous.tempC),
    charging = safeCharging(battery, previous.charging),
    mood = mood.key,
    brainMode = brainMode.name,
    digestHeadline = digest.headline,
    digestBullets = digest.bullets.take(3),
    reflexCount = reflexCount,
    updatedAt = 0L
)

class DeskStateHolder(
    private val store: JsonStore,
    private val publishers: List<SurfacePublisher>
) {
    private val _snapshot = MutableStateFlow(
        sanitizeStored(
            store.readOrDefault(STORE_NAME, DeskSnapshot.serializer()) { DeskSnapshot() }
        )
    )
    val snapshot: StateFlow<DeskSnapshot> = _snapshot.asStateFlow()

    private var job: Job? = null
    private val publication = Mutex()
    @Volatile private var liveDigest: StateFlow<Digest>? = null

    @OptIn(FlowPreview::class)
    fun start(
        scope: CoroutineScope,
        latestSignals: StateFlow<Map<String, Signal>>,
        moodFlow: StateFlow<Mood>,
        brainModeFlow: StateFlow<BrainMode>,
        digestFlow: StateFlow<Digest>,
        reflexCountFlow: StateFlow<Int>
    ) {
        if (job?.isActive == true) return
        liveDigest = digestFlow
        job = scope.launch {
            combine(
                latestSignals,
                moodFlow,
                brainModeFlow,
                digestFlow,
                reflexCountFlow
            ) { signals, mood, brainMode, digest, reflexCount ->
                buildSnapshot(
                    previous = _snapshot.value,
                    battery = signals[Topics.HW_BATTERY],
                    mood = mood,
                    brainMode = brainMode,
                    digest = digest,
                    reflexCount = reflexCount
                )
            }
                .distinctUntilChanged()
                .debounce { next ->
                    val old = _snapshot.value
                    if (next.digestHeadline != old.digestHeadline || next.digestBullets != old.digestBullets) 0L else 1500L
                }
                .collect { raw ->
                    persistAndPublish(raw)
                }
        }
    }

    suspend fun publishCurrent(
        signals: Map<String, Signal>,
        mood: Mood,
        brainMode: BrainMode,
        digest: Digest,
        reflexCount: Int
    ) {
        val raw = buildSnapshot(
            previous = _snapshot.value,
            battery = signals[Topics.HW_BATTERY],
            mood = mood,
            brainMode = brainMode,
            digest = digest,
            reflexCount = reflexCount
        )
        persistAndPublish(raw)
    }

    private suspend fun persistAndPublish(raw: DeskSnapshot) = publication.withLock {
        // A worker or an older debounced battery update may finish after an inbox correction.
        val fresh = liveDigest?.value
        val stamped = raw.copy(
            digestHeadline = fresh?.headline ?: raw.digestHeadline,
            digestBullets = fresh?.bullets?.take(3) ?: raw.digestBullets,
            updatedAt = System.currentTimeMillis()
        )
        _snapshot.value = stamped
        store.write(STORE_NAME, DeskSnapshot.serializer(), stamped)
        publishers.forEach { publisher ->
            try {
                publisher.publish(stamped)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        liveDigest = null
    }

    companion object {
        private const val STORE_NAME = "desk_snapshot"

        fun read(context: Context): DeskSnapshot {
            return JsonStore(context).readOrDefault(STORE_NAME, DeskSnapshot.serializer()) {
                DeskSnapshot()
            }
        }
    }
}
