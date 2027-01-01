// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.surface.live

import android.app.Activity
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.service.quicksettings.TileService
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import io.sunaro.app.R
import io.sunaro.app.core.live.LiveOverlay
import io.sunaro.app.core.live.liveMessage

/** Android controls the bottom-corner gesture and only binds the selected assistant. */
class LiveAssistantService : VoiceInteractionService() {
    override fun onReady() {
        super.onReady()
        setDisabledShowContext(VoiceInteractionSession.SHOW_WITH_ASSIST or VoiceInteractionSession.SHOW_WITH_SCREENSHOT)
    }
}

class LiveAssistantSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession =
        object : VoiceInteractionSession(this) {
            override fun onPrepareShow(args: Bundle?, showFlags: Int) {
                setUiEnabled(false)
                super.onPrepareShow(args, showFlags)
            }

            override fun onShow(args: Bundle?, showFlags: Int) {
                super.onShow(args, showFlags)
                if (!LiveOverlay.checkDevice(allowUnlock = true)) return finish()
                // Never let another app's request for assist data authorize the microphone.
                if (showFlags and SHOW_SOURCE_ASSIST_GESTURE == 0 ||
                    showFlags and SHOW_SOURCE_APPLICATION != 0
                ) return finish()
                runCatching {
                    startAssistantActivity(LiveOverlay.assistantIntent(context))
                }.onFailure {
                    context.liveMessage(R.string.live_overlay_action_failed)
                    finish()
                }
            }

            override fun onLockscreenShown() = finish()
            override fun onTaskFinished(intent: Intent?, taskId: Int) = finish()
        }
}

/** Before Android 12, a voice service would also replace the system speech recognizer. */
class LegacyAssistActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null && intent.action == Intent.ACTION_ASSIST &&
            LiveOverlay.checkDevice(allowUnlock = true)
        ) LiveOverlay.openAssistant(this)
        finish()
    }
}

class LiveQuickTile : TileService() {
    override fun onClick() {
        super.onClick()
        if (isLocked || !LiveOverlay.checkDevice(allowUnlock = true)) return
        val panel = LiveOverlay.assistantIntent(this)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startActivityAndCollapse(PendingIntent.getActivity(this, 0, panel, PendingIntent.FLAG_IMMUTABLE))
            } else {
                openBeforeAndroid14(panel)
            }
        }.onFailure { liveMessage(R.string.live_overlay_action_failed) }
    }

    // The PendingIntent overload does not exist on API 26–33.
    @android.annotation.SuppressLint("StartActivityAndCollapseDeprecated")
    @Suppress("DEPRECATION")
    private fun openBeforeAndroid14(panel: Intent) {
        check(Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        startActivityAndCollapse(panel)
    }
}
