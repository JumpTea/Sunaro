// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.hub

import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HubLimitsTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun expiresAfterADayWithoutPollingOrNewNotices() = runTest {
        with(HubHarness(this, folder.root)) {
            prepare(Scene.INBOX, Scene.CONTENT, Scene.FOLLOW)
            repeat(45) { notice("通知 " + it) }
            assertEquals(40, state.brief.total)
            tick(86_400_010L)
            assertEquals(0, state.brief.total)
        }
    }

    @Test fun mediaDismissalInvalidatesOneShotRequest() = runTest {
        with(HubHarness(this, folder.root)) {
            prepare(Scene.MEDIA)
            val request = hub.requestPlayback(Playback.RESUME)!!
            hub.cancelPlayback(request)
            assertFalse(hub.commitPlayback(request))
            assertTrue(device.mediaKeys.isEmpty())
        }
    }

    @Test fun pendingModelJudgementDoesNotLeakIntoIndependentLabels() = runTest {
        with(HubHarness(this, folder.root)) {
            prepare(Scene.INBOX, Scene.CONTENT, Scene.PRIORITY, Scene.LEARNING)
            hub.cloud(target)
            notice("请确认明天的行程")
            val waiting = state.brief.cards.single()
            assertFalse(waiting.canLabel)
            assertFalse(hub.feedback(waiting, true))
            tick(HubQueue.MERGE_MS)
            val final = state.brief.cards.single()
            assertTrue(final.canLabel)
            assertTrue(hub.feedback(final, true))
            assertEquals(listOf(Label(9, true)), state.config.priority.labels)
        }
    }
}
