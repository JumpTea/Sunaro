// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.live

import io.sunaro.app.core.live.LiveCommand.*
import org.junit.Assert.*
import org.junit.Test

class LiveOverlaySessionTest {
    private val events = mutableListOf<Pair<String, LiveCommand>>()
    private val frames = mutableListOf<Pair<String, ByteArray>>()
    private val attachments = mutableListOf<Pair<String, ByteArray>>()
    private var releases = 0
    private var stops = 0
    private val live = LiveOverlaySession(
        onCommand = { id, action -> events += id to action },
        onFrame = { id, jpeg, at -> assertEquals(420L, at); frames += id to jpeg },
        onScreenshot = { id, jpeg -> attachments += id to jpeg },
        closeCapture = { releases++ },
        closeService = { stops++ }
    )
    private val call = LiveCallStatus("nim-call", muted = true, caption = "Private text")
    private val status get() = live.state.value

    @Test fun coldBridgeIsFailClosedEvenIfAnOldControlOrGrantArrives() {
        assertTrue(LiveOverlay.state.value.locked)
        assertNull(LiveOverlay.state.value.call)
        assertFalse(LiveOverlay.start(call))
        LiveOverlay.update(call)
        assertFalse(LiveOverlay.requestScreenshot(call.sessionId))
        assertFalse(LiveOverlay.requestShare(call.sessionId))
        LiveOverlay.stopSharing(call.sessionId)
        LiveOverlay.stop(call.sessionId)
        assertNull(LiveOverlay.state.value.call)
    }

    @Test fun publicSurfacesNeverShowTheFloatingShortcutAndCallAtOnce() {
        assertFalse(status.showOrb)
        assertFalse(status.showPill)
        live.lock(false)
        assertTrue(status.showOrb)
        start()
        assertFalse(status.showOrb)
        assertFalse(status.showPill)
        live.visibility(false)
        assertFalse(status.showOrb)
        assertTrue(status.showPill)
        live.lock(true)
        assertFalse(status.showPill)
        assertFalse(status.showOrb)
        live.lock(false)
        assertTrue(status.showPill)
        live.end(call.sessionId)
        assertTrue(status.showOrb)
        assertFalse(status.showPill)
    }

    private fun start() {
        live.visibility(true)
        live.lock(false)
        val token = requireNotNull(live.begin(call))
        assertTrue(live.ready(token))
        assertFalse(live.ready(token))
        assertEquals(call.sessionId to READY, events.last())
    }

    private fun project(single: Boolean = false): String {
        val ticket = requireNotNull(live.request(call.sessionId, single))
        assertFalse(live.consumeConsent(ticket))
        assertTrue(live.showConsent(ticket))
        assertFalse(live.showConsent(ticket))
        assertTrue(live.consumeConsent(ticket))
        assertFalse(live.consumeConsent(ticket))
        assertTrue(live.projecting(ticket))
        return ticket
    }

    @Test fun onlyExplicitForegroundStartAndCurrentServiceCanOwnCall() {
        assertNull(live.begin(call))
        live.lock(false)
        assertNull(live.begin(call))
        live.visibility(true)
        assertNull(live.begin(call.copy(sessionId = "")))
        val token = requireNotNull(live.begin(call))
        assertNull(live.begin(call))
        assertFalse(live.ready("stale"))
        assertFalse(status.ready)
        live.end("stale")
        assertEquals(call, status.call)
        assertTrue(live.ready(token))
        live.end(call.sessionId)
        assertFalse(live.ready(token))
        assertNull(status.call)
        assertEquals(1, stops)
        assertEquals(listOf(call.sessionId to READY), events)
    }

    @Test fun mediaFailureBeforeScreenOffPausesOnceAndCannotResumeOnALateCallback() {
        start()
        val ticket = project()
        assertFalse(live.checkDevice(unlocked = false))
        live.lock(true)
        assertFalse(live.checkDevice(unlocked = true))
        assertTrue(status.locked)
        assertTrue(status.ready)
        assertFalse(status.sharing)
        assertEquals(1, releases)
        assertEquals(0, stops)
        live.frame(ticket, byteArrayOf(1), 420L)
        assertTrue(frames.isEmpty())
        assertTrue(live.checkDevice(unlocked = true, allowUnlock = true))
        assertTrue(live.checkDevice(unlocked = true))
        assertEquals(listOf(READY, SHARING_STARTED, LOCK, SHARING_STOPPED, UNLOCK), events.map { it.second })
        assertEquals(call.sessionId, status.call?.sessionId)
        assertFalse(status.sharing)
    }

    @Test fun outsideKeepsCallMuteAndShareUntilLockThenOnlyVoiceResumes() {
        start()
        val ticket = project()
        val controls = live.controlToken
        live.visibility(false)
        live.visibility(false)
        assertTrue(status.sharing)
        assertTrue(status.call!!.muted)
        assertEquals(1, events.count { it.second == BACKGROUND })
        assertTrue(live.control(controls, RETURN))
        live.lock(true)
        live.lock(true)
        assertFalse(status.sharing)
        assertTrue(status.locked)
        assertTrue(status.call!!.caption.isEmpty())
        assertEquals(1, releases)
        assertFalse(live.control(controls, UNMUTE))
        assertFalse(live.control(live.controlToken, RETURN))
        assertNull(live.request(call.sessionId, true))
        live.update(call.copy(muted = false))
        live.lock(false)
        live.lock(false)
        assertFalse(status.sharing)
        assertTrue(status.call!!.muted)
        assertFalse(live.control(controls, UNMUTE))
        assertTrue(live.control(live.controlToken, UNMUTE))
        assertEquals(1, events.count { it.second == LOCK })
        assertEquals(1, events.count { it.second == UNLOCK })
        assertEquals(1, events.count { it.second == SHARING_STOPPED })
        live.frame(ticket, byteArrayOf(1), 420L)
        assertTrue(frames.isEmpty())
    }

    @Test fun stopAndLateIntentsCannotRestartOrTouchANewCall() {
        start()
        val controls = live.controlToken
        val service = live.serviceToken
        val ticket = project()
        assertTrue(live.control(controls, END))
        assertFalse(live.control(controls, END))
        live.serviceLost(service)
        live.lock(true)
        live.lock(false)
        assertEquals(1, stops)
        assertEquals(1, releases)
        assertEquals(1, events.count { it.second == END })
        assertTrue(events.none { it.second == UNLOCK })
        val next = LiveCallStatus("new-chat")
        val nextToken = requireNotNull(live.begin(next))
        assertTrue(live.ready(nextToken))
        live.serviceLost(service)
        live.frame(ticket, byteArrayOf(0), 420L)
        live.update(call)
        assertFalse(live.control(controls, MUTE))
        assertFalse(live.control(controls, RETURN))
        assertFalse(live.control(controls, END))
        assertEquals(next, status.call)
        assertTrue(frames.isEmpty())
        live.serviceLost(nextToken)
        assertNull(status.call)
        assertEquals(next.sessionId to END, events.last())
    }

    @Test fun assistantCannotStartWhileHiddenLockedOrAlreadyInCall() {
        live.lock(false)
        assertFalse(live.assist())
        live.visibility(true)
        live.lock(true)
        assertFalse(live.assist())
        live.lock(false)
        assertTrue(live.assist())
        assertEquals("" to START_CHAT, events.single())
        start()
        assertFalse(live.assist())
        assertFalse(live.control(live.controlToken, START_CHAT))
        assertFalse(live.control(live.controlToken, LOCK))
    }

    @Test fun oneShotIsLocalOnlyAndClosesExactlyOnce() {
        start()
        val ticket = project(single = true)
        assertFalse(status.sharing)
        assertTrue(status.capturePending)
        val jpeg = byteArrayOf(1, 2)
        live.frame(ticket, jpeg, 420L)
        live.frame(ticket, byteArrayOf(9), 420L)
        live.revoked(ticket)
        assertEquals(call.sessionId to jpeg, attachments.single())
        assertEquals(1, releases)
        assertFalse(status.capturePending)
        assertTrue(frames.isEmpty())
        assertTrue(events.none { it.second == SHARING_STARTED })
    }

    @Test fun olderMuteActionsDoNotSurviveAnExplicitChangeInTheApp() {
        start()
        val first = live.controlToken
        assertFalse(live.control(first, MUTE))
        live.update(call.copy(muted = false))
        assertFalse(live.control(first, MUTE))
        val second = live.controlToken
        assertTrue(live.control(second, MUTE))
        live.update(call)
        assertFalse(live.control(first, UNMUTE))
        assertTrue(live.control(live.controlToken, UNMUTE))
    }

    @Test fun lockedSystemCanEndButCannotResumeMuteOrRequestCapture() {
        start()
        project()
        live.lock(true)
        assertNull(live.request(call.sessionId, false))
        assertFalse(live.control(live.controlToken, UNMUTE))
        assertTrue(live.control(live.controlToken, END))
        live.lock(false)
        assertNull(status.call)
        assertEquals(1, releases)
        assertTrue(events.none { it.second == UNLOCK })
    }

    @Test fun delayedServiceStartCannotReopenMicrophoneAfterALock() {
        live.visibility(true)
        live.lock(false)
        val token = requireNotNull(live.begin(call))
        live.lock(true)
        live.lock(false)
        assertFalse(live.ready(token))
        assertNull(status.call)
        assertEquals(listOf(call.sessionId to END), events)
    }

    @Test fun processDeathDiscardsAllControlAndProjectionAuthority() {
        start()
        val grant = project()
        val afterRestart = LiveOverlaySession(
            onCommand = { _, _ -> fail() }, onFrame = { _, _, _ -> fail() },
            onScreenshot = { _, _ -> fail() }, closeCapture = { fail() }, closeService = { fail() }
        )
        afterRestart.lock(false)
        afterRestart.visibility(true)
        assertFalse(afterRestart.ready(live.serviceToken))
        assertFalse(afterRestart.control(live.controlToken, RETURN))
        assertFalse(afterRestart.consumeConsent(grant))
        afterRestart.frame(grant, byteArrayOf(1), 420L)
        assertNull(afterRestart.state.value.call)
    }

    @Test fun continuousCaptureUsesOneGrantAndFreshScreenshotWithoutInterruptingShare() {
        start()
        val ticket = project()
        assertTrue(status.sharing)
        assertFalse(status.capturePending)
        live.frame(ticket, byteArrayOf(1), 420L)
        assertNull(live.request(call.sessionId, false))
        assertNull(live.request("another-call", true))
        assertTrue(live.snapshotNext(call.sessionId))
        assertFalse(live.snapshotNext(call.sessionId))
        assertTrue(attachments.isEmpty())
        val jpeg = byteArrayOf(2)
        live.frame(ticket, jpeg, 420L)
        live.update(call.copy(muted = false))
        live.frame(ticket, byteArrayOf(3), 420L)
        assertEquals(call.sessionId, attachments.single().first)
        assertArrayEquals(jpeg, attachments.single().second)
        assertNotSame(attachments.single().second, frames[1].second)
        assertEquals(3, frames.size)
        assertTrue(status.sharing)
        live.revoked(ticket)
        live.revoked(ticket)
        live.frame(ticket, byteArrayOf(4), 420L)
        assertEquals(3, frames.size)
        assertFalse(status.sharing)
        assertEquals(1, releases)
        assertEquals(1, events.count { it.second == SHARING_STOPPED })
        assertTrue(status.ready)
    }

    @Test fun cancelledOrLockedConsentAndOldProjectionCallbacksAreNeverReused() {
        start()
        val cancelled = requireNotNull(live.request(call.sessionId, true))
        assertNull(live.request(call.sessionId, false))
        live.revoked(cancelled)
        assertFalse(live.consumeConsent(cancelled))
        val pending = requireNotNull(live.request(call.sessionId, false))
        assertTrue(live.showConsent(pending))
        live.lock(true)
        live.lock(false)
        assertFalse(live.consumeConsent(pending))
        val current = project()
        live.revoked(pending)
        live.frame(cancelled, byteArrayOf(9), 420L)
        assertTrue(status.sharing)
        assertTrue(attachments.isEmpty())
        live.revoked(current)
        assertFalse(live.consumeConsent(current))
    }

    @Test fun unavailableContentClearsPendingScreenshotAndCannotSubstitutePreviousImage() {
        start()
        val ticket = project()
        live.frame(ticket, byteArrayOf(1), 420L)
        assertTrue(live.snapshotNext(call.sessionId))
        live.unavailable(ticket)
        assertEquals(call.sessionId to FRAME_UNAVAILABLE, events.last())
        live.frame(ticket, byteArrayOf(2), 420L)
        assertTrue(attachments.isEmpty())
        assertTrue(status.sharing)
        live.revoked(ticket)
        val snapshot = project(single = true)
        live.unavailable(snapshot)
        live.frame(snapshot, byteArrayOf(3), 420L)
        assertFalse(status.capturePending)
        assertTrue(attachments.isEmpty())
    }
}
