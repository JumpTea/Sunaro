// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import io.sunaro.app.R
import io.sunaro.app.core.letters.LetterDelivery
import io.sunaro.app.ui.panels.PreferenceToggle
import io.sunaro.app.ui.theme.SunaroIcons
import io.sunaro.app.ui.theme.SunaroSpace
import io.sunaro.app.ui.theme.rememberActionHaptic

private enum class NotificationAccess { ALLOWED, APP_BLOCKED, CHANNEL_BLOCKED, QUIET }

@Composable
internal fun rememberInitiativeChoice(box: io.sunaro.app.core.letters.LetterBox): (Int) -> Unit {
    val context = LocalContext.current
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    return { level ->
        box.chooseIntelligence(level)
        if (level > 0 && Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED) {
            request.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

/** Check both system switches after returning from settings. Never write the user's preference on resume. */
@Composable
private fun notificationAccess(revision: Int = 0): NotificationAccess {
    val context = LocalContext.current
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    return remember(context, lifecycle, revision) {
        val manager = context.getSystemService(NotificationManager::class.java)
        runCatching {
            when {
                !manager.areNotificationsEnabled() -> NotificationAccess.APP_BLOCKED
                manager.getNotificationChannel(LetterDelivery.CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE ->
                    NotificationAccess.CHANNEL_BLOCKED
                (manager.getNotificationChannel(LetterDelivery.CHANNEL)?.importance
                    ?: NotificationManager.IMPORTANCE_HIGH) < NotificationManager.IMPORTANCE_HIGH ->
                    NotificationAccess.QUIET
                else -> NotificationAccess.ALLOWED
            }
        }.getOrDefault(NotificationAccess.APP_BLOCKED)
    }
}

@Composable
internal fun nimNotificationsActive(enabled: Boolean): Boolean =
    enabled && notificationAccess() in setOf(NotificationAccess.ALLOWED, NotificationAccess.QUIET)

@Composable
internal fun NimNotificationOption(enabled: Boolean, change: (Boolean) -> Unit) {
    val context = LocalContext.current
    val tap = rememberActionHaptic()
    var revision by remember { mutableIntStateOf(0) }
    var denied by rememberSaveable { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val system = notificationAccess(revision)
    val allowed = system == NotificationAccess.ALLOWED || system == NotificationAccess.QUIET
    val blocked = !allowed && (enabled || denied)
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        revision++
        denied = !granted
        change(granted)
    }
    fun openSettings() {
        val intent = if (system != NotificationAccess.APP_BLOCKED) {
            LetterDelivery.ensureChannel(context)
            Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_CHANNEL_ID, LetterDelivery.CHANNEL)
        } else Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        failed = runCatching {
            context.startActivity(intent.putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
        }.isFailure
    }
    val detail = when {
        enabled && system == NotificationAccess.QUIET -> R.string.nim_quiet_channel
        blocked && enabled -> R.string.preference_nim_system_blocked
        blocked -> R.string.mail_notifications_denied
        else -> R.string.preference_nim_notify
    }
    PreferenceToggle(SunaroIcons.Bell, stringResource(R.string.mail_notify), enabled && allowed, { desired ->
        when {
            !desired || allowed -> {
                denied = false
                change(desired)
            }
            blocked -> openSettings()
            Build.VERSION.SDK_INT >= 33 && system == NotificationAccess.APP_BLOCKED ->
                permission.launch(Manifest.permission.POST_NOTIFICATIONS)
            else -> denied = true
        }
    }, stringResource(detail))
    if (blocked || (enabled && allowed)) {
        Column(Modifier.padding(horizontal = SunaroSpace.md)) {
            TextButton({ tap(); openSettings() }) {
                Text(stringResource(if (blocked) R.string.preference_nim_open_system else R.string.nim_banner_settings))
            }
            if (enabled && allowed) TextButton({
                tap()
                LetterDelivery(context).testBanner()
            }) { Text(stringResource(R.string.nim_test_banner)) }
            if (blocked && enabled) TextButton({ tap(); change(false) }) {
                Text(stringResource(R.string.preference_nim_disable))
            }
            if (failed) Text(stringResource(R.string.preference_nim_settings_failed),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
    }
}
