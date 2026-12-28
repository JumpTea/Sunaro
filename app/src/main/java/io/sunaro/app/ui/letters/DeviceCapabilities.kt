// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import android.Manifest
import android.app.Activity
import android.app.Application
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.ContactsContract
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.connectors.DeviceCapability
import io.sunaro.app.core.digest.InboxAccess
import io.sunaro.app.core.letters.LetterDelivery
import io.sunaro.app.core.world.WorldProtocol
import io.sunaro.app.ui.gallery.requiredMediaPermissions
import io.sunaro.app.ui.panels.PreferenceIcons
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.settings.WorldSettingsSection
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.theme.SunaroIcons

internal fun DeviceCapability.enabled(vm: SunaroViewModel): Boolean {
    val context = vm.getApplication<Application>()
    fun granted(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    return when (this) {
        DeviceCapability.CALENDAR -> granted(Manifest.permission.READ_CALENDAR)
        DeviceCapability.ALARM -> vm.core.settings.current().letters.notify && nimCanNotify(context)
        DeviceCapability.MEDIA -> vm.core.mediaStore.access().any
        DeviceCapability.NOTIFICATIONS -> InboxAccess.notificationsAllowed(context)
        DeviceCapability.HOME -> with(vm.worldConfig.value) {
            homeAssistant.enabled || mqtt.enabled || webhook.enabled ||
                vm.worldNodes.value.any { it.protocol == WorldProtocol.HOME_ASSISTANT ||
                    it.protocol == WorldProtocol.MQTT || it.protocol == WorldProtocol.WEBHOOK } ||
                (ble.enabled && (Build.VERSION.SDK_INT < 31 || granted(Manifest.permission.BLUETOOTH_CONNECT)))
        }
        DeviceCapability.DIAL -> true // Only a system picker and ACTION_DIAL. No standing grant.
        DeviceCapability.CALLS -> granted(Manifest.permission.READ_CALL_LOG)
    }
}

internal fun DeviceCapability.icon() = when (this) {
    DeviceCapability.CALENDAR -> SunaroIcons.Plans
    DeviceCapability.ALARM -> PreferenceIcons.Clock
    DeviceCapability.MEDIA -> SunaroIcons.Photo
    DeviceCapability.NOTIFICATIONS -> SunaroIcons.Bell
    DeviceCapability.HOME -> SunaroIcons.Home
    DeviceCapability.DIAL -> SunaroIcons.Handset
    DeviceCapability.CALLS -> SunaroIcons.History
}

@Composable
internal fun DeviceCapabilities(vm: SunaroViewModel) {
    DeviceCapability.entries.forEach { item ->
        DeviceControl(vm, item) { enabled, action ->
            val status = when {
                item == DeviceCapability.DIAL -> R.string.ui_cap_dial_available
                !enabled -> R.string.ui_cap_off
                item == DeviceCapability.MEDIA && !vm.core.mediaStore.access().full -> R.string.ui_cap_partial
                else -> R.string.ui_cap_on
            }
            val label = when {
                item == DeviceCapability.DIAL -> R.string.ui_cap_dial_open
                enabled -> R.string.ui_cap_manage
                else -> R.string.ui_cap_enable
            }
            CapabilityRow(item.icon(), stringResource(item.title), stringResource(item.reason),
                stringResource(status), stringResource(label), onAction = action)
        }
    }
}

/** Request launchers are reachable only from a foreground button. Resume merely re-reads grants. */
@Composable
internal fun DeviceControl(
    vm: SunaroViewModel, item: DeviceCapability, content: @Composable (Boolean, () -> Unit) -> Unit
) {
    val context = LocalContext.current
    val world by vm.worldConfig.collectAsStateWithLifecycle()
    val nodes by vm.worldNodes.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    var revision by remember { mutableIntStateOf(0) }
    var denied by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var manage by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { revision++ }
    val active = remember(vm, item, revision, world, nodes, settings.letters.notify) { item.enabled(vm) }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        revision++
        denied = grants.values.none { it }
        if (item == DeviceCapability.ALARM && grants[Manifest.permission.POST_NOTIFICATIONS] == true) {
            vm.core.letters.change { it.copy(notify = true) }
        }
    }
    fun open(intent: Intent) {
        failed = runCatching { context.startActivity(intent) }.isFailure
    }
    fun appSettings() = open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.fromParts("package", context.packageName, null)))
    val pickNumber = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val uri = result.data?.data
        // Only accept the single phone row returned by the system contacts provider.
        val number = runCatching {
            require(uri != null && uri.scheme == "content" && uri.authority == ContactsContract.AUTHORITY)
            context.contentResolver.query(uri, arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER),
                null, null, null)?.use { cursor ->
                if (cursor.count == 1 && cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()?.replace(Regex("""[ ()-]"""), "")
        if (number != null && number.matches(Regex("""\+?[0-9]{3,20}""")))
            open(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null)))
        else failed = true
    }
    if (manage) SunaroSheet(stringResource(item.title), { manage = false }) {
        if (item == DeviceCapability.HOME) WorldSettingsSection(vm)
        else NimNotificationOption(settings.letters.notify) { allow -> vm.core.letters.change { it.copy(notify = allow) } }
    }
    content(active) {
        failed = false
        try {
            when (item) {
                DeviceCapability.HOME -> manage = true
                DeviceCapability.NOTIFICATIONS -> open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                DeviceCapability.DIAL -> pickNumber.launch(Intent(Intent.ACTION_PICK).setType(
                    ContactsContract.CommonDataKinds.Phone.CONTENT_TYPE))
                DeviceCapability.ALARM -> when {
                    active -> manage = true
                    Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                        PackageManager.PERMISSION_GRANTED -> permissions.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
                    !nimCanNotify(context) -> manage = true
                    else -> vm.core.letters.change { it.copy(notify = true) }
                }
                else -> if (active) appSettings() else permissions.launch(when (item) {
                    DeviceCapability.CALENDAR -> arrayOf(Manifest.permission.READ_CALENDAR)
                    DeviceCapability.CALLS -> arrayOf(Manifest.permission.READ_CALL_LOG)
                    DeviceCapability.MEDIA -> requiredMediaPermissions()
                    else -> error("Unexpected runtime permission")
                })
            }
        } catch (_: RuntimeException) {
            failed = true
        }
    }
    if (failed) Text(stringResource(R.string.ui_cap_failed), color = MaterialTheme.colorScheme.error)
    if (denied && !active) {
        HubHint(stringResource(R.string.ui_cap_denied))
        TextButton(::appSettings) { Text(stringResource(R.string.ui_cap_settings)) }
    }
}

private fun nimCanNotify(context: android.content.Context) = runCatching {
    val manager = context.getSystemService(NotificationManager::class.java)
    manager.areNotificationsEnabled() &&
        manager.getNotificationChannel(LetterDelivery.CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
}.getOrDefault(false)
