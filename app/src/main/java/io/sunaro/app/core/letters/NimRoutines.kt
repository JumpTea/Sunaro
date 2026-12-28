// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import io.sunaro.app.R
import io.sunaro.app.uiString
import kotlinx.serialization.Serializable
import java.security.MessageDigest
import java.text.DateFormat
import java.text.Normalizer
import java.util.Date
import java.util.UUID

@Serializable
internal enum class RoutineSchedule(private val labelRes: Int) {
    WEEKDAY_MORNING(R.string.ui_routine_weekdays_08_30),
    DAILY_MORNING(R.string.ui_routine_daily_08_30),
    DAILY_EVENING(R.string.ui_routine_daily_18_30),
    MANUAL_ONLY(R.string.ui_routine_manual_only);

    val label get() = uiString(labelRes)
}

@Serializable
internal enum class RoutineStepRisk { READ_ONLY, LOCAL_WRITE, EXTERNAL_EFFECT }

@Serializable
internal enum class RoutineStepKind(private val labelRes: Int, val autoRunnable: Boolean) {
    READ_CALENDAR(R.string.ui_routine_check_meetings_availability_seven_days, true),
    READ_PENDING_TASKS(R.string.ui_routine_summarize_pending_tasks_reminders, true),
    READ_MAIL_SUMMARY(R.string.ui_routine_extract_tasks_meeting_changes_from, true),
    READ_MONITORS(R.string.ui_routine_check_tracked_changes, true),
    READ_SMART_HOME(R.string.ui_routine_check_smart_home_status, true),
    CREATE_NOTE_DRAFT(R.string.ui_routine_create_local_note_draft, false),
    OPEN_CALENDAR_DRAFT(R.string.ui_routine_find_slot_open_an_event, false),
    SEND_MAIL_DRAFT(R.string.ui_routine_draft_an_email_reply, false),
    CONTROL_HOME_DEVICE(R.string.ui_routine_control_smart_home_device, false);

    val label get() = uiString(labelRes)

    val risk: RoutineStepRisk
        get() = when (this) {
            READ_CALENDAR, READ_PENDING_TASKS, READ_MAIL_SUMMARY, READ_MONITORS, READ_SMART_HOME -> RoutineStepRisk.READ_ONLY
            CREATE_NOTE_DRAFT -> RoutineStepRisk.LOCAL_WRITE
            OPEN_CALENDAR_DRAFT, SEND_MAIL_DRAFT, CONTROL_HOME_DEVICE -> RoutineStepRisk.EXTERNAL_EFFECT
        }

    val rollbackLabel: String
        get() = when (this) {
            READ_CALENDAR, READ_PENDING_TASKS, READ_MAIL_SUMMARY, READ_MONITORS, READ_SMART_HOME -> uiString(R.string.ui_routine_read_only)
            CREATE_NOTE_DRAFT -> uiString(R.string.ui_routine_undo_creation_if_draft_is)
            CONTROL_HOME_DEVICE -> uiString(R.string.ui_routine_requires_confirmation_previous_state_may)
            OPEN_CALENDAR_DRAFT, SEND_MAIL_DRAFT -> uiString(R.string.ui_routine_external_action_automatic_undo_may)
        }

    // No external step binds an immutable target, connector or payload in this plan format.
    val canTrust: Boolean get() = this == CREATE_NOTE_DRAFT
    val isBackgroundSafe: Boolean get() = (risk == RoutineStepRisk.READ_ONLY && autoRunnable) || canTrust
}

/**
 * Maps persisted [LetterAccess.initiativeLevel] to effective routine tier.
 * Legacy `null` maps to Tier 1 (read-only auto); any unexpected integer fails closed to Tier 0.
 */
internal fun effectiveRoutineTier(access: LetterAccess?): Int = when (access?.initiativeLevel) {
    null -> 1
    0 -> 0
    1 -> 1
    2 -> 2
    else -> 0
}

internal fun routineTierLabel(tier: Int): String = when (tier) {
    0 -> uiString(R.string.ui_routine_level_0_manual)
    1 -> uiString(R.string.ui_routine_level_1_automatic_reads)
    2 -> uiString(R.string.ui_routine_level_2_configurable_trust)
    else -> uiString(R.string.ui_routine_level_0_manual)
}

/**
 * Opt-in Tier-2 trust grant bound to an exact routine definition via SHA-256 [confirmedRiskHash].
 * Never throws in `init` so corrupt or forged JSON fails closed without bricking `letters.json`.
 */
@Serializable
internal data class RoutineTrustGrant(
    val version: Int = CURRENT_VERSION,
    val trustedStepKinds: Set<RoutineStepKind> = emptySet(),
    val grantedAt: Long = 0L,
    val expiresAt: Long = 0L,
    val revokedAt: Long? = null,
    val firstConfirmedAt: Long = 0L,
    val externalDisclaimerAccepted: Boolean = false,
    val tierAtGrant: Int = -1,
    val grantEpoch: Long = 0L,
    val reviewCount: Int = 0,
    val confirmedRiskHash: String = ""
) {
    companion object {
        const val CURRENT_VERSION = 1
        const val DEFAULT_TTL_MS = 7L * 24 * 60 * 60 * 1000L // 604_800_000L
        const val MAX_TTL_MS = DEFAULT_TTL_MS
        const val MAX_CONFIRM_WINDOW_MS = 5L * 60 * 1000L    // 300_000L

        fun safeNextReviewCount(previous: Int): Int =
            if (previous < 0) 1 else if (previous >= Int.MAX_VALUE) Int.MAX_VALUE else previous + 1
    }
}

internal enum class RoutineTrustStatus {
    NONE,
    INVALID_FORGED,
    REVOKED,
    TIER_SUSPENDED,
    PAUSED_SUSPENDED,
    EXPIRED_REVIEW_DUE,
    ACTIVE
}

@Serializable
internal enum class RoutineRollbackKind {
    NONE, LOCAL_NOTE_DELETE, LOCAL_REMINDER_CANCEL, DEVICE_INVERSE, EXTERNAL_MANUAL
}

@Serializable
internal enum class RoutineRollbackState {
    PENDING, UNDOING, UNDONE, FAILED, SKIPPED_MODIFIED, MANUAL_ONLY
}

@Serializable
internal data class RoutineActionReceipt(
    val id: String = UUID.randomUUID().toString(),
    val runId: String = "",
    val stepKind: RoutineStepKind,
    val autoExecuted: Boolean,
    val summary: String,
    val rollbackKind: RoutineRollbackKind = RoutineRollbackKind.NONE,
    val rollbackState: RoutineRollbackState =
        if (rollbackKind == RoutineRollbackKind.NONE || rollbackKind == RoutineRollbackKind.EXTERNAL_MANUAL) {
            RoutineRollbackState.MANUAL_ONLY
        } else {
            RoutineRollbackState.PENDING
        },
    val targetId: String = "",
    val expectedContentHash: String = "",
    val previousState: String = "",
    val undoneAt: Long? = null,
    val expectedUpdatedAt: Long = 0L
) {
    fun normalized(): RoutineActionReceipt {
        val clean = sanitizeReceiptSummary(summary)
        val finalSummary = clean.ifEmpty { "已完成：${stepKind.label}（摘要已脱敏）" }
        val safeTarget = targetId.takeIf { NimRoutines.validId(it) }.orEmpty()
        val safeHash = expectedContentHash.takeIf { it.matches(contentHashPattern) }.orEmpty()
        val safePrev = previousState.takeIf { it == "ON" || it == "OFF" }.orEmpty()
        val finalState = when {
            rollbackKind == RoutineRollbackKind.NONE || rollbackKind == RoutineRollbackKind.EXTERNAL_MANUAL ->
                RoutineRollbackState.MANUAL_ONLY
            else -> rollbackState
        }
        return copy(
            summary = finalSummary,
            targetId = safeTarget,
            expectedContentHash = safeHash,
            previousState = safePrev,
            rollbackState = finalState
        )
    }

    companion object {
        private val contentHashPattern = Regex("[0-9a-f]{64}")

        fun sanitizeReceiptSummary(raw: String): String {
            if (raw.length > 512 || !LetterPolicy.wellFormed(raw)) return ""
            val nfkc = Normalizer.normalize(raw, Normalizer.Form.NFKC)
            if (LetterPolicy.sensitive(raw) || LetterPolicy.sensitive(nfkc)) return ""
            if ('@' in nfkc || nfkc.any(LetterPolicy::unsafeChar)) return ""
            val sanitized = LetterPolicy.sanitize(nfkc, 160).trim()
            if (LetterPolicy.sensitive(sanitized) || '@' in sanitized) return ""
            return sanitized
        }

        fun safeCreate(
            stepKind: RoutineStepKind,
            autoExecuted: Boolean,
            summary: String,
            rollbackKind: RoutineRollbackKind = RoutineRollbackKind.NONE,
            targetId: String = "",
            expectedContentHash: String = "",
            previousState: String = "",
            runId: String = "",
            expectedUpdatedAt: Long = 0L
        ): RoutineActionReceipt {
            val clean = sanitizeReceiptSummary(summary).ifEmpty { "已完成：${stepKind.label}（摘要已脱敏）" }
            val state = when (rollbackKind) {
                RoutineRollbackKind.NONE, RoutineRollbackKind.EXTERNAL_MANUAL -> RoutineRollbackState.MANUAL_ONLY
                RoutineRollbackKind.LOCAL_NOTE_DELETE,
                RoutineRollbackKind.LOCAL_REMINDER_CANCEL,
                RoutineRollbackKind.DEVICE_INVERSE -> RoutineRollbackState.PENDING
            }
            return RoutineActionReceipt(
                runId = LetterPolicy.sanitize(runId, 64),
                stepKind = stepKind,
                autoExecuted = autoExecuted,
                summary = clean,
                rollbackKind = rollbackKind,
                rollbackState = state,
                targetId = LetterPolicy.sanitize(targetId, 128),
                expectedContentHash = LetterPolicy.sanitize(expectedContentHash, 64),
                previousState = previousState,
                expectedUpdatedAt = expectedUpdatedAt
            ).normalized()
        }
    }
}

@Serializable
internal data class RoutineStep(
    val kind: RoutineStepKind,
    val allowAutoRun: Boolean = kind.autoRunnable
) {
    /** Write and external steps may never auto-run, even if persisted JSON requests it. */
    val effectiveAutoRun: Boolean get() = allowAutoRun && kind.autoRunnable && kind.risk == RoutineStepRisk.READ_ONLY

    fun normalized(): RoutineStep = copy(allowAutoRun = effectiveAutoRun)

    fun policyLabel(): String = if (effectiveAutoRun) uiString(R.string.ui_routine_automatic_read_allowed) else uiString(R.string.ui_routine_confirm_each_write_external_action)
}

@Serializable
internal enum class RoutineRunMode(private val labelRes: Int) {
    DRY_RUN(R.string.ui_routine_test_run),
    EXECUTE(R.string.ui_routine_run);

    val label get() = uiString(labelRes)
}

@Serializable
internal data class RoutineRunRecord(
    val at: Long,
    val mode: RoutineRunMode,
    val summary: String,
    val autoSteps: Int,
    val confirmationSteps: Int,
    val pausedBlocked: Boolean = false,
    val tierAtRun: Int = 1,
    val trustedAutoSteps: Int = 0,
    val receipts: List<RoutineActionReceipt> = emptyList()
)

@Serializable
internal data class NimRoutine(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val schedule: RoutineSchedule = RoutineSchedule.WEEKDAY_MORNING,
    val steps: List<RoutineStep>,
    val paused: Boolean = false,
    val createdAt: Long = 0L,
    val lastRunAt: Long = 0L,
    val history: List<RoutineRunRecord> = emptyList(),
    val trustGrant: RoutineTrustGrant? = null,
    val customMinute: Int? = null
) {
    val autoSteps: List<RoutineStep> get() = steps.filter { it.effectiveAutoRun }
    val confirmSteps: List<RoutineStep> get() = steps.filterNot { it.effectiveAutoRun }
    val writeOrExternalSteps: List<RoutineStep> get() = steps.filterNot { it.kind.risk == RoutineStepRisk.READ_ONLY }

    fun scheduleDisplayLabel(): String {
        val m = customMinute
        if (m == null || schedule == RoutineSchedule.MANUAL_ONLY || m !in NimRoutines.FIRST_CUSTOM_MINUTE..NimRoutines.LAST_CUSTOM_MINUTE) {
            return schedule.label
        }
        val hhmm = "%02d:%02d".format(m / 60, m % 60)
        return when (schedule) {
            RoutineSchedule.WEEKDAY_MORNING -> uiString(R.string.ui_routine_weekdays, hhmm)
            RoutineSchedule.DAILY_MORNING, RoutineSchedule.DAILY_EVENING -> uiString(R.string.ui_routine_daily, hhmm)
            RoutineSchedule.MANUAL_ONLY -> schedule.label
        }
    }

    fun valid(): Boolean {
        val clean = title.trim()
        return id.length in 1..64 && id.none(LetterPolicy::unsafeChar) && id.isNotBlank() &&
            clean.length in 1..60 &&
            clean.none(LetterPolicy::unsafeChar) &&
            LetterPolicy.wellFormed(clean) &&
            !LetterPolicy.sensitive(clean) &&
            (customMinute == null || customMinute in NimRoutines.FIRST_CUSTOM_MINUTE..NimRoutines.LAST_CUSTOM_MINUTE) &&
            steps.isNotEmpty() &&
            steps.size <= 6 &&
            steps.distinctBy { it.kind }.size == steps.size
    }

    /**
     * Normalizes title and baseline step flags, and strips structurally invalid or forged grants
     * while preserving valid expired/revoked grants so the UI can show review/revoked badges.
     */
    fun normalized(): NimRoutine {
        val base = copy(
            title = title.trim(),
            steps = steps.map(RoutineStep::normalized)
        )
        val grant = base.trustGrant
        return if (grant != null && !NimRoutines.isGrantStructurallyValid(base, grant)) {
            base.copy(trustGrant = null)
        } else {
            base
        }
    }

    fun trustStatus(
        now: Long,
        tier: Int,
        boxPaused: Boolean,
        cloudRevoked: Boolean = false
    ): RoutineTrustStatus {
        val grant = trustGrant ?: return RoutineTrustStatus.NONE
        val base = copy(title = title.trim(), steps = steps.map(RoutineStep::normalized))
        if (!NimRoutines.isGrantStructurallyValid(base, grant)) return RoutineTrustStatus.INVALID_FORGED
        if (grant.revokedAt != null) return RoutineTrustStatus.REVOKED
        if (tier != 2 || cloudRevoked) return RoutineTrustStatus.TIER_SUSPENDED
        if (boxPaused || paused) return RoutineTrustStatus.PAUSED_SUSPENDED
        if (now < grant.grantedAt || now >= grant.expiresAt) return RoutineTrustStatus.EXPIRED_REVIEW_DUE
        return RoutineTrustStatus.ACTIVE
    }

    fun effectiveAutoRunFor(
        step: RoutineStep,
        now: Long,
        tier: Int,
        boxPaused: Boolean,
        cloudRevoked: Boolean = false
    ): Boolean {
        // Model consent gates trusted writes. Each data source has its own read grant.
        if (boxPaused || paused || tier !in 1..2 || !valid()) return false
        val normalizedStep = step.normalized()
        if (steps.singleOrNull { it.kind == step.kind }?.normalized() != normalizedStep) return false
        // This gate is shared by dry runs and the last check before dispatch in NimTools.
        // A new kind must be reviewed here even if it declares itself auto-runnable.
        return when (step.kind) {
            RoutineStepKind.READ_CALENDAR, RoutineStepKind.READ_PENDING_TASKS,
            RoutineStepKind.READ_MAIL_SUMMARY, RoutineStepKind.READ_MONITORS,
            RoutineStepKind.READ_SMART_HOME -> normalizedStep.effectiveAutoRun
            RoutineStepKind.CREATE_NOTE_DRAFT ->
                tier == 2 && !cloudRevoked && step.kind.canTrust &&
                    trustGrant?.trustedStepKinds?.contains(step.kind) == true &&
                    trustStatus(now, tier, boxPaused, cloudRevoked) == RoutineTrustStatus.ACTIVE
            RoutineStepKind.OPEN_CALENDAR_DRAFT, RoutineStepKind.SEND_MAIL_DRAFT,
            RoutineStepKind.CONTROL_HOME_DEVICE -> false
        }
    }
}

internal data class RoutineDryRunReport(
    val routineId: String,
    val title: String,
    val scheduleLabel: String,
    val paused: Boolean,
    val autoPreviewLines: List<String>,
    val confirmStepLabels: List<String>,
    val summaryLine: String,
    val trustedAutoCount: Int = 0
) {
    fun formatText(): String = buildString {
        append("试跑结果 · $title（$scheduleLabel")
        if (paused) append(" · 当前已暂停")
        append("）")
        append(if (trustedAutoCount == 0) "\n允许自动执行（只读）" else "\n允许自动执行（只读和已授权写入）")
        if (autoPreviewLines.isEmpty()) {
            append("\n• 无自动只读步骤")
        } else {
            autoPreviewLines.forEach { append("\n• $it") }
        }
        append("\n仍需逐次确认的步骤")
        if (confirmStepLabels.isEmpty()) {
            append("\n• 无写入步骤")
        } else {
            confirmStepLabels.forEach { append("\n• $it") }
        }
        append("\n本次试跑未执行任何写入、发信、改日历或设备控制操作。")
    }
}

internal sealed interface RoutineCommand {
    data object OpenPanel : RoutineCommand
    data class SaveRule(val title: String, val schedule: RoutineSchedule, val steps: List<RoutineStep>) : RoutineCommand
    data class DryRun(val query: String) : RoutineCommand
    data class TogglePause(val pause: Boolean, val query: String) : RoutineCommand
    data object History : RoutineCommand
}

internal object NimRoutines {
    const val LIMIT = 8
    const val HISTORY_LIMIT = 12
    const val RECEIPTS_LIMIT = 6
    const val FIRST_CUSTOM_MINUTE = 8 * 60
    const val LAST_CUSTOM_MINUTE = 21 * 60 + 59
    private const val TRUST_HASH_DOMAIN = "sunaro.nim.routine-trust.v1"
    private val uuidPattern = Regex("[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}")
    fun validId(id: String): Boolean = id.matches(uuidPattern)

    /**
     * Length-prefixed SHA-256 over the routine's exact ordered plan, identity, schedule,
     * selected trusted kinds, grantEpoch, timestamps, disclaimer, tier, and reviewCount.
     * `revokedAt` is intentionally excluded so one-tap revoke preserves auditability while
     * immediately invalidating execution.
     */
    fun computeRiskHash(routine: NimRoutine, grant: RoutineTrustGrant): String {
        val digest = MessageDigest.getInstance("SHA-256")
        fun feed(value: String) {
            val bytes = value.toByteArray(Charsets.UTF_8)
            val len = bytes.size
            digest.update(
                byteArrayOf(
                    ((len ushr 24) and 0xFF).toByte(),
                    ((len ushr 16) and 0xFF).toByte(),
                    ((len ushr 8) and 0xFF).toByte(),
                    (len and 0xFF).toByte()
                )
            )
            digest.update(bytes)
        }
        val normalizedSteps = routine.steps.map(RoutineStep::normalized)
        feed(TRUST_HASH_DOMAIN)
        feed(grant.version.toString())
        feed(routine.id)
        feed(routine.title.trim())
        feed(routine.schedule.name)
        if (routine.customMinute != null) feed("customMinute:${routine.customMinute}")
        feed(normalizedSteps.size.toString())
        normalizedSteps.forEach { step ->
            feed("${step.kind.name}:${step.allowAutoRun}")
        }
        val sortedTrusted = grant.trustedStepKinds.map { it.name }.sorted()
        feed(sortedTrusted.size.toString())
        sortedTrusted.forEach(::feed)
        feed(grant.grantEpoch.toString())
        feed(grant.grantedAt.toString())
        feed(grant.expiresAt.toString())
        feed(grant.firstConfirmedAt.toString())
        feed(grant.externalDisclaimerAccepted.toString())
        feed(grant.tierAtGrant.toString())
        feed(grant.reviewCount.toString())
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun isGrantStructurallyValid(routine: NimRoutine, grant: RoutineTrustGrant): Boolean {
        if (!routine.valid() || grant.version != RoutineTrustGrant.CURRENT_VERSION) return false
        if (grant.tierAtGrant != 2) return false
        if (!grant.externalDisclaimerAccepted) return false
        if (grant.reviewCount < 0) return false
        if (grant.grantEpoch < 0L) return false
        if (grant.trustedStepKinds.isEmpty()) return false
        val routineKinds = routine.steps.mapTo(mutableSetOf()) { it.kind }
        if (grant.trustedStepKinds.any { !it.canTrust || it !in routineKinds }) return false
        if (grant.grantedAt !in 1L..(Long.MAX_VALUE - RoutineTrustGrant.MAX_TTL_MS)) return false
        if (grant.expiresAt <= grant.grantedAt || grant.expiresAt > grant.grantedAt + RoutineTrustGrant.MAX_TTL_MS) return false
        if (grant.firstConfirmedAt !in 1L..grant.grantedAt) return false
        if ((grant.grantedAt - grant.firstConfirmedAt) > RoutineTrustGrant.MAX_CONFIRM_WINDOW_MS) return false
        if (grant.revokedAt != null && grant.revokedAt <= 0L) return false
        val rawHash = grant.confirmedRiskHash.lowercase()
        if (rawHash.length != 64 || rawHash.any { it !in '0'..'9' && it !in 'a'..'f' }) return false
        val expected = computeRiskHash(routine, grant)
        return MessageDigest.isEqual(
            expected.toByteArray(Charsets.UTF_8),
            rawHash.toByteArray(Charsets.UTF_8)
        )
    }

    fun createTrustGrant(
        routine: NimRoutine,
        selectedStepKinds: Set<RoutineStepKind>,
        grantedAt: Long,
        firstConfirmedAt: Long,
        disclaimerAccepted: Boolean,
        grantEpoch: Long,
        previousReviewCount: Int,
        expiresAtOverride: Long? = null
    ): RoutineTrustGrant? {
        if (!routine.valid() || !disclaimerAccepted || grantEpoch < 0L) return null
        if (grantedAt !in 1L..(Long.MAX_VALUE - RoutineTrustGrant.MAX_TTL_MS)) return null
        if (firstConfirmedAt !in 1L..grantedAt) return null
        if ((grantedAt - firstConfirmedAt) > RoutineTrustGrant.MAX_CONFIRM_WINDOW_MS) return null
        val routineKinds = routine.steps.mapTo(mutableSetOf()) { it.kind }
        val selected = selectedStepKinds.toSet()
        if (selected.isEmpty() || selected.any { !it.canTrust || it !in routineKinds }) {
            return null
        }
        val expiresAt = expiresAtOverride ?: (grantedAt + RoutineTrustGrant.DEFAULT_TTL_MS)
        if (expiresAt <= grantedAt || expiresAt > grantedAt + RoutineTrustGrant.MAX_TTL_MS) return null
        val reviewCount = if (expiresAtOverride != null) {
            previousReviewCount.coerceAtLeast(0)
        } else {
            RoutineTrustGrant.safeNextReviewCount(previousReviewCount)
        }
        val unsigned = RoutineTrustGrant(
            version = RoutineTrustGrant.CURRENT_VERSION,
            trustedStepKinds = selected,
            grantedAt = grantedAt,
            expiresAt = expiresAt,
            revokedAt = null,
            firstConfirmedAt = firstConfirmedAt,
            externalDisclaimerAccepted = true,
            tierAtGrant = 2,
            grantEpoch = grantEpoch,
            reviewCount = reviewCount,
            confirmedRiskHash = ""
        )
        val hash = computeRiskHash(routine, unsigned)
        return unsigned.copy(confirmedRiskHash = hash)
    }

    fun remainingDays(grant: RoutineTrustGrant, now: Long): Int {
        if (now >= grant.expiresAt) return 0
        val remainingMs = grant.expiresAt - maxOf(now, grant.grantedAt)
        val dayMs = 24L * 60L * 60L * 1000L
        return ((remainingMs + dayMs - 1L) / dayMs).toInt().coerceIn(0, 7)
    }

    private val panelTriggers = setOf(
        "例行任务", "管理例行任务", "查看例行任务", "我的例行任务", "管理规则", "我的规则", "查看规则", "查看我的规则"
    )
    private val historyTriggers = setOf(
        "例行任务记录", "查看例行任务记录", "规则记录", "规则执行记录", "查看规则记录"
    )
    private val questionOrNegation = Regex("吗|？|\\?|如何|怎么|为什么|不要|别|不用|不想")
    private val savePrefix = Regex("^(?:保存|新建|创建|添加)(?:一条|一个)?(?:例行任务|例行规则|规则)[：: ]*(.+)$")
    private val saveWrap = Regex("^把(.+?)(?:保存|存)(?:为|成)(?:例行任务|例行规则|规则)$")
    private val dryRunRegex = Regex("^(?:试跑|预览)(?:例行任务|规则)?[：: ]*(.*)$")
    private val pauseRegex = Regex("^(暂停|恢复)(?:例行任务|规则)[：: ]*(.*)$")

    fun weekdayMorningPreset(now: Long): NimRoutine = NimRoutine(
        title = uiString(R.string.ui_routine_weekday_meetings_tasks),
        schedule = RoutineSchedule.WEEKDAY_MORNING,
        steps = listOf(
            RoutineStep(RoutineStepKind.READ_CALENDAR),
            RoutineStep(RoutineStepKind.READ_PENDING_TASKS),
            RoutineStep(RoutineStepKind.READ_MONITORS),
            RoutineStep(RoutineStepKind.CREATE_NOTE_DRAFT, allowAutoRun = false)
        ),
        createdAt = now
    )

    fun mailTodoSlotPreset(now: Long): NimRoutine = NimRoutine(
        title = uiString(R.string.ui_routine_email_tasks_suggested_openings),
        schedule = RoutineSchedule.DAILY_MORNING,
        steps = listOf(
            RoutineStep(RoutineStepKind.READ_MAIL_SUMMARY),
            RoutineStep(RoutineStepKind.READ_PENDING_TASKS),
            RoutineStep(RoutineStepKind.OPEN_CALENDAR_DRAFT, allowAutoRun = false)
        ),
        createdAt = now
    )

    fun eveningWrapUpPreset(now: Long): NimRoutine = NimRoutine(
        title = uiString(R.string.ui_routine_evening_task_review),
        schedule = RoutineSchedule.DAILY_EVENING,
        steps = listOf(
            RoutineStep(RoutineStepKind.READ_PENDING_TASKS),
            RoutineStep(RoutineStepKind.READ_MONITORS),
            RoutineStep(RoutineStepKind.CREATE_NOTE_DRAFT, allowAutoRun = false)
        ),
        createdAt = now
    )

    /** Compatibility preview of a rule's read-only plan if resumed. Never used for dispatch. */
    fun dryRun(routine: NimRoutine, box: Mailbox, now: Long): RoutineDryRunReport =
        dryRun(routine.copy(paused = false), box, now, tier = 1).copy(paused = routine.paused || box.paused)

    fun dryRun(
        routine: NimRoutine,
        box: Mailbox,
        now: Long,
        calendarNote: String = uiString(R.string.ui_preview_calendar),
        mailNote: String = uiString(R.string.ui_preview_mail),
        smartHomeNote: String = uiString(R.string.ui_preview_home),
        tier: Int = 1,
        boxPaused: Boolean = box.paused,
        cloudRevoked: Boolean = false,
        trustCurrent: Boolean = false,
        sources: BriefState? = null
    ): RoutineDryRunReport {
        val normalized = if (trustCurrent) routine.normalized() else routine.copy(trustGrant = null).normalized()
        val paused = normalized.paused || boxPaused || box.paused
        val autoLines = mutableListOf<String>()
        val confirmLines = mutableListOf<String>()
        var trustedAutoCount = 0
        for (step in normalized.steps) {
            if (!normalized.effectiveAutoRunFor(step, now, tier, paused, cloudRevoked)) {
                confirmLines += uiString(R.string.ui_preview_needs_confirmation, step.kind.label)
                continue
            }
            val sourceKind = BriefKind.entries.firstOrNull { it.step == step.kind }
            val count = if (sources != null && sourceKind != null) sources.sourceCount(normalized, sourceKind) else null
            if (count == 0) {
                confirmLines += uiString(R.string.ui_preview_no_source, step.kind.label)
                continue
            }
            val preview = when (step.kind) {
                RoutineStepKind.READ_PENDING_TASKS ->
                    DayBriefRanker.formatTasksSummary(Mailbox(tasks = box.tasks), now).lines().take(2).joinToString(" / ")
                RoutineStepKind.READ_MONITORS ->
                    uiString(R.string.ui_preview_changes, box.monitors.size, box.monitors.count { it.change.isNotEmpty() })
                RoutineStepKind.READ_CALENDAR -> count?.let { uiString(R.string.ui_preview_calendars, it) } ?: calendarNote
                RoutineStepKind.READ_MAIL_SUMMARY -> count?.let { uiString(R.string.ui_preview_accounts, it) } ?: mailNote
                RoutineStepKind.READ_SMART_HOME -> smartHomeNote
                RoutineStepKind.CREATE_NOTE_DRAFT -> uiString(R.string.ui_preview_note, step.kind.rollbackLabel)
                RoutineStepKind.OPEN_CALENDAR_DRAFT, RoutineStepKind.SEND_MAIL_DRAFT,
                RoutineStepKind.CONTROL_HOME_DEVICE -> {
                    confirmLines += uiString(R.string.ui_preview_needs_confirmation, step.kind.label)
                    continue
                }
            }
            if (!step.effectiveAutoRun) trustedAutoCount++
            val trust = if (step.effectiveAutoRun) "" else uiString(R.string.ui_preview_trusted)
            autoLines += uiString(R.string.ui_preview_line, step.kind.label, trust, preview)
        }
        val summary = uiString(R.string.ui_preview_reads, autoLines.size - trustedAutoCount) +
            (if (trustedAutoCount > 0) uiString(R.string.ui_preview_auto, trustedAutoCount) else "") +
            uiString(R.string.ui_preview_confirm, confirmLines.size) +
            if (paused) uiString(R.string.ui_preview_paused) else ""
        return RoutineDryRunReport(
            routineId = normalized.id,
            title = normalized.title,
            scheduleLabel = normalized.scheduleDisplayLabel(),
            paused = paused,
            autoPreviewLines = autoLines,
            confirmStepLabels = confirmLines,
            summaryLine = summary,
            trustedAutoCount = trustedAutoCount
        )
    }

    fun parse(raw: String): RoutineCommand? {
        val input = raw.trim().trimEnd('。', '！', '!')
        if (input.isEmpty() || input.length > 120) return null
        if (input.any(LetterPolicy::unsafeChar) || !LetterPolicy.wellFormed(input)) return null
        if (questionOrNegation.containsMatchIn(input)) return null

        val cleaned = input.removePrefix("请").trim().removePrefix("帮我").trim()
        when (cleaned.lowercase().removePrefix("please ").removeSuffix(".")) {
            "manage routines", "list routines", "my routines", "show my routines", "open routines" -> return RoutineCommand.OpenPanel
            "routine history", "show routine history" -> return RoutineCommand.History
        }
        if (cleaned in panelTriggers) return RoutineCommand.OpenPanel
        if (cleaned in historyTriggers) return RoutineCommand.History

        val saveBody = savePrefix.matchEntire(cleaned)?.groupValues?.get(1)?.trim()
            ?: saveWrap.matchEntire(cleaned)?.groupValues?.get(1)?.trim()
        if (saveBody != null) {
            val title = saveBody.trimEnd('。', '！', '!', '，', ',').trim()
            if (title.length !in 1..60 || LetterPolicy.sensitive(title)) return null
            val schedule = inferSchedule(title)
            val steps = inferSteps(title)
            if (steps.size !in 1..6) return null
            return RoutineCommand.SaveRule(title, schedule, steps)
        }

        dryRunRegex.matchEntire(cleaned)?.let { match ->
            val query = match.groupValues[1].trim()
            if (query.isEmpty() && !cleaned.contains("例行任务") && !cleaned.contains("规则")) return null
            return RoutineCommand.DryRun(query)
        }

        pauseRegex.matchEntire(cleaned)?.let { match ->
            return RoutineCommand.TogglePause(
                pause = match.groupValues[1] == "暂停",
                query = match.groupValues[2].trim()
            )
        }

        return null
    }

    fun matchRoutine(routines: List<NimRoutine>, query: String): NimRoutine? {
        val target = query.trim()
        if (target.isEmpty()) return routines.singleOrNull()
        routines.firstOrNull { it.title.equals(target, ignoreCase = true) }?.let { return it }
        return routines.filter { it.title.contains(target, ignoreCase = true) }.singleOrNull()
    }

    fun formatSavedReply(routine: NimRoutine): String = buildString {
        append("已保存例行任务「${routine.title}」（${routine.schedule.label}）")
        routine.steps.forEach { step ->
            append("\n• ${step.kind.label} · ${step.policyLabel()}")
        }
        append("\n你可以说「试跑${routine.title}」预览结果，或说「管理例行任务」暂停、恢复和查看记录。")
    }

    fun formatHistoryReply(routines: List<NimRoutine>): String {
        val all = routines.flatMap { r -> r.history.map { r.title to it } }
            .sortedByDescending { it.second.at }
            .take(8)
        if (all.isEmpty()) {
            return "目前还没有例行任务运行或试跑记录。可以说「管理例行任务」添加或试跑。"
        }
        val fmt = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
        return buildString {
            append("最近例行任务记录（共 ${all.size} 条）")
            all.forEach { (title, record) ->
                append("\n• ${fmt.format(Date(record.at))} · ${record.mode.label} · $title")
                append("\n  ${record.summary}")
            }
        }
    }

    private fun inferSchedule(text: String): RoutineSchedule = when {
        text.contains("工作日") -> RoutineSchedule.WEEKDAY_MORNING
        Regex("每天早晨|每天早上|每日早晨").containsMatchIn(text) -> RoutineSchedule.DAILY_MORNING
        Regex("傍晚|晚上|每晚").containsMatchIn(text) -> RoutineSchedule.DAILY_EVENING
        Regex("早晨|早上").containsMatchIn(text) -> RoutineSchedule.WEEKDAY_MORNING
        else -> RoutineSchedule.MANUAL_ONLY
    }

    /** An unmatched title grants no reads. Only explicit presets supply default steps. */
    private fun inferSteps(text: String): List<RoutineStep> {
        val steps = mutableListOf<RoutineStep>()
        fun add(kind: RoutineStepKind) {
            if (steps.none { it.kind == kind }) steps += RoutineStep(kind, allowAutoRun = kind.autoRunnable)
        }
        if (Regex("会议|日程|日历").containsMatchIn(text)) add(RoutineStepKind.READ_CALENDAR)
        if (Regex("待办|提醒|清单").containsMatchIn(text)) add(RoutineStepKind.READ_PENDING_TASKS)
        if (Regex("邮件|来信|收件").containsMatchIn(text)) add(RoutineStepKind.READ_MAIL_SUMMARY)
        if (Regex("监测|跟踪|变化").containsMatchIn(text)) add(RoutineStepKind.READ_MONITORS)
        if (Regex("笔记|存成笔记|存笔记|记录到笔记").containsMatchIn(text)) add(RoutineStepKind.CREATE_NOTE_DRAFT)
        if (Regex("空档|排日程|加日历|安排时间").containsMatchIn(text)) add(RoutineStepKind.OPEN_CALENDAR_DRAFT)
        if (Regex("回复|发信|发邮件").containsMatchIn(text)) add(RoutineStepKind.SEND_MAIL_DRAFT)
        if (Regex("开灯|关灯|控制.*(?:家居|灯|开关|设备)").containsMatchIn(text)) add(RoutineStepKind.CONTROL_HOME_DEVICE)
        else if (Regex("家居状态|智能家居|查看.*设备").containsMatchIn(text)) add(RoutineStepKind.READ_SMART_HOME)
        else if (Regex("家居|灯光|设备").containsMatchIn(text)) add(RoutineStepKind.CONTROL_HOME_DEVICE)
        return steps
    }
}
