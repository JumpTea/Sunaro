// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.surface.live

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import io.sunaro.app.R
import io.sunaro.app.core.live.LiveCommand
import io.sunaro.app.core.live.LiveConnection
import io.sunaro.app.core.live.LiveOverlay
import io.sunaro.app.core.live.LiveOverlayState
import io.sunaro.app.withAppLanguage

internal const val LIVE_NOTIFICATION = 0x534c
private const val CHANNEL = "sunaro_live_calls"
private const val STOP = "stop"
internal const val OPEN = "open"
internal const val CONSENT = "consent"

internal fun Context.callSummary(state: LiveOverlayState): String {
    val call = state.call
    return when {
        state.locked -> getString(R.string.live_overlay_paused)
        !state.ready || call == null -> getString(R.string.live_overlay_connect)
        else -> listOfNotNull(
            when {
                state.sharing -> getString(R.string.live_overlay_sharing)
                state.capturePending && LiveOverlay.session.singleCapture && LiveOverlay.session.consentTicket == null ->
                    getString(R.string.live_overlay_single)
                state.capturePending -> getString(R.string.live_overlay_requested)
                call.videoPaused -> getString(R.string.live_overlay_video_paused)
                else -> null
            },
            getString(when (call.connection) {
                LiveConnection.CONNECTING -> R.string.live_overlay_connect
                LiveConnection.RECONNECTING -> R.string.live_call_reconnecting
                LiveConnection.PAUSED -> R.string.live_call_paused
                LiveConnection.ONLINE -> if (call.muted) R.string.live_overlay_muted else R.string.live_overlay_listen
            })
        ).joinToString(" · ")
    }
}

internal class LiveNotification(service: Context) {
    private val context = service.withAppLanguage()
    private val manager = requireNotNull(context.getSystemService(NotificationManager::class.java))
    private val startedAt = System.currentTimeMillis()

    init {
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.live_overlay_channel), NotificationManager.IMPORTANCE_LOW)
                .apply {
                    setSound(null, null)
                    enableVibration(false)
                    setShowBadge(false)
                }
        )
    }

    fun enabled(): Boolean = manager.areNotificationsEnabled() &&
        manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE

    fun build(state: LiveOverlayState, promote: Boolean): Notification {
        val session = LiveOverlay.session
        val token = session.controlToken
        val end = broadcast(LiveCommand.END.name, token)
        val title = context.getString(R.string.live_overlay_name)
        val builder = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_live_island)
            .setContentTitle(title)
            .setContentText(context.callSummary(state))
            .setContentIntent(activity(OPEN, token))
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setWhen(startedAt)
            .setUsesChronometer(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_CALL)
        if (Build.VERSION.SDK_INT >= 31) {
            val caller = Person.Builder().setName(title).setBot(true).build()
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                .setStyle(Notification.CallStyle.forOngoingCall(caller, end))
        }
        if (Build.VERSION.SDK_INT >= 36 && promote &&
            runCatching { manager.canPostPromotedNotifications() }.getOrDefault(false)
        ) {
            // SDK 36.0 exposes short text. The promotion setter arrived in a later SDK.
            builder.extras.putBoolean("android.requestPromotedOngoing", true)
            if (state.sharing) builder.setShortCriticalText(context.getString(R.string.live_overlay_sharing))
        }
        if (!state.locked) {
            val muted = state.call?.muted == true
            val action = if (muted) LiveCommand.UNMUTE else LiveCommand.MUTE
            builder.addAction(button(
                if (muted) R.string.live_overlay_unmute else R.string.live_overlay_mute,
                broadcast(action.name, token)
            ))
            val ticket = session.captureTicket
            when {
                ticket == null -> Unit
                session.consentTicket != null -> builder.addAction(
                    button(R.string.live_overlay_request, activity(CONSENT, ticket))
                )
                else -> builder.addAction(button(
                    if (state.sharing) R.string.live_overlay_stop else R.string.live_overlay_stop_capture,
                    broadcast(STOP, ticket)
                ))
            }
        }
        if (Build.VERSION.SDK_INT < 31) builder.addAction(button(R.string.live_overlay_end, end))
        return builder.build()
    }

    private fun button(label: Int, intent: PendingIntent): Notification.Action =
        Notification.Action.Builder(null, context.getString(label), intent).build()

    private fun broadcast(action: String, nonce: String): PendingIntent = PendingIntent.getBroadcast(
        context, 0, controlIntent(context, LiveNotificationReceiver::class.java, action, nonce),
        PendingIntent.FLAG_IMMUTABLE
    )

    private fun activity(action: String, nonce: String): PendingIntent = PendingIntent.getActivity(
        context, 0, controlIntent(context, LiveActionActivity::class.java, action, nonce)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE
    )
}

/** PendingIntent identity includes the per-call (or per-projection) nonce, never conversation data. */
internal fun controlIntent(context: Context, target: Class<*>, action: String, nonce: String): Intent =
    Intent(context, target).setAction(action).setData(Uri.Builder().scheme("sunaro-live")
        .authority("control").appendPath(nonce).build())

class LiveNotificationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val token = intent.data?.lastPathSegment ?: return
        when (intent.action) {
            STOP -> LiveOverlay.session.revoked(token)
            LiveCommand.END.name -> LiveOverlay.control(token, LiveCommand.END)
            LiveCommand.MUTE.name -> LiveOverlay.control(token, LiveCommand.MUTE)
            LiveCommand.UNMUTE.name -> LiveOverlay.control(token, LiveCommand.UNMUTE)
        }
    }
}
