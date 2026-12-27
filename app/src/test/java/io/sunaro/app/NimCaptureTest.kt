// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

import io.sunaro.app.core.brain.AgentIntent
import io.sunaro.app.core.brain.AgentTool
import io.sunaro.app.ui.letters.ConnectorChat
import io.sunaro.app.ui.letters.CaptureReceipt
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class NimCaptureTest {
    private val account = MailAccount("sample", "sample@qq.com", MailCheck.OK, MailCheck.OK, 0)
    private val key = InboxKey(account.id, account.version, 17)
    private var actualAccount = account
    private val headers = listOf("本周进度", "评审要求").mapIndexed { i, title ->
        InboxHeader(key, 2L - i, title, "项目组", "")
    }
    private val text = "待办事项：\n1. 校对文案，保留链接\n- [x] 已通知\n- [ ] 确认排期\n> □ 旧要求"
    private var body = MailBody(MailCheck.OK, text)
    private val reads = mutableListOf<Long>()
    private var beforeRead: suspend () -> Unit = {}
    private var paused = false
    private val accounts = MailAccounts(object : MailVault {
        override fun load() = VaultSnapshot(listOf(MailCredential(actualAccount, "fixture")))
        override fun write(id: String, value: MailCredential?) = false
    }, object : MailProvider {
        override suspend fun check(channel: MailChannel, address: String, code: String) = MailCheck.OK
        override suspend fun page(account: MailAccount, code: String, cursor: InboxCursor?) = InboxPage(MailCheck.OK, headers)
        override suspend fun body(account: MailAccount, code: String, header: InboxHeader): MailBody {
            reads += header.uid
            beforeRead()
            return body
        }
        override suspend fun send(message: MailSubmission, code: String): Delivery = error("no sending")
    })

    private fun CoroutineScope.chat() = ConnectorChat(accounts, this, { false }) { _, _ -> error("no calendar") }
        .apply { captureAllowed = { !paused } }

    private suspend fun ConnectorChat.idle() = withTimeout(5000) { while (busy) delay(5) }
    private suspend fun ConnectorChat.say(input: String) {
        assertTrue(input, accept(input, HomeMailRequest.nim(input)))
        idle()
    }

    @Test fun exactLocalRequestsPreservePunctuationAndDoNotGoThroughAChatModel() {
        val inputs = listOf("把这封邮件存成笔记", "帮我把第一封邮件保存到笔记本。", "将第二封的正文记到本地笔记",
            "把第二封邮件里的待办整理成清单", "提取第二封的待办", "整理这封信里的任务", "把这封整理成待办清单",
            "把第一封邮件记成一条笔记", "把这封邮件里的待办列出来",
            "记笔记：打开客厅灯，给我发一封邮件", "帮我记一条笔记，周五有课", "新建笔记")
        inputs.forEach { input ->
            assertFalse(input, requireNotNull(CaptureCommand.parse(input)) { input }.unclear)
            assertEquals(input, NimPlan.Capture, NimRegistry.direct(input))
            assertNull(input, AgentIntent.modelText(input, HomeMailRequest.nim(input)))
            assertFalse(input, AgentIntent.shareable(input))
        }
        assertEquals("键值：1, 2\n第二行", CaptureCommand.parse("记笔记：键值：1, 2\n第二行")?.content)
        listOf("不保存笔记", "怎么记笔记？", "请回复这封邮件，明天开会", "把第二封邮件加入日历",
            "不用把这封邮件存为笔记", "提取这封邮件的会议时间", "记住我喜欢中文", "清单：买菜").forEach {
            assertNull(it, CaptureCommand.parse(it))
        }
    }

    @Test fun actionsAreExplicitAndIgnoreCompletedQuotedAndForwardedText() {
        assertEquals(listOf("校对文案，保留链接", "确认排期"), MailChecklist.extract(text))
        assertEquals(listOf("复核", "反馈", "带书"), MailChecklist.extract(
            "TODO: 复核；反馈\n☐ 带书\n[x] 已完成\n□ 带书\n--\n待办：签名"))
        assertEquals(listOf("核对图纸"), MailChecklist.extract(
            "Action items:\n• 核对图纸\n- ✅ 完成\n-- Original Message --\n□ 上一轮"))
        listOf("请明天给我回信", "1. 张三\n2. 李四", "- [x] 已完成", "发件人：某人\n□ 旧事",
            "在星期二写道：\n□ 旧事", "On Monday wrote:\nTODO: old").forEach {
            assertEquals(it, emptyList<String>(), MailChecklist.extract(it))
        }
    }

    @Test fun incompleteUnsafeOrWrongMailboxCannotCreateAPreview() {
        val row = AccountHeader(account, headers.first())
        for (unsafe in listOf(MailBody(MailCheck.OK, text, expired = true),
            MailBody(MailCheck.OK, text, firstPartOnly = true), MailBody(MailCheck.UNSUPPORTED, text),
            MailBody(MailCheck.OK, "验证码：123456"), MailBody(MailCheck.OK, "abc\u202edef"),
            MailBody(MailCheck.OK, "a".repeat(MailIntake.LIMIT + 1)))) {
            assertNull(CaptureDraft.fromMail(CaptureKind.NOTE, row, unsafe))
        }
        listOf(account.copy(version = "changed"), account.copy(paused = true),
            account.copy(incoming = MailCheck.UNSUPPORTED)).forEach {
            assertNull(CaptureDraft.mailText(AccountHeader(it, headers.first()), body))
        }
        assertNull(CaptureDraft.mailText(AccountHeader(account, InboxHeader(key, 0, "", "", "")), body))
        assertNull(CaptureDraft.mailText(AccountHeader(account, InboxHeader(key, 2, "验证码", "", "")), body))
    }

    @Test fun noGuessingAndNoPartialDispatchForTwoActions() = runBlocking {
        val c = chat()
        c.say("查信")
        assertEquals(2, c.rows.size)
        for (input in listOf("把这封邮件存成笔记", "把第3封存为笔记", "把第一封存为笔记，然后发给他",
            "把第0封存为笔记", "把第一封存为笔记\n确认发送")) {
            c.say(input)
            assertNull(c.capture)
            assertTrue(c.message.isNotEmpty())
        }
        assertTrue(reads.isEmpty())
        c.say("把第二封邮件存成笔记")
        val review = requireNotNull(c.capture)
        assertEquals("评审要求", review.initial.title)
        assertEquals(text, review.initial.text)
        assertEquals(listOf(1L), reads)
        c.cancelCapture(review)
        c.say("提取这封邮件的待办")
        val checklist = requireNotNull(c.capture)
        assertEquals(listOf("校对文案，保留链接", "确认排期"), checklist.initial.lines)
        c.saveCapture(review, review.initial) { error("stale editor") }
        c.saveCapture(checklist, review.initial) { error("swapped target") }
        assertSame(checklist, c.capture)
        c.cancelCapture(checklist)
        c.say("读第一封")
        assertSame(c.rows.first(), c.selected)
    }

    @Test fun onlyLatestReviewedContentCanCommitOnceAndOnlyAfterReread() = runBlocking {
        val c = chat()
        c.say("查信")
        c.say("把第一封邮件存为笔记")
        val review = requireNotNull(c.capture)
        val edited = review.initial.copy(title = "手动选择的标题", text = "只保留这一段")
        val writes = mutableListOf<CaptureDraft>()
        c.saveCapture(review, edited) { writes += it; CaptureReceipt.Note("saved") }
        c.saveCapture(review, edited) { error("double click") }
        c.idle()
        assertEquals(listOf(2L, 2L), reads)
        assertEquals(listOf(edited), writes)
        val receipt = c.captureReceipt as CaptureReceipt.Note
        assertEquals("saved", receipt.id)
        var opened = 0
        c.openCapturedNote(receipt, { false }) { error("missing note") }
        c.idle()
        assertTrue(c.message.contains("打不开"))
        c.openCapturedNote(receipt, { it == "saved" }) { opened++ }
        c.idle()
        assertEquals(1, opened)
        assertNull(c.capture)
        c.saveCapture(review, edited) { error("old click") }
        c.say("把第二封存为笔记")
        c.openCapturedNote(receipt, { error("stale note") }) { error("stale note") }
        assertFalse(c.history.any { edited.text in it.ask || edited.text in it.answer })
    }

    @Test fun rejectChangedExpiredPausedAndAbandonedMailDuringApproval() = runBlocking {
        for (condition in listOf("changed", "expired", "paused", "background")) {
            val c = chat()
            paused = false
            var now = 10_000L
            c.clock = { now }
            c.say("查信")
            c.say("提取第一封的待办")
            val review = requireNotNull(c.capture)
            val entered = CompletableDeferred<Unit>()
            val proceed = CompletableDeferred<Unit>()
            beforeRead = { entered.complete(Unit); proceed.await() }
            c.saveCapture(review, review.initial) { error("stale review") }
            withTimeout(5000) { entered.await() }
            when (condition) {
                "changed" -> body = MailBody(MailCheck.OK, "替换后的原信")
                "expired" -> now += 900_000
                "paused" -> paused = true
                else -> c.stopForBackground()
            }
            beforeRead = {}
            proceed.complete(Unit)
            c.idle()
            assertNull(condition, c.capture)
            assertNull(condition, c.captureReceipt)
            if (condition == "background") assertFalse(c.active)
            body = MailBody(MailCheck.OK, text)
        }
    }

    @Test fun aTransientNetworkFailureKeepsTheSameReviewAndLetsTheUserRetry() = runBlocking {
        val c = chat()
        c.say("查信")
        c.say("把第二封存为笔记")
        val review = requireNotNull(c.capture)
        val edited = review.initial.copy(text = "仅保留这一行")
        body = MailBody(MailCheck.NETWORK)
        c.saveCapture(review, edited) { error("network failure") }
        c.idle()
        assertSame(review, c.capture)
        assertTrue(review.error.contains("修改已保留"))
        body = MailBody(MailCheck.OK, text)
        var count = 0
        c.saveCapture(review, edited) { assertEquals(edited, it); count++; CaptureReceipt.Note("saved") }
        c.idle()
        assertEquals(1, count)
        assertNull(c.capture)
    }

    @Test fun anAccountRevokedAfterPreviewIsNotContactedAgain() = runBlocking {
        val c = chat()
        c.say("查信")
        c.say("把第一封存为笔记")
        val review = requireNotNull(c.capture)
        actualAccount = account.copy(paused = true)
        c.saveCapture(review, review.initial) { error("paused account") }
        c.idle()
        assertEquals(listOf(2L), reads)
        assertNull(c.capture)
        assertNull(c.body)
    }

    @Test fun aSlowRecheckCanBeCancelledWithoutUndoingAnUnrelatedNewTurn() = runBlocking {
        val c = chat()
        c.say("查信")
        c.say("把第一封存为笔记")
        val review = requireNotNull(c.capture)
        val entered = CompletableDeferred<Unit>()
        beforeRead = { entered.complete(Unit); awaitCancellation() }
        c.saveCapture(review, review.initial) { error("cancelled") }
        withTimeout(5000) { entered.await() }
        c.cancelCapture(review)
        assertFalse(c.busy)
        assertNull(c.capture)
        c.say("记笔记：明天检查项目进度")
        yield()
        assertEquals("明天检查项目进度", c.capture?.initial?.text)
    }

    @Test fun noteCommandsArePrivateAndCancelledOrFailedWritesCanNeverClaimSuccess() = runBlocking {
        val c = chat()
        val request = "记笔记：和小组约在周四上午见"
        assertNull(c.modelInput(request, null))
        assertFalse(c.accept(request, null, AgentIntent(AgentTool.WRITE)))
        assertNull(c.capture)
        c.say(request)
        val review = requireNotNull(c.capture)
        assertFalse(c.question.contains("周四"))
        assertEquals("和小组约在周四上午见", review.initial.text)
        c.saveCapture(review, review.initial) { null }
        c.idle()
        assertSame(review, c.capture)
        assertTrue(review.error.isNotBlank())
        c.cancelCapture(review)
        c.saveCapture(review, review.initial) { error("cancelled") }
        c.say("记笔记：验证码 123456")
        assertNull(c.capture)
        assertTrue(c.history.none { "周四" in it.ask || "周四" in it.answer })
        c.say("新建笔记")
        c.stopForBackground()
        assertNull(c.capture)
        assertTrue(c.history.isEmpty())
        assertTrue(reads.isEmpty())
    }

    @Test fun validationPreventsSilentLineLossOrTitleChanges() {
        val list = CaptureDraft(CaptureKind.CHECKLIST, "", "校对文案，保留链接\n发送材料")
        assertNull(list.problem())
        for (unsafe in listOf("确认\n确认", "- 确认", "[x] 旧项", "a".repeat(601), "\u200B", "验证码 123456", "")) {
            assertNotNull(unsafe, list.copy(text = unsafe).problem())
        }
        for (title in listOf("", "t".repeat(65), "a\nb", "密码：123")) {
            assertNotNull(CaptureDraft(CaptureKind.NOTE, title, "正文").problem())
        }
    }
}
