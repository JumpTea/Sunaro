// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.surface.island

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import io.sunaro.app.R
import io.sunaro.app.core.desk.DeskLaunchContract
import io.sunaro.app.core.surface.LiveIslandSnapshot
import io.sunaro.app.core.surface.islandLabel

class LiveIslandNotificationPublisher(private val app: Context) {
    private val manager = app.getSystemService(NotificationManager::class.java)

    fun sync(enabled: Boolean, snapshot: LiveIslandSnapshot) {
        val notifications = manager ?: return
        val title = snapshot.safeLockscreenTitle
        try {
            if (!enabled || !snapshot.active || title.isBlank() ||
                title != snapshot.kind?.let { app.getString(it.islandLabel()) } ||
                (Build.VERSION.SDK_INT >= 33 && app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                    PackageManager.PERMISSION_GRANTED) || !notifications.areNotificationsEnabled()
            ) {
                notifications.cancel(ID)
                return
            }
            val channel = NotificationChannel(CHANNEL, app.getString(R.string.ui_island_channel),
                NotificationManager.IMPORTANCE_LOW).apply {
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            }
            notifications.createNotificationChannel(channel)
            val intent = DeskLaunchContract.mainIntent(app)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(DeskLaunchContract.EXTRA_OPEN_TARGET, snapshot.launchTarget)
            val pending = PendingIntent.getActivity(app, ID, intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val builder = NotificationCompat.Builder(app, CHANNEL)
                .setSmallIcon(R.drawable.ic_live_island)
                .setContentIntent(pending)
                .setContentTitle(title)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            val notification = builder.build()
            notifications.notify(ID, if (Build.VERSION.SDK_INT >= 36) liveUpdate(notification, title) else notification)
        } catch (_: SecurityException) {
            // Notification permission can change between the permission check and the binder call.
        }
    }

    @RequiresApi(36)
    private fun liveUpdate(notification: Notification, title: String): Notification {
        val builder = Notification.Builder.recoverBuilder(app, notification)
            .setShortCriticalText(title.substringBefore(' '))
        // The base 36 SDK only has the short-text setter. Where the platform setter is
        // absent, use the same request extra as AndroidX setRequestPromotedOngoing(true).
        val promoted = runCatching {
            Notification.Builder::class.java.getMethod("setRequestPromotedOngoing", Boolean::class.javaPrimitiveType)
                .invoke(builder, true)
        }
        if (promoted.isFailure) builder.extras.putBoolean("android.requestPromotedOngoing", true)
        return builder.build()
    }

    private companion object {
        const val CHANNEL = "sunaro_live_island"
        const val ID = 0x5349
    }
}
