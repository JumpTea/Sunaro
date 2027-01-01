// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.live

import android.Manifest
import android.app.Activity
import android.app.Application
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.annotation.MainThread
import androidx.core.content.ContextCompat
import io.sunaro.app.R
import java.util.WeakHashMap

internal interface LiveForegroundHost {
    fun requestConsent(ticket: String): Boolean
    fun project(ticket: String, consent: Intent): Boolean
    fun nextScreenshot()
    fun closeCapture()
    fun closeService()
}

/**
 * Application-scoped entry point. The owner keeps the original role and conversation under
 * a unique call id. READY is the first point at which it should start recording.
 */
@MainThread
object LiveOverlay {
    private const val SERVICE = "io.sunaro.app.surface.live.SunaroLiveService"
    private const val ASSISTANT = "io.sunaro.app.surface.live.LiveAssistantActivity"
    internal const val TOKEN = "io.sunaro.app.live.TOKEN"

    private var application: Application? = null
    private val visibility = Visibility()
    private var command: ((String, LiveCommand) -> Unit)? = null
    private var frame: ((String, ByteArray, Long) -> Unit)? = null
    private var attachment: ((String, ByteArray) -> Unit)? = null
    private var service: LiveForegroundHost? = null

    internal val session = LiveOverlaySession(
        onCommand = { id, action -> command?.invoke(id, action) },
        onFrame = { id, jpeg, at -> frame?.invoke(id, jpeg, at) },
        onScreenshot = { id, jpeg -> attachment?.invoke(id, jpeg) },
        closeCapture = { service?.closeCapture() },
        closeService = {
            val host = service
            service = null
            host?.closeService()
        }
    )
    val state = session.state

    fun install(
        application: Application,
        onCommand: (sessionId: String, action: LiveCommand) -> Unit,
        onFrame: (sessionId: String, jpeg: ByteArray, capturedAt: Long) -> Unit,
        onScreenshot: (sessionId: String, jpeg: ByteArray) -> Unit
    ) {
        if (this.application != null) return
        this.application = application
        command = onCommand
        frame = onFrame
        attachment = onScreenshot
        application.registerActivityLifecycleCallbacks(visibility)
        ContextCompat.registerReceiver(application, object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_SCREEN_OFF) session.lock(true)
                else checkDevice(allowUnlock = true)
            }
        }, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        checkDevice(allowUnlock = true)
    }

    fun start(status: LiveCallStatus): Boolean {
        val app = application ?: return false
        if (!checkDevice() || !app.microphoneGranted()) return false
        val token = session.begin(status) ?: return false
        val intent = Intent().setClassName(app, SERVICE).putExtra(TOKEN, token)
        val accepted = runCatching { app.startForegroundService(intent) != null }.getOrDefault(false)
        if (!accepted) session.end(status.sessionId)
        return accepted
    }

    fun update(status: LiveCallStatus) = session.update(status)

    fun stop(sessionId: String) = session.end(sessionId)

    fun requestShare(sessionId: String): Boolean = request(sessionId, single = false)

    fun requestScreenshot(sessionId: String): Boolean = request(sessionId, single = true)

    fun stopSharing(sessionId: String) {
        if (state.value.call?.sessionId == sessionId) session.captureTicket?.let(session::revoked)
    }

    fun openAssistant(context: Context): Boolean {
        if (!checkDevice()) return false
        return launch(context, assistantIntent(context))
    }

    fun openAssistantSettings(context: Context): Boolean =
        launch(context, Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)) ||
            launch(context, Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))

    internal fun assistantIntent(context: Context): Intent = Intent().setClassName(context, ASSISTANT)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)

    private fun launch(context: Context, intent: Intent): Boolean = runCatching {
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        true
    }.getOrDefault(false)

    private fun request(sessionId: String, single: Boolean): Boolean {
        val host = service ?: return false
        if (!checkDevice()) return false
        if (single && session.snapshotNext(sessionId)) {
            host.nextScreenshot()
            return true
        }
        val ticket = session.request(sessionId, single) ?: return false
        if (host.requestConsent(ticket)) return true
        session.revoked(ticket)
        return false
    }

    internal fun completeConsent(ticket: String, consent: Intent?) {
        if (session.consentTicket != ticket || !checkDevice()) return
        if (consent == null) {
            session.revoked(ticket)
            return
        }
        if (!session.consumeConsent(ticket)) return
        if (service?.project(ticket, consent) != true) {
            session.revoked(ticket)
            application?.liveMessage(R.string.live_overlay_projection_failed)
        }
    }

    internal fun attached(host: LiveForegroundHost, token: String): Boolean {
        if (token != session.serviceToken || service != null || !checkDevice()) return false
        service = host
        if (session.ready(token)) return true
        service = null
        return false
    }

    internal fun assist(): Boolean = checkDevice() && application?.microphoneGranted() == true && session.assist()

    internal fun control(token: String, action: LiveCommand): Boolean {
        if (action != LiveCommand.END && !checkDevice()) return false
        return session.control(token, action)
    }

    /** Screen-on is insufficient on a device that still shows a keyguard. */
    internal fun checkDevice(allowUnlock: Boolean = false): Boolean {
        val app = application ?: return false
        val keyguard = app.getSystemService(KeyguardManager::class.java)
        val unlocked = app.getSystemService(PowerManager::class.java)?.isInteractive == true &&
            keyguard?.isKeyguardLocked == false && !keyguard.isDeviceLocked
        if (state.value.call != null && !app.microphoneGranted()) {
            session.serviceLost(session.serviceToken)
            app.liveMessage(R.string.live_overlay_mic_lost)
            session.checkDevice(unlocked, allowUnlock)
            return false
        }
        return session.checkDevice(unlocked, allowUnlock)
    }

    /** Recents may keep a live, RESUMED window on screen until the user
     * selects a task. Losing top-resumed differs from opening our own menu. */
    internal fun topChanged(activity: Activity, top: Boolean) = visibility.topChanged(activity, top)

    private class Visibility : Application.ActivityLifecycleCallbacks {
        private val started = WeakHashMap<Activity, Boolean>()

        fun topChanged(activity: Activity, top: Boolean) {
            if (activity !in started || activity.isChangingConfigurations) return
            started[activity] = top || activity.isInMultiWindowMode
            session.visibility(started.containsValue(true))
        }

        override fun onActivityStarted(activity: Activity) {
            started[activity] = true
            session.visibility(true)
            checkDevice(allowUnlock = true)
        }

        override fun onActivityStopped(activity: Activity) {
            started.remove(activity)
            if (!started.containsValue(true) && !activity.isChangingConfigurations) session.visibility(false)
        }

        override fun onActivityResumed(activity: Activity) {
            checkDevice(allowUnlock = true)
        }

        override fun onActivityDestroyed(activity: Activity) = onActivityStopped(activity)
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    }
}

internal fun Context.microphoneGranted() =
    checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

internal fun Context.liveMessage(resource: Int) {
    android.widget.Toast.makeText(applicationContext, resource, android.widget.Toast.LENGTH_LONG).show()
}
