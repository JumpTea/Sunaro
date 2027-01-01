// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.connectors.NimConnectorHub
import io.sunaro.app.core.connectors.oauth.*
import io.sunaro.app.core.connectors.providers.*
import io.sunaro.app.core.connectors.workflow.ConnectorWorkflowEngine
import io.sunaro.app.core.mail.*
import io.sunaro.app.core.voice.*
import io.sunaro.app.core.voice.LiveCallToolKind.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

class LiveSourceIsolationTest {
    private val now = Instant.parse("2026-12-31T09:00:00Z").toEpochMilli()
    private class Inbox : MailVault, MailProvider {
        val account = MailAccount("local", "fixture@${MailService.QQ.domain}", MailCheck.OK, MailCheck.OK, 1)
        private var credential = MailCredential(account, "fixture")
        private val key = InboxKey(account.id, account.version, 4)
        private val headers = listOf(
            InboxHeader(key, 3, "OTP: 123456", "First <one@example.org>", "Thu, 31 Dec 2026 08:40:00 GMT"),
            InboxHeader(key, 2, "Review", "Two <two@example.org>", "Thu, 31 Dec 2026 08:00:00 GMT"),
            InboxHeader(key, 1, "Yesterday", "Three <three@example.org>", "Wed, 30 Dec 2026 07:00:00 GMT")
        )
        val accounts = MailAccounts(this, this)
        var sent = 0
        var read = 0
        var replyTo = "verified@example.org"
        var beforePage: () -> Unit = {}
        override fun load() = VaultSnapshot(listOf(credential))
        override fun write(id: String, value: MailCredential?): Boolean {
            credential = requireNotNull(value)
            return true
        }
        override suspend fun check(channel: MailChannel, address: String, code: String) = MailCheck.OK
        override suspend fun page(account: MailAccount, code: String, cursor: InboxCursor?): InboxPage {
            beforePage()
            return InboxPage(MailCheck.OK, headers)
        }
        override suspend fun body(account: MailAccount, code: String, header: InboxHeader): MailBody {
            read++
            return MailBody(MailCheck.OK, "<b>Meet</b>\n**验证码：654321**\u0001 " + "detail ".repeat(50),
                reply = ReplyOrigin(account.id, account.version, key.validity, header.uid,
                    replyTo, "<message${header.uid}@example.org>"))
        }
        override suspend fun send(message: MailSubmission, code: String): Delivery {
            check(message.allowed())
            sent++
            return Delivery.ACCEPTED
        }
    }
    @Test fun switchSource() = runBlocking<Unit> {
        val inbox = Inbox()
        val time = now
        val transport = object : OAuthTokenTransport {
            override suspend fun exchange(request: OAuthTokenRequest) =
                OAuthTokenResponse("fixture-access", expiresInSeconds = 3600)
            override suspend fun refresh(request: OAuthTokenRequest) = error("no silent refresh")
            override suspend fun revoke(request: OAuthRevokeRequest) = Unit
        }
        val engine = ConnectorWorkflowEngine(emptyMap(), Dispatchers.Default, { time }) { service ->
            object : WorkspaceConnectorClient {
                override val provider = service
                override suspend fun listRecentItems(token: String, limit: Int): Result<List<WorkspaceItem>> {
                    assertEquals("fixture-access", token)
                    return Result.success(listOf(WorkspaceItem("1", provider, WorkspaceItemKind.MESSAGE,
                        "GMAIL_RESULT", "<b>OTP: 123456</b>\n$token")))
                }
                override suspend fun submitApprovedWrite(token: String, action: WorkspaceWriteAction,
                    approval: WriteApproval): Result<WorkspaceWriteReceipt> = error("ASR cannot write")
            }
        }
        val id = ConnectorCatalog.GOOGLE_GMAIL
        NimConnectorHub(clock = { time }, transport = transport, publicBroker = "https://broker.invalid",
            publicClients = mapOf(id to "fixture-app"), workflows = engine).use { hub ->
            val subject = LiveCallCapabilityRouter(connectorHub = hub, mailAccounts = inbox.accounts, clock = { now }, zone = ZoneOffset.UTC)
            suspend fun login() {
                val launch = hub.oauth.beginAuthorization(id, ConnectorCatalog.defaultRedirect(id)) as OAuthStart.Ready
                hub.oauth.completeAuthorization(launch.request.redirectUri + "?code=fixture&state=" + launch.request.state)
                assertTrue(hub.oauth.snapshot(id).connected)
            }
            login()
            for (mode in LiveCallModality.entries) {
                val cache = LiveCallSessionCache()
                suspend fun ask(text: String) = subject.routeInCall(text, cache, mode)
                val qq = requireNotNull(ask("查最近邮件"))
                assertEquals(MAIL_LIST, qq.kind)
                val gmail = requireNotNull(ask("check Gmail"))
                assertEquals(WORKSPACE_READ, gmail.kind)
                assertTrue(gmail.body.contains("GMAIL_RESULT"))
                val read = ask("读第一封")
                val reply = ask("回复第一封说下午三点到")
                assertTrue(cache.rows.isEmpty())
                assertNull(cache.lastMailBody)
                assertFalse(read?.mailRows.orEmpty().any { it.accountId == inbox.account.id })
                assertNull(reply?.mailDraft)
                assertEquals(0, inbox.read)
                assertEquals(0, inbox.sent)
            }
        }
    }
    @Test fun disconnectedSourceAndLateListNeverReuseASelection() = runBlocking<Unit> {
        val inbox = Inbox()
        val subject = LiveCallCapabilityRouter(mailAccounts = inbox.accounts)
        val cache = LiveCallSessionCache()
        subject.route("查最近邮件", cache = cache)
        val personal = cache.rows
        val oldGeneration = cache.beginList()
        val connect = subject.route("check Gmail", cache = cache)
        assertEquals(CONNECTOR_CONNECT, connect?.kind)
        assertFalse(cache.publish(oldGeneration, personal))
        val voice = LiveCallSessionCache()
        cache.moveMailTo(voice)
        assertTrue(voice.workspaceMail)
        assertTrue(voice.rows.isEmpty())
        assertNull(subject.route("回复第一封说收到", cache = voice)?.mailDraft)
        subject.route("查最近邮件", cache = voice)
        assertFalse(voice.workspaceMail)
        assertEquals(personal.size, voice.rows.size)
    }

    @Test fun cancellationIsHandledLocallyAndRevokesPendingSelection() = runBlocking<Unit> {
        val inbox = Inbox()
        val subject = LiveCallCapabilityRouter(mailAccounts = inbox.accounts)
        val cache = LiveCallSessionCache()
        suspend fun ask(words: String) = subject.routeInCall(words, cache, LiveCallModality.VIDEO)
        ask("查最近邮件")
        val pending = requireNotNull(ask("回复第一封说下午三点到"))
        assertNotNull(cache.replyRow(pending.id))
        val stop = requireNotNull(ask("先别发了"))
        assertFalse(stop.requiresConfirmation)
        assertNull(stop.mailDraft)
        assertNull(cache.replyRow(pending.id))
        assertEquals(0, inbox.sent)
    }
}
