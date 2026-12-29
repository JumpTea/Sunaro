// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.connectors.NimConnectorHub
import io.sunaro.app.core.connectors.oauth.ConnectorCatalog
import io.sunaro.app.core.connectors.oauth.ConnectorSetupState
import io.sunaro.app.core.connectors.oauth.OAuthStart
import io.sunaro.app.core.connectors.remote.RemotePcState
import io.sunaro.app.core.connectors.workflow.WorkflowDefinition
import io.sunaro.app.core.connectors.workflow.WorkflowStepDefinition
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NimConnectorHubTest {
    private val hub = NimConnectorHub(clock = { 1_800_000_000_000L }, publicClients = emptyMap(), publicBroker = "")
    private val overview = hub.overview
    private val fingerprint = "ab".repeat(32)

    @After
    fun tearDown() = hub.close()

    @Test
    fun initialCatalogIsCompleteAndDisconnected() {
        val apps = overview.value.oauthApps
        assertEquals(11, apps.size)
        assertEquals(ConnectorCatalog.all.map { it.id }, apps.map { it.id })
        assertTrue(apps.none { it.connected })
        assertTrue(apps.all { it.setupState == ConnectorSetupState.NEEDS_CONFIGURATION })
        apps.forEach { tile ->
            val app = ConnectorCatalog.require(tile.id)
            assertEquals(app.readOnlyActions.size, tile.readOnlyCount)
            assertEquals(app.approvalActions.size, tile.approvalCount)
            assertEquals(app.consoleUrl, tile.consoleUrl)
            assertEquals(app.documentationUrl, tile.documentationUrl)
        }
        assertTrue(overview.value.mcpServers.isEmpty())
        assertEquals(RemotePcState.UNPAIRED, overview.value.remotePcState)
    }

    @Test
    fun configurationAndPendingAuthorizationNeverImplyConnection() = runBlocking {
        val id = ConnectorCatalog.GOOGLE_GMAIL
        fun tile() = overview.value.oauthApps.single { it.id == id }
        val redirect = "sunaro://oauth/gmail"
        val setup = hub.configureOAuthClient(id, "gmail-client-123", redirect)
        assertEquals(ConnectorSetupState.READY, setup.state)
        assertEquals(setup.state, tile().setupState)
        assertFalse(tile().connected)
        val readyLabel = tile().statusLabel
        val start = hub.beginOAuthAuthorization(id) as OAuthStart.Ready
        assertEquals(redirect, start.request.redirectUri)
        assertFalse(tile().connected)
        assertTrue(readyLabel != tile().statusLabel)
        hub.disconnectOAuth(id)
        assertEquals(readyLabel, tile().statusLabel)
        assertFalse(tile().connected)

        hub.configureOAuthClient(ConnectorCatalog.NOTION, "notion-client-123")
        val notion = overview.value.oauthApps.single { it.id == ConnectorCatalog.NOTION }
        assertEquals(ConnectorSetupState.NEEDS_BROKER, notion.setupState)
        assertFalse(notion.connected)
        hub.configureOAuthClient(id, "placeholder")
        assertEquals(ConnectorSetupState.NEEDS_CONFIGURATION, tile().setupState)
    }

    @Test
    fun mcpRegistrationHealthAndRemovalUpdateTheSameFlow() = runBlocking {
        val endpoint = "https://tools.example.org/mcp"
        assertTrue(hub.registerMcpServer("unsafe", "Unsafe", "http://tools.example.org").isFailure)
        assertTrue(overview.value.mcpServers.isEmpty())
        hub.registerMcpServer("tools", "Tools", endpoint, "private-bearer").getOrThrow()
        fun server() = overview.value.mcpServers.single()
        assertEquals("Tools", server().name)
        assertTrue(server().enabled)
        assertNull(server().healthy)
        assertTrue(hub.registerMcpServer("tools", "Duplicate", endpoint).isFailure)
        hub.setMcpServerEnabled("tools", false).getOrThrow()
        assertFalse(server().enabled)
        assertFalse(hub.checkMcpHealth("tools").healthy) // Disabled: no network call.
        assertEquals(false, server().healthy)
        hub.setMcpServerEnabled("tools", true).getOrThrow()
        assertTrue(server().enabled)
        assertNull(server().healthy)
        assertTrue(hub.removeMcpServer("tools"))
        assertTrue(overview.value.mcpServers.isEmpty())
        assertFalse(hub.removeMcpServer("tools"))
        assertTrue(hub.setMcpServerEnabled("tools", true).isFailure)
    }

    @Test
    fun remoteInvitationDoesNotConnectUntilPairingSucceeds() {
        val invite = hub.beginRemotePcPairing("pc", "Office", "https://pc.example.org", fingerprint).getOrThrow()
        assertTrue(invite.code.isNotBlank())
        assertEquals(RemotePcState.UNPAIRED, overview.value.remotePcState)
        assertTrue(overview.value.remotePcAuditCount > 0)
        assertFalse(overview.value.toString().contains(invite.code))
        hub.remotePc.pair(invite.code, "pc", fingerprint, "cd".repeat(32))
        hub.refresh()
        assertEquals(RemotePcState.CONNECTED, overview.value.remotePcState)
        assertEquals("Office", overview.value.remotePcHostName)
        val auditCount = overview.value.remotePcAuditCount
        hub.revokeRemotePc()
        assertEquals(RemotePcState.REVOKED, overview.value.remotePcState)
        assertNull(overview.value.remotePcHostName)
        assertTrue(overview.value.remotePcAuditCount > auditCount)
    }

    @Test
    fun invalidMailboxesLeaveTheLastValidProxyIntact() {
        val address = "nim+forms@proxy.example"
        assertEquals(address, hub.setProxyMailbox(" NIM+Forms@Proxy.Example ").getOrThrow()?.address)
        for (invalid in listOf("me@example.org", "nim@example.org", "nim+@example.org",
            "nim+a+b@example.org", "nim+alias@localhost", "nim+alias@@example.org", "nim+a@ example.org")) {
            assertTrue(hub.setProxyMailbox(invalid).isFailure)
            assertEquals(address, overview.value.proxyMailboxAddress)
        }
        assertNull(hub.setProxyMailbox(null).getOrThrow())
        assertNull(overview.value.proxyMailboxAddress)
    }

    @Test
    fun syncTogglePreservesDeviceAndPersonalMailboxCount() {
        val device = overview.value.syncDeviceId
        assertTrue(device.isNotBlank())
        assertFalse(overview.value.syncEnabled)
        hub.refresh(personalMailboxCount = 2)
        hub.setSyncEnabled(true)
        assertTrue(overview.value.syncEnabled)
        assertEquals(0, overview.value.syncPendingCount)
        hub.setSyncEnabled(false)
        assertFalse(overview.value.syncEnabled)
        assertEquals(device, overview.value.syncDeviceId)
        assertEquals(2, overview.value.personalMailboxCount)
    }

    @Test
    fun workflowSnapshotsUpdateCountsWithoutManualRefresh() {
        val step = WorkflowStepDefinition("send", "mail", "send", requiresApproval = true)
        assertNotNull(hub.workflows.submit(WorkflowDefinition("draft", steps = listOf(step))))
        assertEquals(1, overview.value.activeWorkflowCount)
        assertEquals(1, overview.value.pendingApprovalCount)
        assertTrue(hub.workflows.cancel("draft"))
        assertEquals(0, overview.value.activeWorkflowCount)
        assertEquals(0, overview.value.pendingApprovalCount)
    }

    @Test
    fun summaryExcludesCredentialsIdentifiersAndFreeText() {
        hub.configureOAuthClient(ConnectorCatalog.GOOGLE_GMAIL, "private-client-id")
        hub.registerMcpServer("hidden-id", "name-secret", "https://tools.example.org/mcp", "token-123").getOrThrow()
        hub.setProxyMailbox("nim+confidential@proxy.example").getOrThrow()
        val invite = hub.beginRemotePcPairing("pc", "secret-host", "https://pc.example.org", fingerprint).getOrThrow()
        val summary = hub.statusSummaryText()
        assertTrue(summary.contains("OAuth"))
        assertTrue(summary.contains("MCP"))
        assertTrue(summary.contains("代理邮箱"))
        for (sensitive in listOf("private-client-id", "hidden-id", "secret", "token", "Bearer",
            "example.org", "confidential", fingerprint, invite.code, overview.value.syncDeviceId)) {
            assertFalse(summary.contains(sensitive, ignoreCase = true))
        }
        assertFalse(overview.value.toString().contains("token-123"))
    }
}
