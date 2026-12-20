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
    val signals by vm.latestSignals.collectAsStateWithLifecycle()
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

    val bat = signals[Topics.HW_BATTERY]
    // 3. Eye-comfort sliders + Cross-app Global Floating Overlay
    SectionTitle(stringResource(R.string.section_hardware))
    SettingsGroupCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            val batLine = if (bat != null) {
                val pct = bat.values["level"]?.toInt() ?: 0
                val temp = String.format(Locale.US, "%.1f", bat.values["tempC"] ?: 0.0)
                stringResource(R.string.widget_battery_fmt, pct, temp)
            } else {
                stringResource(R.string.widget_battery_pending)
            }
            Text(
                text = batLine,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (comfort.dim > 0.01f || comfort.warmth > 0.01f) {
                PillButton(
                    text = stringResource(R.string.hint_comfort_reset),
                    onClick = vm::resetComfort
                )
            }
        }
        HairlineDivider()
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
internal fun DeviceStatusSettings(vm: SunaroViewModel) {
    val context = LocalContext.current
    val visuals = LocalSunaroVisuals.current
    val plugins by vm.pluginStatuses.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    var refreshTick by remember { mutableIntStateOf(0) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refreshTick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val visiblePlugins = plugins.filter {
        settings.showAdvancedTiers || it.descriptor.tier == CapabilityTier.L1_STANDARD
    }
    val actuators = remember(settings.showAdvancedTiers, refreshTick) { vm.actuators() }

    // 6. Smart sensing plugins & actuators
    SectionTitle(stringResource(R.string.section_plugins))
    SettingsGroupCard {
        visiblePlugins.forEachIndexed { idx, status ->
            if (idx > 0) HairlineDivider()
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = status.descriptor.title,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = if (status.running) stringResource(R.string.status_running) else stringResource(R.string.status_idle),
                        style = MaterialTheme.typography.labelSmall,
                        color = visuals.telemetry
                    )
                }
                Text(
                    text = status.descriptor.summary,
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                    color = visuals.muted
                )
            }
        }
    }

    SectionTitle(stringResource(R.string.section_actuators))
    SettingsGroupCard {
        actuators.forEachIndexed { idx, act ->
            if (idx > 0) HairlineDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        if (!act.available) {
                            Modifier.clickable {
                                val intent = if (act.id == "l1.dnd") {
                                    Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
                                } else {
                                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                        data = Uri.fromParts("package", context.packageName, null)
                                    }
                                }
                                runCatching {
                                    context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                }
                            }
                        } else {
                            Modifier
                        }
                    )
                    .padding(vertical = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = act.title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = if (act.available) stringResource(R.string.status_ready) else "${stringResource(R.string.status_need_perm)} ›",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (act.available) visuals.telemetry else MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

@Composable
internal fun MemorySettings(vm: SunaroViewModel) {
    // 7. Self-evolution rules & Dreaming cross-session memory
    SettingsGroupCard {
        EvolutionSection(vm = vm)
    }

    SettingsGroupCard {
        MemoryDreamSection(vm = vm)
    }
}
