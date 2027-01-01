// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.connectors.NimConnectorHub
import io.sunaro.app.core.connectors.oauth.*
import io.sunaro.app.core.connectors.providers.*
import io.sunaro.app.core.connectors.workflow.ConnectorWorkflowEngine
import io.sunaro.app.core.voice.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SharedToolWorkspaceTest {
    private val now = 1_798_707_600_000L
    private val id = ConnectorCatalog.GOOGLE_GMAIL
    private var failRead = false
    private var failWrite = false
    private var wrongReceipt = false
    private var onSubmit: () -> Unit = {}
    private var writes = 0
    private val transport = object : OAuthTokenTransport {
        override suspend fun exchange(request: OAuthTokenRequest) =
            OAuthTokenResponse("test-access", expiresInSeconds = 3600)
        override suspend fun refresh(request: OAuthTokenRequest) = error("No refresh")
        override suspend fun revoke(request: OAuthRevokeRequest) = Unit
    }
    private val workflows = ConnectorWorkflowEngine(emptyMap(), Dispatchers.Default, { now }) { service ->
        object : WorkspaceConnectorClient {
            override val provider = service
            override suspend fun listRecentItems(token: String, limit: Int): Result<List<WorkspaceItem>> {
                if (failRead) return Result.failure(IllegalStateException("read failed"))
                return Result.success(listOf(WorkspaceItem("1", provider, WorkspaceItemKind.MESSAGE,
                    "Gmail result", "test-access")))
            }
            override suspend fun submitApprovedWrite(token: String, action: WorkspaceWriteAction,
                approval: WriteApproval): Result<WorkspaceWriteReceipt> {
                approval.validate(service, action, now)
                onSubmit()
                val guard = kotlin.coroutines.coroutineContext[WorkspaceDispatchGuard]!!
                if (!guard.allowed()) return Result.failure(ConnectorApprovalException("revoked"))
                writes++
                if (failWrite) return Result.failure(IllegalStateException("unknown"))
                return Result.success(WorkspaceWriteReceipt(service, action.kind, action.target,
                    "remote", if (wrongReceipt) "other" else approval.approvalId, now))
            }
        }
    }

    @Test fun failedListDisplacesPersonalReplyAndOnlyExplicitNewGmailSendsWithGrant() = runBlocking<Unit> {
        val inbox = ToolInbox()
        NimConnectorHub(clock = { now }, transport = transport, publicBroker = "https://broker.invalid",
            publicClients = mapOf(id to "test-app"), workflows = workflows).use { hub ->
            suspend fun link(permissions: Set<String>) {
                val launch = hub.oauth.beginAuthorization(id, ConnectorCatalog.defaultRedirect(id), permissions) as OAuthStart.Ready
                hub.oauth.completeAuthorization(launch.request.redirectUri + "?code=test&state=" + launch.request.state)
                assertTrue(hub.oauth.snapshot(id).connected)
            }
            link(emptySet())
            val tools = LiveCallCapabilityRouter(mailAccounts = inbox.accounts, connectorHub = hub, clock = { now })
            val command = "Gmail 发邮件给 team@example.org 主题 日报：已完成"
            val cache = LiveCallSessionCache()
            suspend fun turn(text: String, turn: String, mode: ToolSurface = ToolSurface.CHAT_TEXT) =
                requireNotNull(tools.routeTurn(text, cache, mode, turn, { true }, { true }))
            turn(command, "no-grant")
            assertEquals(0, writes)
            hub.oauth.disconnect(id)
            link(setOf("send-mail"))
            for (fail in listOf(true, false)) {
                failRead = fail
                turn("查最近邮件", "list" + fail)
                val prior = tools.route("回复第一封说明天见", cache = cache)!!
                assertNotNull(cache.replyRow(prior.id))
                val gmail = turn("check Gmail", "switch" + fail)
                assertEquals(!fail, "Gmail result" in gmail.resultText)
                assertFalse("test-access" in gmail.resultText)
                assertNull(cache.replyRow(prior.id))
                assertTrue(cache.rows.isEmpty())
                for (words in listOf("读第一封", "回复第一封说下午三点到", "回复林然，说我下午三点到",
                    "发邮件给 lin@example.org，说我三点到")) {
                    val card = turn(words, words + fail, ToolSurface.CHAT_VIDEO)
                    assertNull(card.mailDraft)
                    assertNull(card.receipt)
                    assertTrue(card.mailRows.isEmpty())
                }
            }
            turn("Gmail 起草邮件给 team@example.org 主题 日报：已完成", "wording")
            turn(command + "，先别发", "cancel")
            assertEquals(0, writes)
            val saved = turn(command, "send")
            assertEquals(ToolOutcome.SERVER_ACCEPTED, saved.receipt?.outcome)
            turn(command, "send")
            assertEquals(1, writes)
            failWrite = true
            val unknown = turn(command, "second")
            assertEquals(ToolOutcome.UNKNOWN, unknown.receipt?.outcome)
            turn(command, "second")
            assertEquals(2, writes)
            assertTrue(inbox.sent.isEmpty())
        }
    }

    @Test fun feishuIdRequiresScopedAuthorityAndMatchingReceipt() = runBlocking<Unit> {
        val feishu = ConnectorCatalog.FEISHU
        NimConnectorHub(clock = { now }, transport = transport, publicBroker = "https://broker.invalid",
            publicClients = mapOf(feishu to "test-app"), workflows = workflows).use { hub ->
            val launch = hub.oauth.beginAuthorization(feishu, ConnectorCatalog.defaultRedirect(feishu),
                setOf("send-message")) as OAuthStart.Ready
            hub.oauth.completeAuthorization(launch.request.redirectUri + "?code=test&state=" + launch.request.state)
            val tools = LiveCallCapabilityRouter(connectorHub = hub, clock = { now })
            val cache = LiveCallSessionCache()
            var unlocked = true
            val command = "飞书给 ou_sample 发消息：下午三点到"
            suspend fun ask(key: String, words: String = command) = requireNotNull(
                tools.routeTurn(words, cache, ToolSurface.NIM_VIDEO, key, { unlocked }, { true }))
            assertNull(ask("fuzzy", "飞书给 Lin 发消息：下午三点到").receipt)
            assertNull(ask("frame", "飞书给 ou_sample 发消息：画面内容").receipt)
            onSubmit = { unlocked = false }
            assertEquals(ToolOutcome.NOT_SENT, ask("lock").receipt?.outcome)
            assertEquals(0, writes)
            unlocked = true
            onSubmit = {}
            assertEquals(ToolOutcome.SERVER_ACCEPTED, ask("fresh").receipt?.outcome)
            wrongReceipt = true
            assertEquals(ToolOutcome.UNKNOWN, ask("unknown").receipt?.outcome)
            ask("unknown")
            assertEquals(2, writes)
        }
    }
}
