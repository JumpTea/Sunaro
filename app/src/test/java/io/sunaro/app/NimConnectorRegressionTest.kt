// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.actuator.ActuatorHub
import io.sunaro.app.core.actuator.ActuatorResult
import io.sunaro.app.core.actuator.ComfortChannel
import io.sunaro.app.core.actuator.DisabledL2Bridge
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.connectors.NimHome
import io.sunaro.app.core.evolution.AdaptiveTuner
import io.sunaro.app.core.evolution.HabitLogStore
import io.sunaro.app.core.hub.BusySlot
import io.sunaro.app.core.letters.*
import io.sunaro.app.core.mail.*
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.core.world.*
import io.sunaro.app.ui.letters.CaptureCommit
import io.sunaro.app.ui.letters.CaptureReceipt
import io.sunaro.app.ui.letters.ConnectorChat
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NimConnectorRegressionTest {
    @get:Rule val folder = TemporaryFolder()

    private val zone = ZoneId.of("Asia/Shanghai")
    private fun at(local: String) = LocalDateTime.parse(local).atZone(zone).toInstant().toEpochMilli()
    private val now = at("2026-12-30T09:00") // Wednesday in the last ISO week of 2026.
    private val reads = mutableListOf<Long>()
    private val calendarReads = mutableListOf<BusySlot>()
    private val scheduled = mutableListOf<Pair<String, Long>>()
    private var box = Mailbox()
    private var meetingText = "项目评审会原定 12月31日 14:00 改为 下周一 10:00。\n> 早前建议下周二 11:00"
    private var checklistText = "☐ 校对文案\n- [x] 已通知\n□ 校对文案\n* [ ] 确认排期\n＞ 旧回复\n>> TODO: 旧任务\n□ 旧要求"
    private val board = TaskBoard(
        Mutex(), { box }, { box = it; true },
        object : MailDelivery {
            override fun schedule(time: Long) = Unit
            override fun dismiss() = Unit
            override fun notifyUser() = Unit
            override fun task(id: String, at: Long, cloud: Boolean, replace: Boolean) {
                scheduled += id to at
            }
        },
        { now }, { LetterAccess() }, { null }, TaskExecutor { error("unexpected task execution") }, { "local" }
    )

    private fun CoroutineScope.chat(): ConnectorChat {
        val account = MailAccount("fixture", "reader@example.invalid", MailCheck.OK, MailCheck.OK, 0)
        val key = InboxKey(account.id, account.version, 17)
        val headers = listOf(
            InboxHeader(key, 42L, "Re: 【改期】项目评审会", "项目组", ""),
            InboxHeader(key, 41L, "评审要求", "项目组", "")
        )
        val accounts = MailAccounts(object : MailVault {
            override fun load() = VaultSnapshot(listOf(MailCredential(account, "fixture")))
            override fun write(id: String, value: MailCredential?) = false
        }, object : MailProvider {
            override suspend fun check(channel: MailChannel, address: String, code: String) = MailCheck.OK
            override suspend fun page(account: MailAccount, code: String, cursor: InboxCursor?) =
                InboxPage(MailCheck.OK, headers)
            override suspend fun body(account: MailAccount, code: String, header: InboxHeader): MailBody {
                reads += header.uid
                return MailBody(MailCheck.OK, if (header.uid == 42L) meetingText else checklistText)
            }
            override suspend fun send(message: MailSubmission, code: String): Delivery = error("unexpected send")
        })
        return ConnectorChat(accounts, this, { true }) { _, _ -> error("unexpected direct calendar access") }.apply {
            clock = { now }
            localZone = { zone }
            captureAllowed = { !box.paused }
            pendingTasks = { box.tasks }
            readSlots = { start, end ->
                calendarReads += BusySlot(start, end)
                emptyList()
            }
        }
    }

    private suspend fun ConnectorChat.idle() = withTimeout(5000) { while (busy) delay(5) }
    private suspend fun ConnectorChat.say(text: String) {
        assertTrue(text, accept(text, HomeMailRequest.nim(text)))
        idle()
    }

    @Test fun spokenCorrectionsScheduleOnlyTheEditedSecondPendingItemOnTheRequestedWeekday() = runBlocking {
        val chat = chat()
        chat.say("查信")
        val voice = VoiceDraft()
        val first = voice.begin()
        assertTrue(voice.request(VoiceDraft.Action.PAUSE))
        assertNull(voice.finish(first, "把第一封里的待办列出来，再给第一项找下周一下午一小时"))
        val next = voice.begin()
        assertTrue(voice.request(VoiceDraft.Action.SEND))
        val result = requireNotNull(voice.finish(next, "不对，第二封，不对，第二项，不对，半小时"))
        assertTrue(result.send)
        chat.say(result.text)
        val review = requireNotNull(chat.capture)
        assertEquals(listOf(41L), reads)
        assertEquals(listOf("校对文案", "确认排期"), review.initial.lines)
        assertTrue(box.tasks.isEmpty())
        assertTrue(calendarReads.isEmpty())

        val edited = review.initial.copy(text = "校对文案\n确认发布排期")
        chat.saveCapture(review, edited, requireNotNull(review.followUpSlot)) {
            if (board.saveChecklistLines(it.lines)) CaptureCommit.Saved(CaptureReceipt.Checklist)
            else CaptureCommit.Failed
        }
        chat.idle()
        assertEquals(listOf(41L, 41L), reads)
        assertSame(CaptureReceipt.Checklist, chat.captureReceipt)
        val saved = box.tasks.single()
        assertEquals(TaskKind.CHECKLIST, saved.kind)
        assertEquals(TaskPhase.DONE, saved.phase)
        assertEquals(edited.text, saved.goal)
        assertEquals("□ 校对文案\n□ 确认发布排期", saved.output)
        val noon = at("2027-01-04T12:00")
        assertEquals(listOf(BusySlot(noon, at("2027-01-04T18:00"))), calendarReads)
        val plan = requireNotNull(chat.pendingSlot)
        assertEquals(1, plan.itemIndex)
        val step = requireNotNull(plan.calendarStep())
        assertEquals("确认发布排期", step.text)
        assertEquals(noon, step.start)
        assertEquals(30, step.durationMinutes)

        // A zone change invalidates the calendar handoff, not the already approved local checklist.
        chat.localZone = { ZoneId.of("UTC") }
        var launches = 0
        chat.openSlotCalendarDraft { launches++; true }
        chat.idle()
        assertEquals(0, launches)
        assertTrue(requireNotNull(chat.pendingSlot).conflict)
        assertNull(chat.pendingSlot?.calendarStep())
        assertEquals(listOf(saved), box.tasks)
    }

    @Test fun changingOnlyTheExcludedMailThreadInvalidatesApprovalBeforeAnyCalendarRead() = runBlocking {
        val chat = chat()
        chat.say("查信")
        chat.say("把第二封里的待办列出来，再给第二项找这周五上午半小时")
        val review = requireNotNull(chat.capture)
        assertEquals(listOf("校对文案", "确认排期"), review.initial.lines)
        checklistText += "\n□ 另一个旧要求"
        assertEquals(review.initial.lines, MailChecklist.extract(checklistText))
        var writes = 0
        chat.saveCapture(review, review.initial, requireNotNull(review.followUpSlot)) {
            writes++
            if (board.saveChecklistLines(it.lines)) CaptureCommit.Saved(CaptureReceipt.Checklist)
            else CaptureCommit.Failed
        }
        chat.idle()
        assertEquals(listOf(41L, 41L), reads)
        assertEquals(0, writes)
        assertNull(chat.capture)
        assertNull(chat.body)
        assertNull(chat.captureReceipt)
        assertNull(chat.pendingSlot)
        assertTrue(box.tasks.isEmpty())
        assertTrue(calendarReads.isEmpty())
    }

    @Test fun crossYearReschedulePreservesTheExistingReminderAndItsLeadOnlyOnce() = runBlocking {
        val old = AgentTaskState("项目评审会", TaskKind.REMINDER, at("2026-12-31T13:35"), id = "review")
        box = Mailbox(tasks = listOf(old))
        val chat = chat()
        chat.say("查信")
        chat.say("把第一封邮件里的会议改期")
        val change = requireNotNull(chat.meetingChange)
        val due = at("2027-01-04T09:35")
        assertEquals(old, change.selectedTask)
        assertEquals(25, change.leadMinutes)
        assertEquals(due, change.newDue)
        assertTrue(scheduled.isEmpty())
        repeat(2) {
            chat.applyMeetingChange(change) {
                board.rescheduleMeetingReminder(requireNotNull(it.selectedTask), requireNotNull(it.newDue))
            }
            chat.idle()
        }
        assertTrue(requireNotNull(chat.meetingChange).applied)
        assertEquals(listOf(42L, 42L), reads)
        assertEquals(listOf(old.id to due), scheduled)
        assertEquals(old.id, box.tasks.single().id)
        assertEquals(due, box.tasks.single().scheduled)
    }

    @Test fun competingWeekdaysInTheCurrentMessageCannotProduceARescheduleCard() = runBlocking {
        val old = AgentTaskState("项目评审会", TaskKind.REMINDER, at("2026-12-31T13:35"), id = "review")
        box = Mailbox(tasks = listOf(old))
        meetingText = "项目评审会原定 12月31日 14:00 改为 下周一 10:00 或下周二 11:00。"
        val chat = chat()
        chat.say("查信")
        chat.say("把第一封邮件里的会议改期")
        assertEquals(listOf(42L), reads)
        assertNull(chat.meetingChange)
        assertNull(chat.meeting)
        assertEquals(listOf(old), box.tasks)
        assertTrue(scheduled.isEmpty())
    }

    private val fan = PhysicalNode("switch.study", "ha", WorldProtocol.HOME_ASSISTANT, NodeKind.SWITCH,
        "风扇 A", mapOf("state" to "off"), connection = 7L)

    private inner class Home(node: PhysicalNode) : WorldAdapter {
        override val id = node.adapterId
        override val protocol = node.protocol
        private var devices = listOf(node)
        private val hub = WorldHub(listOf(this))
        private val bus = SignalBus()
        private val store = JsonStore(folder.newFolder())
        val dispatcher = UnifiedControlDispatcher(hub, ActuatorHub(bus, hub, DisabledL2Bridge, { false }),
            ComfortChannel(), AdaptiveTuner(store, bus), HabitLogStore(store, bus))
        val calls = mutableListOf<WorldAction>()
        override suspend fun discover() = devices
        override suspend fun perform(action: WorldAction): ActuatorResult {
            calls += action
            return ActuatorResult.Done("accepted")
        }
        suspend fun refresh(vararg nodes: PhysicalNode): List<PhysicalNode> {
            devices = nodes.toList()
            return hub.refreshNodes()
        }
        fun assertOnlyOpened(target: PhysicalNode) {
            val action = calls.single()
            assertEquals(target.id, action.nodeId)
            assertEquals("on", action.verb)
            assertTrue(action.matchesConnection(target.connection))
        }
    }

    private suspend fun verifySwitchChange(node: PhysicalNode, changed: List<PhysicalNode>) {
        val home = Home(node)
        val text = "请帮我把「风扇　A」打开！"
        val preview = (NimHome.parse(text, home.refresh(node)) as NimHome.Device).request
        assertNull(NimHome.parse(text, home.refresh(*changed.toTypedArray())))
        home.dispatcher.confirm(preview)
        assertTrue(home.calls.isEmpty())
        val fresh = (NimHome.parse(text, home.refresh(node)) as NimHome.Device).request
        home.dispatcher.confirm(preview)
        assertTrue(home.calls.isEmpty())
        home.dispatcher.confirm(fresh)
        home.dispatcher.confirm(fresh)
        home.assertOnlyOpened(node)
    }

    @Test fun normalizedSwitchAndMixedLampCollisionsInvalidateTheOldConfirmation() = runBlocking {
        val other = fan.copy(id = "switch.hall", name = "风扇　A")
        verifySwitchChange(fan, listOf(fan, other))
        verifySwitchChange(fan, listOf(fan, other.copy(id = "light.hall", kind = NodeKind.LIGHT)))
    }

    @Test fun mqttBecomingOfflineConsumesThePreviewEvenIfTheSwitchRecovers() = runBlocking {
        val mqtt = fan.copy(adapterId = "mqtt", protocol = WorldProtocol.MQTT)
        verifySwitchChange(mqtt, listOf(mqtt.copy(state = mapOf("state" to " OFFLINE "))))
    }

    @Test fun choosingTheSecondOfTwoSameNameLightsRequiresItsCurrentConnection() = runBlocking {
        val first = fan.copy(id = "light.desk", name = "台灯 A", kind = NodeKind.LIGHT)
        val second = first.copy(id = "light.hall", name = "台灯　Ａ")
        val home = Home(first)
        val text = "麻烦打开台灯 A。"
        val preview = (NimHome.parse(text, home.refresh(first, second)) as NimHome.Lights).request
        assertEquals(listOf(first, second), preview.options)
        val reconnected = second.copy(connection = second.connection + 1)
        val current = home.refresh(first, reconnected)
        home.dispatcher.confirmLamp(preview, second)
        home.dispatcher.confirmLamp(preview, first)
        assertTrue(home.calls.isEmpty())
        val fresh = (NimHome.parse(text, current) as NimHome.Lights).request
        home.dispatcher.confirmLamp(fresh, fresh.options.single { it.id == second.id })
        home.dispatcher.confirmLamp(fresh, first)
        home.assertOnlyOpened(reconnected)
    }
}
