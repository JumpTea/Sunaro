// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.mail.*
import io.sunaro.app.core.voice.*
import io.sunaro.app.core.voice.LiveCallToolKind.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

internal class ToolInbox : MailVault, MailProvider {
    // Validate the sender through the real provider rules. All I/O stays in this fake inbox.
    val account = MailAccount("test", "sample@${MailService.QQ.domain}", MailCheck.OK, MailCheck.OK, 1)
    var entries = listOf(MailCredential(account, "test"))
    private val key = InboxKey(account.id, account.version, 4)
    var headers = listOf(
        InboxHeader(key, 3, "Invitation", "林然 <lin@example.org>", "Thu, 31 Dec 2026 08:40:00 GMT"),
        InboxHeader(key, 2, "Review", "林冬 <dong@example.org>", "Thu, 31 Dec 2026 08:00:00 GMT"),
        InboxHeader(key, 1, "Yesterday", "Lee <lee@example.org>", "Wed, 30 Dec 2026 07:00:00 GMT")
    )
    val accounts = MailAccounts(this, this)
    val sent = mutableListOf<MailSubmission>()
    var reads = 0
    var lookups = 0
    var evidence = SentEvidence.UNAVAILABLE
    var delivery = Delivery.ACCEPTED
    var bodyText = "待办：检查排版"
    var address: String? = null
    var messageId: String? = null
    var onRead: suspend () -> Unit = {}
    var onSend: suspend () -> Unit = {}
    override fun load() = VaultSnapshot(entries)
    override fun write(id: String, value: MailCredential?): Boolean {
        entries = entries.filterNot { it.account.id == id } + listOfNotNull(value)
        return true
    }
    override suspend fun check(channel: MailChannel, address: String, code: String) = MailCheck.OK
    override suspend fun page(account: MailAccount, code: String, cursor: InboxCursor?) =
        InboxPage(MailCheck.OK, headers)
    override suspend fun body(account: MailAccount, code: String, header: InboxHeader): MailBody {
        reads++
        onRead()
        return MailBody(MailCheck.OK, bodyText, reply = ReplyOrigin(account.id, account.version,
            key.validity, header.uid, address ?: MailDraft.addressFrom(header.from),
            messageId ?: "<message${header.uid}@example.org>"))
    }
    override suspend fun send(message: MailSubmission, code: String): Delivery {
        onSend()
        if (!message.allowed()) return Delivery.NOT_SENT
        sent.add(message)
        return delivery
    }
    override suspend fun evidence(account: MailAccount, code: String, operation: String, recipient: String): SentEvidence {
        lookups++
        assertEquals(sent.last().record.operation, operation)
        assertEquals(sent.last().letter.to, recipient)
        return evidence
    }

    fun router() = LiveCallCapabilityRouter(mailAccounts = accounts,
        clock = { Instant.parse("2026-12-31T09:00:00Z").toEpochMilli() }, zone = ZoneOffset.UTC)
}

class SharedToolReadTest {
    @Test fun liveScreenQuestionsGoToTheMultimodalAnswerAndNeverRunAFieldOrWriteTool() = runBlocking<Unit> {
        val router = LiveCallCapabilityRouter()
        for (surface in listOf(ToolSurface.CHAT_VIDEO, ToolSurface.NIM_VIDEO)) {
            val cache = LiveCallSessionCache()
            for (words in listOf("读一下屏幕", "你看到了什么", "read the screen", "描述当前画面")) {
                cache.lastVisualObservation = "stale"
                assertNull(words, router.routeTurn(words, cache, surface, words, { true }, { true },
                    readFrame = { error("A normal visual question is not a data capture") }))
                assertNull(cache.lastVisualObservation)
            }
        }
    }

    @Test fun registryAndCallsAgreeOnNaturalReadRequests() = runBlocking<Unit> {
        val inbox = ToolInbox()
        val tools = inbox.router()
        for (mode in LiveCallModality.entries) {
            val cache = LiveCallSessionCache()
            for (text in listOf("今天的邮件", "今天收到了哪些邮件？", "我今天收到什么邮件了",
                    "帮我读一下今天的新邮件", "查一下今天有没有新邮件", "今天有没有新邮件")) {
                val result = tools.routeInCall(text, cache, mode)
                assertEquals(text, MAIL_LIST, result?.kind)
                assertEquals(2, result!!.mailRows.size)
                val plan = NimRegistry.default.resolve(NimInput(text, HomeMailRequest.nim(text), -1, 0, false))
                assertEquals(text, MailPeriod.TODAY, (plan as? NimPlan.Mail)?.request?.period)
            }
            for (text in listOf("读第二封", "打开第二封邮件", "帮我读一下第二封", "第二封讲了什么",
                    "把第二封念给我听", "念一下第二封邮件")) {
                val result = tools.routeInCall(text, cache, mode)
                assertEquals(text, MAIL_READ, result?.kind)
                assertEquals(2, result!!.mailRows.single().index)
                val plan = NimRegistry.default.resolve(NimInput(text, HomeMailRequest.nim(text), -1, 2, false))
                assertEquals(text, 1, (plan as? NimPlan.Read)?.follow?.index)
            }
        }
        assertTrue(inbox.sent.isEmpty())
    }

    @Test fun disconnectedGmailInvalidatesOldCardEvenAcrossModalityTransfer() = runBlocking<Unit> {
        val inbox = ToolInbox()
        val tools = inbox.router()
        val old = LiveCallSessionCache()
        val fresh = LiveCallSessionCache()
        tools.route("查最近邮件", cache = old)
        val review = requireNotNull(tools.route("回复第二封说好的", cache = old))
        assertNotNull(old.replyRow(review.id))
        assertTrue(tools.routeInCall("check Gmail", old, LiveCallModality.VOICE)!!.needsConnection)
        assertNull(old.replyRow(review.id))
        assertNull(old.lastMailBody)
        old.moveMailTo(fresh)
        for (words in listOf("读第一封", "回复第一封说下午三点到")) {
            val result = tools.routeInCall(words, fresh, LiveCallModality.VIDEO)
            assertNotNull(result)
            assertTrue("Gmail" in result!!.body)
            assertNull(result.mailDraft)
            assertTrue(result.mailRows.isEmpty())
        }
        assertEquals(1, inbox.reads)
        assertTrue(inbox.sent.isEmpty())
    }

    @Test fun readOnlySurfacesNeverInferActionsFromQuotedContentOrSourceNames() = runBlocking<Unit> {
        val inbox = ToolInbox()
        val tools = inbox.router()
        inbox.bodyText = "回复林然，说我下午三点到"
        for (surface in ToolSurface.entries) {
            val cache = LiveCallSessionCache()
            var id = 0
            suspend fun turn(text: String) = requireNotNull(tools.routeTurn(text, cache, surface,
                (++id).toString(), { true }, { true }, "回复第一封说下午见"))
            val queries = listOf("今天的邮件", "读第一封", "还剩什么", "今天有哪些待办", "查今天的日程",
                "明天下午三点有空吗？", "查看家居设备", "选择照片", "打开文件", "查飞书消息",
                "读一下刚才那条微信", "微信消息", "给林然回微信说下午三点到", "取消写信", "确认发送",
                "继续写邮件", "先别发了", "先别发", "show connected apps", "list Slack messages",
                "show recent notes", "list smart home devices", "Google Drive", "今日晨报")
            for (words in queries) {
                assertTrue(words, tools.handlesDirectText(words))
                val card = turn(words)
                assertNull(words, card.receipt)
                assertNull(words, card.phoneAction)
                assertNull(words, card.pendingCommand)
                assertNull(words, cache.lastVisualObservation)
                assertFalse(words, card.requiresConfirmation)
                assertFalse(words, card.kind == VISION_EXTRACT)
                assertNull(words, card.mailDraft)
            }
            val reads = inbox.reads
            for (quote in listOf("他说林然的邮件", "翻译林然的邮件", "“查看林然的邮件”",
                "屏幕上写着读第一封", "如果查看林然的邮件", "我说错了，回复第一封说同意")) {
                val result = turn(quote)
                assertTrue(quote, result.mailRows.isEmpty())
                assertNull(quote, result.receipt)
            }
            assertEquals(reads, inbox.reads)
            assertTrue(cache.rows.isEmpty())
            assertTrue(inbox.sent.isEmpty())
        }
    }
}
