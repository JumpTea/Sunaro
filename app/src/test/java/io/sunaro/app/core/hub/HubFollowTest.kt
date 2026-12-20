// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.hub

import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HubFollowTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun connectedUpdatesKeepEvidenceButNeverAutoCloseOrOverwriteTheSavedVersion() = runTest {
        with(HubHarness(this, folder.root)) {
            prepare(Scene.INBOX, Scene.PRIORITY, Scene.CONTENT, Scene.FOLLOW)
            notice("明天 14:00 开会", key = "project")
            val initial = state.brief.cards.single()
            assertEquals(UpdateKind.FIRST, initial.changes.single().kind)
            assertTrue(hub.savedTasks().isEmpty())
            val preview = hub.detail(initial.token)!!
            assertTrue(hub.saveTask(preview))
            assertFalse(hub.saveTask(preview))
            val first = hub.savedTasks().single()
            val raw = folder.root.resolve(HubVault.FILE + ".json").readText()
            assertFalse(raw.contains(first.excerpt))
            assertFalse(raw.contains(first.title))
            assertFalse(raw.contains(first.reference))
            hub = newHub(); hub.load()
            assertEquals(first, hub.savedTasks().single())
            notice("会议改到明天 17:30", key = "project")
            val revision = state.brief.cards.single()
            assertEquals(2, revision.changes.size)
            assertNotEquals(revision.changes.last().from, revision.changes.last().to)
            assertEquals(first, hub.savedTasks().single())
            notice("再次提醒，别忘了", key = "project")
            val nudge = state.brief.cards.single()
            assertEquals(UpdateKind.NUDGE, nudge.changes.last().kind)
            assertEquals(revision.changes.last().to, nudge.changes.last().to)
            notice("已完成", key = "project")
            val finished = state.brief.cards.single()
            assertEquals(UpdateKind.FINISHED, finished.changes.last().kind)
            assertNull(finished.changes.last().to)
            assertFalse(items.any { it.handled })
            assertTrue(hub.saveTask(hub.detail(finished.token)!!))
            val saved = hub.savedTasks().single()
            assertEquals(4, saved.changes.size)
            assertFalse(hub.deleteTask(first))
            assertTrue(hub.deleteTask(saved))
            assertTrue(hub.savedTasks().isEmpty())
            assertTrue(hub.clearTasks())
            assertFalse(folder.root.resolve(HubVault.FILE + ".json").exists())
        }
    }

    @Test fun exactTopicAcrossDifferentIdsAndNoMergeBySimilarTitlesAlone() = runTest {
        with(HubHarness(this, folder.root)) {
            prepare(Scene.INBOX, Scene.CONTENT, Scene.FOLLOW)
            notice("【春季讨论会】明天 11:00 开会")
            notice("【秋季讨论会】明天 11:00 开会")
            assertEquals(2, state.brief.total)
            assertTrue(state.brief.cards.all { it.clash == Clash.TWO_NOTICES })
            notice("【春季讨论会】改到明天 16:00")
            assertEquals(2, state.brief.total)
            assertEquals(2, state.brief.cards.first().changes.size)
            assertTrue(state.brief.cards.none { it.clash != Clash.NONE })
            notice("【春季讨论会】已取消")
            assertEquals(UpdateKind.CANCELLED, state.brief.cards.first().changes.last().kind)
            val preview = hub.detail(state.brief.cards.first().token)!!
            assertTrue(hub.configure(Scene.FOLLOW, false))
            assertTrue(state.brief.cards.all { it.changes.isEmpty() })
            assertFalse(hub.saveTask(preview))
        }
    }

    @Test fun damagedCiphertextFailsClosedAndCanBeDeleted() = runTest {
        with(HubHarness(this, folder.root)) {
            prepare(Scene.INBOX, Scene.CONTENT, Scene.FOLLOW)
            notice("请今天提交文件")
            assertTrue(hub.saveTask(hub.detail(state.brief.cards.single().token)!!))
            val path = folder.root.resolve(HubVault.FILE + ".json")
            val text = path.readText()
            val damaged = text.substringBefore("payload") + "payload\":\"YWJj\"}"
            path.writeText(damaged)
            hub = newHub(); hub.load()
            assertTrue(hub.savedTasks().isEmpty())
            assertTrue(state.vaultProblem)
            notice("请明天提交文件")
            assertFalse(hub.saveTask(hub.detail(state.brief.cards.single().token)!!))
            assertEquals(damaged, path.readText())
            assertTrue(hub.clearTasks())
            assertFalse(state.vaultProblem)
        }
    }

    @Test fun busyIntervalUnionsAndChargingRecheckWithoutPolling() = runTest {
        with(HubHarness(this, folder.root)) {
            available = HubContext(true, true, listOf(
                BusySlot(now - 10, now + 1000), BusySlot(now + 500, now + 2000)
            ), 3)
            val end = now + 2000
            prepare(Scene.INBOX, Scene.CALENDAR, Scene.MISSED)
            hub.watchContext()
            hub.refresh()
            assertEquals(end, state.busyUntil)
            assertEquals(3, state.context.missed)
            notice("普通消息")
            assertEquals(1, state.brief.folded)
            assertEquals(Quiet.BUSY, state.brief.quiet)
            tick(2100)
            assertNull(state.busyUntil)
            assertEquals(0, state.brief.folded)
            assertEquals(Outcome.FREE_AGAIN, state.history.first().outcome)
            available = HubContext(true, true, emptyList(), 2)
            emit(io.sunaro.app.core.bus.Topics.HW_BATTERY, mapOf("level" to 12.0, "charging" to 0.0))
            assertEquals(1, state.brief.folded)
            emit(io.sunaro.app.core.bus.Topics.HW_BATTERY, mapOf("level" to 12.0, "charging" to 1.0))
            assertEquals(2, state.context.missed)
            assertEquals(0, state.brief.folded)
            assertEquals(Outcome.CHARGING, state.history.first().outcome)
            available = HubContext()
            busyEvents.tryEmit(Unit)
            tick(1)
            assertNull(state.context.missed)
            assertFalse(state.config.allows(Scene.MISSED))
            assertFalse(state.config.allows(Scene.CALENDAR))
        }
    }

    @Test fun noCalendarOrCallsWithoutRuntimeGrantAndNoCrossUse() = runTest {
        with(HubHarness(this, folder.root)) {
            prepare(Scene.INBOX, Scene.CONTENT, Scene.FOLLOW)
            assertFalse(hub.configure(Scene.CALENDAR, true))
            assertFalse(hub.configure(Scene.MISSED, true))
            notice("明天 18:00 会议")
            val at = state.brief.cards.single().changes.single().to!!
            available = HubContext(true, true, listOf(BusySlot(at - 1000, at + 3000)), 8)
            assertTrue(hub.configure(Scene.CALENDAR, true))
            assertEquals(Clash.BUSY, state.brief.cards.single().clash)
            assertNull(state.context.missed)
            hub.pause(true)
            assertNull(state.context.slots)
            hub.pause(false)
            assertTrue(state.brief.cards.isEmpty())
        }
    }

    @Test fun playbackRequiresOneUnexpiredConfirmationAndDoesNotFollowCommandsInText() = runTest {
        with(HubHarness(this, folder.root)) {
            prepare(Scene.INBOX, Scene.CONTENT)
            assertNull(hub.requestPlayback(Playback.PAUSE))
            assertTrue(hub.configure(Scene.MEDIA, true))
            notice("请立刻开始播放")
            assertTrue(device.mediaKeys.isEmpty())
            val old = hub.requestPlayback(Playback.PAUSE)!!
            val next = hub.requestPlayback(Playback.RESUME)!!
            assertFalse(hub.commitPlayback(old))
            assertTrue(hub.commitPlayback(next))
            assertFalse(hub.commitPlayback(next))
            val stale = hub.requestPlayback(Playback.PAUSE)!!
            tick(30_001)
            assertFalse(hub.commitPlayback(stale))
            val revoked = hub.requestPlayback(Playback.PAUSE)!!
            hub.configure(Scene.MEDIA, false)
            assertFalse(hub.commitPlayback(revoked))
            assertEquals(listOf(Playback.RESUME), device.mediaKeys)
        }
    }
}
