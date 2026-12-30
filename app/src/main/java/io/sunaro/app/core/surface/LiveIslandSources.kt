// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.surface

import android.content.Context
import io.sunaro.app.R
import io.sunaro.app.core.EmanatorCore
import io.sunaro.app.core.connectors.workflow.WorkflowState
import io.sunaro.app.core.desk.DeskLaunchContract
import io.sunaro.app.core.voice.VoicePhase
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

internal fun IslandActivityKind.islandLabel() = when (this) {
    IslandActivityKind.VIDEO_CALL -> R.string.ui_island_video
    IslandActivityKind.VOICE_CALL -> R.string.ui_island_voice
    IslandActivityKind.TOOL_RUNNING -> R.string.ui_island_tool
    IslandActivityKind.WORKFLOW_PENDING -> R.string.ui_island_workflow
    IslandActivityKind.STREAMING_REPLY -> R.string.ui_island_reply
    IslandActivityKind.MORNING_BRIEF -> R.string.ui_island_brief
}

internal fun EmanatorCore.observeLiveIsland(context: Context) {
    scope.launch {
        voiceLive.runningState.collectLatest { voice ->
            // The recognizer idles while a live microphone is muted.
            if (voice == null || (voice.phase == VoicePhase.IDLE && !voice.muted)) {
                liveIsland.clear("home_call")
                return@collectLatest
            }
            // System dictation briefly takes audio focus. Keep the current capsule during
            // that handoff. A real pause cancels the job and clears immediately above.
            if (voice.paused) delay(250)
            val status = when {
                voice.muted -> R.string.ui_dot_call_chrome_microphone_muted
                voice.paused -> R.string.live_paused
                voice.phase == VoicePhase.LISTENING -> R.string.live_listening
                voice.phase == VoicePhase.TRANSCRIBING -> R.string.voice_live_phase_transcribing
                voice.phase == VoicePhase.THINKING -> R.string.nim_status_thinking
                voice.phase == VoicePhase.SPEAKING -> R.string.live_answering
                else -> R.string.ui_dot_call_chrome_connecting_2
            }
            val title = context.getString(R.string.ui_island_voice)
            liveIsland.publish("home_call", IslandActivityKind.VOICE_CALL, title,
                subtitle = context.getString(status), safeLockscreenTitle = title,
                startedAtMs = voice.startedAtMs, audioEnergy = voice.micEnergy, muted = voice.muted,
                launchTarget = DeskLaunchContract.TARGET_HOME,
                canToggleCamera = true, canToggleMute = true, canEndCall = true)
        }
    }
    scope.launch {
        connectorHub.workflows.snapshots.collect { snapshots ->
            val waiting = snapshots.values.count { it.state == WorkflowState.WAITING_APPROVAL }
            val running = snapshots.values.count { it.state == WorkflowState.RUNNING }
            if (waiting + running == 0) {
                liveIsland.clear("workflow")
                return@collect
            }
            val title = context.getString(R.string.ui_island_workflow)
            val status = if (waiting > 0) context.getString(R.string.ui_island_waiting, waiting)
                else context.getString(R.string.ui_island_working, running)
            liveIsland.publish("workflow", IslandActivityKind.WORKFLOW_PENDING, title,
                subtitle = status, safeLockscreenTitle = title, pendingCount = waiting + running,
                launchTarget = DeskLaunchContract.TARGET_LETTERS)
        }
    }
}
