// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.brain.BrainChunk
import io.sunaro.app.core.brain.BrainConfig
import io.sunaro.app.core.brain.BrainMode
import io.sunaro.app.core.brain.BrainProvider
import io.sunaro.app.core.brain.BrainRequest
import io.sunaro.app.core.brain.NativeBlockReason
import io.sunaro.app.core.brain.NativeBook
import io.sunaro.app.core.brain.NativeProfile
import io.sunaro.app.core.brain.NativeProfiles
import io.sunaro.app.core.brain.ProfileAccess
import io.sunaro.app.core.letters.AgentTaskState
import io.sunaro.app.core.letters.ErrandAction
import io.sunaro.app.core.letters.LetterAccess
import io.sunaro.app.core.letters.LetterPolicy
import io.sunaro.app.core.letters.MailDelivery
import io.sunaro.app.core.letters.Mailbox
import io.sunaro.app.core.letters.OfflineTicket
import io.sunaro.app.core.letters.PendingMeeting
import io.sunaro.app.core.letters.StepResult
import io.sunaro.app.core.letters.TaskBoard
import io.sunaro.app.core.letters.TaskExecutor
import io.sunaro.app.core.letters.TaskKind
import io.sunaro.app.core.letters.TaskPhase
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.core.sync.SyncKind
import io.sunaro.app.core.sync.SyncPayload
import io.sunaro.app.core.sync.SyncRecord
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime

class NimP0HardeningTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private var time = LocalDateTime.of(2026, 12, 14, 10, 0).atZone(ZoneId.of("UTC")).toInstant().toEpochMilli()
    private var target = "fixture"
    private var grant = LetterAccess(since = time, cloudSince = time, destination = target, notify = true)
    private var mail = Mailbox()
    private val pending = mutableMapOf<String, Long>()
    private var badWrites = 0

    private val delivery = object : MailDelivery {
        override fun schedule(time: Long) = Unit
        override fun dismiss() = Unit
        override fun notifyUser() = Unit
        override fun task(id: String, at: Long, cloud: Boolean, replace: Boolean) {
            if (at > 0L) pending[id] = at else pending.remove(id)
        }
    }

    private fun board() = TaskBoard(
        lock = Mutex(),
        load = { mail },
        save = {
            if (badWrites > 0) {
                badWrites--
                false
            } else {
                mail = it
                true
            }
        },
        delivery = delivery,
        clock = { time },
        permissions = { grant },
        destination = { target },
        executor = TaskExecutor { StepResult(TaskPhase.REVIEW, "draft") },
        label = { "interrupted" }
    ) { _, _ -> emptyList() }

    @Test
    fun restoreDropsExpiredPendingStateAndCancelsPausedRevokedHandledAndInterruptedWork() = runBlocking {
        val later = time + 2 * 3_600_000L
        val revoked = AgentTaskState("revoked", TaskKind.DRAFT, later, id = "t-revoked", destination = "other", approvedAt = time)
        val handled = AgentTaskState("handled", TaskKind.REMINDER, later, id = "t-handled", handled = true)
        val offline = AgentTaskState("offline", TaskKind.REMINDER, later, id = "t-offline", offline = true)
        val killed = AgentTaskState("killed", TaskKind.REMINDER, later, id = "t-killed", phase = TaskPhase.RUNNING)
        val valid = AgentTaskState("valid", TaskKind.REMINDER, later, id = "t-valid")

        val expiredMeeting = PendingMeeting("过期会议", time + 3_600_000L, 15, time - 20 * LetterPolicy.MINUTE)
        val expiredTicket = OfflineTicket("id-exp", "left", "right", time - 20 * LetterPolicy.MINUTE)
        mail = Mailbox(
            tasks = listOf(revoked, handled, offline, killed, valid),
            meeting = expiredMeeting,
            ticket = expiredTicket
        )
        listOf(revoked, handled, offline, killed, valid).forEach { pending[it.id] = later }

        board().restore()

        assertNull(mail.meeting)
        assertNull(mail.ticket)
        assertEquals(mapOf("t-valid" to later), pending)
        assertEquals(TaskPhase.INTERRUPTED, mail.tasks.single { it.id == "t-killed" }.phase)
        assertEquals(TaskPhase.PAUSED, mail.tasks.single { it.id == "t-revoked" }.phase)

        // A global pause drops the handoff and background work but keeps explicit local alarms.
        val validMeeting = PendingMeeting("待核对会议", time + 3 * 3_600_000L, 15, time)
        assertTrue(validMeeting.valid(time))
        val project = revoked.copy(id = "t-project", destination = target)
        val paused = valid.copy(id = "t-paused", phase = TaskPhase.PAUSED)
        mail = Mailbox(tasks = listOf(valid, project, paused, handled, offline), meeting = validMeeting, paused = true)
        pending.clear()
        mail.tasks.filterNot { it == valid }.forEach { pending[it.id] = later }

        board().restore()

        assertNull(mail.meeting)
        assertTrue(mail.paused)
        assertEquals(mapOf(valid.id to later), pending)
    }

    @Test
    fun taskCompletionAndReconnectSyncCancelStaleSchedulesAndRespectPausedAndWriteFailures() = runBlocking {
        val board = board()
        assertTrue(board.saveChecklistLines(listOf("核对文案")))
        val listTask = mail.tasks.single()
        assertTrue(board.act(listTask, ErrandAction.CheckLater))
        assertTrue(pending.containsKey(listTask.id))

        val withCheck = mail.tasks.single()
        assertTrue(board.act(withCheck, ErrandAction.Toggle(0)))
        assertFalse(pending.containsKey(listTask.id))
        assertEquals(0L, mail.tasks.single().checklistCheckAt)

        // Create two active local reminders whose schedules should cancel on remote deletion/completion.
        val due = time + 3 * 3_600_000L
        val rDel = AgentTaskState("远端将删除", TaskKind.REMINDER, due, id = "r-del")
        val rDone = AgentTaskState("远端已完成", TaskKind.REMINDER, due, id = "r-done")
        assertTrue(board.create(rDel))
        assertTrue(board.create(rDone))
        assertTrue(pending.containsKey("r-del"))
        assertTrue(pending.containsKey("r-done"))

        val remoteRecords = listOf(
            SyncRecord(
                recordId = "r-del",
                kind = SyncKind.TASK_BOARD,
                deviceId = "tablet-2",
                lamport = 1L,
                updatedAt = time + 1000L,
                deleted = true
            ),
            SyncRecord(
                recordId = "r-done",
                kind = SyncKind.TASK_BOARD,
                deviceId = "tablet-2",
                lamport = 2L,
                updatedAt = time + 2000L,
                payload = SyncPayload(
                    title = "远端已完成",
                    status = "DONE|handled=true",
                    metadata = mapOf("taskId" to "r-done", "kind" to "REMINDER", "handled" to "true", "phase" to "DONE")
                )
            )
        )

        // Paused mailbox must ignore reconcile cleanly.
        mail = mail.copy(paused = true)
        val pausedReport = board.reconcileFromSync(remoteRecords, "phone-1")
        assertEquals(0, pausedReport.checkedRemoteCount)
        assertFalse(mail.tasks.single { it.id == "r-del" }.handled)
        assertFalse(mail.tasks.single { it.id == "r-done" }.handled)

        // Failed disk write must not claim merged changes or cancel active alarms.
        mail = mail.copy(paused = false)
        badWrites = 1
        val failedReport = board.reconcileFromSync(remoteRecords, "phone-1")
        assertEquals(0, failedReport.mergedProgressCount)
        assertTrue(pending.containsKey("r-del"))
        assertTrue(pending.containsKey("r-done"))

        // Successful reconcile marks both handled and immediately cancels both scheduled jobs.
        val okReport = board.reconcileFromSync(remoteRecords, "phone-1")
        assertEquals(2, okReport.mergedProgressCount)
        assertTrue(mail.tasks.single { it.id == "r-del" }.handled)
        assertTrue(mail.tasks.single { it.id == "r-done" }.handled)
        assertFalse(pending.containsKey("r-del"))
        assertFalse(pending.containsKey("r-done"))
    }

    @Test
    fun crossTimezoneQuietHoursDstRecurringAndPendingMeetingInvariance() {
        val shanghai = ZoneId.of("Asia/Shanghai")
        val utc = ZoneId.of("UTC")
        val ny = ZoneId.of("America/New_York")

        // Quiet hour 23:00 in Shanghai rolls to 08:15 next day local.
        val shNight = ZonedDateTime.of(2026, 12, 14, 23, 0, 0, 0, shanghai).toInstant().toEpochMilli()
        val shMorning = ZonedDateTime.of(2026, 12, 15, 8, 15, 0, 0, shanghai).toInstant().toEpochMilli()
        assertEquals(shMorning, LetterPolicy.daytime(shNight, shanghai))

        // At that same instant UTC is 15:00 (daytime), so daytime(t, utc) is unchanged.
        assertEquals(shNight, LetterPolicy.daytime(shNight, utc))
        val shAfterMidnight = ZonedDateTime.of(2026, 12, 15, 1, 0, 0, 0, shanghai).toInstant().toEpochMilli()
        assertTrue(LetterPolicy.day(shAfterMidnight, shanghai) > LetterPolicy.day(shAfterMidnight, utc))

        // NY DST spring-forward (2026-03-08): 01:30 EST rolls to 08:15 EDT.
        val nySpring = ZonedDateTime.of(2026, 3, 8, 1, 30, 0, 0, ny).toInstant().toEpochMilli()
        val nySpringMorning = ZonedDateTime.of(2026, 3, 8, 8, 15, 0, 0, ny).toInstant().toEpochMilli()
        assertEquals(nySpringMorning, LetterPolicy.daytime(nySpring, ny))

        // NY DST fall-back (2026-11-01): daily recurrence keeps local 09:00 across DST change.
        val anchor = ZonedDateTime.of(2026, 10, 31, 9, 0, 0, 0, ny).toInstant().toEpochMilli()
        val nowAfterAnchor = ZonedDateTime.of(2026, 11, 1, 10, 0, 0, 0, ny).toInstant().toEpochMilli()
        val next = AgentTaskState.nextOccurrence(anchor, nowAfterAnchor, 1, ny)
        val nextLocal = Instant.ofEpochMilli(next).atZone(ny)
        assertEquals(2, nextLocal.dayOfMonth)
        assertEquals(9, nextLocal.hour)

        // PendingMeeting due/expires/valid are UTC-invariant across zones; display honors zone.
        val start = ZonedDateTime.of(2026, 12, 15, 14, 0, 0, 0, utc).toInstant().toEpochMilli()
        val created = start - 2 * 3_600_000L
        val ticket = PendingMeeting("跨时区会议", start, 15, created)
        assertEquals(start - 15 * LetterPolicy.MINUTE, ticket.due)
        assertTrue(ticket.valid(created + 60_000L))
        assertEquals("12月15日 14:00", ticket.time(start, utc))
        assertEquals("12月15日 22:00", ticket.time(start, shanghai))
    }

    @Test
    fun extraAiIsolationBlocksPrivateMailCaptureAndSecretsWithoutCallingProvider() = runBlocking {
        // Direct classification checks.
        assertEquals(NativeBlockReason.PERSONAL_NIM, NativeProfiles.isolationBlock("记笔记：周五带转接头"))
        assertEquals(NativeBlockReason.PERSONAL_NIM, NativeProfiles.isolationBlock("把第二封邮件存成笔记"))
        assertEquals(NativeBlockReason.PERSONAL_NIM, NativeProfiles.isolationBlock("把没完成的事存成笔记"))
        assertEquals(NativeBlockReason.PERSONAL_NIM, NativeProfiles.isolationBlock("查看最近邮件"))
        assertEquals(NativeBlockReason.PERSONAL_NIM, NativeProfiles.isolationBlock("整理邮件"))
        assertEquals(NativeBlockReason.PERSONAL_NIM, NativeProfiles.isolationBlock("打开邮箱"))
        assertEquals(NativeBlockReason.LOCAL_PRIVATE, NativeProfiles.isolationBlock("发给 lin@example.org 明天见"))
        assertEquals(NativeBlockReason.LOCAL_PRIVATE, NativeProfiles.isolationBlock("这段仅留在本地"))
        assertEquals(NativeBlockReason.LOCAL_PRIVATE, NativeProfiles.isolationBlock("验证码 123456"))
        assertNull(NativeProfiles.isolationBlock("以后用中文回答，先说结论"))
        assertNull(NativeProfiles.isolationBlock("解释 Kotlin 协程"))

        // End-to-end NativeProfiles.reply must return false and never invoke provider.
        var calls = 0
        val fakeProvider = object : BrainProvider {
            override val mode = BrainMode.CLOUD
            override fun isReady() = true
            override fun stream(request: BrainRequest): Flow<BrainChunk> = flow {
                calls++
                emit(BrainChunk.Token("should not run"))
                emit(BrainChunk.Done)
            }
        }
        val profile = NativeProfile(
            id = "p-extra",
            name = "Extra AI",
            config = BrainConfig(
                endpoint = "https://example.org/v1/chat/completions",
                model = "gpt-test"
            )
        )
        val store = JsonStore(tempFolder.newFolder("native_profiles"))
        val access = object : ProfileAccess {
            override fun slots() = emptyList<String>()
            override fun replaceSlot(slot: String, value: String?) = true
            override fun provider(profile: NativeProfile) = fakeProvider
        }
        val profiles = NativeProfiles(store, access)
        val book = NativeBook().add(profile)
        assertTrue(store.write("native_profiles", NativeBook.serializer(), book))
        profiles.load()
        val loaded = requireNotNull(profiles.book.value)
        assertNotNull(loaded.selected)

        assertFalse(profiles.reply(loaded, "记笔记：周五带转接头"))
        assertFalse(profiles.reply(loaded, "查看最近邮件"))
        assertFalse(profiles.reply(loaded, "发给 lin@example.org 明天见"))
        assertFalse(profiles.reply(loaded, "打开邮箱"))
        assertEquals(0, calls)
    }
}
