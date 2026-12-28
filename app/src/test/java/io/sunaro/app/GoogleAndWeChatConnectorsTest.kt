// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.connectors.providers.*
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class GoogleAndWeChatConnectorsTest {

    private fun mockClient(calls: AtomicInteger, body: String, code: Int = 200): OkHttpClient =
        OkHttpClient.Builder().addInterceptor { chain ->
            calls.incrementAndGet()
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("OK")
                .body(body.toResponseBody("application/json".toMediaType()))
                .build()
        }.build()

    @Test fun gmailListsMessagesCreatesApprovedDraftAndBlocksTampering() = runBlocking {
        val calls = AtomicInteger()
        val client = GoogleGmailConnectorClient(
            httpClient = mockClient(calls, """{"messages":[{"id":"m1","threadId":"t1"}]}"""),
            nowMillis = { 1000L }
        )
        val items = client.listRecentItems("tok_123456", 5).getOrThrow()
        assertEquals(1, items.size)
        assertEquals("m1", items.first().id)

        val action = WorkspaceWriteAction.GoogleGmailDraft("a@example.com", "周报", "验证码 123456")
        val approval = WriteApproval.issue(ConnectorProvider.GOOGLE_GMAIL, action, "user", 500L, 5000L)
        val callsBefore = calls.get()
        // Tampered content must be rejected BEFORE touching the network.
        val tampered = action.copy(body = "改过的内容")
        assertTrue(client.submitApprovedWrite("tok_123456", tampered, approval).isFailure)
        assertEquals(callsBefore, calls.get())

        val writeClient = GoogleGmailConnectorClient(
            httpClient = mockClient(calls, """{"id":"draft_99"}"""),
            nowMillis = { 1000L }
        )
        val receipt = writeClient.submitApprovedWrite("tok_123456", action, approval).getOrThrow()
        assertEquals("draft_99", receipt.resourceId)
    }

    @Test fun calendarAndDriveEnforceApprovalBeforeNetwork() = runBlocking {
        val calCalls = AtomicInteger()
        val calClient = GoogleCalendarConnectorClient(
            httpClient = mockClient(calCalls, """{"id":"evt_1","htmlLink":"https://calendar.google.com/e1"}"""),
            nowMillis = { 1000L }
        )
        val calAction = WorkspaceWriteAction.GoogleCalendarEvent(
            summary = "评审",
            startIso = "2026-12-29T09:00:00Z",
            endIso = "2026-12-29T10:00:00Z"
        )
        val expired = WriteApproval.issue(ConnectorProvider.GOOGLE_CALENDAR, calAction, "user", 100L, 500L)
        assertTrue(calClient.submitApprovedWrite("tok_abc", calAction, expired).isFailure)
        assertEquals(0, calCalls.get())

        val valid = WriteApproval.issue(ConnectorProvider.GOOGLE_CALENDAR, calAction, "user", 500L, 5000L)
        assertEquals("evt_1", calClient.submitApprovedWrite("tok_abc", calAction, valid).getOrThrow().resourceId)

        val driveCalls = AtomicInteger()
        val driveClient = GoogleDriveConnectorClient(
            httpClient = mockClient(driveCalls, """{"files":[{"id":"f1","name":"方案.md","mimeType":"text/markdown"}]}"""),
            nowMillis = { 1000L }
        )
        assertEquals("方案.md", driveClient.listRecentItems("tok_abc", 10).getOrThrow().first().title)
    }

    @Test fun weChatAndWeComAreStrictlyReadOnly() = runBlocking {
        val wxCalls = AtomicInteger()
        val wx = WeChatOpenConnectorClient(mockClient(wxCalls, """{"openid":"oid_1","nickname":"小王"}"""))
        assertEquals("小王", wx.listRecentItems("tok_wx", 1).getOrThrow().first().title)
        val dummy = WorkspaceWriteAction.SlackMessage("C1", "hi")
        val approval = WriteApproval.issue(ConnectorProvider.SLACK, dummy, "user", 1L, 10L)
        val before = wxCalls.get()
        assertTrue(wx.submitApprovedWrite("tok_wx", dummy, approval).isFailure)
        assertEquals(before, wxCalls.get())

        val wecomCalls = AtomicInteger()
        val wecom = WeComConnectorClient(mockClient(wecomCalls, """{"userid":"zhangsan"}"""))
        assertEquals("zhangsan", wecom.listRecentItems("tok_wc", 1).getOrThrow().first().id)
        val beforeWc = wecomCalls.get()
        assertTrue(wecom.submitApprovedWrite("tok_wc", dummy, approval).isFailure)
        assertEquals(beforeWc, wecomCalls.get())
    }
}
