// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.evolution

import io.sunaro.app.core.brain.BrainMode
import io.sunaro.app.core.brain.BrainPurpose
import io.sunaro.app.core.brain.BrainRequest
import io.sunaro.app.core.brain.BrainRouter
import io.sunaro.app.core.brain.ChatRole
import io.sunaro.app.core.brain.ChatTurn
import io.sunaro.app.core.brain.Persona
import io.sunaro.app.core.bus.Signal
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.bus.Topics
import io.sunaro.app.core.session.SessionRepository
import io.sunaro.app.core.store.CoreJson
import io.sunaro.app.core.store.JsonExtractor
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

@Serializable
private data class DreamFactDraft(
    val category: String = "context",
    val summary: String = "",
    val confidence: Double = 0.78
)

@Serializable
private data class DreamRoutineDraft(
    val label: String = "",
    val windowHint: String = "",
    val confidence: Double = 0.78
)

@Serializable
private data class DreamOutputPayload(
    val summary: String = "",
    val upsertFacts: List<DreamFactDraft> = emptyList(),
    val upsertRoutines: List<DreamRoutineDraft> = emptyList(),
    val pruneIds: List<String> = emptyList()
)

/**
 * ChatGPT Dreaming-inspired cross-session memory consolidator.
 * Merges insights across MAIN, WORLD, NOTEBOOK, and GALLERY sessions into compact [LongTermFact] and [Routine] items.
 */
class MemoryDreamer(
    private val memory: MemoryStore,
    private val sessions: SessionRepository,
    private val habitLog: HabitLogStore,
    private val router: BrainRouter,
    private val bus: SignalBus,
    private val access: () -> io.sunaro.app.core.AccessOptions = { io.sunaro.app.core.AccessOptions() }
) {
    private val running = AtomicBoolean(false)
    private val _dreaming = MutableStateFlow(false)
    val dreaming: StateFlow<Boolean> = _dreaming.asStateFlow()

    suspend fun dream(trigger: String = "manual"): Result<DreamRecord> {
        if (!running.compareAndSet(false, true)) {
            return Result.failure(IllegalStateException("记忆整理正在进行中"))
        }
        _dreaming.value = true
        return try {
            val policy = access()
            if (!policy.useMemory || policy.sharedPages.isEmpty()) return Result.failure(IllegalStateException("记忆已暂停"))
            val profile = memory.profile.value.visibleTo(policy)
            val index = sessions.index.value
            val startedAt = System.currentTimeMillis()
            val newest = index.sessions.asSequence()
                .filter { it.messageCount > 0 && policy.shares(it.scope.name) }
                .maxOfOrNull { it.updatedAt } ?: 0L
            // Habit entries have no page provenance. Never rebuild hidden routines from their raw events.
            val useHabits = policy.sharesAllPages()
            val lastHabit = if (useHabits) habitLog.state.value.entries.maxOfOrNull { it.at } ?: 0L else 0L
            if (trigger != "manual" && profile.pendingTurnsCount == 0 &&
                maxOf(newest, lastHabit) <= maxOf(profile.lastDreamAt, profile.forgetBefore)) {
                return Result.success(DreamRecord(mode = "SKIPPED", summary = "暂无新增内容"))
            }
            fun current() = access() == policy && profile.version == memory.profile.value.version &&
                sessions.index.value === index
            val snippets = sessions.recentSnippetsAcrossScopes(8, 6, policy.sharedPages, profile.forgetBefore)
            val routeReady = if (policy.accountDream) router.usesAccountForChat() else router.mode.value == BrainMode.CLOUD
            val wantsCloud = policy.cloudDream && snippets.isNotEmpty()
            val useCloud = wantsCloud && access() == policy && routeReady

            val cancelled = IllegalStateException("整理已取消，请稍后重试")
            if (!current()) return Result.failure(cancelled)
            val cloud = if (useCloud) withTimeoutOrNull(60_000L) {
                runCloudDream(snippets, profile, policy.accountDream, useHabits, ::current)
            } else null
            currentCoroutineContext().ensureActive()
            if (!current()) return Result.failure(cancelled)
            val plan = cloud ?: runLocalDream(snippets, profile, trigger, fallback = wantsCloud, useHabits = useHabits)
            currentCoroutineContext().ensureActive()
            if (!current()) return Result.failure(cancelled)
            val record = memory.applyDreamResult(plan.facts, plan.prune, plan.record.copy(timestamp = startedAt),
                upsertRoutines = plan.routines, expectedVersion = profile.version, stillCurrent = ::current)
                ?: return Result.failure(IllegalStateException("记忆已更新或写入失败"))
            bus.tryEmit(
                Signal(
                    topic = Topics.MEMORY_DREAM,
                    tags = mapOf("trigger" to trigger, "mode" to record.mode)
                )
            )
            Result.success(record)
        } finally {
            _dreaming.value = false
            running.set(false)
        }
    }

    private data class Plan(
        val facts: List<LongTermFact>, val prune: Set<String>, val record: DreamRecord, val routines: List<Routine>
    )

    private suspend fun runCloudDream(
        snippets: List<io.sunaro.app.core.session.CrossScopeSnippet>,
        profile: MemoryProfile,
        accountDream: Boolean,
        useHabits: Boolean,
        current: () -> Boolean
    ): Plan? {
        val input = buildString {
            append("【已有长期记忆】\n")
            if (profile.facts.isEmpty()) {
                append("（暂无）\n")
            } else {
                profile.facts.forEach { f ->
                    append("- id=").append(f.id).append(" [").append(f.category).append("] ")
                        .append(f.summary).append('\n')
                }
            }
            append("\n【已有周期节律】\n")
            if (profile.routines.isEmpty()) {
                append("（暂无）\n")
            } else {
                profile.routines.forEach { r ->
                    append("- [").append(r.windowHint).append("] ").append(r.label).append('\n')
                }
            }
            val habitSummary = if (useHabits) habitLog.slotFrequencySummary(profile.forgetBefore) else ""
            if (habitSummary.isNotEmpty()) {
                append("\n【近期设备与行为时段规律】\n").append(habitSummary).append('\n')
            }
            append("\n【跨场景近期对话片段】\n")
            append("按发言时间从早到晚排列，以最近的明确更正为准。\n")
            snippets.asReversed().forEach { s ->
                append("[").append(s.scope.name).append("] 用户: ").append(s.text).append('\n')
            }
        }
        val req = BrainRequest(
            turns = listOf(
                ChatTurn(ChatRole.SYSTEM, Persona.MEMORY_DREAM_SYSTEM_PROMPT),
                ChatTurn(ChatRole.USER, input)
            ),
            purpose = BrainPurpose.MEMORY_DREAM, accountDream = accountDream
        )
        val before = access()
        if (!current() || !before.cloudDream || !before.useMemory || snippets.any { !before.shares(it.scope.name) }) return null
        val raw = router.complete(req).getOrNull() ?: return null
        if (access() != before || profile.version != memory.profile.value.version) return null
        val cleaned = JsonExtractor.extractFirstObject(raw) ?: return null
        val parsed = runCatching { CoreJson.decodeFromString(DreamOutputPayload.serializer(), cleaned) }.getOrNull()
            ?: return null

        val upserts = parsed.upsertFacts.asSequence()
            .mapNotNull { draft ->
                val summary = draft.summary.safeSingleLine(MAX_CLOUD_FACT_SUMMARY)
                if (summary.isBlank()) return@mapNotNull null
                LongTermFact(
                    id = UUID.randomUUID().toString().take(8),
                    category = draft.category.safeSingleLine(MAX_CATEGORY_LENGTH).ifBlank { "context" },
                    summary = summary,
                    confidence = safeConfidence(draft.confidence),
                    sourceScope = "CROSS_SCOPE"
                )
            }
            .take(MAX_CLOUD_FACTS)
            .toList()
        val routines = parsed.upsertRoutines.asSequence()
            .mapNotNull { draft ->
                val label = draft.label.safeSingleLine(MAX_ROUTINE_LABEL)
                if (label.isBlank()) return@mapNotNull null
                Routine(
                    label = label,
                    windowHint = draft.windowHint.safeSingleLine(MAX_ROUTINE_HINT),
                    confidence = safeConfidence(draft.confidence)
                )
            }
            .take(MAX_CLOUD_ROUTINES)
            .toList()
        val record = DreamRecord(
            mode = "CLOUD",
            summary = parsed.summary.safeSingleLine(MAX_DREAM_SUMMARY)
                .ifBlank { "已完成云端跨会话记忆整理" }
        )
        val factIds = profile.facts.map { it.id }.toSet()
        val prune = parsed.pruneIds.asSequence()
            .take(MAX_PRUNE_IDS)
            .filter { it in factIds }
            .toSet()
        return Plan(upserts, prune, record, routines)
    }

    private fun runLocalDream(
        snippets: List<io.sunaro.app.core.session.CrossScopeSnippet>,
        profile: MemoryProfile,
        trigger: String,
        fallback: Boolean,
        useHabits: Boolean
    ): Plan {
        val upserts = mutableListOf<LongTermFact>()
        val scopeCount = snippets.map { it.scope }.distinct().size
        val prune = mutableSetOf<String>()
        val seen = mutableSetOf<String>()
        // Newest explicit first-person statement wins. Never infer a preference from a question.
        val temporary = Regex("这一次|这次|仅限今天|只限今天|暂时|临时|今天先|仅此一次")
        val statement = Regex("""^我(?:现在|以后)?(不再喜欢|不喜欢|更喜欢|喜欢|偏好|习惯|计划|打算)([^，。！？?!；;]{1,42})[。！!]?$""")
        for (snippet in snippets) {
            val label = when (snippet.scope.name) {
                "MAIN" -> "对话"
                "NOTEBOOK" -> "笔记本"
                "GALLERY" -> "相册"
                "WORLD" -> "控制"
                else -> "日常"
            }
            if (upserts.size >= 4) break
            val userText = snippet.text.trim()
            if (userText.any { it in "？?" } || userText.contains("吗") || temporary.containsMatchIn(userText)) continue
            val clauses = userText.split('，', ',', '。', '；', ';').map { it.trim() }
            if (!statement.matches(clauses.first()) || userText.any { it in "“”「」『』" }) continue
            for (clause in clauses.asReversed()) {
                if (upserts.size >= 4) break
                val match = statement.matchEntire(clause) ?: continue
                val (_, verb, raw) = match.groupValues
                val subject = raw.trim()
                if (subject.isBlank() || subject.endsWith("吗") || subject.endsWith("呢")) continue
                val action = when (verb) {
                    "不再喜欢" -> "不喜欢"
                    "更喜欢" -> "喜欢"
                    else -> verb
                }
                val key = if (action.endsWith("喜欢")) "喜欢" else action
                if (!seen.add(key + subject)) continue
                val summary = "$label · 我$action$subject".safeSingleLine(MAX_LOCAL_FACT_SUMMARY)
                if (summary.isBlank()) continue
                if (key == "喜欢") {
                    val opposite = if (action == "喜欢") "不喜欢" else "喜欢"
                    profile.facts.filter { it.sourceScope != "USER" && it.summary.endsWith(" · 我$opposite$subject") }
                        .mapTo(prune) { it.id }
                }
                if (profile.facts.any { it.summary.substringAfter(" · ") == "我$action$subject" }) continue
                upserts += LongTermFact(
                    id = UUID.randomUUID().toString().take(8),
                    category = if (action == "计划" || action == "打算") "goal" else "preference",
                    summary = summary, confidence = 0.65, sourceScope = snippet.scope.name
                )
            }
        }
        val localRoutines = if (useHabits)
            habitLog.detectLocalRoutines(minOccurrences = 3, after = profile.forgetBefore) else emptyList()
        val triggerLabel = when (trigger) {
            "manual" -> "手动"
            "periodic" -> "定时"
            "turn_threshold" -> "自动"
            else -> "本地"
        }
        val summary = if (snippets.isEmpty() && localRoutines.isEmpty()) {
            "本地记忆巡检完成（暂无新对话片段）"
        } else {
            "本地整理完成（覆盖 $scopeCount 个场景 · $triggerLabel）"
        }
        val record = DreamRecord(mode = "LOCAL",
            summary = if (fallback) "云端未完成，已改用本机整理" else summary)
        return Plan(upserts, prune, record, localRoutines)
    }

    private fun safeConfidence(raw: Double): Double {
        val base = if (raw.isFinite()) raw else DEFAULT_CONFIDENCE
        return base.coerceIn(0.3, 1.0)
    }

    private companion object {
        const val DEFAULT_CONFIDENCE = 0.78
        const val MAX_CLOUD_FACT_SUMMARY = 60
        const val MAX_CATEGORY_LENGTH = 40
        const val MAX_ROUTINE_LABEL = 36
        const val MAX_ROUTINE_HINT = 24
        const val MAX_CLOUD_FACTS = 8
        const val MAX_CLOUD_ROUTINES = 4
        const val MAX_DREAM_SUMMARY = 400
        const val MAX_PRUNE_IDS = 128
        const val MAX_LOCAL_FACT_SUMMARY = 120
    }
}
