// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.surface.live

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.provider.Settings
import io.sunaro.app.R
import io.sunaro.app.appearance.AppearanceHost
import io.sunaro.app.core.emanator
import io.sunaro.app.core.live.LiveForegroundHost
import io.sunaro.app.core.live.LiveOverlay
import io.sunaro.app.core.live.liveMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** A task swipe removes the UI, not this user-started call. Android must never redeliver it. */
class SunaroLiveService : Service(), LiveForegroundHost {
    private val session get() = LiveOverlay.session
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var owner = ""
    private var notification: LiveNotification? = null
    private var pill: LivePill? = null
    private var projection: LiveProjection? = null
    private var observing: Job? = null
    private var consentTimeout: Job? = null
    private var projectionType = false
    private var lastNotice: Notice? = null

    private data class Notice(
        val summary: String,
        val promote: Boolean,
        val token: String,
        val ticket: String?,
        val awaitingConsent: Boolean
    )

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val token = intent?.getStringExtra(LiveOverlay.TOKEN)
        if (token.isNullOrEmpty() || token != session.serviceToken || owner.isNotEmpty()) {
            if (owner.isEmpty()) stopSelfResult(startId)
            return START_NOT_STICKY
        }
        owner = token
        val promoted = runCatching {
            val calls = LiveNotification(this)
            notification = calls
            if (!LiveOverlay.checkDevice()) return@runCatching false
            foreground(calls.build(session.state.value, promote = false), screen = false)
            true
        }.getOrDefault(false)
        if (!promoted || !LiveOverlay.attached(this, token)) {
            session.serviceLost(token)
            closeService()
            if (!promoted) liveMessage(R.string.live_overlay_start_failed)
            return START_NOT_STICKY
        }
        if (owner == token) {
            pill = runCatching { LivePill(this, SystemClock.elapsedRealtime()) }.getOrNull()
            observe()
        }
        return START_NOT_STICKY
    }

    private fun observe() {
        val settings = emanator().settings.settings
        val appearance = (application as AppearanceHost).appearance
        observing = scope.launch {
            launch {
                combine(
                    session.state.map { it.copy(call = it.call?.copy(caption = "")) }.distinctUntilChanged(),
                    settings.map { it.dynamicIslandEnabled }.distinctUntilChanged(),
                    appearance.config
                ) { _, _, _ -> Unit }.collect { render() }
            }
            // Device policy or screen pinning may change without an activity transition.
            while (isActive) {
                delay(1_000L)
                LiveOverlay.checkDevice(allowUnlock = true)
                render()
            }
        }
    }

    private fun render() {
        val state = session.state.value
        val calls = notification ?: return
        if (owner.isEmpty() || session.serviceToken != owner || !state.ready) return
        val enabled = emanator().settings.settings.value.dynamicIslandEnabled
        val canDraw = enabled && Settings.canDrawOverlays(this)
        val external = state.showPill
        val drawn = if (external && canDraw) runCatching { pill?.show(state) == true }.getOrDefault(false) else {
            pill?.hide()
            false
        }
        val notificationsEnabled = calls.enabled()
        val unavailable = !(if (external) drawn else canDraw && pill != null) && !notificationsEnabled
        if (unavailable != state.controlsUnavailable) {
            session.controlsUnavailable(unavailable)
            if (unavailable) liveMessage(R.string.live_overlay_unavailable)
        }
        val notice = Notice(
            callSummary(state), enabled && external && !drawn, session.controlToken,
            session.captureTicket, session.consentTicket != null
        )
        if (!notificationsEnabled || (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
        ) {
            lastNotice = null
            return
        }
        if (notice != lastNotice) {
            try {
                val next = calls.build(state, notice.promote)
                getSystemService(NotificationManager::class.java)?.notify(LIVE_NOTIFICATION, next)
                lastNotice = notice
            } catch (_: SecurityException) {
                lastNotice = null
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        pill?.hide()
        projection?.configurationChanged()
        lastNotice = null
        render()
    }

    override fun requestConsent(ticket: String): Boolean {
        if (session.consentTicket != ticket || owner != session.serviceToken) return false
        val visible = session.state.value.visible || pill?.showing == true
        val opened = visible && runCatching {
            startActivity(controlIntent(this, LiveActionActivity::class.java, CONSENT, ticket)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        }.getOrDefault(false)
        if (!opened && notification?.enabled() != true) {
            liveMessage(R.string.live_overlay_projection_failed)
            return false
        }
        render()
        consentTimeout?.cancel()
        consentTimeout = scope.launch {
            delay(90_000)
            if (session.consentTicket == ticket) session.revoked(ticket)
        }
        return true
    }

    override fun project(ticket: String, consent: Intent): Boolean {
        if (owner != session.serviceToken || session.captureTicket != ticket ||
            projection != null || !LiveOverlay.checkDevice()
        ) return false
        val calls = notification ?: return false
        consentTimeout?.cancel()
        return runCatching {
            // On Android 14+ the order is grant, foreground type, token, callback, display.
            foreground(calls.build(session.state.value, promote = false), screen = true)
            val manager = requireNotNull(getSystemService(MediaProjectionManager::class.java))
            val approved = requireNotNull(manager.getMediaProjection(Activity.RESULT_OK, consent))
            val capture = LiveProjection(
                this, approved,
                onStopped = { session.revoked(ticket) },
                onFrame = { jpeg, capturedAt ->
                    if (LiveOverlay.checkDevice() && session.captureTicket == ticket)
                        session.frame(ticket, jpeg, capturedAt)
                    else jpeg.fill(0)
                },
                onUnavailable = {
                    if (session.captureTicket == ticket && LiveOverlay.checkDevice()) {
                        val requested = session.state.value.capturePending
                        session.unavailable(ticket)
                        if (requested) liveMessage(R.string.live_overlay_no_frame)
                    }
                }
            )
            projection = capture
            capture.start()
            lastNotice = null
            session.projecting(ticket)
        }.getOrDefault(false)
    }

    override fun nextScreenshot() {
        projection?.freshFrame()
    }

    private fun foreground(notice: Notification, screen: Boolean) {
        if (Build.VERSION.SDK_INT >= 29) {
            val mic = if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
            val media = if (screen) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0
            startForeground(LIVE_NOTIFICATION, notice, mic or media)
        } else {
            startForeground(LIVE_NOTIFICATION, notice)
        }
        projectionType = screen
    }

    override fun closeCapture() {
        consentTimeout?.cancel()
        projection?.close()
        projection = null
        lastNotice = null
        val calls = notification ?: return
        if (projectionType && owner.isNotEmpty() && owner == session.serviceToken) {
            runCatching { foreground(calls.build(session.state.value, promote = false), screen = false) }
                .onFailure { session.serviceLost(owner) }
        }
    }

    override fun closeService() {
        if (owner.isEmpty()) return
        owner = ""
        observing?.cancel()
        pill?.hide()
        pill = null
        closeCapture()
        notification = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (owner.isNotEmpty()) session.serviceLost(owner)
        closeService()
        scope.cancel()
        super.onDestroy()
    }
}
