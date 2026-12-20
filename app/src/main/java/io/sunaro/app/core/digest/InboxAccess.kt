// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.digest

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.provider.Settings
import io.sunaro.app.core.CoreSettings
import io.sunaro.app.core.NotificationFilterConfig
import io.sunaro.app.core.TranscriptConfig
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Capture and display decisions apply to this app component and the currently approved directory. */
data class InboxAccess(
    val notifications: Boolean = false,
    val calls: Boolean = false,
    val folder: String? = null,
    val filter: NotificationFilterConfig = NotificationFilterConfig()
) {
    private val notificationFilter = NotificationFilter { filter }

    fun allows(item: InfoItem) = when (item.kind) {
        InfoSourceKind.NOTIFICATION -> notifications && notificationFilter.includes(item)
        InfoSourceKind.CALL_LOG -> calls
        InfoSourceKind.TRANSCRIPT -> !folder.isNullOrBlank() && item.id.startsWith("transcript:$folder:")
    }

    companion object {
        fun read(context: Context, settings: CoreSettings) = InboxAccess(
            notifications = notificationsAllowed(context),
            calls = context.checkSelfPermission(Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED,
            folder = approvedFolder(context, settings.transcript),
            filter = settings.notifFilter
        )

        fun notificationsAllowed(context: Context): Boolean = runCatching {
            val expected = ComponentName(context.packageName, NOTIFICATION_TAP_SERVICE_CLASS)
            Settings.Secure.getString(context.contentResolver, LISTENERS).orEmpty().split(':')
                .any { ComponentName.unflattenFromString(it) == expected }
        }.getOrDefault(false)

        fun approvedFolder(context: Context, config: TranscriptConfig): String? {
            if (!config.enabled || config.treeUri.isBlank()) return null
            return runCatching {
                if (context.contentResolver.persistedUriPermissions.any {
                        it.isReadPermission && it.uri.toString() == config.treeUri
                    }) folderId(config.treeUri) else null
            }.getOrNull()
        }

        internal fun folderId(tree: String) = java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(tree.toByteArray()))

        private const val LISTENERS = "enabled_notification_listeners"

        internal fun observe(
            scope: CoroutineScope, context: Context, settings: StateFlow<CoreSettings>, engine: DigestEngine
        ) {
            scope.launch(Dispatchers.IO) {
                val changes = object : ContentObserver(null) {
                    override fun onChange(selfChange: Boolean) {
                        scope.launch { engine.reconcile() }
                    }
                }
                val resolver = context.contentResolver
                val observing = runCatching {
                    resolver.registerContentObserver(Settings.Secure.getUriFor(LISTENERS), false, changes)
                }.isSuccess
                try {
                    settings.map { Triple(it.notifFilter, it.transcript, it.access.cloudDigest) }
                        .distinctUntilChanged().collect { engine.reconcile() }
                } finally {
                    if (observing) resolver.unregisterContentObserver(changes)
                }
            }
        }
    }
}
