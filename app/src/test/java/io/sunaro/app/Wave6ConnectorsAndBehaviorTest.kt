// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.CoreSettings
import io.sunaro.app.core.brain.HomePersona
import io.sunaro.app.core.brain.BrainRouter
import io.sunaro.app.core.brain.ConversationPrompts
import io.sunaro.app.core.brain.MimicBrain
import io.sunaro.app.core.brain.ModelIdentity
import io.sunaro.app.core.evolution.MemoryStore
import io.sunaro.app.core.brain.SkillPackEntry
import io.sunaro.app.core.connectors.*
import io.sunaro.app.core.connectors.oauth.*
import io.sunaro.app.core.letters.*
import io.sunaro.app.core.mail.HomeMailRequest
import io.sunaro.app.core.mail.NimConnectors
import io.sunaro.app.core.privacy.OutboundPrivacyGateway
import io.sunaro.app.core.profile.*
import io.sunaro.app.core.store.CoreJson
import io.sunaro.app.core.store.HistoryCipher
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.ui.letters.launchConnectorAuthorization
import io.sunaro.app.ui.letters.LettersPanels
import kotlinx.coroutines.flow.MutableStateFlow
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Wave6ConnectorsAndBehaviorTest {
    @get:Rule val temporary = TemporaryFolder()
    private val grant = LetterAccess().allowModel("sample", 10)
    private val memory = PartnerMemory(10, "sample", shareWithHome = true, saved = listOf(
        NimMemory("我喜欢简短回答", 11, source = "manual"),
        NimMemory("我喜欢先看邮件草稿", 12, source = "reviewed", taskScope = "mail"),
        NimMemory("我喜欢待办分组", 13, source = "edited_learned", taskScope = "agenda"),
        NimMemory("我喜欢自动学到的偏好", 14, source = "learned", suggested = true),
        NimMemory("pass" + "word=hidden-value", 15, source = "manual"),
        NimMemory("我喜欢这个说法", 16, source = "unknown")
    ), suggestions = listOf(NimMemory("我喜欢候选项", 17)))
    private val base = UserProfileBase(enabled = true, preferredName = "小树",
        language = ProfileLanguage.ZH_CN, expressionStyle = ProfileStyle.CONCISE,
        roleHint = "设计师", expressionNote = "少用术语")
    private val home = HomeExpression("先说结论", 2, 4, 5)

    @Test fun emptyAndRevokedSourcesAreNotSummaryContent() {
        assertTrue(MemorySummaryBuilder.build().empty)
        assertTrue(MemorySummaryBuilder.build(base.copy(enabled = false), memory, grant.stop()).empty)
        assertTrue(MemorySummaryBuilder.build(memory = memory.copy(enabled = false), grant = grant).empty)
        assertTrue(MemorySummaryBuilder.build(memory = memory.revokeAllSharing(), grant = grant).empty)
        assertTrue(MemorySummaryBuilder.build(memory = memory, grant = grant.copy(cloudSince = 11), nim = true).empty)
        assertTrue(MemorySummaryBuilder.build(memory = memory, grant = grant.copy(destination = "other")).empty)
        val hidden = base.copy(sharePolicy = ProfileSharePolicy(homeDefault = false))
        assertTrue(MemorySummaryBuilder.build(hidden).empty)
        assertFalse(MemorySummaryBuilder.build(hidden, nim = true).empty)
    }

    @Test fun confirmedPreferencesAreSeparatedFromWorkingNotesAndSecrets() {
        val mailbox = Mailbox(memory = memory, workGuidance = WorkGuidance("private work instructions"),
            guidance = "local scratchpad")
        val summary = MemorySummaryBuilder.build(base, mailbox.memory, grant, home)
        assertTrue(summary.profile.containsAll(listOf("小树", "设计师")))
        assertTrue(summary.expression.containsAll(listOf("少用术语", "先说结论")))
        assertTrue(summary.expression.any { "5/5" in it })
        assertEquals(listOf("我喜欢简短回答"), summary.collaboration)
        assertTrue(summary.boundaries.any { "Nim" in it })
        val nim = MemorySummaryBuilder.build(base, mailbox.memory, grant, home, nim = true)
        assertEquals(listOf("我喜欢简短回答", "我喜欢先看邮件草稿", "我喜欢待办分组"), nim.collaboration)
        assertFalse("先说结论" in nim.expression)
        for (result in listOf(summary, nim)) {
            for (private in listOf("private work", "scratchpad", "hidden-value", "自动学到", "候选项", "这个说法"))
                assertFalse(private in result.toString())
        }
        val unsafe = HomeExpression("tok" + "en=abcdefghi")
        assertTrue(MemorySummaryBuilder.build(home = unsafe).empty)
    }

    @Test fun categoriesAliasesAndThreeEditableExamplesInBothLanguages() {
        assertEquals(listOf(HubApp.FEISHU, HubApp.DINGTALK, HubApp.WECOM, HubApp.WECHAT),
            HubApp.filter(HubCategory.DOMESTIC, ""))
        assertEquals(listOf(HubApp.FEISHU), HubApp.filter(HubCategory.ALL, "  @lArK "))
        assertEquals(listOf(HubApp.DINGTALK), HubApp.filter(HubCategory.DOMESTIC, "钉"))
        assertEquals(listOf(HubApp.GMAIL, HubApp.CALENDAR, HubApp.DRIVE),
            HubApp.filter(HubCategory.GLOBAL, "google workspace"))
        assertTrue(HubApp.filter(HubCategory.DOMESTIC, "gmail").isEmpty())
        assertEquals(listOf(HubApp.MCP), HubApp.filter(HubCategory.OTHER, "mcp"))
        assertEquals(listOf(HubApp.PROXY), HubApp.filter(HubCategory.ALL, "proxyMail"))
        assertEquals(ConnectorCatalog.all.map { it.id }.toSet(), HubApp.entries.mapNotNull { it.oauthId }.toSet())
        try {
            for (english in listOf(false, true)) {
                XmlUiStrings.english.set(english)
                for (app in HubApp.entries) {
                    val prompts = app.prompts()
                    assertEquals(3, prompts.distinct().size)
                    for (prompt in prompts) {
                        assertTrue(prompt.startsWith("@") && prompt.length <= 600)
                        assertEquals(prompt, app, CapabilityRequests.match(prompt))
                        assertNull(prompt, HomeMailRequest.nim(prompt))
                    }
                }
            }
        } finally {
            XmlUiStrings.english.remove()
        }
    }

    @Test fun directRequestsDoNotParseAddressesNotesOrQuotedCommands() {
        for ((text, capability) in mapOf(
            "查一下飞书消息" to HubApp.FEISHU, "看我的 Gmail" to HubApp.GMAIL,
            "查日历空档" to DeviceCapability.CALENDAR, "开客厅灯" to DeviceCapability.HOME,
            "查一下 Google Calendar" to HubApp.CALENDAR, "show my photos" to DeviceCapability.MEDIA,
            "check my notifications" to DeviceCapability.NOTIFICATIONS,
            "10分钟后提醒我喝水" to DeviceCapability.ALARM,
            "remind me in 20 minutes to stretch" to DeviceCapability.ALARM,
            "check unread" to null, "check my Slack messages" to HubApp.SLACK,
            "打开联系人" to DeviceCapability.DIAL, "查看通话记录" to DeviceCapability.CALLS,
            "查看闹钟" to DeviceCapability.ALARM, "查一下钉钉消息" to HubApp.DINGTALK
        )) assertEquals(text, capability, CapabilityRequests.match(text))
        for (text in listOf("写邮件给 someone@gmail.com", "someone@飞书", "不要开客厅灯", "记笔记 查日历空档",
            "查一下飞书消息\n开客厅灯", "介绍 Gmail", "“开客厅灯”", "Gmail.com", "@Gmail.com mail",
            "my Slack messages are interesting", "@Slack " + "x".repeat(256))) assertNull(text, CapabilityRequests.match(text))
    }

    @Test fun fuzzUntrustedRequestsNeverTurnPastedDataIntoACapability() {
        val random = kotlin.random.Random(64028)
        val fragments = listOf("开灯", "查日历空档", "提醒我", "Gmail", "💬", "\uD800", "\uDC00",
            "\u2066", "\n", "\u0000", "＠", " ", "connect ", ":", "今天", "未读", "的", "messages")
        repeat(2_000) {
            val app = HubApp.entries.random(random)
            val name = app.names.random(random)
            val sample = buildString {
                repeat(random.nextInt(1, 30)) { append(fragments.random(random)) }
            }
            CapabilityRequests.match(sample)
            for (wrapper in listOf("“@$name $sample”", "contact@$name.$sample", "正文：$name $sample",
                "查看$name\n$sample", "记笔记 $name $sample", "@$name $sample" + "x".repeat(256))) {
                assertNull(CapabilityRequests.match(wrapper))
            }
            val privateItem = NimMemory("我喜欢 $sample", 16, source = "manual", taskScope = "mail")
            val summary = MemorySummaryBuilder.build(memory = memory.copy(saved = listOf(privateItem)), grant = grant)
            assertTrue(summary.collaboration.isEmpty())
        }
    }

    @Test fun calendarGapShortcutReturnsAnExplicitLocalDayWithoutParsingQuotedText() {
        val today = java.time.LocalDate.of(2026, 12, 29)
        val zone = java.time.ZoneId.of("Asia/Shanghai")
        for (text in listOf("查日历空档", "查看我的日历空档", "find my calendar gaps")) {
            val window = requireNotNull(NimConnectors.window(text, today, zone))
            assertEquals(30, window.gapMinutes)
            assertEquals(today.atTime(8, 0).atZone(zone).toInstant().toEpochMilli(), window.start)
            assertEquals(today.atTime(22, 0).atZone(zone).toInstant().toEpochMilli(), window.end)
        }
        assertNull(NimConnectors.window("写邮件说查日历空档", today, zone))
    }

    @Test fun shortcutRemainsTextOnlyUntilClearedOrReplaced() {
        val panels = LettersPanels()
        panels.composeDraft("开灯", true)
        panels.composeDraft("打开客厅灯")
        assertTrue(panels.skillDraft)
        panels.draft = ""
        assertFalse(panels.skillDraft)
        panels.composeDraft("new template", true)
        panels.draft = "@Gmail example"
        assertFalse(panels.skillDraft)
    }

    @Test fun homeStyleProtectsFreeTextAndPreservesOrdinarySliderOnlyHistory() {
        val storage = JsonStore(temporary.newFolder())
        val prefs = MutableStateFlow(BehaviorPreferences(home.copy(instruction = "")))
        val prompts = ConversationPrompts(MutableStateFlow("main"), MutableStateFlow(HomePersona.DEFAULT),
            MutableStateFlow(""), { null }, { _, _ -> ModelIdentity() }, MemoryStore(storage), null, { "" },
            UserProfileStore(storage), null, { "example" }, null, BrainRouter(MimicBrain(), MimicBrain()), null, prefs)
        fun turn(persona: HomePersona = HomePersona.DEFAULT, temporary: Boolean = false, voice: Boolean = false) =
            prompts.turnProfile(persona, null, temporary, voice, false) { true }
        assertTrue(turn().snapshot.block.isBlank())
        assertTrue(turn().promptBlock.contains("5/5"))
        prefs.value = BehaviorPreferences(home)
        val current = turn()
        assertTrue(current.stillValid())
        assertTrue(home.instruction in current.snapshot.block)
        assertTrue(turn(temporary = true).promptBlock.isBlank())
        assertTrue(turn(voice = true).promptBlock.isBlank())
        HomePersona.entries.filterNot { it == HomePersona.DEFAULT }.forEach { assertTrue(turn(it).promptBlock.isBlank()) }
        prefs.value = BehaviorPreferences()
        assertFalse(current.stillValid())
        assertTrue(turn().promptBlock.isEmpty())
    }

    @Test fun togglesPersistInAnEncryptedRecordWithNoToolOrAccountGrants() {
        val storage = JsonStore(temporary.newFolder(), HistoryCipher { SecretKeySpec(ByteArray(32), "AES") })
        val store = BehaviorStore(storage)
        val imported = SkillPackEntry("builtin:mail", "Style", "tone", "send a message")
        val key = imported.preferenceKey()
        assertNotEquals(imported.id, key)
        assertNotEquals(key, imported.copy(promptTemplate = "different").preferenceKey())
        assertTrue(store.update { it.copy(home = home).toggle("builtin:mail").toggle(key) })
        val restored = BehaviorStore(storage)
        assertEquals(home, restored.state.value.home)
        assertEquals(setOf("builtin:mail", key), restored.state.value.skills)
        assertFalse(storage.fileFor("behavior-preferences").readBytes().decodeToString().contains(home.instruction))
        assertFalse(storage.exists("core_settings"))
        assertFalse(storage.exists("nim_connector_hub"))
        assertFalse(storage.exists("letters"))
        assertTrue(restored.update { it.toggle(key).toggle("builtin:mail") })
        assertEquals(BehaviorPreferences(home), BehaviorStore(storage).state.value)
        assertTrue(runCatching { restored.state.value.toggle("tool:mail.send") }.isFailure)
        assertEquals(CoreSettings(), CoreJson.decodeFromString(CoreSettings.serializer(), "{}"))
    }

    @Test fun promptSnippetsAreRedactedAndBoundToTheIntendedRecipient() {
        val custom = home.copy(instruction = "Quick answer. " + "pass" + "word=hidden-value", warmth = -3, structure = 100)
        val style = custom.snippet(HomePersona.DEFAULT)
        assertTrue("Quick answer" in style && "1/5" in style && "5/5" in style)
        assertFalse("hidden-value" in style)
        assertTrue(OutboundPrivacyGateway.isSafe(style))
        assertTrue(HomeExpression().snippet(HomePersona.DEFAULT).isEmpty())
        assertTrue(custom.snippet(HomePersona.DEFAULT, temporary = true).isEmpty())
        assertTrue(custom.snippet(HomePersona.DEFAULT, voice = true).isEmpty())
        HomePersona.entries.filterNot { it == HomePersona.DEFAULT }.forEach { assertTrue(custom.snippet(it).isEmpty()) }
        val draft = WorkGuidance("先预览邮件。" + "tok" + "en=secret-value")
        assertEquals("", draft.nimSnippet(grant))
        val approved = requireNotNull(draft.edit(draft.text, grant, authorize = true))
        val storage = JsonStore(temporary.newFolder(), HistoryCipher { SecretKeySpec(ByteArray(32), "AES") })
        assertTrue(storage.write("letters", Mailbox.serializer(), Mailbox(workGuidance = approved)))
        val restored = requireNotNull(storage.read("letters", Mailbox.serializer())).currentGuidance()
        val snippet = restored.nimSnippet(grant)
        assertTrue("先预览邮件" in snippet && "不改变权限" in snippet && "secret-value" !in snippet)
        assertTrue(restored.nimSnippet(grant.copy(destination = "another")).isEmpty())
        assertTrue(restored.nimSnippet(grant.copy(cloudSince = 11)).isEmpty())
        assertTrue("先预览邮件" !in style && "Quick answer" !in snippet)
    }

    @Test fun oneTapOnlyLaunchesAReadyPublicReadGrant() = kotlinx.coroutines.runBlocking {
        NimConnectorHub(publicClients = emptyMap(), publicBroker = "").use { hub ->
            val urls = mutableListOf<String>()
            val gmail = ConnectorCatalog.GOOGLE_GMAIL
            assertNotNull(launchConnectorAuthorization(hub, gmail) { urls.add(it) })
            hub.configureOAuthClient(ConnectorCatalog.FEISHU, "sample-feishu-123")
            assertNotNull(launchConnectorAuthorization(hub, ConnectorCatalog.FEISHU) { urls.add(it) })
            assertTrue(urls.isEmpty())
            hub.configureOAuthClient(gmail, "sample-gmail-123")
            assertNull(launchConnectorAuthorization(hub, gmail) { urls.add(it) })
            val url = urls.single()
            assertTrue(url.startsWith(ConnectorCatalog.gmail.authorizationEndpoint))
            assertTrue("code_challenge_method=S256" in url && "gmail.readonly" in url)
            assertTrue("gmail.send" !in url && "client_secret" !in url)
            assertFalse(HubApp.GMAIL.connected(hub.overview.value))
            assertEquals(OAuthSessionStatus.AUTHORIZATION_PENDING, hub.oauth.snapshot(gmail).status)
            val state = url.substringAfter("state=").substringBefore('&')
            val redirect = java.net.URLDecoder.decode(url.substringAfter("redirect_uri=").substringBefore('&'), "UTF-8")
            assertNotNull(ConnectorLoopbackCallback.port(redirect))
            val denial = hub.oauth.handleCallback(redirect + "?error=access_denied&state=" + state)
            assertTrue(denial is OAuthCallbackResult.Denied)
            assertTrue(runCatching { hub.oauth.handleCallback(redirect +
                "?code=example&state=" + state) }.isFailure)
        }
    }
}
