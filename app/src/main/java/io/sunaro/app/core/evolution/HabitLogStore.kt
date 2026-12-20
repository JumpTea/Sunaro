// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.evolution

import io.sunaro.app.core.bus.Signal
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.bus.Topics
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import java.util.Calendar

@Serializable
enum class HabitKind {
    REFLEX_FIRED,
    USER_OVERRIDE,
    MANUAL_CONTROL,
    WORLD_ACTION,
    SENSOR_MILESTONE,
    AUDIO_ROUTE,
    NFC_SCAN
}

@Serializable
data class HabitEntry(
    val kind: HabitKind,
    val topic: String,
    val summary: String,
    val slot: String,
    val hour: Int,
    val at: Long = System.currentTimeMillis()
)

@Serializable
data class HabitLogState(
    val entries: List<HabitEntry> = emptyList(),
    val eventsSinceLastAutoSynthesize: Int = 0,
    val lastAutoSynthesizeAt: Long = 0L
)

/**
 * Desensitized persistent behavioral habit log for Layer 2 rule emergence and Layer 3 Routine distillation.
 * Stores only coarse time slots, telemetry milestones, reflex firings, and manual override actions — never chat PII.
 */
class HabitLogStore(
    private val store: JsonStore,
    private val bus: SignalBus
) {
    private val lock = Any()
    private val _state = MutableStateFlow(
        store.readOrDefault(STORE_NAME, HabitLogState.serializer()) { HabitLogState() }
    )
    val state: StateFlow<HabitLogState> = _state.asStateFlow()

    private var job: Job? = null
    private var lastAudioTag: String? = null
    private var lastFaceDown: String? = null
    private var lastDarkLogAt: Long = 0L
    private var lastBatteryLogAt: Long = 0L

    fun start(scope: CoroutineScope) {
        if (job?.isActive == true) return
        job = scope.launch {
            bus.stream().collect { sig ->
                handleSignal(sig)
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    fun record(kind: HabitKind, topic: String, summary: String, countTowardAutoSynthesize: Boolean = true) {
        val clean = summary.trim().take(80)
        if (clean.isEmpty()) return
        val now = System.currentTimeMillis()
        val cal = Calendar.getInstance().apply { timeInMillis = now }
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        val entry = HabitEntry(
            kind = kind,
            topic = topic,
            summary = clean,
            slot = slotForHour(hour),
            hour = hour,
            at = now
        )
        synchronized(lock) {
            _state.update { cur ->
                val nextEntries = (cur.entries + entry).takeLast(MAX_ENTRIES)
                val nextCount = if (countTowardAutoSynthesize) cur.eventsSinceLastAutoSynthesize + 1 else cur.eventsSinceLastAutoSynthesize
                cur.copy(entries = nextEntries, eventsSinceLastAutoSynthesize = nextCount)
            }
            store.write(STORE_NAME, HabitLogState.serializer(), _state.value)
        }
    }

    fun formatForPrompt(limit: Int = 35): String {
        val items = _state.value.entries.filterNot { it.kind == HabitKind.NFC_SCAN || it.kind == HabitKind.WORLD_ACTION }.takeLast(limit)
        if (items.isEmpty()) return ""
        return items.joinToString("\n") { e ->
            "[${e.slot} ${e.hour.toString().padStart(2, '0')}:00] ${e.kind.name}: ${e.summary}"
        }
    }

    fun slotFrequencySummary(after: Long = 0L): String {
        val grouped = _state.value.entries.filter { it.at > after && it.kind !in setOf(HabitKind.WORLD_ACTION, HabitKind.NFC_SCAN) }
            .groupBy { it.slot to it.summary }
            .filterValues { it.size >= 2 }
            .entries
            .sortedByDescending { it.value.size }
            .take(8)
        if (grouped.isEmpty()) return ""
        return grouped.joinToString("\n") { (key, list) ->
            "- ${key.first} · ${key.second}（共 ${list.size} 次）"
        }
    }

    fun detectLocalRoutines(minOccurrences: Int = 3, after: Long = 0L): List<Routine> {
        val entries = _state.value.entries.filter { it.at > after && it.kind !in setOf(HabitKind.WORLD_ACTION, HabitKind.NFC_SCAN) }
        if (entries.isEmpty()) return emptyList()
        return entries
            .filter { it.kind != HabitKind.USER_OVERRIDE }
            .groupBy { it.slot to it.summary }
            .filterValues { it.size >= minOccurrences }
            .entries
            .sortedByDescending { it.value.size }
            .take(4)
            .map { (key, list) ->
                val conf = (0.55 + (list.size - minOccurrences) * 0.08).coerceIn(0.55, 0.92)
                Routine(
                    label = key.second.removePrefix("触发规则:").removePrefix("触碰NFC:").take(28),
                    windowHint = key.first,
                    confidence = conf
                )
            }
    }

    fun shouldAutoSynthesize(pendingProposalCount: Int): Boolean {
        if (pendingProposalCount >= 2) return false
        val st = _state.value
        if (st.eventsSinceLastAutoSynthesize < AUTO_SYNTH_EVENT_THRESHOLD) return false
        val now = System.currentTimeMillis()
        return (now - st.lastAutoSynthesizeAt) >= AUTO_SYNTH_COOLDOWN_MS
    }

    fun markAutoSynthesized() {
        synchronized(lock) {
            _state.update {
                it.copy(
                    eventsSinceLastAutoSynthesize = 0,
                    lastAutoSynthesizeAt = System.currentTimeMillis()
                )
            }
            store.write(STORE_NAME, HabitLogState.serializer(), _state.value)
        }
    }

    private fun handleSignal(sig: Signal) {
        when (sig.topic) {
            Topics.REFLEX_FIRED -> {
                val label = sig.tags["title"] ?: sig.tags["ruleId"] ?: return
                record(HabitKind.REFLEX_FIRED, sig.topic, "触发规则:$label")
            }
            Topics.EVO_OVERRIDE -> {
                val target = sig.tags["target"] ?: return
                val act = sig.tags["userAction"] ?: "manual"
                record(HabitKind.USER_OVERRIDE, sig.topic, "反向覆盖:$target($act)")
            }
            Topics.WORLD_NFC_TAG -> {
                record(HabitKind.NFC_SCAN, sig.topic, "触碰 NFC")
            }
            Topics.HW_AUDIO_ROUTE -> {
                val bt = sig.tags["btConnected"] == "1" ||
                    (sig.tags["kind"] == "bt_audio" && (sig.values["connected"] ?: 0.0) >= 0.5)
                val wired = sig.tags["wiredConnected"] == "1" ||
                    (sig.tags["kind"] == "wired_audio" && (sig.values["connected"] ?: 0.0) >= 0.5)
                val routeTag = "bt=${if (bt) 1 else 0},wired=${if (wired) 1 else 0}"
                if (routeTag == lastAudioTag) return
                lastAudioTag = routeTag
                val label = when {
                    bt -> "连接蓝牙音频"
                    wired -> "连接有线音频"
                    else -> "切回外放音频"
                }
                record(HabitKind.AUDIO_ROUTE, sig.topic, label)
            }
            Topics.HW_SENSOR -> {
                val faceDown = sig.tags["faceDown"]
                if (faceDown != null && faceDown != lastFaceDown) {
                    lastFaceDown = faceDown
                    if (faceDown == "1") {
                        record(HabitKind.SENSOR_MILESTONE, sig.topic, "手机扣屏静置")
                    }
                }
                val lux = sig.values["lux"]
                if (lux != null && lux < 15.0 && sig.at - lastDarkLogAt >= MILESTONE_THROTTLE_MS) {
                    lastDarkLogAt = sig.at
                    record(HabitKind.SENSOR_MILESTONE, sig.topic, "处于暗光环境")
                }
            }
            Topics.HW_BATTERY -> {
                if (sig.at - lastBatteryLogAt < MILESTONE_THROTTLE_MS) return
                val level = sig.values["level"]
                val tempC = sig.values["tempC"]
                val charging = sig.tags["charging"] == "1"
                when {
                    level != null && level < 20.0 && !charging -> {
                        lastBatteryLogAt = sig.at
                        record(HabitKind.SENSOR_MILESTONE, sig.topic, "未充电低电量")
                    }
                    tempC != null && tempC > 41.0 -> {
                        lastBatteryLogAt = sig.at
                        record(HabitKind.SENSOR_MILESTONE, sig.topic, "机身温度偏高")
                    }
                }
            }
        }
    }

    private fun slotForHour(hour: Int): String = when (hour) {
        in 0..5 -> "深夜"
        in 6..8 -> "清晨"
        in 9..11 -> "上午"
        in 12..13 -> "午间"
        in 14..17 -> "下午"
        in 18..21 -> "晚间"
        else -> "夜间"
    }

    companion object {
        private const val STORE_NAME = "habit_log"
        private const val MAX_ENTRIES = 120
        private const val MILESTONE_THROTTLE_MS = 30 * 60 * 1000L
        private const val AUTO_SYNTH_EVENT_THRESHOLD = 15
        private const val AUTO_SYNTH_COOLDOWN_MS = 24 * 60 * 60 * 1000L
    }
}
