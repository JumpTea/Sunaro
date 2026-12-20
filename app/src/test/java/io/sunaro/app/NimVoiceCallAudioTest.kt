// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import android.app.NotificationManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import io.sunaro.app.core.voice.CallAudioScope
import io.sunaro.app.core.voice.VoiceLiveState
import io.sunaro.app.core.voice.VoicePermissionWatch
import io.sunaro.app.core.voice.VoicePhase
import io.sunaro.app.core.voice.voiceAudioProfile
import io.sunaro.app.core.voice.voiceAudioUsage
import io.sunaro.app.core.voice.voiceCallAudio
import io.sunaro.app.ui.letters.CallRingbackPolicy
import io.sunaro.app.ui.letters.CallSessionCoordinator
import io.sunaro.app.ui.letters.callRouteLabel
import io.sunaro.app.ui.letters.ringbackPcm
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Test
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.math.abs

class NimVoiceCallAudioTest {

    @Test fun cloudSpeechUsesCommunicationAttributesOnlyInCallMode() {
        val media = voiceAudioProfile(communication = false)
        assertEquals(AudioAttributes.USAGE_MEDIA, media.usage)
        assertEquals(AudioAttributes.CONTENT_TYPE_SPEECH, media.contentType)

        val call = voiceAudioProfile(communication = true)
        assertEquals(AudioAttributes.USAGE_VOICE_COMMUNICATION, call.usage)
        assertEquals(AudioAttributes.CONTENT_TYPE_SPEECH, call.contentType)

        assertEquals(AudioAttributes.USAGE_MEDIA, voiceAudioUsage(false))
        assertEquals(AudioAttributes.USAGE_VOICE_COMMUNICATION, voiceAudioUsage(true))
    }

    @Test fun callAudioScopePropagatesCommunicationModeThroughCoroutines() = runBlocking {
        assertFalse(voiceCallAudio(false, EmptyCoroutineContext))
        assertTrue(voiceCallAudio(true, EmptyCoroutineContext))
        assertTrue(voiceCallAudio(false, CallAudioScope))
        assertTrue(withContext(CallAudioScope) { voiceCallAudio(false, coroutineContext) })
        assertFalse(withContext(Dispatchers.Default) { voiceCallAudio(false, coroutineContext) })
    }

    @Test fun rapidMuteThenResumeWaitsForOldSessionAndNeverEndsCall() = runBlocking {
        val scope = CoroutineScope(coroutineContext + Job())
        try {
            val coordinator = CallSessionCoordinator(scope)
            var starts = 0
            var abnormalEnds = 0
            val firstStarted = CompletableDeferred<Unit>()
            val cleanupEntered = CompletableDeferred<Unit>()
            val cleanupGate = CompletableDeferred<Unit>()
            val secondStarted = CompletableDeferred<Unit>()
            val body: suspend CoroutineScope.(Long) -> Unit = { token ->
                val self = coroutineContext.job
                val session = ++starts
                try {
                    if (session == 1) firstStarted.complete(Unit) else secondStarted.complete(Unit)
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) {
                        if (session == 1) {
                            cleanupEntered.complete(Unit)
                            cleanupGate.await()
                        }
                        if (coordinator.sessionFinished(token, self)) abnormalEnds++
                    }
                }
            }
            assertTrue(coordinator.begin({ true }, body))
            withTimeout(1000) { firstStarted.await() }
            assertTrue(coordinator.mute())
            assertTrue(coordinator.muted)
            assertNull(coordinator.active)
            withTimeout(1000) { cleanupEntered.await() }

            // Resume while the cancelled session is still releasing audio/network resources.
            assertTrue(coordinator.resume({ true }, body))
            assertFalse(coordinator.muted)
            delay(40)
            assertEquals("old session must finish before restart", 1, starts)
            assertFalse(secondStarted.isCompleted)

            cleanupGate.complete(Unit)
            withTimeout(1000) { secondStarted.await() }
            assertEquals(2, starts)
            assertEquals("mute/resume is intentional and must not end the call", 0, abnormalEnds)
            assertNotNull(coordinator.active)

            assertTrue(coordinator.mute())
            assertTrue(coordinator.end())
        } finally {
            scope.coroutineContext[Job]?.cancelAndJoin()
        }
    }

    @Test fun repeatedMuteResumeDuringCleanupStartsSingleReplacement() = runBlocking {
        val scope = CoroutineScope(coroutineContext + Job())
        try {
            val coordinator = CallSessionCoordinator(scope)
            var starts = 0
            var abnormalEnds = 0
            val firstStarted = CompletableDeferred<Unit>()
            val cleanupEntered = CompletableDeferred<Unit>()
            val cleanupGate = CompletableDeferred<Unit>()
            val secondStarted = CompletableDeferred<Unit>()
            val body: suspend CoroutineScope.(Long) -> Unit = { token ->
                val self = coroutineContext.job
                val session = ++starts
                try {
                    if (session == 1) firstStarted.complete(Unit) else secondStarted.complete(Unit)
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) {
                        if (session == 1) {
                            cleanupEntered.complete(Unit)
                            cleanupGate.await()
                        }
                        if (coordinator.sessionFinished(token, self)) abnormalEnds++
                    }
                }
            }
            assertTrue(coordinator.begin({ true }, body))
            withTimeout(1000) { firstStarted.await() }
            assertTrue(coordinator.mute())
            withTimeout(1000) { cleanupEntered.await() }

            assertTrue(coordinator.resume({ true }, body))
            assertTrue(coordinator.mute())
            assertTrue(coordinator.resume({ true }, body))
            assertFalse(coordinator.muted)
            cleanupGate.complete(Unit)
            withTimeout(1000) { secondStarted.await() }
            delay(50)
            assertEquals("queued resumes must not start duplicate sessions", 2, starts)
            assertEquals(0, abnormalEnds)
            assertTrue(coordinator.end())
        } finally {
            scope.coroutineContext[Job]?.cancelAndJoin()
        }
    }

    @Test fun abnormalSessionExitEndsCallOnceAndEndIsIdempotent() = runBlocking {
        val scope = CoroutineScope(coroutineContext + Job())
        try {
            val coordinator = CallSessionCoordinator(scope)
            var endings = 0
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val body: suspend CoroutineScope.(Long) -> Unit = { token ->
                val self = coroutineContext.job
                try {
                    started.complete(Unit)
                    release.await()
                } finally {
                    if (coordinator.sessionFinished(token, self)) endings++
                }
            }
            assertTrue(coordinator.begin({ true }, body))
            withTimeout(1000) { started.await() }
            release.complete(Unit)
            withTimeout(1000) { while (coordinator.active != null) delay(5) }
            assertEquals(1, endings)
            assertTrue(coordinator.end())
            assertFalse(coordinator.end())
            assertFalse(coordinator.begin({ true }, body))
            assertFalse(coordinator.resume({ true }, body))
            assertFalse(coordinator.begin({ false }, body))
        } finally {
            scope.coroutineContext[Job]?.cancelAndJoin()
        }
    }

    @Test fun permissionWatchWaitsWithoutTimedPolling() = runBlocking {
        val watch = VoicePermissionWatch()
        val state = MutableStateFlow(VoiceLiveState(VoicePhase.ERROR))
        val refreshed = async { watch.awaitChange(state, watch.revision.value) }
        yield()
        delay(60)
        assertFalse("must not time out or poll on its own", refreshed.isCompleted)
        watch.notifyChanged()
        withTimeout(1000) { refreshed.await() }

        val muted = async { watch.awaitChange(state, watch.revision.value) }
        yield()
        delay(20)
        assertFalse(muted.isCompleted)
        state.value = state.value.copy(muted = true)
        withTimeout(1000) { muted.await() }

        state.value = state.value.copy(muted = false)
        val paused = async { watch.awaitChange(state, watch.revision.value) }
        yield()
        delay(20)
        assertFalse(paused.isCompleted)
        state.value = state.value.copy(paused = true)
        withTimeout(1000) { paused.await() }
    }

    @Test fun ringbackRespectsSilentVibrateMuteVolumeAndDnd() {
        val all = NotificationManager.INTERRUPTION_FILTER_ALL
        assertTrue(CallRingbackPolicy.audible(AudioManager.RINGER_MODE_NORMAL, false, 5, all))
        assertFalse(CallRingbackPolicy.audible(AudioManager.RINGER_MODE_SILENT, false, 5, all))
        assertFalse(CallRingbackPolicy.audible(AudioManager.RINGER_MODE_VIBRATE, false, 5, all))
        assertFalse(CallRingbackPolicy.audible(AudioManager.RINGER_MODE_NORMAL, true, 5, all))
        assertFalse(CallRingbackPolicy.audible(AudioManager.RINGER_MODE_NORMAL, false, 0, all))
        assertFalse(CallRingbackPolicy.audible(AudioManager.RINGER_MODE_NORMAL, false, 5,
            NotificationManager.INTERRUPTION_FILTER_PRIORITY))
        assertFalse(CallRingbackPolicy.audible(AudioManager.RINGER_MODE_NORMAL, false, 5,
            NotificationManager.INTERRUPTION_FILTER_NONE))
        assertFalse(CallRingbackPolicy.audible(AudioManager.RINGER_MODE_NORMAL, false, 5,
            NotificationManager.INTERRUPTION_FILTER_ALARMS))
        assertTrue(CallRingbackPolicy.audible(AudioManager.RINGER_MODE_NORMAL, false, 5,
            NotificationManager.INTERRUPTION_FILTER_UNKNOWN))
        assertEquals(AudioManager.STREAM_VOICE_CALL, CallRingbackPolicy.STREAM)

        assertFalse(CallRingbackPolicy.shouldRing(true, true, AudioManager.RINGER_MODE_NORMAL, false, 5, all))
        assertFalse(CallRingbackPolicy.shouldRing(false, false, AudioManager.RINGER_MODE_NORMAL, false, 5, all))
        assertTrue(CallRingbackPolicy.shouldRing(true, false, AudioManager.RINGER_MODE_NORMAL, false, 5, all))
    }

    @Test fun ringbackToneMatchesCadenceAndFadesEdges() {
        val pcm = ringbackPcm()
        assertEquals(24_000 * CallRingbackPolicy.TONE_MS / 1000L, pcm.size.toLong())
        assertEquals(0, pcm.first().toInt())
        assertEquals(0, pcm.last().toInt())
        val peak = pcm.maxOf { abs(it.toInt()) }
        assertTrue(peak in 1..(Short.MAX_VALUE / 3))
        assertEquals(570L, CallRingbackPolicy.TONE_MS)
        assertEquals(2600L, CallRingbackPolicy.PERIOD_MS)
        assertEquals(6, CallRingbackPolicy.MAX_REPEATS)
    }

    @Test fun callRouteLabelsDescribeCurrentAudioPath() {
        assertEquals("听筒", callRouteLabel(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE))
        assertEquals("扬声器", callRouteLabel(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
        assertEquals("蓝牙", callRouteLabel(AudioDeviceInfo.TYPE_BLUETOOTH_SCO))
        assertEquals("蓝牙", callRouteLabel(AudioDeviceInfo.TYPE_BLE_HEADSET))
        assertEquals("有线耳机", callRouteLabel(AudioDeviceInfo.TYPE_WIRED_HEADSET))
        assertEquals("USB 音频", callRouteLabel(AudioDeviceInfo.TYPE_USB_HEADSET))
        assertEquals("系统默认", callRouteLabel(null))
    }
}
