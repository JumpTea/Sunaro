// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.panels

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.actuator.CapabilityTier
import io.sunaro.app.core.bus.Topics
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun CapabilityPanel(
    vm: SunaroViewModel,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val visuals = LocalSunaroVisuals.current
    val signals by vm.latestSignals.collectAsStateWithLifecycle()
    val plugins by vm.pluginStatuses.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val comfort by vm.comfort.collectAsStateWithLifecycle()

    var callLogGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALL_LOG) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val callLogLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        callLogGranted = granted
        if (granted) vm.refreshDigest()
    }

    val cardShape = visuals.shapes.card
    val bat = signals[Topics.HW_BATTERY]
    val visiblePlugins = plugins.filter {
        settings.showAdvancedTiers || it.descriptor.tier == CapabilityTier.L1_STANDARD
    }
    val actuators = vm.actuators()
    val dshGoInstalled = remember(settings.dshGoPackage) { vm.isDshGoInstalled() }

    SunaroSheet(
        title = stringResource(R.string.panel_capability_title),
        onDismiss = onDismiss
    ) {
        // Real-time battery telemetry
        SectionTitle(stringResource(R.string.section_hardware))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(cardShape)
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f), cardShape)
                .padding(14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            val batLine = if (bat != null) {
                val pct = bat.values["level"]?.takeIf { it.isFinite() }
                    ?.roundToInt()?.coerceIn(0, 100) ?: 0
                val temp = bat.values["tempC"]?.takeIf { it.isFinite() }
                    ?.let { String.format(Locale.US, "%.1f", it) } ?: "—"
                stringResource(R.string.widget_battery_fmt, pct, temp)
            } else {
                stringResource(R.string.widget_battery_pending)
            }
            Text(
                text = batLine,
                style = MaterialTheme.typography.bodyLarge,
                color = visuals.telemetry
            )
            if (comfort.dim > 0.01f || comfort.warmth > 0.01f) {
                PillButton(
                    text = stringResource(R.string.hint_comfort_reset),
                    onClick = vm::resetComfort
                )
            }
        }

        // Hot-pluggable capability plugins
        SectionTitle(stringResource(R.string.section_plugins))
        visiblePlugins.forEach { status ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(cardShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = status.descriptor.title,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    val tierText = if (status.descriptor.tier == CapabilityTier.L1_STANDARD) {
                        stringResource(R.string.tier_l1)
                    } else {
                        stringResource(R.string.tier_l2)
                    }
                    val runText = if (status.running) {
                        stringResource(R.string.status_running)
                    } else {
                        stringResource(R.string.status_idle)
                    }
                    Text(
                        text = "$tierText · $runText",
                        style = MaterialTheme.typography.labelSmall,
                        color = visuals.telemetry
                    )
                }
                Text(
                    text = status.descriptor.summary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = visuals.muted
                )
            }
        }

        // L1 Actuators
        SectionTitle(stringResource(R.string.section_actuators))
        actuators.forEach { act ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(cardShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.28f))
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = act.title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = if (act.available) stringResource(R.string.status_ready) else stringResource(R.string.status_need_perm),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (act.available) visuals.telemetry else visuals.muted
                )
            }
        }

        // Opt-in info permissions
        SectionTitle(stringResource(R.string.section_info_sources))
        PillButton(
            text = stringResource(R.string.action_open_notif_settings),
            onClick = {
                runCatching {
                    context.startActivity(
                        Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            },
            modifier = Modifier.fillMaxWidth()
        )
        if (callLogGranted) {
            Text(
                text = stringResource(R.string.hint_call_log_granted),
                style = MaterialTheme.typography.labelMedium,
                color = visuals.telemetry
            )
        } else {
            PillButton(
                text = stringResource(R.string.action_request_call_log),
                onClick = { callLogLauncher.launch(Manifest.permission.READ_CALL_LOG) },
                modifier = Modifier.fillMaxWidth()
            )
        }

        // Cloud brain configuration
        BrainSettingsSection(vm = vm)

        // Self-evolution rules & snapshots
        EvolutionSection(vm = vm)

        // Ecosystem partner card: DSH-GO
        SectionTitle(stringResource(R.string.section_partner))
        var details by remember { mutableStateOf(false) }
        DshGoHubCapsuleRow(dshGoInstalled, onDetailClick = { details = true })
        if (details) {
            DshGoDetailDialog(
                installed = dshGoInstalled,
                onOpenApp = { details = false; vm.openDshGo() },
                onOpenGitHub = { details = false; vm.openDshGoGitHub() },
                onDismiss = { details = false }
            )
        }
    }
}
