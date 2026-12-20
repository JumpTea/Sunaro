// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.gallery.*
import io.sunaro.app.core.vision.VisualSignature
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.LocalDate

class GalleryLocalTest {
    @get:Rule val files = TemporaryFolder()
    private fun fixture(test: GalleryHarness.() -> Unit) = GalleryHarness(files.root).use(test)

    @Test fun localSearchAndNoResultsNeverMakeARequestOrIncludeHiddenEntries() = fixture {
        items.value = listOf(item(1, "Ocean.jpg"), item(2, "screenshot_demo.png"), item(3, "Clip", kind = MediaKind.VIDEO))
        select(1)
        agent.ask("帮我筛选出相册里的视频")
        assertEquals(setOf(3L), agent.filter.value.aiMatchedIds)
        agent.ask("找一下海边")
        assertEquals(emptySet<Long>(), agent.filter.value.aiMatchedIds)
        agent.ask("搜索今天的截屏")
        assertEquals(setOf(2L), agent.filter.value.aiMatchedIds)
        agent.ask("帮我找一下最近拍的照片")
        assertEquals(setOf(1L, 2L), agent.filter.value.aiMatchedIds)
        assertTrue(requests.isEmpty() && encoded.isEmpty() && hashed.isEmpty() && snippets().isEmpty())
        assertEquals("grid", engine.lines.value.first { it.text.contains("帮我筛选") }.tags["galleryView"])
        agent.clearSelection()
        agent.ask("你能做什么")
        assertEquals("chat", engine.lines.value.last { "galleryView" in it.tags }.tags["galleryView"])
    }

    @Test fun ordinaryQuantifiersDoNotHideMatchingPhotosAndPlaceNamesRemainIntact() = fixture {
        items.value = listOf(item(1, "颐和园.jpg"), item(2, "颐园.jpg"), item(3, "海边.mp4", kind = MediaKind.VIDEO))
        agent.ask("帮我找一张颐和园的照片")
        assertEquals(setOf(1L), agent.filter.value.aiMatchedIds)
        agent.ask("找一段海边的视频")
        assertEquals(setOf(3L), agent.filter.value.aiMatchedIds)
        assertTrue(requests.isEmpty())
    }

    @Test fun localCalendarUsesLocalMidnightAndWeekAcrossDstChange() = fixture {
        fun day(day: Int) = LocalDate.of(2026, 3, day).atStartOfDay(clock.zone).toEpochSecond()
        items.value = listOf(item(1, date = day(9)), item(2, date = day(9) - 1), item(3, date = day(8)),
            item(4, date = day(2)), item(5, date = day(2) - 1), item(6, date = day(1) - 1))
        agent.ask("找昨天的照片")
        assertEquals(setOf(2L, 3L), agent.filter.value.aiMatchedIds)
        agent.ask("上周的照片")
        assertEquals(setOf(2L, 3L, 4L), agent.filter.value.aiMatchedIds)
        agent.ask("上个月的照片")
        assertEquals(setOf(6L), agent.filter.value.aiMatchedIds)
        agent.ask("找近七天照片")
        assertEquals(setOf(1L, 2L, 3L), agent.filter.value.aiMatchedIds)
        assertTrue(requests.isEmpty() && encoded.isEmpty())
    }

    @Test fun duplicateScanSkipsMissingAndVideoReportsGroupsLocally() = fixture {
        items.value = listOf(item(1), item(2), item(3), item(4), item(5, kind = MediaKind.VIDEO))
        unreadable = 3
        agent.ask("筛相似连拍")
        assertEquals(listOf(1L, 2L, 3L, 4L), hashed)
        val result = summaries.single().result
        assertEquals(3, result.checked)
        assertEquals(1, result.skipped)
        assertEquals(listOf(listOf(2L, 4L)), agent.filter.value.clusters)
        assertEquals(setOf(2L, 4L), result.localMatchedIds)
        items.value = items.value.take(2)
        agent.ask("本机查重")
        assertEquals(emptySet<Long>(), agent.filter.value.aiMatchedIds)
        assertTrue(requests.isEmpty() && encoded.isEmpty() && snippets().isEmpty())
    }

    @Test fun scanBoundAndLowDetailColoursPreventFalseClusters() = fixture {
        val red = VisualSignature.sample { _, _ -> 0xffff0000.toInt() }
        val blue = VisualSignature.sample { _, _ -> 0xff0000ff.toInt() }
        val redJpeg = VisualSignature.sample { x, _ -> 0xfffc0202.toInt() + x }
        assertFalse(red.similarTo(blue, burst = true))
        assertTrue(red.similarTo(redJpeg, burst = false))
        val bands = VisualSignature.sample { _, y -> if (y < 5) 0x111111 else 0xDDDDDD }
        val bandsInverse = VisualSignature.sample { _, y -> if (y >= 5) 0x111111 else 0xDDDDDD }
        assertFalse(bands.similarTo(bandsInverse, burst = true))
        items.value = (1L..120L).map { item(it) }
        agent.ask("找重复")
        assertEquals(80, hashed.size)
        assertEquals(80L, hashed.last())
    }

    @Test fun indexUsesOnePromptPerApprovedItemAndNeverReadsLongTermPreferences() = fixture {
        memory.editFact(null, "我喜欢胶片")
        select(1, 2)
        agent.requestIndex()
        val first = checkNotNull(agent.review.value)
        assertNull(first.preferences)
        agent.confirm(first, share = true)
        assertTrue(requests.isEmpty())
        agent.requestIndex()
        response = """{"caption":"色块","tags":["海边","海边","  "]}"""
        agent.confirm(checkNotNull(agent.review.value))
        assertEquals(GalleryNotice.INDEX_COMPLETE, agent.notice.value)
        assertEquals(2, agent.indexing.value.completed)
        assertEquals(listOf(1L to true, 2L to true), encoded)
        assertEquals(2, requests.size)
        requests.forEach { req ->
            assertEquals(1, req.turns.flatMap { it.images }.size)
            assertFalse(req.turns.any { "胶片" in it.content || "hidden" in it.content || "secretBucket" in it.content })
        }
        assertTrue(snippets().isEmpty())
        agent.requestIndex()
        assertEquals(GalleryNotice.INDEX_CURRENT, agent.notice.value)
        agent.clearSelection()
        items.value = listOf(item(2))
        agent.ask("海边")
        assertEquals(setOf(2L), agent.filter.value.aiMatchedIds)
        val stored = GalleryIndexStore(store).index.value
        assertEquals(listOf("海边"), stored.current(item(2))?.tags)
        assertNotNull(stored.current(item(1)))
        assertNull(stored.current(item(1).copy(sizeBytes = 88)))
        assertNull(stored.current(item(1).copy(dateModifiedSec = 100)))
        assertNull(stored.current(item(1).copy(kind = MediaKind.VIDEO)))
        assertNull(MediaVisionIndex(mapOf(1L to MediaVisionEntry(1L, "旧"))).current(item(1)))
        items.value = listOf(item(2).copy(sizeBytes = 111))
        agent.ask("海边")
        assertTrue(agent.filter.value.aiMatchedIds!!.isEmpty())
    }

    @Test fun indexStopsOnFirstIncompleteResultAndOnlyRetriesByExplicitAction() = fixture {
        select(1, 2)
        for (body in listOf("not json", """{"caption":"  "}""", """{"caption":"有效"}""")) {
            response = body
            done = "有效" !in body
            agent.requestIndex()
            agent.confirm(checkNotNull(agent.review.value))
            assertEquals(GalleryNotice.INDEX_FAILED, agent.notice.value)
            assertTrue(index.index.value.entries.isEmpty())
            assertFalse(agent.working.value)
        }
        assertEquals(3, requests.size)
        done = true
        unreadable = 2
        agent.requestIndex()
        agent.confirm(checkNotNull(agent.review.value))
        assertEquals(GalleryNotice.READ_FAILED, agent.notice.value)
        assertEquals(1, agent.indexing.value.completed)
        agent.requestIndex()
        assertEquals(listOf(item(2)), agent.review.value?.items)
    }

    @Test fun cancellationDuringIndexStopsRemainingImages() = fixture {
        select(1, 2)
        replyGate = CompletableDeferred()
        response = """{"caption":"有效"}"""
        agent.requestIndex()
        agent.confirm(checkNotNull(agent.review.value))
        agent.stop()
        replyGate!!.complete(Unit)
        assertEquals(1, requests.size)
        assertEquals(GalleryNotice.INDEX_STOPPED, agent.notice.value)
        assertTrue(index.index.value.entries.isEmpty())
    }

    @Test fun failedWriteDoesNotPretendIndexIsCurrent() = fixture {
        val file = store.fileFor("gallery_vision_index")
        assertTrue(file.mkdir())
        file.resolve("fixture").writeText("test")
        response = """{"caption":"有效"}"""
        select(1)
        agent.requestIndex()
        agent.confirm(checkNotNull(agent.review.value))
        assertEquals(GalleryNotice.WRITE_FAILED, agent.notice.value)
        assertTrue(index.index.value.entries.isEmpty())
    }
}
