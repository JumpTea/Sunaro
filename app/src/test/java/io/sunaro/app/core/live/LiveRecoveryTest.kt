// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.live

import io.sunaro.app.core.live.LiveEvent.Fault.Reason
import org.junit.Assert.*
import org.junit.Test

class LiveRecoveryTest {
    @Test fun openingMicrophoneKeepsTheFirstWordButNeverAcrossMuteOrLock() {
        val pending = LiveMicBuffer()
        assertFalse(pending.append(byteArrayOf(44)))
        pending.start(1, 0)
        assertTrue(pending.append(byteArrayOf(1, 2)))
        pending.clear()
        pending.start(2, 20)
        val samples = byteArrayOf(3, 4)
        assertTrue(pending.append(samples))
        samples.fill(0)
        pending.complete(1) { fail("stale handshake") }
        assertTrue(pending.pending)
        assertTrue(pending.append(byteArrayOf(5, 6)))
        var returned: ByteArray? = null
        pending.complete(2) {
            assertArrayEquals(byteArrayOf(3, 4, 5, 6), it)
            returned = it
        }
        assertArrayEquals(ByteArray(4), returned)
        assertFalse(pending.pending)
        pending.complete(2) { fail("duplicate handshake") }
        pending.start(3, 60)
        assertTrue(pending.append(ByteArray(64_000)))
        assertFalse(pending.append(ByteArray(2)))
        assertFalse(pending.expired(2059))
        assertTrue(pending.expired(2060))
        pending.clear()
        assertFalse(pending.expired(9_000))
    }

    @Test fun failedHandshakesAndFlappingSocketsHaveOneBudget() {
        val recovery = LiveRecovery()
        assertEquals(350L, recovery.retryAfter(Reason.NETWORK, 0))
        recovery.connected(700)
        assertEquals(1_000L, recovery.retryAfter(Reason.NETWORK, 900))
        recovery.connected(2200)
        assertNull(recovery.retryAfter(Reason.NETWORK, 2300))
        assertNull(recovery.retryAfter(Reason.NETWORK, 99_000))
    }

    @Test fun stableConnectionRestoresTheBudgetButNeverRetriesServiceOrPermissionErrors() {
        val recovery = LiveRecovery()
        recovery.connected(0)
        repeat(4) {
            val now = 50_000L * (it + 1)
            assertEquals(350L, recovery.retryAfter(Reason.NETWORK, now))
            recovery.connected(now + 500)
        }
        for (reason in Reason.entries - Reason.NETWORK) {
            assertNull(LiveRecovery().retryAfter(reason, 0))
        }
    }

    @Test fun reconnectPreservesIdentityAndUserChoicesButDropsTransientMediaAndOldText() {
        for (role in CallRole.entries) {
            val initial = CallState("call", role, "conversation", true, false, true,
                muted = true, mode = LiveMode.FULL, sharing = true)
            assertEquals(LiveConnection.CONNECTING, initial.status().connection)
            val online = initial.copy(phase = CallPhase.SPEAKING, startedAt = 91L,
                partial = "phrase", question = "question", caption = "personal", detail = "notes", level = 1f)
            assertEquals(LiveConnection.ONLINE, online.status().connection)
            val next = online.suspendMedia(CallPhase.CONNECTING, "")
            assertEquals(initial.copy(startedAt = 91L), next)
            assertFalse(next.acceptFrame("call", true))
            assertEquals(LiveConnection.RECONNECTING, next.status().connection)
            assertEquals("", next.status().caption)
            assertEquals(LiveConnection.PAUSED, next.suspendMedia(CallPhase.PAUSED, "focus").status().connection)
            assertEquals(next.lock(), next.lock().suspendMedia(CallPhase.CONNECTING, ""))
        }
    }
}
