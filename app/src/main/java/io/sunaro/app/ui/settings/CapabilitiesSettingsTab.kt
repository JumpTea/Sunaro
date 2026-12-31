// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.settings

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.net.toUri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.actuator.CapabilityTier
import io.sunaro.app.core.bus.Topics
import io.sunaro.app.ui.panels.BrainSettingsSection
import io.sunaro.app.ui.panels.EvolutionSection
import io.sunaro.app.ui.panels.HairlineDivider
import io.sunaro.app.ui.panels.PillButton
import io.sunaro.app.ui.panels.SectionTitle
import io.sunaro.app.ui.panels.SettingsGroupCard
import io.sunaro.app.ui.panels.ToggleRow
import io.sunaro.app.ui.panels.VisionBrainSettingsSection
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import java.util.Locale
import kotlin.math.roundToInt

@Composable
internal fun ComfortSettings(vm: SunaroViewModel) {
    val context = LocalContext.current
    val settings by vm.settings.collectAsStateWithLifecycle()
    val comfort by vm.comfort.collectAsStateWithLifecycle()

    var canOverlay by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                canOverlay = Settings.canDrawOverlays(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val overlaySettingsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        canOverlay = Settings.canDrawOverlays(context)
        if (canOverlay) vm.setGlobalComfortOverlay(true)
    }

    SectionTitle(stringResource(R.string.item_comfort))
    SettingsGroupCard {
        LabeledSlider(
            label = stringResource(R.string.label_comfort_warmth),
            valueText = "${(comfort.warmth * 100f).roundToInt()}%",
            value = comfort.warmth,
            valueRange = 0f..0.6f,
            onValueChange = vm::setComfortWarmth
        )
        LabeledSlider(
            label = stringResource(R.string.label_comfort_dim),
            valueText = "${(comfort.dim * 100f).roundToInt()}%",
            value = comfort.dim,
            valueRange = 0f..0.7f,
            onValueChange = vm::setComfortDim
        )
        if (comfort.dim > 0.01f || comfort.warmth > 0.01f) {
            PillButton(text = stringResource(R.string.hint_comfort_reset), onClick = vm::resetComfort)
        }
        HairlineDivider()
        ToggleRow(
            label = stringResource(R.string.toggle_global_overlay),
            subtitle = stringResource(R.string.toggle_global_overlay_subtitle),
            checked = settings.globalComfortOverlay && canOverlay,
            onCheckedChange = { wantEnable ->
                canOverlay = Settings.canDrawOverlays(context)
                if (wantEnable && !canOverlay) {
                    val intent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        "package:${context.packageName}".toUri()
                    )
                    overlaySettingsLauncher.launch(intent)
                } else {
                    vm.setGlobalComfortOverlay(wantEnable)
                }
            }
        )
        if (!canOverlay && settings.globalComfortOverlay) {
            PillButton(
                text = stringResource(R.string.action_grant_overlay_perm),
                onClick = {
                    val intent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        "package:${context.packageName}".toUri()
                    )
                    overlaySettingsLauncher.launch(intent)
                },
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
internal fun DynamicIslandAndOrbSettings(vm: SunaroViewModel) {
    val context = LocalContext.current
    val settings by vm.settings.collectAsStateWithLifecycle()
    var canOverlay by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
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
        if (canOverlay) vm.setGlobalFloatingOrbEnabled(true)
    }
    fun openOverlayPermission() {
        overlaySettingsLauncher.launch(
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, "package:${context.packageName}".toUri())
        )
    }

    SectionTitle(stringResource(R.string.settings_dynamic_island_orb_title))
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
                if (wantEnable && !canOverlay) openOverlayPermission()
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
                onClick = ::openOverlayPermission,
                modifier = Modifier.fillMaxWidth()
            )
        }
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
