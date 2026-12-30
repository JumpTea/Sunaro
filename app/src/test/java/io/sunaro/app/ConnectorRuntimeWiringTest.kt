// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.CoreSettingsRepository
import io.sunaro.app.core.brain.BrainChunk
import io.sunaro.app.core.brain.BrainConfig
import io.sunaro.app.core.brain.BrainMode
import io.sunaro.app.core.brain.BrainProvider
import io.sunaro.app.core.brain.BrainRequest
import io.sunaro.app.core.brain.BrainRouter
import io.sunaro.app.core.brain.MimicBrain
import io.sunaro.app.core.connectors.McpRegistry
import io.sunaro.app.core.connectors.McpRiskLevel
import io.sunaro.app.core.connectors.McpServerConfig
import io.sunaro.app.core.connectors.NimConnectorHub
import io.sunaro.app.core.connectors.oauth.*
import io.sunaro.app.core.connectors.providers.*
import io.sunaro.app.core.connectors.workflow.*
import io.sunaro.app.core.evolution.LongTermFact
import io.sunaro.app.core.evolution.MemoryStore
import io.sunaro.app.core.letters.*
import io.sunaro.app.core.session.SessionRepository
import io.sunaro.app.core.store.CoreJson
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.core.sync.*
import io.sunaro.app.ui.letters.auditDescription
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.atomic.AtomicInteger

class ConnectorRuntimeWiringTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun hubResolvesTheCatalogIdsToPinnedClientsWithoutCreatingSessions() {
        val hub = NimConnectorHub()
        try {
            val types = mapOf(
                ConnectorCatalog.FEISHU to FeishuWorkspaceClient::class.java,
                ConnectorCatalog.DINGTALK to DingTalkWorkspaceClient::class.java,
                ConnectorCatalog.SLACK to SlackWorkspaceClient::class.java,
                ConnectorCatalog.NOTION to NotionWorkspaceClient::class.java,
                ConnectorCatalog.GOOGLE_GMAIL to GoogleGmailConnectorClient::class.java,
                ConnectorCatalog.GOOGLE_CALENDAR to GoogleCalendarConnectorClient::class.java,
                ConnectorCatalog.GOOGLE_DRIVE to GoogleDriveConnectorClient::class.java,
                ConnectorCatalog.WECHAT_OPEN to WeChatOpenConnectorClient::class.java,
                ConnectorCatalog.WECOM to WeComConnectorClient::class.java
            )
            assertEquals(ConnectorProvider.entries.map { it.id }.toSet(), types.keys)
            for ((id, type) in types) {
                val client = requireNotNull(hub.workflows.resolveClient(id))
                assertEquals(type, client.javaClass)
                assertEquals(id, client.provider.id)
                assertSame(client, hub.workflows.resolveClient(id))
                val app = hub.overview.value.oauthApps.single { it.id == id }
                assertFalse(app.connected)
                val connector = ConnectorCatalog.require(id)
                assertTrue(connector.authorizationScopes().none { it in connector.approvalScopes })
            }
            assertNull(hub.workflows.resolveClient("unknown"))
            assertNull(hub.workflows.resolveClient("google-drive:read-files"))
        } finally {
            hub.close()
        }
    }

    @Test fun googleUsesReadOnlyPkceWhileIdentityProvidersRequireABroker() = runBlocking {
        val hub = NimConnectorHub()
        try {
            for (credential in listOf("GOCSPX" + "-fixture", "ya29" + ".fixture", "access_" + "token=fixture")) {
                assertFalse(ConnectorCatalog.isUsableClientId(credential))
            }
            for (app in listOf(ConnectorCatalog.gmail, ConnectorCatalog.googleCalendar, ConnectorCatalog.googleDrive)) {
                hub.configureOAuthClient(app.id, "public-client.apps.googleusercontent.com")
                val request = (hub.beginOAuthAuthorization(app.id) as OAuthStart.Ready).request
                assertTrue(request.authorizationUrl.contains("code_challenge_method=S256"))
                assertFalse(request.authorizationUrl.contains("client_secret"))
                assertEquals(app.readOnlyScopes, request.scopes)
                hub.disconnectOAuth(app.id)
                assertEquals(OAuthSessionStatus.DISCONNECTED, hub.oauth.snapshot(app.id).status)
            }
            for (app in listOf(ConnectorCatalog.wechatOpen, ConnectorCatalog.wecom)) {
                assertTrue(app.requiresBroker && !app.supportsPkce)
                assertTrue(app.approvalActions.isEmpty())
                hub.configureOAuthClient(app.id, "public-client")
                val start = hub.beginOAuthAuthorization(app.id) as OAuthStart.NeedsSetup
                assertEquals(ConnectorSetupState.NEEDS_BROKER, start.setup.state)
            }
        } finally {
            hub.close()
        }
    }

    @Test fun workflowReadsWithLiveScopesAndKeepsCredentialsAndProviderDataOutOfCheckpoints() = runBlocking {
        val calls = AtomicInteger()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            calls.incrementAndGet()
            val request = chain.request()
            check(request.method == "GET" && request.url.host == "www.googleapis.com")
            check(request.url.encodedPath == "/drive/v3/files" && request.url.queryParameter("pageSize") == "3")
            check(request.header("Authorization") == "Bearer " + "session-fixture")
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"files":[{"id":"internal-id","name":"private-file"}]}""".toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
        val clock = { 1_800_000_000_000L }
        val engine = ConnectorWorkflowEngine(emptyMap(), Dispatchers.Default, clock) { it.createWorkspaceClient(clock, http) }
        val drive = ConnectorCatalog.googleDrive
        val calendar = ConnectorCatalog.googleCalendar
        val store = InMemoryOAuthTokenStore()
        store.save(drive.id, OAuthTokenGrant("session-fixture", scopes = drive.readOnlyScopes.toSet()))
        store.save(calendar.id, OAuthTokenGrant("wrong-grant", scopes = drive.readOnlyScopes.toSet()))
        val sessions = OAuthSessionManager(
            transport = object : OAuthTokenTransport {
                override suspend fun exchange(request: OAuthTokenRequest): Nothing = error("unexpected exchange")
                override suspend fun refresh(request: OAuthTokenRequest): Nothing = error("unexpected refresh")
                override suspend fun revoke(request: OAuthRevokeRequest) = Unit
            },
            configs = listOf(drive, calendar).associate { it.id to OAuthClientConfig(it.id, "public-client") },
            store = store, clock = clock
        )
        suspend fun execute(id: String, app: OAuthConnector, limit: String = "3"): WorkflowSnapshot {
            val step = WorkflowStepDefinition("read", app.id, app.readOnlyActions.single().id, parameters = mapOf("limit" to limit))
            checkNotNull(engine.submit(WorkflowDefinition(id, steps = listOf(step))))
            return withTimeout(5000) { checkNotNull(engine.observe(id)).first { it.isTerminal } }
        }
        try {
            engine.bindWorkspaceOAuth(sessions)
            val read = execute("read", drive)
            assertEquals(WorkflowState.COMPLETED, read.state)
            assertTrue(read.steps.single().output.contains("1 项"))
            assertEquals(WorkflowState.FAILED, execute("invalid", drive, "101").state)
            assertEquals(WorkflowState.FAILED, execute("scope", calendar).state)
            for (app in listOf(ConnectorCatalog.wechatOpen, ConnectorCatalog.wecom)) {
                assertTrue(execute(app.id, app).error.contains("代理"))
            }
            sessions.disconnect(drive.id)
            assertEquals(WorkflowState.FAILED, execute("revoked", drive).state)
            val saved = engine.encodeAllCheckpoints()
            for (privateText in listOf("session-fixture", "wrong-grant", "internal-id", "private-file")) {
                assertFalse(saved.contains(privateText))
            }
            assertEquals(1, calls.get())
        } finally {
            engine.close()
        }
    }

    @Test fun auditRowsDistinguishValidationFromSuccessWithoutEchoingSecretsOrApprovalIds() {
        val registry = McpRegistry()
        registry.register(McpServerConfig(id = "server", displayName = "Tools", endpoint = "https://tools.example.org/mcp"))
        val log = registry.client("server").auditLog
        log.record("server", "lookup", McpRiskLevel.READ_ONLY, "hidden-approval", 1, false,
            "private-field: 包含潜在敏感信息（验证码）")
        log.record("server", "create", McpRiskLevel.WRITE, "hidden-approval", 2, true, "调用完成")
        val (ok, invalid) = registry.auditReceipts(limit = 8)
        val failure = invalid.auditDescription()
        assertTrue(failure.contains("lookup") && failure.contains("审批已核验") && failure.contains("校验未通过"))
        assertFalse(failure.contains("private-field") || failure.contains("hidden-approval"))
        assertTrue(ok.auditDescription().contains("调用成功"))
        assertTrue(ok.auditDescription().contains("调用完成"))
        val error = invalid.copy(toolName = "unknown@example.test", summary = "private server response")
        assertFalse(error.auditDescription().contains("private") || error.auditDescription().contains("@"))
    }

    private val proxy = AgentProxyAddress("nim+inbox@proxy.example")
    private val personal = PersonalAccount("owner@example.test")
    private val reply = RouteRequest(
        MailPurpose.REPLY, listOf("recipient@example.test"),
        InboundMail(proxy.asMailIdentity(), "recipient@example.test"),
        requestedIdentity = personal.asMailIdentity()
    )

    private fun SendPreview.consent() = IdentitySwitchConsent(id, digest, checkNotNull(origin), identity, createdAt)

    @Test fun collisionsAreRecheckedAtPreviewApprovalAndHandoff() {
        val directory = mutableListOf(" NIM+INBOX@PROXY.EXAMPLE ")
        val box = ProxyMailboxIdentity(listOf(proxy), listOf(personal), personalEmails = { directory })
        assertTrue(box.createPreview(reply, "Subject", "Hello") is PreviewResult.Denied)
        directory.clear()
        val preview = (box.createPreview(reply, "Subject", "Hello") as PreviewResult.Ready).preview
        directory += proxy.address
        val rejected = box.approve(preview.id, preview.digest, preview.consent()) as ApprovalResult.Rejected
        assertEquals(ApprovalDenial.IDENTITY_CONFLICT, rejected.code)
        directory.clear()
        val permit = (box.approve(preview.id, preview.digest, preview.consent()) as ApprovalResult.Approved).permit
        directory += proxy.address
        assertTrue(box.dispatch(permit) { error("Conflict reached transport") } is DispatchResult.Blocked)
    }

    @Test fun explicitSwitchInEitherDirectionNeedsConsentBoundToTheFrozenPreview() {
        val box = ProxyMailboxIdentity(listOf(proxy), listOf(personal))
        assertTrue(box.createPreview(reply.copy(purpose = MailPurpose.NEW_OUTBOUND),
            "Subject", "Hello") is PreviewResult.Denied)
        val reverse = reply.copy(
            inbound = InboundMail(personal.asMailIdentity(), "recipient@example.test"),
            requestedIdentity = proxy.asMailIdentity()
        )
        for (request in listOf(reply, reverse)) {
            val recipients = request.to.toMutableList()
            val preview = (box.createPreview(request.copy(to = recipients), "Subject", "Hello") as PreviewResult.Ready).preview
            recipients.clear()
            assertEquals(request.to, preview.to)
            assertThrows(UnsupportedOperationException::class.java) { (preview.to as MutableList).clear() }
            assertTrue(preview.identitySwitched && preview.consentRequired)
            assertEquals(request.requestedIdentity, preview.identity)
            val missing = box.approve(preview.id, preview.digest) as ApprovalResult.Rejected
            assertEquals(ApprovalDenial.CONSENT_REQUIRED, missing.code)
            val wrong = box.approve(preview.id, preview.digest, preview.consent().copy(previewId = "other"))
            assertEquals(ApprovalDenial.CONSENT_MISMATCH, (wrong as ApprovalResult.Rejected).code)
            val permit = (box.approve(preview.id, preview.digest, preview.consent()) as ApprovalResult.Approved).permit
            val sent = box.dispatch(permit) {
                TransportResult(DispatchStatus.ACCEPTED, "message-id", "验证码 123456",
                    DispatchEvidence(it.operationId, it.identity.address, it.to, it.subject, it.body))
            } as DispatchResult.Sent
            assertFalse(sent.receipt.detail.contains("123456"))
        }
    }

    @Test fun directoryRefreshCannotResurrectACancelledPermit() {
        var onRead: () -> Unit = {}
        val box = ProxyMailboxIdentity(listOf(proxy), listOf(personal), personalEmails = { onRead(); emptyList() })
        val preview = (box.createPreview(reply, "Subject", "Hello") as PreviewResult.Ready).preview
        val permit = (box.approve(preview.id, preview.digest, preview.consent()) as ApprovalResult.Approved).permit
        onRead = { assertTrue(box.cancel(preview.id)) }
        val blocked = box.dispatch(permit) { error("Cancelled preview reached transport") } as DispatchResult.Blocked
        assertEquals(PreviewState.CANCELLED, blocked.state)
    }

    @Test fun sensitivePayloadNeverReachesTransportAndBadReceiptsAreTerminal() {
        val box = ProxyMailboxIdentity(listOf(proxy), listOf(personal))
        fun permit(body: String): SendPermit {
            val preview = (box.createPreview(reply, "Subject", body) as PreviewResult.Ready).preview
            return (box.approve(preview.id, preview.digest, preview.consent()) as ApprovalResult.Approved).permit
        }
        var calls = 0
        assertTrue(box.dispatch(permit("验证码 123456")) {
            calls++
            TransportResult(DispatchStatus.ACCEPTED, "unsafe")
        } is DispatchResult.Blocked)
        for (case in listOf("missing", "operation", "sender", "recipient", "subject", "body")) {
            val approved = permit("Hello")
            val outcome = box.dispatch(approved) {
                calls++
                val evidence = DispatchEvidence(
                    if (case == "operation") "other" else it.operationId,
                    if (case == "sender") proxy.address else it.identity.address,
                    if (case == "recipient") listOf("other@example.test") else it.to,
                    if (case == "subject") "changed" else it.subject,
                    if (case == "body") "changed" else it.body
                )
                TransportResult(DispatchStatus.ACCEPTED, if (case == "missing") "" else "message-id",
                    "untrusted response", evidence)
            }
            assertTrue(case, outcome is DispatchResult.Uncertain)
            assertEquals(PreviewState.UNCERTAIN, box.preview(approved.previewId)?.state)
            assertFalse((outcome as DispatchResult.Uncertain).receipt.detail.contains("untrusted"))
            assertTrue(box.dispatch(approved) { error("Duplicate send") } is DispatchResult.Blocked)
        }
        assertEquals(6, calls)
    }

    @Test fun unknownDescriptionsNeverGrantReadsAndKnownPhrasesKeepExactSteps() {
        for (text in listOf("保存例行任务：每天早上", "把帮我整理一下保存为规则", "新建规则：随便看看")) {
            assertNull(text, NimRoutines.parse(text))
        }
        fun kinds(text: String) = (NimRoutines.parse(text) as RoutineCommand.SaveRule).steps.map { it.kind }
        assertEquals(listOf(RoutineStepKind.READ_CALENDAR, RoutineStepKind.READ_PENDING_TASKS,
            RoutineStepKind.CREATE_NOTE_DRAFT), kinds("保存例行任务：工作日早晨汇总会议和待办，并存笔记"))
        assertEquals(listOf(RoutineStepKind.READ_PENDING_TASKS), kinds("把每天傍晚复盘待办保存为规则"))
        assertEquals(listOf(RoutineStepKind.READ_SMART_HOME), kinds("保存例行任务：每天晚上查看智能家居状态"))
    }

    @Test fun everyKindHasAnExplicitExecutionAndPreviewPolicyEvenForForgedAutoFlags() {
        for (kind in RoutineStepKind.entries) {
            val read = when (kind) {
                RoutineStepKind.READ_CALENDAR, RoutineStepKind.READ_PENDING_TASKS, RoutineStepKind.READ_MONITORS,
                RoutineStepKind.READ_MAIL_SUMMARY, RoutineStepKind.READ_SMART_HOME -> true
                RoutineStepKind.CREATE_NOTE_DRAFT, RoutineStepKind.SEND_MAIL_DRAFT,
                RoutineStepKind.OPEN_CALENDAR_DRAFT, RoutineStepKind.CONTROL_HOME_DEVICE -> false
            }
            for (allow in listOf(false, true)) {
                val step = RoutineStep(kind, allow)
                val rule = NimRoutine(title = "检查", steps = listOf(step))
                for (tier in 0..2) {
                    val automatic = allow && read && tier > 0
                    assertEquals(kind.name, automatic, rule.effectiveAutoRunFor(step, 100, tier, false))
                    val report = NimRoutines.dryRun(rule, Mailbox(), 100, tier = tier)
                    assertEquals(kind.name, automatic, report.autoPreviewLines.isNotEmpty())
                    assertEquals(kind.name, !automatic, report.confirmStepLabels.isNotEmpty())
                }
                assertFalse(rule.effectiveAutoRunFor(step, 100, 2, boxPaused = true))
            }
        }
    }

    @Test fun revokeIsolatesBothDirectionsAcrossReloadAndUndoRestoresOnlyPriorGrants() {
        val grant = LetterAccess().allowModel("model", 1)
        val local = "我喜欢简洁的回答"
        val fact = LongTermFact("home", "偏好", "我喜欢骑车", updatedAt = 2)
        val another = LongTermFact("other", "偏好", "我喜欢爬山", updatedAt = 3)
        val facts = listOf(fact, another)
        val base = requireNotNull(PartnerMemory(1, "model").store(local, 2))
        fun reload(memory: PartnerMemory) = CoreJson.decodeFromString(PartnerMemory.serializer(),
            CoreJson.encodeToString(PartnerMemory.serializer(), memory))
        for (all in listOf(false, true)) {
            val before = base.copy(shareHome = all, shareWithHome = true, links = listOf(MemoryLink.of(fact)))
            val context = "骑车和爬山"
            val selected = before.select(context, facts)
            assertTrue(fact.summary in selected)
            assertEquals(all, another.summary in selected)
            assertEquals(listOf(local), before.homePreferences(grant))
            val revoked = reload(before.revokeAllSharing())
            assertEquals(base.copy(shareHome = false, shareWithHome = false), revoked)
            assertEquals(revoked, revoked.revokeAllSharing())
            assertEquals(listOf(local), revoked.select(context, facts))
            assertTrue(revoked.linked(facts).isEmpty())
            assertTrue(revoked.homePreferences(grant).isEmpty())
            assertEquals(listOf(local), revoked.copy(shareWithHome = true).select(context, facts))
            val restored = reload(before)
            assertEquals(selected, restored.select(context, facts))
            assertEquals(listOf(local), restored.homePreferences(grant))
            assertTrue(restored.homePreferences(grant.allowModel("model", 10)).isEmpty())
            if (!all) assertEquals(listOf(local), restored.select(context, listOf(fact.copy(updatedAt = 4))))
        }
    }

    @Test fun mailboxUndoRequiresTheExactRevokedSnapshotAndRestoresBothDirections() = runBlocking {
        val store = JsonStore(folder.newFolder())
        val settings = CoreSettingsRepository(store)
        val memory = MemoryStore(store) { settings.current().access }
        val config = BrainConfig("https://fixture.invalid/v1", "fixture")
        val now = 1_800_000_000_000L
        val grant = LetterAccess(since = now, cloudSince = now, independentChat = true,
            destination = requireNotNull(LetterTarget.api(config)).id)
        settings.update { it.copy(brain = config) }
        settings.update { it.copy(letters = grant) }
        val cloud = object : BrainProvider {
            override val mode = BrainMode.CLOUD
            override fun isReady() = true
            override fun stream(request: BrainRequest) = emptyFlow<BrainChunk>()
        }
        val delivery = object : MailDelivery {
            override fun schedule(time: Long) = Unit
            override fun dismiss() = Unit
            override fun notifyUser() = Unit
        }
        val router = BrainRouter(cloud, MimicBrain()).apply { refreshMode() }
        val box = LetterBox(delivery, { "fixture" }, { arrayOf("fixture") }, settings, store, router,
            SessionRepository(store), this, memory.profile) { now }
        val local = "我喜欢简洁的回答"
        val home = "我喜欢骑车"
        assertTrue(memory.editFact(null, home))
        val link = MemoryLink.of(box.availableFacts().single())
        assertTrue(box.updateMemory(box.state.value.memory, grant) {
            requireNotNull(it.store(local, now)).copy(shareHome = true, shareWithHome = true, links = listOf(link))
        })
        val before = box.state.value.memory
        assertTrue(box.updateMemory(before, grant) { it.revokeAllSharing() })
        val revoked = box.state.value.memory
        assertNull(box.homePreferences())
        assertEquals(listOf(local), revoked.select("骑车", box.availableFacts()))
        assertFalse(box.updateMemory(before, grant) { before })
        assertTrue(box.updateMemory(revoked, grant) { before })
        assertEquals(before, box.state.value.memory)
        assertEquals(listOf(local), box.homePreferences()?.second)
        assertTrue(home in box.state.value.memory.select("骑车", box.availableFacts()))
        assertTrue(box.updateMemory(before, grant) { it.revokeAllSharing() })
        assertTrue(box.updateMemory(revoked, grant) { it.copy(learning = true) })
        assertFalse(box.updateMemory(revoked, grant) { before })
        assertNull(box.homePreferences())
        assertEquals(listOf(local), box.state.value.memory.select("骑车", box.availableFacts()))
    }
}
