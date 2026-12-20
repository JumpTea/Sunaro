// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.CoreSettings
import io.sunaro.app.core.CoreSettingsRepository
import io.sunaro.app.core.brain.*
import io.sunaro.app.core.resetAccountUses
import io.sunaro.app.core.store.CoreJson
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VisionRoutingTest {
    @get:Rule val files = TemporaryFolder()
    private val api = BrainConfig(VisionTarget.DEEPSEEK, VisionTarget.FLASH)
    private val target = checkNotNull(VisionTarget.from(api))
    private val login = VisionTarget.account(Any())
    private val photo = ImageAttachment(base64Data = "eA==")
    private val user = ChatTurn(ChatRole.USER, "看颜色", listOf(photo))
    private val request = BrainRequest(
        listOf(ChatTurn(ChatRole.SYSTEM, "答一行"), user), BrainPurpose.LIVE_VISION, approvedVision = login
    )

    private class Provider(var selected: VisionTarget?) : BrainProvider {
        var calls = 0
        var ready = true
        override val mode = BrainMode.CLOUD
        override fun isReady() = ready
        override fun visionTarget() = selected
        override fun stream(request: BrainRequest) =
            flowOf(BrainChunk.Token("ok"), BrainChunk.Done).also { calls++ }
    }

    @Test fun accountNeverFallsThroughToApiAndLoginChangeInvalidatesConsent() = runBlocking {
        val account = Provider(login)
        val api = Provider(target)
        var enabled = false
        val router = BrainRouter(api, MimicBrain(), account) { enabled }
        assertFalse(router.visionTarget()!!.isAccount)
        assertTrue(router.complete(request).isFailure)
        enabled = true
        assertEquals("ok", router.complete(request).getOrThrow())
        assertTrue(router.complete(request.copy(approvedVision = target)).isFailure)
        account.ready = false
        assertNull(router.visionTarget())
        assertTrue(router.complete(request).isFailure)
        account.ready = true
        account.selected = VisionTarget.account(Any())
        assertTrue(router.complete(request).isFailure)
        enabled = false
        assertTrue(router.complete(request).isFailure)
        assertEquals(0, api.calls)
        assertEquals(1, account.calls)
        assertEquals("ok", router.complete(request.copy(approvedVision = target)).getOrThrow())
        assertEquals(1, api.calls)
    }

    @Test fun previewSwitchIsOffByDefaultAndClearedForNewLogin() {
        val original = CoreSettings()
        assertFalse(original.access.accountVision)
        val changed = original.copy(access = original.access.copy(accountVision = true))
        assertFalse(changed.resetAccountUses().access.accountVision)
        val store = JsonStore(files.root)
        val settings = CoreSettingsRepository(store)
        assertTrue(settings.update { changed })
        assertTrue(CoreSettingsRepository(store).current().access.accountVision)
        assertTrue(files.root.resolve("core_settings.json.tmp").mkdir())
        assertFalse(settings.update { original })
        assertTrue(settings.current().access.accountVision)
    }

    @Test fun accountPayloadUsesInlineJpegAndFastModeAndNeverLeaksOpenAiFields() {
        val data = CoreJson.parseToJsonElement(DeepSeekChat.messages(request)).jsonObject
        assertEquals("deepseek-flash", data["model"]?.jsonPrimitive?.content)
        assertEquals("disabled", data.getValue("thinking").jsonObject["type"]?.jsonPrimitive?.content)
        assertEquals("答一行", data["system"]?.jsonPrimitive?.content)
        val message = data.getValue("messages").jsonArray.single().jsonObject
        val blocks = message.getValue("content").jsonArray
        assertEquals(2, blocks.size)
        assertEquals("image", blocks.first().jsonObject.getValue("type").jsonPrimitive.content)
        val source = blocks.first().jsonObject.getValue("source").jsonObject
        assertEquals("base64", source.getValue("type").jsonPrimitive.content)
        assertEquals("image/jpeg", source.getValue("media_type").jsonPrimitive.content)
        assertEquals("eA==", source.getValue("data").jsonPrimitive.content)
        assertFalse("image_url" in data.toString())
        assertEquals("看颜色", blocks.last().jsonObject.getValue("text").jsonPrimitive.content)
    }

    @Test fun comparisonSendsOldThenCurrentToBothProtocolsAndRejectsUnexpectedShapes() {
        val images = listOf(photo, ImageAttachment(base64Data = "eQ=="))
        val pair = request.copy(turns = listOf(user.copy(images = images)), compareFrames = true)
        assertTrue(pair.validVisionTurn() && pair.eligibleForAccount())
        val account = CoreJson.parseToJsonElement(DeepSeekChat.messages(pair)).jsonObject
            .getValue("messages").jsonArray.single().jsonObject.getValue("content").jsonArray
        assertEquals(listOf("eA==", "eQ=="), account.take(2).map {
            it.jsonObject.getValue("source").jsonObject.getValue("data").jsonPrimitive.content
        })
        val apiPair = pair.copy(approvedVision = target)
        assertTrue(apiPair.validVisionTurn() && !apiPair.eligibleForAccount())
        val urls = CoreJson.parseToJsonElement(openAiPayload(apiPair, api)).jsonObject
            .getValue("messages").jsonArray.single().jsonObject.getValue("content").jsonArray
            .drop(1).map { it.jsonObject.getValue("image_url").jsonObject.getValue("url").jsonPrimitive.content }
        assertEquals(images.map { "data:image/jpeg;base64," + it.base64Data }, urls)
        assertFalse(pair.copy(purpose = BrainPurpose.GALLERY_INDEX).validVisionTurn())
        assertFalse(pair.copy(turns = listOf(user)).validVisionTurn())
        assertFalse(pair.copy(turns = listOf(user.copy(images = images + photo))).validVisionTurn())
    }

    @Test fun openAiFlashUsesOptimisedDetailOnlyForLive() {
        val live = request.copy(approvedVision = target)
        val payload = openAiPayload(live, api)
        assertTrue("data:image/jpeg;base64,eA==" in payload)
        assertTrue("\"detail\":\"low\"" in payload)
        assertTrue("\"thinking\"" in payload)
        assertFalse("\"detail\"" in openAiPayload(live.copy(purpose = BrainPurpose.GALLERY_AGENT), api))
        val thirdParty = BrainConfig("https://api.deepseek.com.example.invalid", "other")
        val custom = openAiPayload(live.copy(approvedVision = VisionTarget.from(thirdParty)), thirdParty)
        assertFalse("\"detail\"" in custom || "\"thinking\"" in custom)
        assertNull(VisionTarget.from(api.copy(model = "deepseek-v4-pro")))
    }

    @Test fun noVisualRequestWithWrongPurposeAccountOrAttachmentShape() {
        val pair = user.copy(images = listOf(photo, photo))
        for (bad in listOf(
            request.copy(turns = listOf(pair)), request.copy(turns = listOf(user, user)),
            request.copy(approvedVision = null), request.copy(homeText = true),
            request.copy(accountDream = true), request.copy(approvedVision = target),
            request.copy(purpose = BrainPurpose.MEMORY_DREAM),
            request.copy(turns = listOf(user.copy(role = ChatRole.ASSISTANT))),
            request.copy(turns = listOf(user.copy(images = listOf(photo.copy(mimeType = "text/plain")))))
        )) {
            assertFalse(bad.eligibleForAccount())
            assertTrue(runCatching { DeepSeekChat.messages(bad) }.isFailure)
        }
        assertTrue(request.copy(purpose = BrainPurpose.GALLERY_AGENT, turns = listOf(pair)).eligibleForAccount())
        assertTrue(request.copy(purpose = BrainPurpose.GALLERY_INDEX).eligibleForAccount())
    }
}
