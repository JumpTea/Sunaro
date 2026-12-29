// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.settings

import io.sunaro.app.uiString
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.ui.digest.isNotificationTapEnabled
import io.sunaro.app.ui.hub.MobileHubEntry
import io.sunaro.app.ui.panels.HairlineDivider
import io.sunaro.app.ui.panels.PillButton
import io.sunaro.app.ui.panels.SectionTitle
import io.sunaro.app.ui.panels.SettingsGroupCard
import io.sunaro.app.ui.panels.ToggleRow
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.theme.LocalSunaroVisuals

@Composable
internal fun DigestAndSourcesSection(vm: SunaroViewModel) {
    val context = LocalContext.current
    val visuals = LocalSunaroVisuals.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val settings by vm.settings.collectAsStateWithLifecycle()

    var notifEnabled by remember { mutableStateOf(isNotificationTapEnabled(context)) }
    var callLogGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALL_LOG) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                notifEnabled = isNotificationTapEnabled(context)
                callLogGranted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.READ_CALL_LOG
                ) == PackageManager.PERMISSION_GRANTED
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val callLogLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        callLogGranted = granted
        if (granted) vm.refreshDigest()
    }

    val transcriptTreeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            vm.setTranscriptFolder(treeUri.toString())
        }
    }

    SectionTitle(stringResource(R.string.section_info_sources))
    MobileHubEntry()
    SettingsGroupCard {
        ToggleRow(
            label = stringResource(R.string.toggle_bg_digest),
            subtitle = stringResource(R.string.toggle_bg_digest_subtitle),
            checked = settings.backgroundDigestEnabled,
            onCheckedChange = { vm.setBackgroundDigest(it) }
        )
        if (settings.backgroundDigestEnabled) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.50f))
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                listOf(
                    15 to R.string.interval_15m,
                    30 to R.string.interval_30m,
                    60 to R.string.interval_60m
                ).forEach { (mins, labelRes) ->
                    SegmentTabButton(
                        label = stringResource(labelRes),
                        selected = settings.digestIntervalMin == mins,
                        onClick = { vm.setBackgroundDigest(true, mins) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
        HairlineDivider()
        Text(
            text = if (notifEnabled) uiString(R.string.ui_advanced_and_digest_section_notification_access_live_message_summaries) else uiString(R.string.ui_advanced_and_digest_section_notification_access_off),
            style = MaterialTheme.typography.labelSmall,
            color = if (notifEnabled) visuals.telemetry else visuals.muted
        )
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
                style = MaterialTheme.typography.labelSmall,
                color = visuals.telemetry
            )
        } else {
            PillButton(
                text = stringResource(R.string.action_request_call_log),
                onClick = { callLogLauncher.launch(Manifest.permission.READ_CALL_LOG) },
                modifier = Modifier.fillMaxWidth()
            )
        }
        HairlineDivider()
        ToggleRow(
            label = stringResource(R.string.toggle_transcript_source),
            subtitle = stringResource(R.string.toggle_transcript_subtitle),
            checked = settings.transcript.enabled,
            onCheckedChange = vm::setTranscriptEnabled
        )
        PillButton(
            text = stringResource(R.string.action_pick_transcript_folder),
            onClick = { transcriptTreeLauncher.launch(null) },
            modifier = Modifier.fillMaxWidth()
        )
        if (settings.transcript.treeUri.isNotBlank()) {
            Text(
                text = stringResource(R.string.hint_transcript_folder_selected),
                style = MaterialTheme.typography.labelSmall,
                color = visuals.telemetry
            )
            ToggleRow(
                label = stringResource(R.string.toggle_cloud_transcribe),
                subtitle = stringResource(R.string.toggle_cloud_transcribe_subtitle),
                checked = settings.transcript.cloudTranscribe,
                onCheckedChange = vm::setCloudTranscribe
            )
        }
    }
}

@Composable
internal fun PartnerAndAdvancedSection(vm: SunaroViewModel) {
    val visuals = LocalSunaroVisuals.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val settings by vm.settings.collectAsStateWithLifecycle()
    var customPkg by remember(settings.dshGoPackage) { mutableStateOf(settings.dshGoPackage) }
    var resumeTick by remember { mutableIntStateOf(0) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                resumeTick++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val resolvedPkg = remember(settings.dshGoPackage, resumeTick) { vm.resolvedDshGoPackage() }

    SectionTitle(stringResource(R.string.section_advanced))
    SettingsGroupCard {
        Text(
            text = if (resolvedPkg != null) {
                stringResource(R.string.label_dshgo_status_found, resolvedPkg)
            } else {
                stringResource(R.string.label_dshgo_status_missing)
            },
            style = MaterialTheme.typography.labelMedium,
            color = if (resolvedPkg != null) visuals.telemetry else visuals.muted
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = customPkg,
                onValueChange = { customPkg = it },
                placeholder = { Text(stringResource(R.string.hint_dshgo_custom_pkg)) },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            PillButton(
                text = stringResource(R.string.action_save_dshgo_pkg),
                onClick = {
                    vm.setDshGoPackage(customPkg)
                    vm.showBanner(uiString(R.string.ui_advanced_and_digest_section_dsh_go_package_name_saved))
                }
            )
        }
        HairlineDivider()
        ToggleRow(
            label = stringResource(R.string.toggle_advanced_tiers),
            subtitle = stringResource(R.string.toggle_advanced_tiers_subtitle),
            checked = settings.showAdvancedTiers,
            onCheckedChange = vm::setShowAdvancedTiers
        )
        if (settings.showAdvancedTiers) {
            ToggleRow(
                label = stringResource(R.string.toggle_l2_shizuku),
                subtitle = vm.l2StatusSummary(),
                checked = settings.l2Enabled,
                onCheckedChange = vm::setL2Enabled
            )
            if (settings.l2Enabled && vm.isL2ServiceAlive() && !vm.hasL2Permission()) {
                PillButton(
                    text = stringResource(R.string.action_request_shizuku),
                    emphasized = true,
                    onClick = { vm.requestL2Permission() },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}
