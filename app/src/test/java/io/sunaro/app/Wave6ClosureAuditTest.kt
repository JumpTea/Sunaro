// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.sunaro.app.core.connectors.CapabilityRequests
import io.sunaro.app.core.connectors.HubApp
import io.sunaro.app.core.letters.*
import io.sunaro.app.core.privacy.OutboundPrivacyGateway
import io.sunaro.app.core.vault.*
import io.sunaro.app.core.voice.*
import io.sunaro.app.ui.home.FeatureGrid
import io.sunaro.app.ui.letters.LettersPanels
import io.sunaro.app.ui.settings.SettingsDestination
import io.sunaro.app.ui.settings.searchTerms
import io.sunaro.app.ui.shell.MainTab
import io.sunaro.app.ui.theme.SunaroSpace
import java.io.File
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class Wave6ClosureAuditTest {
    // A resource declaration alone survives AAPT but can still disappear from the shrunk APK.
    // Check the production call site separately from the device test that actually opens the dialog.
    @Test fun digestOffersTheRealHubBeforeAnyPermissionDependentControls() {
        val root = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }
        val ui = root.resolve("java/io/sunaro/app/ui")
        val digest = ui.resolve("settings/AdvancedAndDigestSection.kt").readText()
            .substringAfter("fun DigestAndSourcesSection(").substringBefore("\n}")
        val entry = digest.indexOf("MobileHubEntry()")
        assertTrue(entry in 0 until digest.indexOf("SettingsGroupCard {"))
        val hub = ui.resolve("hub/HubPanel.kt").readText()
        for (page in listOf("HubNow", "HubSettings", "HubStudy")) {
            assertTrue(page, hub.contains("-> $page("))
        }
        assertTrue(ui.resolve("hub/HubNow.kt").readText().contains("R.string.hub_save_confirmation"))
        assertTrue(ui.resolve("hub/HubStudy.kt").readText().contains("R.string.hub_review)"))
    }

    @Test fun bothLanguagesLocateTheNewSettingsControls() {
        for ((terms, destination, label) in listOf(
            Triple("手机中枢", SettingsDestination.DIGEST, R.string.hub_title),
            Triple("Phone hub", SettingsDestination.DIGEST, R.string.hub_title),
            Triple("MobileHub", SettingsDestination.DIGEST, R.string.hub_title),
            Triple("记忆摘要", SettingsDestination.MEMORY, R.string.ui_cap_summary),
            Triple("Memory summary", SettingsDestination.MEMORY, R.string.ui_cap_summary),
            Triple("回复与任务偏好", SettingsDestination.MEMORY, R.string.ui_cap_behavior),
            Triple("Replies and tasks", SettingsDestination.MEMORY, R.string.ui_cap_behavior)
        )) {
            assertTrue(terms, destination.matches(terms, ""))
            assertEquals(terms, label, destination.targetLabel(searchTerms(terms)))
        }
    }

    @Test fun narrowLargeTextUsesOneFeatureColumnAndKeepsAllThreeTabs() {
        assertEquals(listOf(MainTab.HOME, MainTab.NIM, MainTab.TOOLS), MainTab.entries)
        fun widths(dp: Int, scale: Float) = with(FeatureGrid) {
            Density(1f, scale).calculateCrossAxisCellSizes(
                (dp.dp - SunaroSpace.lg * 2).value.toInt(), SunaroSpace.md.value.toInt())
        }
        assertEquals(2, widths(320, 1f).size)
        assertEquals(listOf(320 - 2 * SunaroSpace.lg.value.toInt()), widths(320, 1.3f))
        assertEquals(2, widths(412, 1.3f).size)
        assertEquals(2, widths(720, 1f).size)
    }

    @Test fun videoBackReturnsToTheSameCaptionChoiceAndVoiceBackEndsTheSession() {
        val permission = VoicePermission()
        assertEquals(VoicePermission.Action.NONE, permission.resume(allowed = true))
        val voice = HomeVoiceMode().start().captions(false)
        assertEquals(VoicePermission.Action.OPEN, permission.request(allowed = true))
        val camera = voice.type(true).video()
        assertEquals(HomeVoiceMode.Page.FULL_SCREEN_VIDEO, camera.page)
        assertEquals(voice, camera.home())
        assertEquals(HomeVoiceMode(), camera.home().end())
        val stale = VoicePermission()
        stale.resume(false)
        assertEquals(VoicePermission.Action.REQUEST, stale.request(false))
        stale.stop()
        assertEquals(VoicePermission.Action.NONE, stale.result(true))
        assertEquals(VoicePermission.Action.NONE, stale.resume(true))
    }

    @Test fun tryInChatClosesBothKindsOfPreviewAndDoesNotReplaceANewerDraft() {
        val panels = LettersPanels()
        val prompt = HubApp.FEISHU.prompts().first()
        panels.discover = true
        panels.tryInChat(prompt)
        assertFalse(panels.discover || panels.skillDraft)
        assertEquals(HubApp.FEISHU, CapabilityRequests.match(panels.draft))
        panels.draft = ""
        panels.discover = true
        panels.tryInChat("Check my mail", skill = true)
        assertFalse(panels.discover)
        assertTrue(panels.skillDraft)
        panels.composeDraft("Keep this edit")
        panels.discover = true
        panels.tryInChat(prompt)
        assertEquals("Keep this edit", panels.draft)
        assertTrue(panels.skillDraft)
        panels.discover = false
        panels.draft = ""
        panels.tryInChat(prompt)
        assertTrue(panels.draft.isEmpty())
    }

    @Test fun retryReadsAgainAndCannotReviveTheFailedSlot() {
        var reads = 0
        val slot = AttachmentSlot("sample.txt", image = false, read = {
            if (++reads == 1) throw IOException()
            ReviewedAttachment(LocalDocumentParser.read("sample.txt", "second read".byteInputStream()))
        })
        val error = assertThrows(IOException::class.java) { slot.read() }
        val failed = slot.finish(null, error)
        val queue = requireNotNull(AttachmentQueue().add(failed))
        assertFalse(queue.canSend)
        val retry = failed.retry()
        val waiting = queue.replace(failed, retry)
        assertSame(waiting, waiting.replace(failed, failed))
        val ready = waiting.replace(retry, retry.finish(retry.read(), null))
        assertTrue(ready.canSend)
        assertEquals("second read", ready.slots.single().ready?.file?.excerpt)
        assertEquals(2, reads)
    }

    @Test fun behaviorDraftsGrantNothingAndRevocationInvalidatesTheOutboundSnippet() {
        val grant = LetterAccess().allowModel("fixture", 42)
        val input = "Summarize first. " + "pass" + "word=private-example"
        val home = HomeExpression(input).snippet(io.sunaro.app.core.brain.HomePersona.DEFAULT)
        val draft = WorkGuidance(input)
        assertTrue(draft.nimSnippet(grant).isEmpty())
        val approved = requireNotNull(draft.edit(input, grant, authorize = true))
        val nim = approved.nimSnippet(grant)
        for (text in listOf(home, nim)) {
            assertTrue(text.contains("Summarize first"))
            assertFalse(text.contains("private-example"))
            assertTrue(OutboundPrivacyGateway.isSafe(text))
        }
        assertTrue(approved.nimSnippet(grant.stop()).isEmpty())
        assertTrue(approved.nimSnippet(grant.copy(destination = "other")).isEmpty())
        assertTrue(MemorySummaryBuilder.build(home = HomeExpression(input), nim = true).empty)
    }
}
