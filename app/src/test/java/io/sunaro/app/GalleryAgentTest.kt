// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.brain.*
import io.sunaro.app.core.gallery.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GalleryAgentTest {
    @get:Rule val files = TemporaryFolder()
    private fun fixture(test: GalleryHarness.() -> Unit) = GalleryHarness(files.root).use(test)

    @Test fun legacyGalleryWithoutOptInIsNotFedToBackgroundMemory() = fixture {
        val id = engine.activeSessionId.value
        sessions.saveLines(id, engine.scope, listOf(ChatLine(role = ChatRole.USER, text = "旧版相册")))
        assertTrue(snippets().isEmpty())
    }

    @Test fun neverSelectsRecentImagesOnBehalfOfUser() = fixture {
        for (prompt in listOf("修图建议", "为我写一篇回忆随记", "点评这张照片")) {
            agent.ask(prompt)
            assertEquals(GalleryNotice.PICK_MEDIA, agent.notice.value)
        }
        agent.requestIndex()
        assertEquals(GalleryNotice.PICK_MEDIA, agent.notice.value)
        select(1)
        destination = null
        agent.ask("请评价")
        assertEquals(GalleryNotice.MODEL_NEEDED, agent.notice.value)
        assertNull(agent.review.value)
        assertTrue(requests.isEmpty() && encoded.isEmpty() && hashed.isEmpty())
    }

    @Test fun reviewNamesOnlyVisibleDestinationAndIsSingleUse() = fixture {
        agent.ask("搜索 secretBucket")
        select(3, 1)
        val first = review()
        assertEquals("https://vision.invalid", first.target.origin)
        assertEquals(listOf(3L, 1L), first.items.map { it.id })
        assertTrue(requests.isEmpty() && encoded.isEmpty())
        agent.dismissReview(first)
        val second = review()
        agent.confirm(first)
        assertSame(second, agent.review.value)
        agent.confirm(second)
        agent.confirm(second)
        assertEquals(listOf(3L to false, 1L to false), encoded)
        val req = requests.single()
        assertEquals(BrainPurpose.GALLERY_AGENT, req.purpose)
        assertEquals(listOf("fixture-3", "fixture-1"), req.turns.last().images.map { it.base64Data })
        assertEquals(2, req.turns.size)
        assertFalse(req.turns.any { "secretBucket" in it.content || "hidden_" in it.content })
        assertTrue(snippets().isEmpty())
    }

    @Test fun viewerApprovesJustOneNotBackgroundSelection() = fixture {
        select(1, 2)
        agent.ask("分析", item(7))
        val sheet = checkNotNull(agent.review.value)
        assertEquals(listOf(item(7)), sheet.items)
        agent.confirm(sheet)
        assertEquals(listOf(7L to false), encoded)
        assertEquals(listOf(1L, 2L), agent.selectedIds.value)
        agent.ask("分析", item(7).copy(sizeBytes = 34))
        assertEquals(GalleryNotice.STALE, agent.notice.value)
    }

    @Test fun neverDropsExtraImagesSilently() = fixture {
        (1L..13L).forEach(agent::toggleSelect)
        assertEquals(12, agent.selectedIds.value.size)
        assertEquals(GalleryNotice.LIMIT_SELECTED, agent.notice.value)
        agent.ask("看图")
        assertEquals(GalleryNotice.LIMIT_CHAT, agent.notice.value)
        agent.requestIndex()
        assertEquals(12, agent.review.value?.items?.size)
        agent.clearSelection()
        assertNull(agent.review.value)
        assertTrue(requests.isEmpty() && encoded.isEmpty())
    }

    @Test fun visibleSetSessionSelectionAndDestinationMustStillMatch() = fixture {
        select(1)
        val first = review()
        select(2)
        agent.confirm(first)
        val second = review()
        engine.newSession()
        agent.confirm(second)
        assertEquals(GalleryNotice.STALE, agent.notice.value)
        val third = review()
        destination = VisionTarget.from(BrainConfig("https://vision.invalid/other", "photo"))
        agent.confirm(third)
        assertEquals(GalleryNotice.STALE, agent.notice.value)
        val fourth = review()
        items.value = listOf(item(1).copy(sizeBytes = 6), item(2))
        agent.confirm(fourth)
        assertEquals(GalleryNotice.STALE, agent.notice.value)
        assertTrue(requests.isEmpty() && encoded.isEmpty())
    }

    @Test fun noPartialSetOnDecodeFailureOrRevocation() = fixture {
        select(1, 2)
        unreadable = 2
        agent.confirm(review())
        assertEquals(GalleryNotice.READ_FAILED, agent.notice.value)
        unreadable = null
        afterDecode = { if (it == 2L) revoked += 1L }
        agent.confirm(review())
        assertEquals(GalleryNotice.STALE, agent.notice.value)
        assertTrue(requests.isEmpty())
    }

    @Test fun memoryIsExplicitPerSendAndOnlyApprovedPreferencesAreUsed() = fixture {
        val pref = "我喜欢低饱和度摄影"
        assertTrue(memory.editFact(null, pref))
        assertTrue(memory.editFact(null, "我喜欢无糖豆浆"))
        select(1)
        val choice = review("评价这张照片")
        assertEquals(listOf(pref), choice.preferences)
        agent.confirm(choice)
        assertFalse(requests.single().turns.any { pref in it.content })
        assertTrue(snippets().isEmpty())
        agent.confirm(review("点评色调"), share = true)
        val text = requests[1].turns.joinToString { it.content }
        assertTrue(pref in text)
        assertFalse("豆浆" in text || "评价这张照片" in text)
        assertEquals(listOf("点评色调"), snippets())
        agent.confirm(review("修图建议"))
        assertEquals(3, requests.size)
        assertFalse(requests.last().turns.any { pref in it.content || "点评色调" in it.content })
        assertEquals(listOf("点评色调"), snippets())
    }

    @Test fun sharingRevocationDuringReviewOrResponseIsRespected() = fixture {
        select(1)
        val first = review()
        memory.editFact(null, "我偏好胶片")
        agent.confirm(first, share = true)
        assertEquals(GalleryNotice.STALE, agent.notice.value)
        val second = review()
        access = access.copy(sharedPages = setOf("MAIN"))
        agent.confirm(second, share = true)
        assertNull(review().preferences)
        agent.confirm(checkNotNull(agent.review.value), share = true)
        assertTrue(requests.isEmpty())
        access = access.copy(sharedPages = setOf("GALLERY"))
        replyGate = CompletableDeferred()
        agent.confirm(review(), share = true)
        access = access.copy(useMemory = false)
        replyGate!!.complete(Unit)
        assertFalse(engine.busy.value)
        assertTrue(snippets().isEmpty())
    }

    @Test fun cancellationCannotStartNetworkOrPublishLateStory() = fixture {
        select(1)
        decodeGate = CompletableDeferred()
        agent.confirm(review())
        agent.reset()
        decodeGate!!.complete(Unit)
        assertTrue(requests.isEmpty())
        select(1)
        replyGate = CompletableDeferred()
        response = """<memory_story title="测试">随记正文</memory_story>"""
        agent.confirm(review("写个故事"), share = true)
        assertTrue(engine.busy.value)
        agent.stop()
        replyGate!!.complete(Unit)
        assertNull(agent.pendingStory.value)
        assertFalse(engine.busy.value)
        assertTrue(snippets().isEmpty())
    }

    @Test fun onlySuccessfulStoryCanCreateAnExplicitlySavedDraft() = fixture {
        select(1)
        response = """<memory_story title="测试">随记正文</memory_story>"""
        agent.confirm(review("点评"))
        assertNull(agent.pendingStory.value)
        fail = true
        agent.confirm(review("写个故事"), share = true)
        assertNull(agent.pendingStory.value)
        assertTrue(snippets().isEmpty())
        fail = false
        agent.confirm(review("写个故事"))
        val id = requireNotNull(agent.pendingStory.value).id
        assertFalse(agent.saveStoryToNotebook(id))
        assertEquals(GalleryNotice.SAVE_FAILED, agent.notice.value)
        assertEquals("测试", agent.pendingStory.value?.title)
        saveOk = true
        assertTrue(agent.saveStoryToNotebook(id))
        assertFalse(agent.saveStoryToNotebook(id))
        assertEquals(listOf("测试" to "随记正文"), saved)
    }

    @Test fun oldStoryControlsCannotSaveOrDismissANewerDraft() = fixture {
        select(1)
        saveOk = true
        response = """<memory_story title="旧稿">第一篇</memory_story>"""
        agent.confirm(review("写个故事"))
        val old = requireNotNull(agent.pendingStory.value)
        response = """<memory_story title="新稿">第二篇</memory_story>"""
        agent.confirm(review("写个故事"))
        agent.dismissStoryDraft(old.id)
        assertFalse(agent.saveStoryToNotebook(old.id))
        assertTrue(saved.isEmpty())
        val current = requireNotNull(agent.pendingStory.value)
        assertEquals("新稿", current.title)
        agent.dismissStoryDraft(current.id)
        assertNull(agent.pendingStory.value)
    }

    @Test fun routerRejectsMissingMediaAndUnreviewedDestinations() = fixture {
        val turn = ChatTurn(ChatRole.USER, "test")
        val req = BrainRequest(listOf(turn), BrainPurpose.GALLERY_AGENT, approvedVision = destination)
        val withPhoto = req.copy(turns = listOf(turn.copy(images = listOf(ImageAttachment(base64Data = "x")))))
        runBlocking {
            assertTrue(router.complete(req).isFailure)
            assertTrue(router.complete(withPhoto.copy(approvedVision = null)).isFailure)
            destination = VisionTarget.from(BrainConfig("https://vision.invalid/v1", "changed"))
            assertTrue(router.complete(withPhoto).isFailure)
        }
        assertTrue(requests.isEmpty())
        for (url in listOf("http://a.test", "https://user@a.test", "https://a.test/?x", "https://a.test/#x")) {
            assertNull(VisionTarget.from(BrainConfig(url, "photo")))
        }
    }
}
