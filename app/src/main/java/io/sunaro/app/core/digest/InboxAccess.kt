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
import kotlinx.coroutines.CancellationException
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
            calls = runCatching {
                context.checkSelfPermission(Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED
            }.getOrDefault(false),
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

        internal fun folderId(tree: String): String {
            val bytes = if (!hasUnpairedSurrogate(tree)) {
                tree.toByteArray(Charsets.UTF_8)
            } else {
                // Prefix 0xFF never occurs in well-formed UTF-8, so malformed UTF-16 input
                // stays collision-free against valid strings while preserving old hashes.
                val out = ByteArray(1 + tree.length * 2)
                out[0] = 0xFF.toByte()
                for (i in tree.indices) {
                    val code = tree[i].code
                    out[1 + i * 2] = (code ushr 8).toByte()
                    out[2 + i * 2] = code.toByte()
                }
                out
            }
            return java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString(MessageDigest.getInstance("SHA-256").digest(bytes))
        }

        private fun hasUnpairedSurrogate(text: String): Boolean {
            var i = 0
            while (i < text.length) {
                val c = text[i]
                when {
                    c.isHighSurrogate() -> {
                        if (i + 1 >= text.length || !text[i + 1].isLowSurrogate()) return true
                        i += 2
                    }
                    c.isLowSurrogate() -> return true
                    else -> i++
                }
            }
            return false
        }

        private const val LISTENERS = "enabled_notification_listeners"

        internal fun observe(
            scope: CoroutineScope, context: Context, settings: StateFlow<CoreSettings>, engine: DigestEngine
        ) {
            scope.launch(Dispatchers.IO) {
                val changes = object : ContentObserver(null) {
                    override fun onChange(selfChange: Boolean) {
                        scope.launch {
                            try {
                                engine.reconcile()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                            }
                        }
                    }
                }
                val resolver = context.contentResolver
                val observing = runCatching {
                    resolver.registerContentObserver(Settings.Secure.getUriFor(LISTENERS), false, changes)
                }.isSuccess
                try {
                    settings.map { Triple(it.notifFilter, it.transcript, it.access.cloudDigest) }
                        .distinctUntilChanged().collect {
                            try {
                                engine.reconcile()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                            }
                        }
                } finally {
                    if (observing) resolver.unregisterContentObserver(changes)
                }
            }
        }
    }
}
