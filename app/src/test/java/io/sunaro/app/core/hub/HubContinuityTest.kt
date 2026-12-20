// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.hub

import io.sunaro.app.core.bus.Signal
import io.sunaro.app.core.bus.Topics
import io.sunaro.app.core.digest.InfoItem
import io.sunaro.app.core.digest.InfoSourceKind
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HubContinuityTest {
    @get:Rule val folder = TemporaryFolder()

    private fun HubHarness.post(key: String, at: Long, text: String) {
        val row = InfoItem("notif:$key:$at", InfoSourceKind.NOTIFICATION,
            "org.example", "Example", "示例", text, at)
        items.add(row)
        hub.posted(row, null, text)
    }

    @Test fun supersedingAnInFlightTaskDoesNotDiscardOtherNoticesOrHardwareEvents() = runTest {
        with(HubHarness(this, folder.root)) {
            prepare(Scene.INBOX, Scene.CONTENT, Scene.PRIORITY, Scene.AUDIO)
            hub.cloud(target)
            audio(true)
            classify = { awaitCancellation() }
            notice("明天 14:00 会议", key = "one")
            tick(HubQueue.MERGE_MS)
            assertEquals(CloudPhase.RUNNING, state.phase)
            tick(3)
            post("one", now - 1, "改到明天 16:00")
            post("two", now, "请核对材料")
            hub.signal(Signal(Topics.HW_AUDIO_ROUTE, mapOf("connected" to 0.0),
                mapOf("kind" to "bt_audio"), now))
            tick(1)
            assertEquals(2, state.brief.total)
            assertEquals(listOf(0), device.applied)
            classify = { batch -> batch.map { Cue(Hint.TASK, 7) } }
            tick(HubQueue.MERGE_MS)
            assertEquals(listOf("改到明天 16:00", "请核对材料"), batches.last().map { it.body })
            assertEquals(2, state.used)
        }
    }

    @Test fun olderRevisionOfSameTopicCannotReopenOrReplaceNewerVersion() = runTest {
        with(HubHarness(this, folder.root)) {
            prepare(Scene.INBOX, Scene.CONTENT, Scene.FOLLOW)
            tick(100)
            notice("【讨论工作坊】已取消", at = now)
            notice("【讨论工作坊】明天 12:30 会议", at = now - 50)
            assertEquals(1, state.brief.total)
            assertEquals(UpdateKind.CANCELLED, state.brief.cards.single().changes.last().kind)
        }
    }

    @Test fun handledItemCannotBeUndoneOverAnUpdatedTopicOrAfterExpiration() = runTest {
        with(HubHarness(this, folder.root)) {
            prepare(Scene.INBOX, Scene.CONTENT, Scene.FOLLOW)
            notice("【工作例会】明天 14:00 开会")
            val token = state.brief.cards.single().token
            assertTrue(hub.handled(token))
            notice("【工作例会】改到明天 16:00")
            assertFalse(hub.undoHandled(token))
            val latest = state.brief.cards.single().token
            assertTrue(hub.handled(latest))
            tick(86_400_100L)
            assertNull(state.undoItem)
            assertFalse(hub.undoHandled(latest))
        }
    }

    @Test fun quietStateTimesOutEvenWhenTheSensorStopsSending() = runTest {
        with(HubHarness(this, folder.root)) {
            prepare(Scene.INBOX)
            notice("午后阅读")
            emit(Topics.HW_BATTERY, mapOf("level" to 19.0, "charging" to 0.0))
            assertEquals(1, state.brief.folded)
            tick(HubReflex.POWER_TTL + 1)
            assertEquals(0, state.brief.folded)
        }
    }

    @Test fun unrelatedRefreshDoesNotAuthorizeAnExpiredPreviewOrPersistIt() = runTest {
        with(HubHarness(this, folder.root)) {
            prepare(Scene.INBOX, Scene.CONTENT, Scene.FOLLOW)
            notice("后天 19:00 会议")
            val old = hub.detail(state.brief.cards.single().token)!!
            now += 86_400_001
            assertFalse(hub.confirmCalendar(old))
            assertTrue(drafts.isEmpty())
            assertNull(hub.detail(old.token))
            assertTrue(hub.savedTasks().isEmpty())
        }
    }

    @Test fun repostingHistoryNeverUsesItsNewEnvelopeAsTheConsentTimestamp() = runTest {
        with(HubHarness(this, folder.root)) {
            prepare(Scene.INBOX, Scene.CONTENT, Scene.PRIORITY)
            tick(50)
            val old = now
            tick(40)
            hub.cloud(target)
            hub.configure(Scene.FOLLOW, true)
            tick(50)
            fun send(age: Long, body: String) {
                val row = InfoItem("notif:msg${items.size}:$now", InfoSourceKind.NOTIFICATION,
                    "org.example", "Example", "示例", body, now)
                items.add(row)
                hub.posted(row, null, body, age)
                tick(1)
            }
            send(old - 100, "授权前的会议")
            send(old, "本机授权后云端授权前的会议")
            send(now + 5000, "未来的时间")
            send(now, "明天开会")
            tick(HubQueue.MERGE_MS)
            assertEquals(2, state.brief.total)
            assertEquals(1, state.brief.cards.count { it.changes.isNotEmpty() })
            assertEquals("明天开会", batches.single().single().body)
        }
    }

    @Test fun oldDialogDismissalNeverConsumesTheReopenedDialog() = runTest {
        with(HubHarness(this, folder.root)) {
            prepare(Scene.INBOX, Scene.CONTENT)
            notice("明天 14:00 会议")
            val token = state.brief.cards.single().token
            val stale = hub.detail(token)!!
            val fresh = hub.detail(token)!!
            hub.dismissDetail(stale)
            assertFalse(hub.confirmCalendar(stale))
            assertTrue(hub.confirmCalendar(fresh))
            assertEquals(1, drafts.size)
        }
    }

    @Test fun revokedAndRegrantedServiceNeverReceivesThePreviousBatchAgain() = runTest {
        with(HubHarness(this, folder.root)) {
            prepare(Scene.INBOX, Scene.CONTENT, Scene.PRIORITY)
            hub.cloud(target)
            val release = kotlinx.coroutines.CompletableDeferred<Unit>()
            classify = {
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { release.await() }
                listOf(Cue(Hint.TASK, 9))
            }
            notice("此前的消息")
            tick(HubQueue.MERGE_MS)
            hub.cloud(null)
            tick(1)
            hub.cloud(target)
            release.complete(Unit)
            tick(5)
            assertEquals(Basis.LOCAL, state.brief.cards.single().basis)
            classify = { listOf(Cue(Hint.TASK, 8)) }
            notice("新的消息")
            tick(HubQueue.MERGE_MS)
            assertEquals(2, batches.size)
            assertEquals("新的消息", batches.last().single().body)
            assertEquals(1, state.brief.cards.count { it.basis == Basis.MODEL })
        }
    }

    @Test fun expiredVolumeAndCompetingRulesKeepTheMediaSilent() = runTest {
        with(HubHarness(this, folder.root)) {
            prepare(Scene.AUDIO)
            audio(true); audio(false)
            val first = state.config.muted!!
            tick(AudioUndo.RESTORE_WINDOW + 1)
            assertNull(state.config.muted)
            assertFalse(hub.restore(first))
            device.media = device.media.copy(level = 5)
            audio(true); audio(false)
            device.conflict = true
            assertFalse(hub.restore(state.config.muted!!))
            assertEquals(listOf(0, 0), device.applied)
        }
    }

    @Test fun foldedNoticesAreAvailableForManualReviewWithoutChangingTheDecision() = runTest {
        with(HubHarness(this, folder.root)) {
            prepare(Scene.INBOX, Scene.CONTENT, Scene.PRIORITY)
            sense(down = true)
            notice("周末见")
            notice("明天 18:30 开会")
            val card = state.brief.deferred.single()
            assertEquals("周末见", hub.detail(card.token)?.body)
            assertTrue(hub.handled(card.token))
            assertEquals(0, state.brief.folded)
            assertTrue(hub.undoHandled(card.token))
            assertEquals(Quiet.FACE_DOWN, state.brief.quiet)
            assertEquals(1, state.brief.folded)
            assertTrue(state.brief.cards.single().priority)
        }
    }

    @Test fun cancelledTaskCannotBePromotedByALateModelTag() = runTest {
        with(HubHarness(this, folder.root)) {
            prepare(Scene.INBOX, Scene.CONTENT, Scene.FOLLOW, Scene.PRIORITY)
            hub.cloud(target)
            notice("工作会议已取消")
            tick(HubQueue.MERGE_MS)
            val card = state.brief.cards.single()
            assertFalse(card.priority)
            assertEquals(Hint.CANCELLED, card.cue.hint)
            assertFalse(card.canLabel)
        }
    }
}
