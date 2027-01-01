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
        store.readOrDefault(STORE_NAME, MemoryProfile.serializer()) { MemoryProfile() }.let { saved ->
            if ("preference.soft_light" !in saved.traits) saved else
                saved.copy(traits = saved.traits - "preference.soft_light")
                    .also { store.write(STORE_NAME, MemoryProfile.serializer(), it) }
        }
    )
    val profile: StateFlow<MemoryProfile> = _profile.asStateFlow()

    internal fun allowsHomeMemory() = access().shares("MAIN")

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
            val beforeProfile = _profile.value
            val beforeTurns = turnsSinceConsolidation
            val evicted = if (workingWindow.size >= WORKING_CAP) workingWindow.removeFirst() else null
            workingWindow.addLast(WorkingTurn(userText, assistantText, moodKey, sourceScope = scope))
            turnsSinceConsolidation = if (turnsSinceConsolidation == Int.MAX_VALUE) Int.MAX_VALUE else turnsSinceConsolidation + 1

            try {
                if (inferHabits) reinforceHabits(userText)

                if (turnsSinceConsolidation >= CONSOLIDATE_EVERY) {
                    consolidateInternal()
                    turnsSinceConsolidation = 0
                }
                decayInternal()
                val latest = _profile.value
                val nextPending = if (latest.pendingTurnsCount == Int.MAX_VALUE) Int.MAX_VALUE else latest.pendingTurnsCount + 1
                val next = latest.copy(
                    pendingTurnsCount = nextPending,
                    version = nextVersion(latest.version)
                )
                if (store.write(STORE_NAME, MemoryProfile.serializer(), next)) {
                    _profile.value = next
                    if (nextPending >= DREAM_TURN_THRESHOLD) {
                        shouldTriggerDream = true
                    }
                } else {
                    _profile.value = beforeProfile
                    turnsSinceConsolidation = beforeTurns
                    workingWindow.removeLastOrNull()
                    if (evicted != null) workingWindow.addFirst(evicted)
                }
            } catch (t: Throwable) {
                _profile.value = beforeProfile
                turnsSinceConsolidation = beforeTurns
                workingWindow.removeLastOrNull()
                if (evicted != null) workingWindow.addFirst(evicted)
                throw t
            }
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
    }

    /** Never derive a preference from the camera or supply a whole profile with a photo. */
    internal fun livePreferences(question: String): List<String> {
        val shared = sharedProfile("MAIN") ?: return emptyList()
        val terms = twoGramTerms(question, requireLetterOrDigit = true)
        return shared.facts.asSequence()
            .filter { it.sourceScope == "USER" || it.category in setOf("preference", "偏好") }
            .filter { fact -> terms.any { fact.summary.contains(it, true) } }
            .sortedByDescending { it.sourceScope == "USER" }
            .map { it.summary.take(160) }.distinct().take(3).toList()
    }

    fun reinforce(key: String, value: String, delta: Double = 0.15) = synchronized(lock) {
        val before = _profile.value
        reinforceInternal(key, value, delta)
        val next = _profile.value
        if (next != before && !store.write(STORE_NAME, MemoryProfile.serializer(), next)) {
            _profile.value = before
        }
    }

    fun decay(factor: Double = 0.995) = synchronized(lock) {
        val before = _profile.value
        decayInternal(factor)
        val next = _profile.value
        if (next != before && !store.write(STORE_NAME, MemoryProfile.serializer(), next)) {
            _profile.value = before
        }
    }

    fun editFact(id: String?, value: String): Boolean = synchronized(lock) {
        val summary = value.safeSingleLine(MAX_FACT_SUMMARY)
        if (summary.isBlank()) return false
        val p = _profile.value
        if (id != null && p.facts.none { it.id == id }) return false
        val fact = LongTermFact(id ?: java.util.UUID.randomUUID().toString(), "手动保存", summary, 1.0, "USER")
        val others = p.facts.filterNot { it.id == id || it.summary == summary }
        if (others.size >= MAX_FACTS) return false
        val next = p.copy(facts = (listOf(fact) + others.sortedByDescending { it.sourceScope == "USER" }).take(MAX_FACTS),
            forgetBefore = if (id != null) System.currentTimeMillis() else p.forgetBefore,
            version = nextVersion(p.version))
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
            facts = next, version = nextVersion(current.version), forgetBefore = System.currentTimeMillis()
        ))
    }

    fun removeTrait(traitKey: String): Boolean = synchronized(lock) {
        val current = _profile.value
        traitKey !in current.traits || commitRemoval(current.copy(
            traits = current.traits - traitKey, version = nextVersion(current.version)
        ))
    }

    fun removeRoutine(label: String): Boolean = synchronized(lock) {
        val current = _profile.value
        val next = current.routines.filterNot { it.label == label }
        next.size == current.routines.size || commitRemoval(current.copy(
            routines = next, version = nextVersion(current.version), forgetBefore = System.currentTimeMillis()
        ))
    }

    fun clearAllMemory(): Boolean = synchronized(lock) {
        val next = MemoryProfile(version = nextVersion(_profile.value.version), forgetBefore = System.currentTimeMillis())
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
            // Only editFact may create independently saved evidence. A generated summary cannot self-assign it.
            if (incoming.sourceScope == "USER") continue
            val summary = incoming.summary.safeSingleLine(MAX_FACT_SUMMARY)
            val norm = normalizeSummary(summary)
            if (norm.isEmpty()) continue
            val incomingConfidence = safeConfidence(incoming.confidence, DEFAULT_CONFIDENCE)
            val category = incoming.category.safeSingleLine(MAX_CATEGORY_LENGTH)
            val existingIdx = remaining.indexOfFirst {
                it.id == incoming.id || normalizeSummary(it.summary) == norm
            }
            if (existingIdx >= 0) {
                val prev = remaining[existingIdx]
                if (prev.sourceScope != incoming.sourceScope) continue
                if (prev.sourceScope == "USER") continue
                val prevConfidence = safeConfidence(prev.confidence, incomingConfidence)
                remaining[existingIdx] = prev.copy(
                    category = category.ifBlank { prev.category },
                    summary = summary,
                    confidence = maxOf(prevConfidence, incomingConfidence).coerceIn(0.1, 1.0),
                    updatedAt = System.currentTimeMillis()
                )
                merged++
            } else {
                remaining.add(incoming.copy(
                    category = category,
                    summary = summary,
                    confidence = incomingConfidence
                ))
                added++
            }
        }

        val routineList = current.routines.toMutableList()
        for (incoming in upsertRoutines) {
            val label = incoming.label.safeSingleLine(MAX_ROUTINE_LABEL)
            val norm = normalizeSummary(label)
            if (norm.isEmpty()) continue
            val incomingConfidence = safeConfidence(incoming.confidence, DEFAULT_CONFIDENCE)
            val windowHint = incoming.windowHint.safeSingleLine(MAX_ROUTINE_HINT)
            val existingIdx = routineList.indexOfFirst { normalizeSummary(it.label) == norm }
            if (existingIdx >= 0) {
                val prev = routineList[existingIdx]
                val prevConfidence = safeConfidence(prev.confidence, incomingConfidence)
                routineList[existingIdx] = prev.copy(
                    label = label,
                    windowHint = windowHint.ifBlank { prev.windowHint },
                    confidence = maxOf(prevConfidence, incomingConfidence).coerceIn(0.1, 1.0),
                    updatedAt = System.currentTimeMillis()
                )
            } else {
                routineList.add(incoming.copy(
                    label = label,
                    windowHint = windowHint,
                    confidence = incomingConfidence
                ))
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
            version = nextVersion(current.version)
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
                (it.sourceScope == "USER" && PREFERENCE_HINT_REGEX.containsMatchIn(it.summary)) }
            .filter { fact -> terms.any { fact.summary.contains(it) } && fact.summary.length <= MAX_FACT_SUMMARY }
            .sortedByDescending { it.sourceScope == "USER" }
            .map { it.summary }.distinct().take(3).toList()
    }

    fun promptContext(scope: String = "MAIN", query: String = ""): String {
        val p = sharedProfile(scope) ?: return ""
        if (p.facts.isEmpty() && p.traits.isEmpty() && p.routines.isEmpty() && p.episodes.isEmpty()) return ""
        val terms = twoGramTerms(query, requireLetterOrDigit = false)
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

    /** Extract up to 64 distinct 2-gram terms in order without materializing the entire windowed list. */
    private fun twoGramTerms(text: String, requireLetterOrDigit: Boolean): List<String> {
        if (text.length < 2) return emptyList()
        val lower = text.lowercase()
        val terms = LinkedHashSet<String>(64)
        var i = 0
        while (i < lower.length - 1 && terms.size < 64) {
            val a = lower[i]
            val b = lower[i + 1]
            val keep = if (requireLetterOrDigit) {
                a.isLetterOrDigit() && b.isLetterOrDigit()
            } else {
                a.isWhitespace().not() || b.isWhitespace().not()
            }
            if (keep) terms.add(lower.substring(i, i + 2))
            i++
        }
        return terms.toList()
    }

    private fun reinforceInternal(key: String, value: String, delta: Double) {
        val current = _profile.value
        val existing = current.traits[key]
        val nextTrait = if (existing == null) {
            val baseDelta = when {
                delta.isNaN() -> 0.15
                delta == Double.POSITIVE_INFINITY -> 1.0
                delta == Double.NEGATIVE_INFINITY -> 0.15
                else -> delta
            }
            Trait(value = value, confidence = safeConfidence(baseDelta, 0.15).coerceIn(0.15, 1.0), evidence = 1)
        } else {
            val base = safeConfidence(existing.confidence, 0.15)
            val add = when {
                delta.isNaN() -> 0.0
                delta == Double.POSITIVE_INFINITY -> 1.0
                delta == Double.NEGATIVE_INFINITY -> -1.0
                else -> delta
            }
            val raw = base + add
            val confidence = when {
                raw.isNaN() -> base
                raw == Double.POSITIVE_INFINITY -> 1.0
                raw == Double.NEGATIVE_INFINITY -> PRUNE_THRESHOLD
                else -> raw.coerceIn(0.1, 1.0)
            }
            val evidence = if (existing.evidence == Int.MAX_VALUE) Int.MAX_VALUE else existing.evidence + 1
            existing.copy(
                value = value,
                confidence = confidence,
                evidence = evidence,
                updatedAt = System.currentTimeMillis()
            )
        }
        _profile.value = current.copy(traits = current.traits + (key to nextTrait), version = nextVersion(current.version))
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
            version = nextVersion(current.version)
        )
    }

    private fun decayInternal(factor: Double = 0.995) {
        if (!factor.isFinite()) return
        val current = _profile.value
        if (current.traits.isEmpty()) return
        val safeFactor = factor.coerceIn(0.0, 1.0)
        val kept = current.traits.mapValues { (_, trait) ->
            val base = trait.confidence.let { if (it.isFinite()) it.coerceIn(0.0, 1.0) else 0.0 }
            val raw = base * safeFactor
            trait.copy(confidence = if (raw.isFinite()) raw.coerceIn(0.0, 1.0) else 0.0)
        }.filterValues { it.confidence >= PRUNE_THRESHOLD }
        if (kept != current.traits) {
            _profile.value = current.copy(traits = kept, version = nextVersion(current.version))
        }
    }

    private fun normalizeSummary(raw: String): String =
        raw.trim().lowercase().replace(NORMALIZE_SEPARATORS, "")

    private fun safeConfidence(raw: Double, fallback: Double): Double {
        val seed = if (raw.isFinite()) raw else if (fallback.isFinite()) fallback else DEFAULT_CONFIDENCE
        return seed.coerceIn(0.1, 1.0)
    }

    private fun nextVersion(current: Int): Int =
        if (current == Int.MAX_VALUE) Int.MAX_VALUE else current + 1

    companion object {
        private const val STORE_NAME = "memory_profile"
        private const val WORKING_CAP = 12
        private const val CONSOLIDATE_EVERY = 6
        private const val DREAM_TURN_THRESHOLD = 12
        private const val MAX_EPISODES = 30
        private const val MAX_FACTS = 40
        private const val MAX_ROUTINES = 16
        private const val MAX_DREAM_LOG = 10
        private const val MAX_FACT_SUMMARY = 160
        private const val MAX_CATEGORY_LENGTH = 80
        private const val MAX_ROUTINE_LABEL = 160
        private const val MAX_ROUTINE_HINT = 80
        private const val DEFAULT_CONFIDENCE = 0.5
        private const val PRUNE_THRESHOLD = 0.1
        private val NORMALIZE_SEPARATORS = Regex("[\\s，。！？,.!?]+")
        private val PREFERENCE_HINT_REGEX = Regex("偏好|喜欢|倾向|偏爱")
    }
}
