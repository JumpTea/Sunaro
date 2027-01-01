// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.settings

import android.content.Intent
import android.provider.Settings
import androidx.core.net.toUri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.ui.panels.BrainSettingsSection
import io.sunaro.app.ui.panels.EvolutionSection
import io.sunaro.app.ui.panels.HairlineDivider
import io.sunaro.app.ui.panels.PillButton
import io.sunaro.app.ui.panels.SectionTitle
import io.sunaro.app.ui.panels.SettingsGroupCard
import io.sunaro.app.ui.panels.ToggleRow
import io.sunaro.app.ui.panels.VisionBrainSettingsSection
import io.sunaro.app.ui.shell.SunaroViewModel
import kotlin.math.roundToInt

@Composable
internal fun DynamicIslandAndOrbSettings(vm: SunaroViewModel) {
    val context = LocalContext.current
    val settings by vm.settings.collectAsStateWithLifecycle()
    var canOverlay by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var enableAfterGrant by rememberSaveable { mutableStateOf(false) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) canOverlay = Settings.canDrawOverlays(context)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val overlaySettingsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        canOverlay = Settings.canDrawOverlays(context)
        if (enableAfterGrant && canOverlay) vm.setGlobalFloatingOrbEnabled(true)
        enableAfterGrant = false
    }
    fun openOverlayPermission(enableOrb: Boolean) {
        enableAfterGrant = enableOrb
        runCatching {
            overlaySettingsLauncher.launch(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, "package:${context.packageName}".toUri())
            )
        }.onFailure {
            enableAfterGrant = false
            vm.showBanner(context.getString(R.string.settings_overlay_unavailable))
        }
    }

    SettingsGroupCard {
        ToggleRow(
            label = stringResource(R.string.settings_dynamic_island_enabled),
            subtitle = stringResource(R.string.settings_dynamic_island_enabled_subtitle),
            checked = settings.dynamicIslandEnabled,
            onCheckedChange = vm::setDynamicIslandEnabled
        )
        HairlineDivider()
        ToggleRow(
            label = stringResource(R.string.settings_global_floating_orb_enabled),
            subtitle = stringResource(R.string.settings_global_floating_orb_enabled_subtitle),
            checked = settings.globalFloatingOrbEnabled && canOverlay,
            onCheckedChange = { wantEnable ->
                canOverlay = Settings.canDrawOverlays(context)
                if (wantEnable && !canOverlay) openOverlayPermission(enableOrb = true)
                else vm.setGlobalFloatingOrbEnabled(wantEnable)
            }
        )
        if (!canOverlay) {
            Text(
                stringResource(R.string.settings_floating_orb_permission_needed),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall
            )
            PillButton(
                text = stringResource(R.string.settings_floating_orb_open_permission),
                onClick = { openOverlayPermission(enableOrb = false) },
                modifier = Modifier.fillMaxWidth()
            )
        }
        if (settings.globalFloatingOrbEnabled && canOverlay) {
            HairlineDivider()
            ToggleRow(
                label = stringResource(R.string.settings_floating_orb_edge_snap),
                subtitle = stringResource(R.string.settings_floating_orb_edge_snap_subtitle),
                checked = settings.floatingOrbEdgeSnap,
                onCheckedChange = vm::setFloatingOrbEdgeSnap
            )
            LabeledSlider(
                label = stringResource(R.string.settings_floating_orb_idle_opacity),
                valueText = stringResource(
                    R.string.settings_floating_orb_idle_opacity_value,
                    (settings.floatingOrbIdleOpacity.coerceIn(0.35f, 1f) * 100f).roundToInt()
                ),
                value = settings.floatingOrbIdleOpacity,
                valueRange = 0.35f..1f,
                onValueChange = vm::setFloatingOrbIdleOpacity
            )
        }
    }
    SectionTitle(stringResource(R.string.settings_assistant_title))
    SettingsGroupCard {
        Text(
            stringResource(R.string.settings_assistant_hint),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall
        )
        PillButton(
            text = stringResource(R.string.settings_assistant_open),
            onClick = {
                val app = context.applicationContext as? io.sunaro.app.SunaroApp
                if (runCatching { app?.openAssistantSettings?.invoke(context) }.getOrNull() != true) {
                    vm.showBanner(context.getString(R.string.settings_assistant_unavailable))
                }
            },
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
internal fun ModelSettings(vm: SunaroViewModel) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    SettingsGroupCard {
        BrainSettingsSection(vm = vm)
        VisionBrainSettingsSection(vm = vm)
    }
    SettingsGroupCard {
        ToggleRow(
            label = stringResource(R.string.toggle_stream_reply),
            subtitle = stringResource(R.string.toggle_stream_reply_subtitle),
            checked = settings.streamReply,
            onCheckedChange = vm::setStreamReply
        )
    }

}

@Composable
internal fun MemorySettings(vm: SunaroViewModel) {
    val store = vm.core.profileBase
    val profile by store.state.collectAsStateWithLifecycle()
    val unreadable by store.unreadable.collectAsStateWithLifecycle()
    var editing by remember(store) { mutableStateOf(false) }
    BehaviorAndMemorySection(vm, startWithNim = false, editProfile = { editing = true })
    UserProfileBaseSection(profile, unreadable, onOpenEditor = { editing = true })
    if (editing) ProfileBaseEditor(store) { editing = false }

    // 7. Self-evolution rules & Dreaming cross-session memory
    SettingsGroupCard {
        EvolutionSection(vm = vm)
    }

    SettingsGroupCard {
        MemoryDreamSection(vm = vm)
    }
}
