// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.hub

import io.sunaro.app.core.digest.InfoItem
import io.sunaro.app.core.digest.InfoSourceKind
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Instant
import java.time.ZoneId

class HubDetailsTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun userMustConfirmAnExactPreviewOnlyOnce() = runTest {
        with(HubHarness(this, folder.root)) {
            prepare(Scene.INBOX, Scene.CONTENT)
            notice("请在明天 18:00 提交报告")
            val token = state.brief.cards.single().token
            val preview = hub.detail(token)!!
            assertNotNull(preview.draft)
            assertTrue(drafts.isEmpty())
            assertFalse(hub.confirmCalendar(preview.copy()))
            assertTrue(hub.confirmCalendar(preview))
            assertFalse(hub.confirmCalendar(preview))
            assertEquals(1, drafts.size)
            val cancelled = hub.detail(token)!!
            hub.dismissDetail(cancelled)
            assertFalse(hub.confirmCalendar(cancelled))
            val expired = hub.detail(token)!!
            now += 2 * 86_400_000
            assertFalse(hub.confirmCalendar(expired))
            assertEquals(1, drafts.size)
        }
    }

    @Test fun updatePauseAndOsRevocationInvalidateDraft() = runTest {
        with(HubHarness(this, folder.root)) {
            prepare(Scene.INBOX, Scene.CONTENT)
            notice("明天 18:00 开会", key = "same")
            val first = hub.detail(state.brief.cards.single().token)!!
            notice("改到后天 10:00", key = "same")
            assertFalse(hub.confirmCalendar(first))
            val second = hub.detail(state.brief.cards.single().token)!!
            access = false
            assertFalse(hub.confirmCalendar(second))
            access = true
            val third = hub.detail(state.brief.cards.single().token)!!
            hub.pause(true)
            assertFalse(hub.confirmCalendar(third))
            assertTrue(drafts.isEmpty())
        }
    }

    @Test fun markingAndUndoTouchOnlyThatRowAndNeverResubmitCloud() = runTest {
        with(HubHarness(this, folder.root)) {
            prepare(Scene.INBOX, Scene.CONTENT)
            hub.cloud(target)
            notice("周末看书")
            notice("请明天 12:30 回复")
            val token = state.brief.cards.first().token
            writable = false
            assertFalse(hub.handled(token))
            assertNull(state.undoItem)
            writable = true
            assertTrue(hub.handled(token))
            assertEquals(1, items.count { it.handled })
            assertEquals(1, state.brief.total)
            assertFalse(hub.undoHandled(token + 1))
            assertTrue(hub.undoHandled(token))
            assertEquals(0, items.count { it.handled })
            assertFalse(hub.undoHandled(token))
            tick(HubQueue.MERGE_MS)
            assertEquals("周末看书", batches.single().single().body)
            hub.handled(token)
            items.clear()
            assertFalse(hub.undoHandled(token))
        }
    }

    @Test fun calendarRequiresOneClearLocalFutureTime() {
        val now = Instant.parse("2026-12-16T12:00:00Z").toEpochMilli()
        fun parse(text: String) = DraftParser.parse(
            InfoItem("i", InfoSourceKind.NOTIFICATION, "sample", "sample", "评审", text, now), now, ZoneId.of("UTC")
        )
        assertEquals(Instant.parse("2026-12-17T18:30:00Z").toEpochMilli(), parse("明天 18:30 会议")?.start)
        assertEquals(Instant.parse("2026-12-24T11:00:00Z").toEpochMilli(), parse("12月24日 11:00 开会")?.start)
        listOf("今天 09:00", "明天", "下午 18:00", "明天 12:00 至 16:00", "明天 13:00 已取消",
            "今天改到明天 16:00", "明天 16:00 UTC", "明天 14:20 验证码", "2月31日 19:00",
            "明天 15:30 开会吗？", "明天 48:61 会议").forEach { assertNull(it, parse(it)) }
    }

    @Test fun offlineDemoUsesSamePlannerAndSelector() {
        val down = replayHubDemo(true, false)
        assertEquals(1, down.visible)
        assertEquals(2, down.folded)
        assertTrue(down.review!!.passed)
        val drifted = replayHubDemo(false, true)
        assertEquals(3, drifted.visible)
        assertFalse(drifted.review!!.passed)
    }
}
