// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.evolution

import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Calendar

data class WorkingTurn(
    val userText: String,
    val assistantText: String,
    val moodKey: String,
    val sourceScope: String,
    val at: Long = System.currentTimeMillis()
)

interface ProfileDistiller {
    suspend fun distill(recentTurns: List<WorkingTurn>, current: MemoryProfile): MemoryProfile
}

/**
 * Layer 3 of the self-evolution engine: tiered global memory profile.
 * Shared across all scopes (Main, World, Notebook, Gallery) and periodically consolidated by Dreaming.
 */
class MemoryStore(private val store: JsonStore, private val access: () -> io.sunaro.app.core.AccessOptions = { io.sunaro.app.core.AccessOptions() }) {

    private val lock = Any()
    private val workingWindow = ArrayDeque<WorkingTurn>(WORKING_CAP)
    private var turnsSinceConsolidation = 0

    var onDreamThresholdReached: (() -> Unit)? = null

    private val _profile = MutableStateFlow(
        store.readOrDefault(STORE_NAME, MemoryProfile.serializer()) { MemoryProfile() }
    )
    val profile: StateFlow<MemoryProfile> = _profile.asStateFlow()

    fun recentWorkingTurns(): List<WorkingTurn> = synchronized(lock) {
        val policy = access()
        workingWindow.filter { policy.shares(it.sourceScope) }
    }

    private fun sharedProfile(scope: String): MemoryProfile? {
        val policy = access()
        if (!policy.shares(scope)) return null
        return _profile.value.visibleTo(policy).takeIf { access() == policy }
    }

    fun observe(
        userText: String, assistantText: String, moodKey: String,
        scope: String = "MAIN", inferHabits: Boolean = true
    ) {
        var shouldTriggerDream = false
        synchronized(lock) {
            if (!access().shares(scope)) return
            if (workingWindow.size >= WORKING_CAP) workingWindow.removeFirst()
            workingWindow.addLast(WorkingTurn(userText, assistantText, moodKey, sourceScope = scope))
            turnsSinceConsolidation++

            if (inferHabits) reinforceHabits(userText)

            if (turnsSinceConsolidation >= CONSOLIDATE_EVERY) {
                consolidateInternal()
                turnsSinceConsolidation = 0
            }
            decayInternal()
            val nextPending = _profile.value.pendingTurnsCount + 1
            _profile.value = _profile.value.copy(pendingTurnsCount = nextPending, version = _profile.value.version + 1)
            if (nextPending >= DREAM_TURN_THRESHOLD) {
                shouldTriggerDream = true
            }
            persistLocked()
        }
        if (shouldTriggerDream) {
            onDreamThresholdReached?.invoke()
        }
    }

    private fun reinforceHabits(userText: String) {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        if (hour >= 22 || hour < 5) {
            reinforceInternal("schedule.night_owl", "偏爱夜间活动", 0.12)
        }
        if (userText.contains("安静") || userText.contains("累") || userText.contains("勿扰")) {
            reinforceInternal("preference.quiet", "偏好低打扰陪伴", 0.15)
        }
        if (userText.contains("暖") || userText.contains("护眼") || userText.contains("暗")) {
            reinforceInternal("preference.soft_light", "偏好柔和低亮视觉", 0.15)
        }
    }

    /** Never derive a preference from the camera or supply a whole profile with a photo. */
    internal fun livePreferences(question: String): List<String> {
        val shared = sharedProfile("MAIN") ?: return emptyList()
        val terms = question.lowercase().windowed(2).filter { it.all(Char::isLetterOrDigit) }.distinct().take(64)
        return shared.facts.asSequence()
            .filter { it.sourceScope == "USER" || it.category in setOf("preference", "偏好") }
            .filter { fact -> terms.any { fact.summary.contains(it, true) } }
            .sortedByDescending { it.sourceScope == "USER" }
            .map { it.summary.take(160) }.distinct().take(3).toList()
    }

    fun reinforce(key: String, value: String, delta: Double = 0.15) = synchronized(lock) {
        reinforceInternal(key, value, delta)
        persistLocked()
    }

    fun decay(factor: Double = 0.995) = synchronized(lock) {
        decayInternal(factor)
        persistLocked()
    }

    fun editFact(id: String?, value: String): Boolean = synchronized(lock) {
        val summary = value.trim().take(160)
        if (summary.isBlank()) return false
        val p = _profile.value
        if (id != null && p.facts.none { it.id == id }) return false
        val fact = LongTermFact(id ?: java.util.UUID.randomUUID().toString(), "手动保存", summary, 1.0, "USER")
        val others = p.facts.filterNot { it.id == id || it.summary == summary }
        if (others.count { it.sourceScope == "USER" } >= MAX_FACTS) return false
        val next = p.copy(facts = (listOf(fact) + others.sortedByDescending { it.sourceScope == "USER" }).take(MAX_FACTS),
            forgetBefore = if (id != null) System.currentTimeMillis() else p.forgetBefore,
            version = p.version + 1)
        if (!store.write(STORE_NAME, MemoryProfile.serializer(), next)) return false
        _profile.value = next
        true
    }

    private fun commitRemoval(next: MemoryProfile): Boolean {
        if (!store.write(STORE_NAME, MemoryProfile.serializer(), next)) return false
        _profile.value = next
        return true
    }

    fun removeFact(factId: String): Boolean = synchronized(lock) {
        val current = _profile.value
        val next = current.facts.filterNot { it.id == factId }
        next.size == current.facts.size || commitRemoval(current.copy(
            facts = next, version = current.version + 1, forgetBefore = System.currentTimeMillis()
        ))
    }

    fun removeTrait(traitKey: String): Boolean = synchronized(lock) {
        val current = _profile.value
        traitKey !in current.traits || commitRemoval(current.copy(
            traits = current.traits - traitKey, version = current.version + 1
        ))
    }

    fun removeRoutine(label: String): Boolean = synchronized(lock) {
        val current = _profile.value
        val next = current.routines.filterNot { it.label == label }
        next.size == current.routines.size || commitRemoval(current.copy(
            routines = next, version = current.version + 1, forgetBefore = System.currentTimeMillis()
        ))
    }

    fun clearAllMemory(): Boolean = synchronized(lock) {
        val next = MemoryProfile(version = _profile.value.version + 1, forgetBefore = System.currentTimeMillis())
        if (!commitRemoval(next)) return false
        workingWindow.clear()
        turnsSinceConsolidation = 0
        true
    }

    fun applyDreamResult(
        upserts: List<LongTermFact>,
        pruneIds: Set<String>,
        record: DreamRecord,
        upsertRoutines: List<Routine> = emptyList(),
        expectedVersion: Int? = null,
        stillCurrent: () -> Boolean = { true }
    ) = synchronized(lock) {
        val current = _profile.value
        if (expectedVersion != null && expectedVersion != current.version) return@synchronized null
        val remaining = current.facts.filterNot { it.id in pruneIds && it.sourceScope != "USER" }.toMutableList()
        val removed = current.facts.size - remaining.size
        var added = 0
        var merged = 0

        for (incoming in upserts) {
            val norm = normalizeSummary(incoming.summary)
            if (norm.isEmpty()) continue
            val existingIdx = remaining.indexOfFirst {
                it.id == incoming.id || normalizeSummary(it.summary) == norm
            }
            if (existingIdx >= 0) {
                val prev = remaining[existingIdx]
                if (prev.sourceScope != incoming.sourceScope) continue
                if (prev.sourceScope == "USER") continue
                remaining[existingIdx] = prev.copy(
                    category = incoming.category.ifBlank { prev.category },
                    summary = incoming.summary,
                    confidence = maxOf(prev.confidence, incoming.confidence).coerceIn(0.1, 1.0),
                    updatedAt = System.currentTimeMillis()
                )
                merged++
            } else {
                remaining.add(incoming)
                added++
            }
        }

        val routineList = current.routines.toMutableList()
        for (incoming in upsertRoutines) {
            val norm = normalizeSummary(incoming.label)
            if (norm.isEmpty()) continue
            val existingIdx = routineList.indexOfFirst { normalizeSummary(it.label) == norm }
            if (existingIdx >= 0) {
                val prev = routineList[existingIdx]
                routineList[existingIdx] = prev.copy(
                    label = incoming.label,
                    windowHint = incoming.windowHint.ifBlank { prev.windowHint },
                    confidence = maxOf(prev.confidence, incoming.confidence).coerceIn(0.1, 1.0),
                    updatedAt = System.currentTimeMillis()
                )
            } else {
                routineList.add(incoming)
            }
        }

        val cappedFacts = remaining
            .sortedWith(compareByDescending<LongTermFact> { it.sourceScope == "USER" }
                .thenByDescending { it.confidence * 0.6 + (it.updatedAt / 1e13) })
            .take(MAX_FACTS)
        val cappedRoutines = routineList
            .sortedByDescending { it.confidence * 0.6 + (it.updatedAt / 1e13) }
            .take(MAX_ROUTINES)
        val finalRecord = record.copy(
            addedCount = added,
            mergedCount = merged,
            prunedCount = removed
        )

        val next = current.copy(
            facts = cappedFacts,
            routines = cappedRoutines,
            lastDreamAt = finalRecord.timestamp,
            dreamLog = (current.dreamLog + finalRecord).takeLast(MAX_DREAM_LOG),
            pendingTurnsCount = 0,
            version = current.version + 1
        )
        if (!stillCurrent() || !store.write(STORE_NAME, MemoryProfile.serializer(), next)) return@synchronized null
        _profile.value = next
        finalRecord
    }

    /** A gallery review lists these exact preferences before sharing. No routine, history or raw media. */
    internal fun galleryPreferences(prompt: String): List<String>? {
        val shared = sharedProfile("GALLERY") ?: return null
        val topics = listOf("摄影", "拍照", "照片", "照片风格", "构图", "修图", "胶片", "色调", "饱和度", "滤镜", "画面", "色温")
        val specific = listOf("文风", "写作", "随记", "故事", "游记", "日记", "取景", "风景", "人像")
        val terms = topics + specific.filter { prompt.contains(it) }
        return shared.facts.asSequence()
            .filter { it.category in setOf("preference", "偏好") ||
                (it.sourceScope == "USER" && Regex("偏好|喜欢|倾向|偏爱").containsMatchIn(it.summary)) }
            .filter { fact -> terms.any { fact.summary.contains(it) } && fact.summary.length <= 160 }
            .sortedByDescending { it.sourceScope == "USER" }
            .map { it.summary }.distinct().take(3).toList()
    }

    fun promptContext(scope: String = "MAIN", query: String = ""): String {
        val p = sharedProfile(scope) ?: return ""
        if (p.facts.isEmpty() && p.traits.isEmpty() && p.routines.isEmpty() && p.episodes.isEmpty()) return ""
        val terms = query.lowercase().windowed(2).filter { it.isNotBlank() }.distinct().take(64)
        val factLine = p.facts
            .sortedByDescending { f ->
                val ageDays = (System.currentTimeMillis() - f.updatedAt).coerceAtLeast(0) / 86_400_000.0
                f.confidence + 0.25 / (1 + ageDays / 30) + terms.count { f.summary.contains(it, true) } * 0.4
            }
            .take(8)
            .joinToString("；") { it.summary }
        val routineLine = p.routines
            .sortedByDescending { it.confidence }
            .take(5)
            .joinToString("；") { r ->
                if (r.windowHint.isNotBlank()) "${r.label}(${r.windowHint})" else r.label
            }
        val traitLine = p.traits.entries
            .sortedByDescending { it.value.confidence }
            .take(5)
            .joinToString("；") { "${it.value.value}(${(it.value.confidence * 100).toInt()}%)" }
        return buildString {
            if (factLine.isNotEmpty()) append("长期跨会话记忆：").append(factLine).append('\n')
            if (routineLine.isNotEmpty()) append("用户作息节律：").append(routineLine).append('\n')
            if (traitLine.isNotEmpty()) append("用户画像偏好：").append(traitLine).append('\n')
        }.trim()
    }

    private fun reinforceInternal(key: String, value: String, delta: Double) {
        val current = _profile.value
        val existing = current.traits[key]
        val nextTrait = if (existing == null) {
            Trait(value = value, confidence = delta.coerceIn(0.15, 1.0), evidence = 1)
        } else {
            existing.copy(
                value = value,
                confidence = (existing.confidence + delta).coerceIn(0.1, 1.0),
                evidence = existing.evidence + 1,
                updatedAt = System.currentTimeMillis()
            )
        }
        _profile.value = current.copy(traits = current.traits + (key to nextTrait), version = current.version + 1)
    }

    private fun consolidateInternal() {
        val slice = recentWorkingTurns().takeLast(CONSOLIDATE_EVERY)
        if (slice.isEmpty()) return
        val topics = "${slice.size} 轮对话"
        val dominantMood = slice.groupingBy { it.moodKey }.eachCount().maxByOrNull { it.value }?.key ?: "calm"
        val episode = Episode(summary = "近期交流片段：$topics", moodKey = dominantMood)
        val current = _profile.value
        _profile.value = current.copy(
            episodes = (current.episodes + episode).takeLast(MAX_EPISODES),
            version = current.version + 1
        )
    }

    private fun decayInternal(factor: Double = 0.995) {
        val current = _profile.value
        val kept = current.traits.mapValues { (_, trait) ->
            trait.copy(confidence = trait.confidence * factor)
        }.filterValues { it.confidence >= PRUNE_THRESHOLD }
        if (kept.size != current.traits.size || factor != 1.0) {
            _profile.value = current.copy(traits = kept)
        }
    }

    private fun normalizeSummary(raw: String): String =
        raw.trim().lowercase().replace(Regex("[\\s，。！？,.!?]+"), "")

    private fun persistLocked() {
        store.write(STORE_NAME, MemoryProfile.serializer(), _profile.value)
    }

    companion object {
        private const val STORE_NAME = "memory_profile"
        private const val WORKING_CAP = 12
        private const val CONSOLIDATE_EVERY = 6
        private const val DREAM_TURN_THRESHOLD = 12
        private const val MAX_EPISODES = 30
        private const val MAX_FACTS = 40
        private const val MAX_ROUTINES = 16
        private const val MAX_DREAM_LOG = 10
        private const val PRUNE_THRESHOLD = 0.1
    }
}
