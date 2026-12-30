// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.CoreSettings
import io.sunaro.app.core.sanitized
import io.sunaro.app.core.surface.*
import io.sunaro.app.core.surface.IslandActivityKind.*
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class Wave8DynamicIslandTest {
    private val hub = LiveIslandHub { it.name }

    @Test fun everyPriorityWinsAndPromotesItsRunnerUpRegardlessOfInsertionOrder() {
        val order = listOf(VIDEO_CALL, VOICE_CALL, TOOL_RUNNING, WORKFLOW_PENDING, STREAMING_REPLY, MORNING_BRIEF)
        assertEquals(listOf(60, 50, 40, 30, 20, 10), order.map { it.priority })
        assertEquals(IslandActivityKind.entries.toSet(), order.toSet())
        listOf(order, order.reversed(), order.shuffled(kotlin.random.Random(8))).forEach { input ->
            input.forEach { hub.publish(it.name, it, it.name) }
            order.forEachIndexed { index, kind ->
                val primary = hub.state.value
                assertTrue(primary.active)
                assertEquals(kind, primary.kind)
                assertEquals(order.getOrNull(index + 1), primary.satellite?.kind)
                hub.clear(kind.name)
            }
            assertEquals(LiveIslandSnapshot(), hub.state.value)
        }
    }

    @Test fun slotsReplaceInPlaceAndSatellitesUseOnlyTheirOwnPublicBadge() {
        hub.publish("workflow", WORKFLOW_PENDING, "private task", safeLockscreenTitle = WORKFLOW_PENDING.name,
            pendingCount = 3)
        hub.publish("home", VOICE_CALL, "voice")
        hub.publish("home", VIDEO_CALL, "video", cameraOn = true, canToggleCamera = true)
        val snapshot = hub.state.value
        assertEquals(VIDEO_CALL, snapshot.kind)
        assertTrue(snapshot.cameraOn && snapshot.canToggleCamera)
        assertEquals(IslandSatellite(WORKFLOW_PENDING, "3", WORKFLOW_PENDING.name, 3), snapshot.satellite)
        hub.clear("workflow")
        assertNull(hub.state.value.satellite)
        hub.clear("missing")
        assertTrue(hub.state.value.active)
        hub.clear("home")
        assertEquals(LiveIslandSnapshot(), hub.state.value)
    }

    @Test fun sameKindIsStillTwoSlotsAndSamplesCannotStealFocus() {
        hub.publish("first", VOICE_CALL, "A")
        hub.publish("second", VOICE_CALL, "B")
        hub.publish("first", VOICE_CALL, "A", audioEnergy = .6f)
        assertEquals("A", hub.state.value.title)
        assertEquals(VOICE_CALL, hub.state.value.satellite?.kind)
        hub.clear("first")
        assertEquals("B", hub.state.value.title)
        assertNull(hub.state.value.satellite)
        hub.publish("tool", TOOL_RUNNING, "C")
        hub.clearAll()
        assertEquals(LiveIslandSnapshot(), hub.state.value)
        hub.publish("new", MORNING_BRIEF, "D")
        assertNull(hub.state.value.satellite)
    }

    @Test fun energyAndClocksStayFiniteAndNonnegative() {
        listOf(Float.NaN to 0f, Float.POSITIVE_INFINITY to 0f, Float.NEGATIVE_INFINITY to 0f,
            -1f to 0f, .42f to .42f, 2f to 1f).forEach { (input, expected) ->
            hub.publish("mic", VOICE_CALL, "voice", audioEnergy = input, startedAtMs = -4, elapsedMs = -8)
            assertEquals(expected, hub.state.value.audioEnergy, 0f)
            assertEquals(0L, hub.state.value.startedAtMs)
            assertEquals(0L, hub.state.value.elapsedMs)
        }
    }

    @Test fun commandsAreDeliveredInOrderWithoutReplayingAnOldHangup() = runTest {
        hub.dispatch(IslandCommand.EndCall)
        val commands = listOf(IslandCommand.ExpandCall, IslandCommand.ToggleCamera, IslandCommand.ToggleMute,
            IslandCommand.OpenTarget("letters"), IslandCommand.EndCall)
        val received = async(start = CoroutineStart.UNDISPATCHED) { hub.commands.take(commands.size).toList() }
        commands.forEach(hub::dispatch)
        assertEquals(commands, received.await())
        assertTrue(hub.commands.replayCache.isEmpty())
    }

    @Test fun publicTextCannotFallBackToPrivateContentOrAcceptAnUntrustedLabel() {
        val subject = "Confidential meeting notes"
        val transcript = "验证码是 482910"
        hub.publish("private", VOICE_CALL, subject, transcript)
        assertFalse(hub.state.value.subtitle.contains("482910"))
        assertEquals("", hub.state.value.safeLockscreenTitle)
        hub.publish("private", VOICE_CALL, subject, transcript, safeLockscreenTitle = subject)
        assertEquals("", hub.state.value.safeLockscreenTitle)
        hub.publish("video", VIDEO_CALL, subject, transcript, safeLockscreenTitle = VIDEO_CALL.name)
        assertEquals(VIDEO_CALL.name, hub.state.value.safeLockscreenTitle)
        assertEquals("", hub.state.value.satellite?.safeTitle)
    }

    @Test fun oldSettingsKeepDefaultsAndNewSettingsRoundTrip() {
        val old = Json.decodeFromString(CoreSettings.serializer(), """{"streamReply":true}""")
        assertTrue(old.streamReply)
        assertTrue(old.dynamicIslandEnabled)
        assertFalse(old.globalFloatingOrbEnabled)
        assertTrue(old.floatingOrbEdgeSnap)
        assertEquals(.72f, old.floatingOrbIdleOpacity, 0f)
        val updated = old.copy(dynamicIslandEnabled = false, globalFloatingOrbEnabled = true,
            floatingOrbEdgeSnap = false, floatingOrbIdleOpacity = .48f)
        val json = Json.encodeToString(CoreSettings.serializer(), updated)
        assertEquals(updated, Json.decodeFromString(CoreSettings.serializer(), json))
    }

    @Test fun nonFiniteOpacityFallsBackAndFiniteValuesAreClamped() {
        listOf(Float.NaN to .72f, Float.NEGATIVE_INFINITY to .72f, Float.POSITIVE_INFINITY to .72f,
            0f to .35f, .6f to .6f, 2f to 1f).forEach { (input, expected) ->
            assertEquals(expected, CoreSettings(floatingOrbIdleOpacity = input).sanitized().floatingOrbIdleOpacity, 0f)
        }
    }
}
