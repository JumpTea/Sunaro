// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.surface.live

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import io.sunaro.app.R
import io.sunaro.app.core.desk.DeskLaunchContract
import io.sunaro.app.core.live.LiveCommand
import io.sunaro.app.core.live.LiveOverlay
import io.sunaro.app.core.live.liveMessage

internal fun Context.returnToCall(token: String): Boolean {
    if (!LiveOverlay.control(token, LiveCommand.RETURN)) return false
    return runCatching {
        startActivity(DeskLaunchContract.mainIntent(this)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        true
    }.getOrElse {
        liveMessage(R.string.live_overlay_action_failed)
        false
    }
}

/** Only reachable through an immutable notification action or an explicit in-process request. */
class LiveActionActivity : ComponentActivity() {
    private val request = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        intent.data?.lastPathSegment?.let { ticket ->
            LiveOverlay.completeConsent(ticket, result.data?.takeIf { result.resultCode == Activity.RESULT_OK })
        }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val token = intent.data?.lastPathSegment
        if (token == null || !LiveOverlay.checkDevice()) return finish()
        when (intent.action) {
            OPEN -> {
                returnToCall(token)
                finish()
            }
            CONSENT -> {
                if (LiveOverlay.session.consentTicket != token) return finish()
                if (savedInstanceState != null) return
                if (!LiveOverlay.session.showConsent(token)) return finish()
                runCatching {
                    val manager = requireNotNull(getSystemService(MediaProjectionManager::class.java))
                    liveMessage(if (LiveOverlay.session.singleCapture) R.string.live_overlay_allow_snapshot
                        else R.string.live_overlay_allow_share)
                    request.launch(manager.createScreenCaptureIntent())
                }.onFailure {
                    LiveOverlay.completeConsent(token, null)
                    liveMessage(R.string.live_overlay_projection_failed)
                    finish()
                }
            }
            else -> finish()
        }
    }
}
