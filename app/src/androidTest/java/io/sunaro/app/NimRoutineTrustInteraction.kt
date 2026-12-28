// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import android.view.accessibility.AccessibilityNodeInfo as Node
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableLongStateOf
import io.sunaro.app.appearance.AppearanceConfig
import io.sunaro.app.appearance.OfficialPresets
import io.sunaro.app.core.CoreSettingsRepository
import io.sunaro.app.core.brain.BrainMode
import io.sunaro.app.core.brain.BrainProvider
import io.sunaro.app.core.brain.BrainRequest
import io.sunaro.app.core.brain.BrainRouter
import io.sunaro.app.core.letters.*
import io.sunaro.app.core.notebook.NoteRepository
import io.sunaro.app.core.session.SessionRepository
import io.sunaro.app.core.store.HistoryCipher
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.ui.letters.RoutinePanel
import io.sunaro.app.ui.theme.SunaroTheme
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.KeyGenerator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking

private const val NEXT = "下一步：高风险二次确认"
private const val DISCLAIMER = "外部操作触发后可能无法自动撤回。我已了解风险，可随时撤销本地授权。"
private const val CONFIRM = "确认开启 7 天信任授权"
private const val WEEK = 7L * 24 * 60 * 60 * 1000

/** Real panel, mailbox, authority and notebook. Only the fixture clock advances to the review boundary. */
internal fun NimInteraction.routineTrust() {
    val root = File(activity.cacheDir, "routine-trust-${UUID.randomUUID()}")
    check(root.mkdir())
    val lifetime = SupervisorJob()
    try {
        val store = JsonStore(root, HistoryCipher { KeyGenerator.getInstance("AES").generateKey() })
        RoutineTrustScenario(this, store, CoroutineScope(lifetime + Dispatchers.Default)).run()
    } finally {
        runBlocking { lifetime.cancelAndJoin() }
        check(root.deleteRecursively()) { "routine fixture cleanup" }
    }
}

private class RoutineTrustScenario(
    private val ui: NimInteraction,
    private val store: JsonStore,
    scope: CoroutineScope
) {
    private val time = mutableLongStateOf(
        LocalDate.of(2026, 6, 15).atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    )
    private val clock = { time.longValue }
    private val settings = CoreSettingsRepository(store)
    private val notes = NoteRepository(store)
    private val originalIndex = notes.index.value
    private val originalDoc = notes.activeDoc.value
    private val draft = RoutineStepKind.CREATE_NOTE_DRAFT
    private val routine = NimRoutine(title = "整理今日工作", schedule = RoutineSchedule.MANUAL_ONLY,
        steps = listOf(RoutineStep(draft)), createdAt = clock())
    private val unexpected = AtomicBoolean()
    private fun external(): Nothing {
        unexpected.set(true)
        error("unexpected external action in local routine")
    }

    // Model eligibility uses a synthetic destination. No credentials, transports or workers are installed.
    private val model = object : BrainProvider {
        override val mode = BrainMode.CLOUD
        override fun isReady() = true
        override fun stream(request: BrainRequest) = external()
    }
    private val delivery = object : MailDelivery {
        override fun schedule(time: Long) = external()
        override fun part(time: Long) = external()
        override fun task(id: String, at: Long, cloud: Boolean, replace: Boolean) = external()
        override fun monitor(enabled: Boolean) = external()
        override fun dismiss() = external()
        override fun dismissMail() = external()
        override fun notifyUser() = external()
    }
    private val service = LetterBox(delivery, ui.activity::getString, { arrayOf("Nim") }, settings, store,
        BrainRouter(model, model), SessionRepository(store), scope, search = { _, _ -> external() },
        latest = { _, _ -> external() }, clock = clock, notes = notes)
    private lateinit var id: String
    private var panel = -1

    private fun current() = service.state.value.routines.single()

    private fun persisted(): NimRoutine {
        val saved = checkNotNull(store.read("letters", Mailbox.serializer())).routines.single()
        check(saved.id == id && saved == current()) { "routine storage differs from panel state" }
        check(!unexpected.get())
        return saved
    }

    private fun assertBlocked() {
        val before = persisted()
        check(!service.tools.isRoutineTrustCurrent(before))
        check(!runBlocking { service.tools.executeRoutine(id) }) { "untrusted write ran" }
        check(persisted() == before && notes.index.value == originalIndex && notes.activeDoc.value == originalDoc)
    }

    private fun show(label: String): Node {
        var node: Node? = null
        ui.waitFor("missing routine control $label") {
            node = ui.scrollToIn(label, panel)
            node != null
        }
        return checkNotNull(node)
    }

    // Compose may expose text on a child and the role/state on the merging parent.
    private fun control(label: String, checkbox: Boolean): Node {
        val ancestors = generateSequence(show(label)) { it.parent }.takeWhile { it.windowId == panel }
        return checkNotNull(ancestors.firstOrNull {
            it.refresh() && if (checkbox) it.isCheckable else it.isClickable || it.className == "android.widget.Button"
        }) { "missing interactive role for $label" }
    }

    private fun checked(label: String, value: Boolean) {
        ui.waitFor("$label checked=$value") {
            val row = control(label, checkbox = true)
            row.isEnabled && row.isChecked == value
        }
    }

    private fun nextEnabled(value: Boolean) {
        ui.waitFor("disclaimer gate enabled=$value") { control(NEXT, checkbox = false).isEnabled == value }
    }

    private fun tier(level: Int) {
        check(settings.update { it.copy(letters = it.letters.copy(initiativeLevel = level)) })
        show("当前档位：${routineTierLabel(level)}")
        if (level == 2) return
        ui.shot("routine-trust-tier-$level")
        while (ui.scrollView(false, panel)) { /* return to top before collecting full sheet */ }
        val seen = mutableSetOf<String>()
        for (page in 0..10) {
            seen += ui.visibleText(panel).lines()
            if (!ui.scrollView(true, panel)) break
        }
        val required = setOf(routine.title, "试跑", "记录 (0)", "删除")
        check(seen.containsAll(required)) { "missing tier $level controls ${required - seen}" }
        check("配置信任" !in seen && "重新复审" !in seen && CONFIRM !in seen)
        assertBlocked()
    }

    private fun review(renew: Boolean): NimRoutine {
        val before = persisted()
        val tag = if (renew) "review" else "first"
        ui.tapIn(if (renew) "重新复审" else "配置信任", panel)
        show("第 1 步：选择允许自动执行的操作")
        show("默认全部关闭。授权 7 天后过期，须重新复审。草稿只保存此前步骤的本地统计。")
        val draftChoice = "${draft.label}\n${draft.rollbackLabel}"
        checked(draftChoice, false)
        checked(DISCLAIMER, false)
        nextEnabled(false)
        ui.shot("routine-trust-$tag-unchecked")

        // Test each single selection separately across the two visits.
        val first = if (renew) DISCLAIMER else draftChoice
        val second = if (renew) draftChoice else DISCLAIMER
        ui.tapIn(first, panel)
        checked(first, true)
        checked(second, false)
        nextEnabled(false)
        ui.tapIn(second, panel)
        checked(second, true)
        checked(first, true)
        nextEnabled(true)
        check(persisted() == before)
        ui.shot("routine-trust-$tag-selected")

        ui.tapIn(NEXT, panel)
        show("第 2 步：高风险二次确认")
        show("${routine.title}\n${routine.schedule.label}")
        show("允许自动执行的步骤")
        show("• ${draft.label}")
        show(CONFIRM)
        check(persisted() == before && !service.tools.isRoutineTrustCurrent(before))
        ui.shot("routine-trust-$tag-confirm")
        ui.tapIn(CONFIRM, panel)
        ui.waitFor("$tag authorization") { service.tools.isRoutineTrustCurrent(current()) }
        val active = persisted()
        val grant = checkNotNull(active.trustGrant)
        check(active.trustStatus(clock(), 2, false) == RoutineTrustStatus.ACTIVE)
        check(grant.firstConfirmedAt == clock() && grant.grantedAt == clock() && grant.expiresAt == clock() + WEEK)
        check(grant.externalDisclaimerAccepted && grant.tierAtGrant == 2 && grant.trustedStepKinds == setOf(draft))
        check(grant.grantEpoch > 0 && grant.grantEpoch != before.trustGrant?.grantEpoch)
        if (renew) {
            check(grant.reviewCount == checkNotNull(before.trustGrant).reviewCount + 1)
            check(!settings.routineAuthority.isCurrent(before))
        }
        check(active.history.isEmpty() && notes.index.value == originalIndex && notes.activeDoc.value == originalDoc)
        show("信任授权中 · 剩余 7 天")
        ui.shot("routine-trust-$tag-active")
        return active
    }

    private fun executeAndUndo() {
        ui.tapIn("立即执行", panel)
        ui.waitFor("trusted execution") { current().history.isNotEmpty() }
        val run = persisted().history.single()
        check(run.mode == RoutineRunMode.EXECUTE && run.tierAtRun == 2 && run.trustedAutoSteps == 1)
        val receipt = run.receipts.single()
        check(receipt.autoExecuted && receipt.stepKind == draft && receipt.rollbackKind == RoutineRollbackKind.LOCAL_NOTE_DELETE)
        check(receipt.rollbackState == RoutineRollbackState.PENDING && receipt.undoneAt == null)
        check(settings.routineAuthority.canUndo(id, run.at, receipt))
        val target = receipt.targetId
        val note = checkNotNull(notes.previewNote(target))
        check(note.id == target && note.content.isNotBlank() && note.updatedAt == receipt.expectedUpdatedAt)
        check(notes.contentHash(note.title, note.content) == receipt.expectedContentHash)
        val index = notes.index.value
        check(index.notes.size == originalIndex.notes.size + 1 && index.notes.filterNot { it.id == target } == originalIndex.notes)
        check(index.activeNoteId == originalIndex.activeNoteId && notes.activeDoc.value == originalDoc)
        show("记录 (1)")
        ui.tapIn("记录 (1)", panel)
        show(receipt.summary)
        show("撤销创建")
        ui.shot("routine-trust-receipt")
        ui.tapIn("撤销创建", panel)
        ui.waitFor("local receipt undo") {
            current().history.single().receipts.single().rollbackState == RoutineRollbackState.UNDONE
        }
        val after = persisted().history.single()
        check(after.at == run.at && after.receipts.single() == receipt.copy(
            rollbackState = RoutineRollbackState.UNDONE, undoneAt = clock()))
        check(!settings.routineAuthority.canUndo(id, run.at, receipt))
        check(notes.previewNote(target) == null && !store.exists("note_$target"))
        check(notes.index.value == originalIndex && notes.activeDoc.value == originalDoc)
        show("已撤销")
        ui.shot("routine-trust-undone")
        ui.tapIn("记录 (1)", panel)
    }

    fun run() {
        check(settings.update { it.copy(brain = it.brain.copy(endpoint = "https://routine.invalid/v1", model = "fixture")) })
        val target = checkNotNull(service.target()).id
        check(settings.update { it.copy(letters = LetterAccess(initiativeLevel = 0).allowModel(target, clock())) })
        check(runBlocking { service.tools.saveRoutine(routine) })
        id = current().id
        check(persisted().trustGrant == null && current().history.isEmpty())
        ui.lab.runOnMainSync {
            ui.activity.setContent {
                val appearance = AppearanceConfig()
                val preset = OfficialPresets.all.single { it.id == appearance.activePresetId }
                SunaroTheme(preset, appearance, {}) {
                    RoutinePanel(service, settings, notes, clock) { external() }
                }
            }
        }
        panel = ui.waitForSheet("例行任务")
        tier(0)
        tier(1)
        tier(2)
        assertBlocked()
        val first = review(renew = false)
        val expiry = checkNotNull(first.trustGrant).expiresAt
        check(settings.routineAuthority.isCurrent(first, expiry - 1))
        ui.lab.runOnMainSync { time.longValue = expiry }
        show("已过期需复审")
        check(persisted().trustStatus(clock(), 2, false) == RoutineTrustStatus.EXPIRED_REVIEW_DUE)
        assertBlocked()
        ui.shot("routine-trust-expired")
        val renewed = review(renew = true)
        executeAndUndo()
        check(service.tools.isRoutineTrustCurrent(current()))
        ui.tapIn("撤销信任", panel)
        ui.waitFor("revoke renewed trust") { current().trustGrant?.revokedAt != null }
        val revoked = persisted()
        check(revoked.trustGrant == checkNotNull(renewed.trustGrant).copy(revokedAt = clock()))
        check(revoked.trustStatus(clock(), 2, false) == RoutineTrustStatus.REVOKED)
        check(!settings.routineAuthority.isCurrent(renewed))
        assertBlocked()
        show("已撤销「${routine.title}」的信任授权。")
        show("已撤销")
        ui.shot("routine-trust-revoked")
        check(!unexpected.get() && ui.sent.isEmpty())
    }
}
