// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.connectors.providers.ConnectorApprovalException
import io.sunaro.app.core.connectors.providers.ConnectorHttpException
import io.sunaro.app.core.connectors.providers.ConnectorProtocolException
import io.sunaro.app.core.connectors.providers.ConnectorProvider
import io.sunaro.app.core.connectors.providers.ConnectorResponseLimitException
import io.sunaro.app.core.connectors.providers.ConnectorSecurityException
import io.sunaro.app.core.connectors.providers.ConnectorValidationException
import io.sunaro.app.core.connectors.providers.FeishuWorkspaceClient
import io.sunaro.app.core.connectors.providers.MAX_CONNECTOR_RESPONSE_BYTES
import io.sunaro.app.core.connectors.providers.NOTION_API_VERSION
import io.sunaro.app.core.connectors.providers.NotionParentType
import io.sunaro.app.core.connectors.providers.NotionWorkspaceClient
import io.sunaro.app.core.connectors.providers.SlackWorkspaceClient
import io.sunaro.app.core.connectors.providers.WorkspaceItemKind
import io.sunaro.app.core.connectors.providers.WorkspaceWriteAction
import io.sunaro.app.core.connectors.providers.WorkspaceWriteKind
import io.sunaro.app.core.connectors.providers.WriteApproval
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThirdPartyConnectorClientsTest {

    @Test fun feishuForwardsTheBoundOperationUuidExactlyOnce() = runBlocking<Unit> {
        val fake = FakeTransport { FakeReply(body = """{"code":0,"data":{"message_id":"message"}}""") }
        val client = FeishuWorkspaceClient(fake.client, defaultChatId = "oc_chat", nowMillis = { 1_000L })
        val action = WorkspaceWriteAction.FeishuMessage("oc_chat", "已确认")
        val approval = WriteApproval.issue(ConnectorProvider.FEISHU, action, "user", 1_000L, 5_000L)
        val receipt = client.submitApprovedWrite("fixture", action, approval).getOrThrow()
        assertEquals(approval.approvalId, fake.requests.single().json()["uuid"]!!.jsonPrimitive.content)
        assertEquals(approval.approvalId, receipt.approvalId)
    }

    private data class CapturedRequest(
        val method: String,
        val url: String,
        val host: String,
        val path: String,
        val query: String?,
        val authorization: String?,
        val contentType: String?,
        val notionVersion: String?,
        val body: String,
    ) {
        fun json(): JsonObject = Json.parseToJsonElement(body).jsonObject
    }

    private class FakeReply(
        val code: Int = 200,
        val body: String = "",
        val headers: Map<String, String> = emptyMap(),
        val rawBody: ResponseBody? = null,
    )

    private class FakeTransport(private val reply: (CapturedRequest) -> FakeReply) {
        val requests = mutableListOf<CapturedRequest>()

        val client: OkHttpClient = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val buffer = Buffer()
            request.body?.writeTo(buffer)
            val captured = CapturedRequest(
                method = request.method,
                url = request.url.toString(),
                host = request.url.host,
                path = request.url.encodedPath,
                query = request.url.encodedQuery,
                authorization = request.header("Authorization"),
                contentType = request.header("Content-Type"),
                notionVersion = request.header("Notion-Version"),
                body = buffer.readString(Charsets.UTF_8),
            )
            requests.add(captured)
            val fake = reply(captured)
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(fake.code)
                .message(if (fake.code in 200..299) "OK" else "Error")
                .apply { fake.headers.forEach { (name, value) -> header(name, value) } }
                .body(fake.rawBody ?: fake.body.toResponseBody(JSON_MEDIA))
                .build()
        }.build()
    }

    private class ChunkedOversizedBody(private val bytes: ByteArray) : ResponseBody() {
        override fun contentType() = JSON_MEDIA
        override fun contentLength(): Long = -1L
        override fun source(): BufferedSource = Buffer().write(bytes)
    }

    private fun assertApprovalFailure(result: Result<*>, expectedText: String? = null): ConnectorApprovalException {
        val error = result.exceptionOrNull()
        assertTrue("expected ConnectorApprovalException but was $error", error is ConnectorApprovalException)
        val approvalError = error as ConnectorApprovalException
        if (expectedText != null) {
            assertTrue(
                "expected message to contain '$expectedText' but was '${approvalError.message}'",
                approvalError.message.orEmpty().contains(expectedText),
            )
        }
        return approvalError
    }

    // -----------------------------------------------------------------------
    // Read-only protocol tests
    // -----------------------------------------------------------------------

    @Test
    fun feishuReadsRecentMessagesFromOfficialEndpoint() = runBlocking {
        val fake = FakeTransport {
            FakeReply(
                body = """
                    {"code":0,"msg":"success","data":{"items":[
                      {"message_id":"om_1","msg_type":"text","create_time":"1700000000000","chat_id":"oc_chat",
                       "sender":{"id":"ou_alice"},
                       "body":{"content":"{\"text\":\"上线通知\n今晚八点发布\"}"}},
                      {"message_id":"om_2","msg_type":"post","create_time":"1700000001000","chat_id":"oc_chat",
                       "sender":{"id":"ou_bob"},
                       "body":{"content":"{\"zh_cn\":{\"title\":\"周报\",\"content\":[[{\"tag\":\"text\",\"text\":\"本周完成三件事\"}]]}}"}}
                    ]}}
                """.trimIndent(),
            )
        }
        val client = FeishuWorkspaceClient(fake.client, defaultChatId = "oc_chat")
        val items = client.listRecentItems("t-feishu-token", limit = 5).getOrThrow()

        assertEquals(1, fake.requests.size)
        val request = fake.requests.single()
        assertEquals("GET", request.method)
        assertEquals("https://open.feishu.cn/open-apis/im/v1/messages", request.url.substringBefore("?"))
        assertEquals("open.feishu.cn", request.host)
        assertEquals("Bearer " + "t-feishu-token", request.authorization)
        val query = request.query.orEmpty()
        assertTrue(query.contains("container_id_type=chat"))
        assertTrue(query.contains("container_id=oc_chat"))
        assertTrue(query.contains("sort_type=ByCreateTimeDesc"))
        assertTrue(query.contains("page_size=5"))

        assertEquals(2, items.size)
        val first = items[0]
        assertEquals("om_1", first.id)
        assertEquals(ConnectorProvider.FEISHU, first.provider)
        assertEquals(WorkspaceItemKind.MESSAGE, first.kind)
        assertEquals("上线通知", first.title)
        assertEquals("上线通知 今晚八点发布", first.summary)
        assertEquals("ou_alice", first.author)
        assertEquals("oc_chat", first.containerId)
        assertEquals("1700000000000", first.updatedAt)

        val second = items[1]
        assertEquals("om_2", second.id)
        assertEquals("周报", second.title)
        assertEquals("周报 本周完成三件事", second.summary)
    }

    @Test
    fun feishuWithoutDefaultChatListsConversations() = runBlocking {
        val fake = FakeTransport {
            FakeReply(
                body = """{"code":0,"data":{"items":[{"chat_id":"oc_1","name":"研发群","description":"每日同步","owner_id":"ou_1"}]}}""",
            )
        }
        val client = FeishuWorkspaceClient(fake.client)
        val items = client.listRecentItems("t-feishu-token", limit = 3).getOrThrow()

        val request = fake.requests.single()
        assertEquals("https://open.feishu.cn/open-apis/im/v1/chats?page_size=3", request.url)
        val item = items.single()
        assertEquals(WorkspaceItemKind.CONVERSATION, item.kind)
        assertEquals("oc_1", item.id)
        assertEquals("研发群", item.title)
        assertEquals("每日同步", item.summary)
        assertEquals("ou_1", item.author)
    }

    @Test
    fun slackReadsRecentMessagesFromOfficialEndpoint() = runBlocking {
        val fake = FakeTransport {
            FakeReply(
                body = """
                    {"ok":true,"messages":[
                      {"type":"message","user":"U1","text":"部署完成\n请验收","ts":"1700000000.000100"},
                      {"type":"message","bot_id":"B1","text":"机器人提醒","ts":"1700000001.000200"}
                    ],"has_more":false}
                """.trimIndent(),
            )
        }
        val client = SlackWorkspaceClient(fake.client, defaultChannelId = "C123")
        val items = client.listRecentItems(("xox" + "b-test-token"), limit = 10).getOrThrow()

        assertEquals(1, fake.requests.size)
        val request = fake.requests.single()
        assertEquals("GET", request.method)
        assertEquals("https://slack.com/api/conversations.history?channel=C123&limit=10", request.url)
        assertEquals(("Bearer " + "xox" + "b-test-token"), request.authorization)

        assertEquals(2, items.size)
        val first = items[0]
        assertEquals("1700000000.000100", first.id)
        assertEquals(ConnectorProvider.SLACK, first.provider)
        assertEquals(WorkspaceItemKind.MESSAGE, first.kind)
        assertEquals("部署完成", first.title)
        assertEquals("部署完成 请验收", first.summary)
        assertEquals("U1", first.author)
        assertEquals("C123", first.containerId)
        assertEquals("1700000000.000100", first.updatedAt)

        val second = items[1]
        assertEquals("B1", second.author)
        assertEquals("机器人提醒", second.title)
    }

    @Test
    fun slackWithoutDefaultChannelListsConversations() = runBlocking {
        val fake = FakeTransport {
            FakeReply(
                body = """{"ok":true,"channels":[{"id":"C9","name":"general","purpose":{"value":"公司公告"},"topic":{"value":""},"user":"U1"}]}""",
            )
        }
        val client = SlackWorkspaceClient(fake.client)
        val items = client.listRecentItems(("xox" + "b-test-token"), limit = 4).getOrThrow()

        val request = fake.requests.single()
        assertEquals("https://slack.com/api/conversations.list?limit=4&exclude_archived=true", request.url)
        val item = items.single()
        assertEquals(WorkspaceItemKind.CONVERSATION, item.kind)
        assertEquals("#general", item.title)
        assertEquals("公司公告", item.summary)
        assertEquals("C9", item.id)
    }

    @Test
    fun notionSearchesRecentPagesWithPinnedVersionHeader() = runBlocking {
        val fake = FakeTransport {
            FakeReply(
                body = """
                    {"object":"list","results":[{
                      "object":"page","id":"page-1","url":"https://www.notion.so/page-1",
                      "created_time":"2026-01-01T00:00:00.000Z","last_edited_time":"2026-01-02T00:00:00.000Z",
                      "parent":{"type":"database_id","database_id":"db-1"},
                      "last_edited_by":{"id":"user-1"},
                      "properties":{
                        "Name":{"id":"title","type":"title","title":[{"type":"text","text":{"content":"发布计划"},"plain_text":"发布计划"}]},
                        "Summary":{"id":"abc","type":"rich_text","rich_text":[{"type":"text","text":{"content":"周四上线"},"plain_text":"周四上线"}]}
                      }
                    }]}
                """.trimIndent(),
            )
        }
        val client = NotionWorkspaceClient(fake.client)
        val items = client.listRecentItems("ntn-test-token", limit = 7).getOrThrow()

        assertEquals(1, fake.requests.size)
        val request = fake.requests.single()
        assertEquals("POST", request.method)
        assertEquals("https://api.notion.com/v1/search", request.url)
        assertEquals("Bearer " + "ntn-test-token", request.authorization)
        assertEquals(NOTION_API_VERSION, request.notionVersion)
        assertTrue(request.contentType.orEmpty().startsWith("application/json"))
        val payload = request.json()
        assertEquals("page", payload["filter"]!!.jsonObject["value"]!!.jsonPrimitive.content)
        assertEquals("object", payload["filter"]!!.jsonObject["property"]!!.jsonPrimitive.content)
        assertEquals("last_edited_time", payload["sort"]!!.jsonObject["timestamp"]!!.jsonPrimitive.content)
        assertEquals("descending", payload["sort"]!!.jsonObject["direction"]!!.jsonPrimitive.content)
        assertEquals(7, payload["page_size"]!!.jsonPrimitive.content.toInt())

        val item = items.single()
        assertEquals("page-1", item.id)
        assertEquals(ConnectorProvider.NOTION, item.provider)
        assertEquals(WorkspaceItemKind.PAGE, item.kind)
        assertEquals("发布计划", item.title)
        assertEquals("发布计划 · 周四上线", item.summary)
        assertEquals("user-1", item.author)
        assertEquals("db-1", item.containerId)
        assertEquals("2026-01-02T00:00:00.000Z", item.updatedAt)
        assertEquals("https://www.notion.so/page-1", item.url)
    }

    // -----------------------------------------------------------------------
    // Approved write execution
    // -----------------------------------------------------------------------

    @Test
    fun feishuSendsMessageOnlyWithMatchingApproval() = runBlocking {
        val fake = FakeTransport {
            FakeReply(body = """{"code":0,"msg":"success","data":{"message_id":"om_sent_1"}}""")
        }
        val client = FeishuWorkspaceClient(fake.client, defaultChatId = "oc_chat", nowMillis = { 1_000L })
        val action = WorkspaceWriteAction.FeishuMessage(receiveId = "oc_chat", text = "已确认发布")
        val approval = WriteApproval.issue(
            provider = ConnectorProvider.FEISHU,
            action = action,
            approvedBy = "owner",
            nowMillis = 1_000L,
            expiresAtEpochMillis = 5_000L,
            approvalId = "apr-feishu-1",
        )
        val receipt = client.submitApprovedWrite("t-feishu-token", action, approval).getOrThrow()

        assertEquals(1, fake.requests.size)
        val request = fake.requests.single()
        assertEquals("POST", request.method)
        assertEquals("https://open.feishu.cn/open-apis/im/v1/messages", request.url.substringBefore("?"))
        assertEquals("receive_id_type=chat_id", request.query)
        assertEquals("Bearer " + "t-feishu-token", request.authorization)
        assertTrue(request.contentType.orEmpty().startsWith("application/json"))
        val payload = request.json()
        assertEquals("oc_chat", payload["receive_id"]!!.jsonPrimitive.content)
        assertEquals("text", payload["msg_type"]!!.jsonPrimitive.content)
        assertEquals("{\"text\":\"已确认发布\"}", payload["content"]!!.jsonPrimitive.content)

        assertEquals(ConnectorProvider.FEISHU, receipt.provider)
        assertEquals(WorkspaceWriteKind.SEND_MESSAGE, receipt.kind)
        assertEquals("oc_chat", receipt.target)
        assertEquals("om_sent_1", receipt.resourceId)
        assertEquals("apr-feishu-1", receipt.approvalId)
    }

    @Test
    fun slackSendsMessageOnlyWithMatchingApproval() = runBlocking {
        val fake = FakeTransport {
            FakeReply(body = """{"ok":true,"channel":"C123","ts":"1700000002.000300","message":{"text":"已确认上线"}}""")
        }
        val client = SlackWorkspaceClient(fake.client, defaultChannelId = "C123", nowMillis = { 2_000L })
        val action = WorkspaceWriteAction.SlackMessage(channel = "C123", text = "已确认上线")
        val approval = WriteApproval.issue(
            provider = ConnectorProvider.SLACK,
            action = action,
            approvedBy = "owner",
            nowMillis = 1_000L,
            expiresAtEpochMillis = 5_000L,
            approvalId = "apr-slack-1",
        )
        val receipt = client.submitApprovedWrite(("xox" + "b-test-token"), action, approval).getOrThrow()

        assertEquals(1, fake.requests.size)
        val request = fake.requests.single()
        assertEquals("POST", request.method)
        assertEquals("https://slack.com/api/chat.postMessage", request.url)
        assertEquals(("Bearer " + "xox" + "b-test-token"), request.authorization)
        assertTrue(request.contentType.orEmpty().startsWith("application/json"))
        val payload = request.json()
        assertEquals("C123", payload["channel"]!!.jsonPrimitive.content)
        assertEquals("已确认上线", payload["text"]!!.jsonPrimitive.content)
        assertFalse(payload.containsKey("thread_ts"))

        assertEquals(ConnectorProvider.SLACK, receipt.provider)
        assertEquals(WorkspaceWriteKind.SEND_MESSAGE, receipt.kind)
        assertEquals("C123", receipt.target)
        assertEquals("1700000002.000300", receipt.resourceId)
        assertEquals("apr-slack-1", receipt.approvalId)
    }

    @Test
    fun notionCreatesEntryWithVersionHeaderAndMatchingApproval() = runBlocking {
        val fake = FakeTransport {
            FakeReply(
                body = """{"object":"page","id":"page-created-1","url":"https://www.notion.so/page-created-1"}""",
            )
        }
        val client = NotionWorkspaceClient(fake.client, nowMillis = { 2_000L })
        val action = WorkspaceWriteAction.NotionPage(
            parentId = "page-parent",
            title = "发布纪要",
            body = "第一段\n第二段",
            parentType = NotionParentType.PAGE,
        )
        val approval = WriteApproval.issue(
            provider = ConnectorProvider.NOTION,
            action = action,
            approvedBy = "owner",
            nowMillis = 1_000L,
            expiresAtEpochMillis = 5_000L,
            approvalId = "apr-notion-1",
        )
        val receipt = client.submitApprovedWrite("ntn-test-token", action, approval).getOrThrow()

        assertEquals(1, fake.requests.size)
        val request = fake.requests.single()
        assertEquals("POST", request.method)
        assertEquals("https://api.notion.com/v1/pages", request.url)
        assertEquals("Bearer " + "ntn-test-token", request.authorization)
        assertEquals(NOTION_API_VERSION, request.notionVersion)
        val payload = request.json()
        assertEquals("page-parent", payload["parent"]!!.jsonObject["page_id"]!!.jsonPrimitive.content)
        assertFalse(payload["parent"]!!.jsonObject.containsKey("database_id"))
        val titleArray = payload["properties"]!!.jsonObject["title"]!!.jsonObject["title"]!!.jsonArray
        assertEquals("发布纪要", titleArray[0].jsonObject["text"]!!.jsonObject["content"]!!.jsonPrimitive.content)
        val children = payload["children"]!!.jsonArray
        assertEquals(2, children.size)
        assertEquals(
            "第一段",
            children[0].jsonObject["paragraph"]!!.jsonObject["rich_text"]!!.jsonArray[0]
                .jsonObject["text"]!!.jsonObject["content"]!!.jsonPrimitive.content,
        )
        assertEquals(
            "第二段",
            children[1].jsonObject["paragraph"]!!.jsonObject["rich_text"]!!.jsonArray[0]
                .jsonObject["text"]!!.jsonObject["content"]!!.jsonPrimitive.content,
        )

        assertEquals(ConnectorProvider.NOTION, receipt.provider)
        assertEquals(WorkspaceWriteKind.CREATE_PAGE, receipt.kind)
        assertEquals("page-parent", receipt.target)
        assertEquals("page-created-1", receipt.resourceId)
        assertEquals("apr-notion-1", receipt.approvalId)
        assertEquals("https://www.notion.so/page-created-1", receipt.resourceUrl)
    }

    // -----------------------------------------------------------------------
    // Approval / tampering / expiry interception
    // -----------------------------------------------------------------------

    @Test
    fun feishuRejectsUnapprovedTamperedAndExpiredWritesBeforeNetwork() = runBlocking {
        val fake = FakeTransport { error("rejected writes must not reach the network") }
        val client = FeishuWorkspaceClient(fake.client, defaultChatId = "oc_chat", nowMillis = { 10_000L })
        val action = WorkspaceWriteAction.FeishuMessage("oc_chat", "原始内容")
        val approval = WriteApproval.issue(
            provider = ConnectorProvider.FEISHU,
            action = action,
            approvedBy = "owner",
            nowMillis = 1_000L,
            expiresAtEpochMillis = 20_000L,
            approvalId = "apr-1",
        )

        // Content changed after approval.
        assertApprovalFailure(client.submitApprovedWrite("t-secret", action.copy(text = "模型改写内容"), approval), "内容")
        // Target changed after approval.
        assertApprovalFailure(client.submitApprovedWrite("t-secret", action.copy(receiveId = "oc_other"), approval), "目标")
        // Receive-id type changed after approval.
        assertApprovalFailure(client.submitApprovedWrite("t-secret", action.copy(receiveIdType = "open_id"), approval), "目标")
        // Expired immediately at the boundary.
        val expiredClient = FeishuWorkspaceClient(fake.client, defaultChatId = "oc_chat", nowMillis = { 20_000L })
        assertApprovalFailure(expiredClient.submitApprovedWrite("t-secret", action, approval), "过期")
        // Forged approval without hashes / identifier.
        assertApprovalFailure(
            client.submitApprovedWrite("t-secret", action, approval.copy(approvalId = "", targetHash = "", contentHash = "")),
        )
        // Cross-provider replay.
        assertApprovalFailure(
            client.submitApprovedWrite("t-secret", action, approval.copy(provider = ConnectorProvider.SLACK)),
        )
        // Wrong operation kind.
        assertApprovalFailure(
            client.submitApprovedWrite("t-secret", action, approval.copy(kind = WorkspaceWriteKind.CREATE_PAGE)),
        )
        // Slack action + Slack approval submitted to the Feishu client.
        val slackAction = WorkspaceWriteAction.SlackMessage("C123", "hi")
        val slackApproval = WriteApproval.issue(ConnectorProvider.SLACK, slackAction, "owner", 1_000L, 20_000L)
        assertApprovalFailure(client.submitApprovedWrite("t-secret", slackAction, slackApproval))

        assertTrue(fake.requests.isEmpty())
    }

    @Test
    fun slackAndNotionRejectTamperedAndExpiredWritesBeforeNetwork() = runBlocking {
        val fake = FakeTransport { error("rejected writes must not reach the network") }

        val slack = SlackWorkspaceClient(fake.client, defaultChannelId = "C1", nowMillis = { 2_000L })
        val slackAction = WorkspaceWriteAction.SlackMessage("C1", "原始消息")
        val slackApproval = WriteApproval.issue(
            provider = ConnectorProvider.SLACK,
            action = slackAction,
            approvedBy = "owner",
            nowMillis = 1_000L,
            expiresAtEpochMillis = 3_000L,
            approvalId = "apr-slack",
        )
        assertApprovalFailure(slack.submitApprovedWrite(("xox" + "b-secret"), slackAction.copy(text = "改动"), slackApproval), "内容")
        assertApprovalFailure(slack.submitApprovedWrite(("xox" + "b-secret"), slackAction.copy(channel = "C2"), slackApproval), "目标")
        assertApprovalFailure(
            slack.submitApprovedWrite(("xox" + "b-secret"), slackAction.copy(threadTs = "1700000000.000100"), slackApproval),
            "目标",
        )
        val expiredSlack = SlackWorkspaceClient(fake.client, defaultChannelId = "C1", nowMillis = { 3_000L })
        assertApprovalFailure(expiredSlack.submitApprovedWrite(("xox" + "b-secret"), slackAction, slackApproval), "过期")

        val notion = NotionWorkspaceClient(fake.client, nowMillis = { 2_000L })
        val notionAction = WorkspaceWriteAction.NotionPage(parentId = "page-1", title = "标题", body = "正文")
        val notionApproval = WriteApproval.issue(
            provider = ConnectorProvider.NOTION,
            action = notionAction,
            approvedBy = "owner",
            nowMillis = 1_000L,
            expiresAtEpochMillis = 3_000L,
            approvalId = "apr-notion",
        )
        assertApprovalFailure(notion.submitApprovedWrite("ntn-secret", notionAction.copy(title = "改标题"), notionApproval), "内容")
        assertApprovalFailure(notion.submitApprovedWrite("ntn-secret", notionAction.copy(body = "改正文"), notionApproval), "内容")
        assertApprovalFailure(
            notion.submitApprovedWrite("ntn-secret", notionAction.copy(titleProperty = "Other"), notionApproval),
            "内容",
        )
        assertApprovalFailure(notion.submitApprovedWrite("ntn-secret", notionAction.copy(parentId = "page-2"), notionApproval), "目标")
        assertApprovalFailure(
            notion.submitApprovedWrite("ntn-secret", notionAction.copy(parentType = NotionParentType.DATABASE), notionApproval),
            "目标",
        )
        val expiredNotion = NotionWorkspaceClient(fake.client, nowMillis = { 3_000L })
        assertApprovalFailure(expiredNotion.submitApprovedWrite("ntn-secret", notionAction, notionApproval), "过期")

        assertTrue(fake.requests.isEmpty())
    }

    // -----------------------------------------------------------------------
    // Domain pinning, redirect, size and error-redaction hard lines
    // -----------------------------------------------------------------------

    @Test
    fun clientsRefuseNonOfficialDomainsWithoutSendingOrLeakingToken() = runBlocking {
        val fake = FakeTransport { error("non-official hosts must never be called") }
        val token = "secret-token-should-never-leak-123"

        val feishuAction = WorkspaceWriteAction.FeishuMessage("oc_chat", "hello")
        val feishuApproval = WriteApproval.issue(ConnectorProvider.FEISHU, feishuAction, "owner", 1_000L, 9_000L)
        val feishuBadHost = FeishuWorkspaceClient(
            fake.client, defaultChatId = "oc_chat",
            baseUrl = "https://open.feishu.cn.evil.example", nowMillis = { 1_000L },
        )
        val feishuReadError = feishuBadHost.listRecentItems(token, 5).exceptionOrNull()
        assertTrue(feishuReadError is ConnectorSecurityException)
        assertFalse(feishuReadError!!.message.orEmpty().contains(token))
        assertTrue(feishuBadHost.submitApprovedWrite(token, feishuAction, feishuApproval).exceptionOrNull() is ConnectorSecurityException)

        val feishuDowngrade = FeishuWorkspaceClient(
            fake.client, defaultChatId = "oc_chat",
            baseUrl = "http://open.feishu.cn", nowMillis = { 1_000L },
        )
        assertTrue(feishuDowngrade.listRecentItems(token, 5).exceptionOrNull() is ConnectorSecurityException)

        val slackAction = WorkspaceWriteAction.SlackMessage("C123", "hello")
        val slackApproval = WriteApproval.issue(ConnectorProvider.SLACK, slackAction, "owner", 1_000L, 9_000L)
        val slackBadHost = SlackWorkspaceClient(
            fake.client, defaultChannelId = "C123",
            baseUrl = "https://evil.example.com", nowMillis = { 1_000L },
        )
        assertTrue(slackBadHost.listRecentItems(token, 5).exceptionOrNull() is ConnectorSecurityException)
        assertTrue(slackBadHost.submitApprovedWrite(token, slackAction, slackApproval).exceptionOrNull() is ConnectorSecurityException)

        val notionAction = WorkspaceWriteAction.NotionPage("page-1", "标题")
        val notionApproval = WriteApproval.issue(ConnectorProvider.NOTION, notionAction, "owner", 1_000L, 9_000L)
        val notionBadHost = NotionWorkspaceClient(
            fake.client, baseUrl = "https://api.notion.com.evil.example", nowMillis = { 1_000L },
        )
        val notionReadError = notionBadHost.listRecentItems(token, 5).exceptionOrNull()
        assertTrue(notionReadError is ConnectorSecurityException)
        assertFalse(notionReadError!!.message.orEmpty().contains(token))
        assertTrue(notionBadHost.submitApprovedWrite(token, notionAction, notionApproval).exceptionOrNull() is ConnectorSecurityException)

        val notionUserInfoTrick = NotionWorkspaceClient(
            fake.client, baseUrl = "https://api.notion.com@evil.example.com", nowMillis = { 1_000L },
        )
        assertTrue(notionUserInfoTrick.listRecentItems(token, 5).exceptionOrNull() is ConnectorSecurityException)

        val notionPathTrick = NotionWorkspaceClient(
            fake.client, baseUrl = "https://api.notion.com/v1", nowMillis = { 1_000L },
        )
        assertTrue(notionPathTrick.listRecentItems(token, 5).exceptionOrNull() is ConnectorSecurityException)

        assertTrue(fake.requests.isEmpty())
    }

    @Test
    fun redirectsAreRejectedAndNeverFollowed() = runBlocking {
        val fake = FakeTransport {
            FakeReply(code = 302, headers = mapOf("Location" to "https://evil.example.com/steal"))
        }
        val slack = SlackWorkspaceClient(fake.client, defaultChannelId = "C123")
        val error = slack.listRecentItems(("xox" + "b-test-token"), 5).exceptionOrNull()
        assertTrue(error is ConnectorSecurityException)
        assertTrue(error!!.message.orEmpty().contains("重定向"))
        assertEquals(1, fake.requests.size)
    }

    @Test
    fun oversizedDeclaredResponsesAreRejectedBeforeParsing() = runBlocking {
        val oversized = buildString {
            append("""{"code":0,"data":{"items":[]},"padding":"""")
            append("\"")
            repeat(MAX_CONNECTOR_RESPONSE_BYTES.toInt() + 64) { append('a') }
            append("\"}")
        }
        val fake = FakeTransport { FakeReply(body = oversized) }
        val client = FeishuWorkspaceClient(fake.client, defaultChatId = "oc_chat")
        val error = client.listRecentItems("t-feishu-token", 5).exceptionOrNull()
        assertTrue(error is ConnectorResponseLimitException)
        assertTrue(error!!.message.orEmpty().contains("大小上限"))
        assertEquals(1, fake.requests.size)
    }

    @Test
    fun oversizedChunkedResponsesAreRejectedWhileStreaming() = runBlocking {
        val bytes = ByteArray(MAX_CONNECTOR_RESPONSE_BYTES.toInt() + 32) { 'a'.code.toByte() }
        val fake = FakeTransport { FakeReply(rawBody = ChunkedOversizedBody(bytes)) }
        val client = NotionWorkspaceClient(fake.client)
        val error = client.listRecentItems("ntn-test-token", 5).exceptionOrNull()
        assertTrue(error is ConnectorResponseLimitException)
        assertTrue(error!!.message.orEmpty().contains("大小上限"))
        assertEquals(1, fake.requests.size)
    }

    @Test
    fun errorResponsesAreSanitizedAndNeverEchoBearerTokens() = runBlocking {
        val token = "xox" + "b-very-secret-token-987654"

        val slackHttpFake = FakeTransport {
            FakeReply(
                code = 401,
                body = """{"ok":false,"error":"invalid_auth $token","message":"Authorization: Bearer $token","provided":"$token"}""",
            )
        }
        val slack = SlackWorkspaceClient(slackHttpFake.client, defaultChannelId = "C123")
        val slackHttpError = slack.listRecentItems(token, 5).exceptionOrNull()
        assertTrue(slackHttpError is ConnectorHttpException)
        assertEquals(401, (slackHttpError as ConnectorHttpException).statusCode)
        val slackMessage = slackHttpError.message.orEmpty()
        assertTrue(slackMessage.contains("401"))
        assertFalse(slackMessage.contains(token))
        assertFalse(slackMessage.contains("xox" + "b-very-secret"))
        assertFalse(slackMessage.contains("provided"))

        val slackLogicalFake = FakeTransport {
            FakeReply(body = """{"ok":false,"error":"invalid_auth $token"}""")
        }
        val slackLogical = SlackWorkspaceClient(slackLogicalFake.client, defaultChannelId = "C123")
        val slackLogicalError = slackLogical.listRecentItems(token, 5).exceptionOrNull()
        assertTrue(slackLogicalError is ConnectorProtocolException)
        assertFalse(slackLogicalError!!.message.orEmpty().contains(token))

        val feishuFake = FakeTransport {
            FakeReply(body = """{"code":99991663,"msg":"bad token $token"}""")
        }
        val feishu = FeishuWorkspaceClient(feishuFake.client, defaultChatId = "oc_chat")
        val feishuError = feishu.listRecentItems(token, 5).exceptionOrNull()
        assertTrue(feishuError is ConnectorProtocolException)
        val feishuMessage = feishuError!!.message.orEmpty()
        assertTrue(feishuMessage.contains("99991663"))
        assertFalse(feishuMessage.contains(token))

        val notionHttpFake = FakeTransport {
            FakeReply(
                code = 401,
                body = """{"object":"error","status":401,"code":"unauthorized","message":"Bearer $token is invalid"}""",
            )
        }
        val notion = NotionWorkspaceClient(notionHttpFake.client)
        val notionError = notion.listRecentItems(token, 5).exceptionOrNull()
        assertTrue(notionError is ConnectorHttpException)
        val notionMessage = notionError!!.message.orEmpty()
        assertTrue(notionMessage.contains("unauthorized"))
        assertFalse(notionMessage.contains(token))
        assertFalse(notionMessage.contains("Bearer $token"))
    }

    @Test
    fun invalidTokensLimitsAndBlankContentAreRejectedBeforeNetwork() = runBlocking {
        val fake = FakeTransport { error("invalid inputs must not be sent") }
        val notion = NotionWorkspaceClient(fake.client, nowMillis = { 1_000L })

        assertTrue(notion.listRecentItems("", 5).exceptionOrNull() is ConnectorSecurityException)
        assertTrue(notion.listRecentItems("   ", 5).exceptionOrNull() is ConnectorSecurityException)
        assertTrue(notion.listRecentItems("bad\ntoken", 5).exceptionOrNull() is ConnectorSecurityException)
        assertTrue(notion.listRecentItems("ntn-token", 0).exceptionOrNull() is ConnectorValidationException)
        assertTrue(notion.listRecentItems("ntn-token", 101).exceptionOrNull() is ConnectorValidationException)

        val action = WorkspaceWriteAction.NotionPage(parentId = "page-1", title = "   ")
        val approval = WriteApproval.issue(ConnectorProvider.NOTION, action, "owner", 1_000L, 5_000L, "apr-blank")
        assertTrue(notion.submitApprovedWrite("ntn-token", action, approval).exceptionOrNull() is ConnectorValidationException)

        val badParent = WorkspaceWriteAction.NotionPage(parentId = "../admin", title = "标题")
        val badParentApproval = WriteApproval.issue(ConnectorProvider.NOTION, badParent, "owner", 1_000L, 5_000L, "apr-bad")
        assertTrue(
            notion.submitApprovedWrite("ntn-token", badParent, badParentApproval).exceptionOrNull()
                is ConnectorValidationException,
        )

        assertNotNull(approval.targetHash)
        assertNotNull(approval.contentHash)
        assertTrue(fake.requests.isEmpty())
    }

    private companion object {
        val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }
}
