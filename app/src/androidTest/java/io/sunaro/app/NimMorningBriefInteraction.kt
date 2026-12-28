// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import android.view.accessibility.AccessibilityNodeInfo as Node
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.appearance.AppearanceConfig
import io.sunaro.app.appearance.OfficialPresets
import io.sunaro.app.core.CoreSettingsRepository
import io.sunaro.app.core.letters.*
import io.sunaro.app.core.mail.*
import io.sunaro.app.core.notebook.NoteRepository
import io.sunaro.app.core.session.SessionRepository
import io.sunaro.app.core.store.HistoryCipher
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.ui.letters.MorningPanel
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

/**
 * Isolated end-to-end Android test for local morning briefing: explicit read-grant disclosure,
 * follow vs manual routine scope, immediate check + missing-source retry, volatile original
 * verification, TODO checklist edit & confirm, meeting reschedule sync, 30-day review, pause
 * gating, and immediate revoke purge. Zero real network/mail/calendar access.
 */
internal fun NimInteraction.morningBrief() {
    val root = File(activity.cacheDir, "morning-brief-${UUID.randomUUID()}")
    check(root.mkdir())
    val lifetime = SupervisorJob()
    try {
        val store = JsonStore(root, HistoryCipher { KeyGenerator.getInstance("AES").generateKey() })
        MorningBriefScenario(this, store, CoroutineScope(lifetime + Dispatchers.Default)).run()
    } finally {
        runBlocking { lifetime.cancelAndJoin() }
        check(root.deleteRecursively()) { "morning briefing fixture cleanup" }
    }
}

private class MorningBriefScenario(
    private val ui: NimInteraction,
    private val store: JsonStore,
    scope: CoroutineScope
) {
    private val zone = ZoneId.systemDefault()
    private val today = LocalDate.now(zone)
    private val time = mutableLongStateOf(
        today.atTime(9, 0).atZone(zone).toInstant().toEpochMilli()
    )
    private val clock = { time.longValue }
    private val settings = CoreSettingsRepository(store)
    private val notes = NoteRepository(store)
    private val unexpected = AtomicBoolean()
    private fun external(): Nothing {
        unexpected.set(true)
        error("unexpected external action in morning briefing fixture")
    }

    private val account = MailAccount("mail-fixture", "demo@qq.com", MailCheck.OK, MailCheck.OK, clock(), version = "v1")
    private val mailSource = BriefSource(BriefKind.MAIL, account.id, account.version)
    private val calSource = BriefSource(BriefKind.CALENDAR, "1", "cal-v1")
    private val calTwo = BriefSource(BriefKind.CALENDAR, "2", "cal-v2")
    private val inboxKey = InboxKey(account.id, account.version, 77L)
    private val todoHeader = InboxHeader(inboxKey, 11L, "本周待办", "alice@example.org", "2026-12-28")
    private val todoBodyText = "待办：核对晨报样稿\n- [x] 已完成旧项"
    private val todoRow = AccountHeader(account, todoHeader)
    private val todoBody = MailBody(MailCheck.OK, todoBodyText)
    private val todoItem = checkNotNull(extractMorningMail(todoRow, todoBody, clock(), clock(), zone)).single()

    private val moveOldStart = today.plusDays(1).atTime(10, 0).atZone(zone).toInstant().toEpochMilli()
    private val moveNewStart = today.plusDays(1).atTime(14, 0).atZone(zone).toInstant().toEpochMilli()
    private val moveNewEnd = today.plusDays(1).atTime(15, 0).atZone(zone).toInstant().toEpochMilli()
    private val moveItem = MorningItem(
        calSource.key, 201L, "cal-stamp-2", BriefAction.MOVE, "项目评审会", clock(),
        old = moveOldStart, start = moveNewStart, end = moveNewEnd, busy = true
    )
    private val conflictItem = MorningItem(
        calSource.key, 202L, "cal-stamp-3", BriefAction.EVENT, "团队周会", clock(),
        start = moveNewStart, end = moveNewEnd, busy = true
    )

    @Volatile private var mailUnavailable = false
    @Volatile private var includeCalTwo = false

    private val briefReader = object : BriefReader {
        override suspend fun directory(kinds: Set<BriefKind>): BriefDirectory {
            val choices = mutableListOf<BriefChoice>()
            val unavailable = mutableSetOf<BriefKind>()
            if (BriefKind.MAIL in kinds) {
                if (mailUnavailable) unavailable += BriefKind.MAIL
                else choices += BriefChoice(mailSource, account.address)
            }
            if (BriefKind.CALENDAR in kinds) {
                choices += BriefChoice(calSource, "工作日历")
                if (includeCalTwo) choices += BriefChoice(calTwo, "个人日历")
            }
            return BriefDirectory(choices, unavailable)
        }

        override suspend fun read(source: BriefSource, prior: BriefProgress, now: Long, allowed: () -> Boolean): BriefBatch? {
            if (!allowed()) return null
            return when (source) {
                mailSource -> if (mailUnavailable) null else BriefBatch(listOf(todoItem), 77L, 11L)
                calSource -> BriefBatch(listOf(moveItem, conflictItem))
                calTwo -> BriefBatch(emptyList())
                else -> null
            }
        }

        override suspend fun verify(source: BriefSource, point: BriefProgress, item: MorningItem, now: Long,
            allowed: () -> Boolean): BriefOriginal? {
            if (!allowed()) return null
            return when {
                source == mailSource && item == todoItem -> BriefOriginal(item, todoRow, todoBody)
                source == calSource && item == moveItem -> BriefOriginal(item)
                else -> null
            }
        }
    }

    private val briefDelivery = object : BriefDelivery {
        override fun schedule(due: Long?, retryDay: Long?, purgeAt: Long?) = Unit
        override fun publish(count: Int) = Unit
        override fun dismiss() = Unit
    }

    private val mailVault = object : MailVault {
        override fun load() = VaultSnapshot(emptyList(), 0)
        override fun write(id: String, value: MailCredential?) = false
    }
    private val stubMailProvider = object : MailProvider {
        override suspend fun check(channel: MailChannel, address: String, code: String) = external()
        override suspend fun inbox(address: String, code: String) = external()
        override suspend fun page(account: MailAccount, code: String, cursor: InboxCursor?) = external()
        override suspend fun refresh(account: MailAccount, code: String, cached: List<InboxHeader>) = external()
        override suspend fun search(account: MailAccount, code: String, query: InboxSearch) = external()
        override suspend fun arrivals(account: MailAccount, code: String, since: Long, validity: Long, after: Long) = external()
        override suspend fun body(account: MailAccount, code: String, header: InboxHeader) = external()
        override suspend fun parts(account: MailAccount, code: String, header: InboxHeader) = external()
        override suspend fun part(account: MailAccount, code: String, header: InboxHeader, part: MailPart) = external()
        override suspend fun upload(account: MailAccount, letter: MailSubmission, code: String) = external()
        override suspend fun send(letter: MailSubmission, code: String) = external()
        override suspend fun evidence(account: MailAccount, code: String, operation: String, recipient: String) = external()
    }
    private val mailAccounts = MailAccounts(mailVault, stubMailProvider)
    private val mailDelivery = object : MailDelivery {
        override fun schedule(time: Long) = Unit
        override fun part(time: Long) = Unit
        override fun task(id: String, at: Long, cloud: Boolean, replace: Boolean) = Unit
        override fun monitor(enabled: Boolean) = Unit
        override fun dismiss() = Unit
        override fun dismissMail() = Unit
        override fun notifyUser() = Unit
    }
    private val service = LetterBox(
        mailDelivery, ui.activity::getString, { arrayOf("Nim") }, settings, store,
        io.sunaro.app.core.brain.BrainRouter(
            object : io.sunaro.app.core.brain.BrainProvider {
                override val mode = io.sunaro.app.core.brain.BrainMode.MIMIC
                override fun isReady() = true
                override fun stream(request: io.sunaro.app.core.brain.BrainRequest) = external()
            },
            object : io.sunaro.app.core.brain.BrainProvider {
                override val mode = io.sunaro.app.core.brain.BrainMode.MIMIC
                override fun isReady() = true
                override fun stream(request: io.sunaro.app.core.brain.BrainRequest) = external()
            }
        ),
        SessionRepository(store), scope,
        briefReader = briefReader, briefDelivery = briefDelivery, clock = clock, notes = notes
    )
    private val briefs = checkNotNull(service.briefings)
    private val rule = NimRoutine(
        title = "早间汇总",
        schedule = RoutineSchedule.MANUAL_ONLY,
        steps = listOf(RoutineStep(RoutineStepKind.READ_MAIL_SUMMARY), RoutineStep(RoutineStepKind.READ_CALENDAR)),
        createdAt = clock()
    )

    private fun showMorningPanel(): Int {
        ui.lab.runOnMainSync {
            ui.activity.setContent {
                val appearance = AppearanceConfig()
                val preset = OfficialPresets.all.single { it.id == appearance.activePresetId }
                SunaroTheme(preset, appearance, {}) {
                    val config by settings.settings.collectAsStateWithLifecycle()
                    MorningPanel(service, briefs, config.letters, mailAccounts, clock = clock) {}
                }
            }
        }
        return ui.waitForSheet("本机晨报")
    }

    private fun showRoutinePanel(): Int {
        ui.lab.runOnMainSync {
            ui.activity.setContent {
                val appearance = AppearanceConfig()
                val preset = OfficialPresets.all.single { it.id == appearance.activePresetId }
                SunaroTheme(preset, appearance, {}) {
                    RoutinePanel(service, settings, notes, clock) {}
                }
            }
        }
        return ui.waitForSheet("例行任务")
    }

    fun run() {
        check(settings.update { it.copy(letters = LetterAccess(initiativeLevel = 1, notify = true)) })
        check(runBlocking { service.tools.saveRoutine(rule) })
        // Pre-seed one reminder for meeting reschedule matching.
        val oldDue = moveOldStart - 15 * 60_000L
        check(runBlocking {
            service.tasks.createErrand(NimErrand(TaskKind.REMINDER, "项目评审会", oldDue))
        })

        // 1. Open morning panel & explicitly authorize mail source with follow-rule disclosure.
        val panel = showMorningPanel()
        checkNotNull(ui.scrollToIn("授权 · ${account.address}", panel))
        ui.shot("morning-empty")
        ui.tapIn("授权 · ${account.address}", panel)
        val grantSheet = ui.waitForSheet("授权只读")
        checkNotNull(ui.scrollToIn("• ${rule.title}", grantSheet)) { "missing affected follow rule" }
        checkNotNull(ui.scrollToIn("确认授权只读", grantSheet))
        ui.shot("morning-grant-disclosure")
        ui.tapIn("确认授权只读", grantSheet)
        ui.waitFor("mail grant saved") { mailSource.key in briefs.state.value.grants }
        // Authorize calendar source too.
        val panel2 = ui.waitForSheet("本机晨报")
        ui.tapIn("授权 · 工作日历", panel2)
        val grantCal = ui.waitForSheet("授权只读")
        ui.tapIn("确认授权只读", grantCal)
        ui.waitFor("calendar grant saved") { calSource.key in briefs.state.value.grants }

        // Verify encrypted persistence contains no plaintext item labels yet.
        val briefFile = store.fileFor("briefings")
        check(briefFile.exists() && !briefFile.readText().contains(account.address))

        // 2. Manual routine scope: narrow to mail only, then add second calendar and confirm no expansion.
        includeCalTwo = true
        val routineSheet = showRoutinePanel()
        ui.tapIn("读取范围 · 跟随晨报", routineSheet)
        val scopeSheet = ui.waitForSheet("读取范围")
        ui.tapIn("跟随晨报", scopeSheet)
        ui.waitFor("calendar toggle enabled") {
            val row = ui.findIn("工作日历", scopeSheet)
            row != null && generateSequence(row) { it.parent }.takeWhile { it.windowId == scopeSheet }
                .any { it.isCheckable && it.isEnabled }
        }
        ui.tapIn("工作日历", scopeSheet)
        ui.tapIn("保存范围", scopeSheet)
        ui.waitFor("manual scope saved") {
            val savedRule = service.state.value.routines.single()
            briefs.state.value.scopes[savedRule.id] == setOf(mailSource.key)
        }
        check(runBlocking { briefs.authorize(calTwo, emptyMap()) })
        val savedRule = service.state.value.routines.single()
        check(briefs.state.value.sourceKeys(savedRule) == setOf(mailSource.key)) { "manual scope silently expanded" }
        ui.shot("morning-manual-scope")

        // 3. Back to morning panel: test partial failure (mail unavailable) & retry recovery.
        mailUnavailable = true
        val pScan = showMorningPanel()
        ui.tapIn("立即核对", pScan)
        ui.waitFor("mail marked missing") {
            mailSource.key in briefs.state.value.missing && calSource.key !in briefs.state.value.missing
        }
        checkNotNull(ui.scrollToIn("补查缺失来源", pScan))
        ui.shot("morning-missing-retry")
        mailUnavailable = false
        ui.tapIn("补查缺失来源", pScan)
        ui.waitFor("missing source recovered") { briefs.state.value.missing.isEmpty() }

        // 4. Verify meeting MOVE first (important items sort ahead of TODO): conflict + reminder sync in place.
        ui.waitFor("move item visible") { ui.scrollToIn("会议改期 · 项目评审会", pScan) != null }
        ui.waitFor("conflict visible") { ui.scrollToIn("冲突 1 项：团队周会", pScan) != null }
        ui.shot("morning-items")
        ui.tapIn("核对原件", pScan)
        val moveSheet = ui.waitForSheet("核对原件与方案")
        checkNotNull(ui.scrollToIn("确认更新原提醒", moveSheet))
        ui.shot("morning-review-move")
        ui.tapIn("确认更新原提醒", moveSheet)
        val expectedDue = moveNewStart - 15 * 60_000L
        ui.waitFor("meeting reminder updated in place") {
            val reminders = service.state.value.tasks.filter { it.kind == TaskKind.REMINDER }
            reminders.size == 1 && reminders.single().due == expectedDue &&
                briefs.state.value.items.any { it.kind == BriefAction.MOVE && it.done }
        }

        // 5. Verify volatile mail original -> edit & save TODO checklist with two-step confirm.
        val pTodo = ui.waitForSheet("本机晨报")
        ui.waitFor("todo item visible") { ui.scrollToIn("待办 · 核对晨报样稿", pTodo) != null }
        ui.tapIn("核对原件", pTodo)
        val reviewSheet = ui.waitForSheet("核对原件与方案")
        checkNotNull(ui.scrollToIn(todoBodyText, reviewSheet)) { "missing volatile original letter" }
        ui.shot("morning-review-todo")
        ui.tapIn("保存为待办清单", reviewSheet)
        val confirmBtn = checkNotNull(ui.scrollToIn("确认保存清单", reviewSheet))
        check(confirmBtn.isEnabled)
        ui.tapIn("确认保存清单", reviewSheet)
        ui.waitFor("todo saved and marked done") {
            service.state.value.tasks.any { it.kind == TaskKind.CHECKLIST && it.goal.contains("核对晨报样稿") } &&
                briefs.state.value.items.any { it.kind == BriefAction.TODO && it.done }
        }

        // 6. 30-day review prompt, pause gating, and revoke purge.
        val pReview = ui.waitForSheet("本机晨报")
        ui.lab.runOnMainSync { time.longValue += 30 * BRIEF_DAY }
        ui.tapIn("管理来源", pReview)
        ui.waitFor("30-day review button") { ui.scrollToIn("已检查全部来源", pReview) != null }
        ui.tapIn("已检查全部来源", pReview)
        ui.waitFor("30-day review cleared") { !briefs.state.value.needsReview(clock()) }
        runBlocking { service.pause(true).join() }
        ui.waitFor("service paused") { service.state.value.paused }
        ui.waitFor("pause hint") {
            while (ui.scrollView(false, pReview)) { /* return to top for pause hint */ }
            ui.findIn("Nim 已暂停。仍可撤销来源或关闭定时晨报。", pReview) != null ||
                ui.scrollToIn("Nim 已暂停。仍可撤销来源或关闭定时晨报。", pReview) != null
        }
        ui.tapIn("撤销授权", pReview)
        ui.waitFor("one source revoked") { briefs.state.value.grants.size == 2 }
        val finalText = briefFile.readText()
        check(account.address !in finalText && todoItem.label !in finalText && moveItem.label !in finalText && todoBodyText !in finalText)
        ui.shot("morning-revoked")
        check(!unexpected.get() && ui.sent.isEmpty())
    }
}
