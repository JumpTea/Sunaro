// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.settings

import io.sunaro.app.uiString
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.world.NodeKind
import io.sunaro.app.core.world.hasDuplicateNameIn
import io.sunaro.app.core.world.isOfflineOrUnavailable
import io.sunaro.app.core.world.protocolDisplayName
import io.sunaro.app.core.world.quickVerb
import io.sunaro.app.core.world.sanitizeForDisplay
import io.sunaro.app.core.world.stateDisplayLabel
import io.sunaro.app.core.world.WorldProtocol
import io.sunaro.app.ui.panels.HairlineDivider
import io.sunaro.app.ui.panels.PillButton
import io.sunaro.app.ui.panels.SectionTitle
import io.sunaro.app.ui.panels.SettingsGroupCard
import io.sunaro.app.ui.panels.ToggleRow
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.theme.LocalSunaroVisuals

private enum class WorldProtocolTab {
    MQTT,
    WEBHOOK,
    LOCAL
}

@Composable
fun WorldSettingsSection(vm: SunaroViewModel) {
    val context = LocalContext.current
    val visuals = LocalSunaroVisuals.current
    val worldCfg by vm.worldConfig.collectAsStateWithLifecycle()
    val nodes by vm.worldNodes.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableStateOf(WorldProtocolTab.MQTT) }

    var bleGranted by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    val blePermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        bleGranted = granted
        if (granted) vm.setBleEnabled(true)
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                bleGranted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.BLUETOOTH_CONNECT
                ) == PackageManager.PERMISSION_GRANTED
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    SectionTitle(stringResource(R.string.section_world))
    Text(
        text = uiString(R.string.ui_world_settings_section_read_device_status_lights_switches),
        style = MaterialTheme.typography.bodySmall,
        color = visuals.muted,
        modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
    )
    HomeConnection(vm)
    var advanced by rememberSaveable { mutableStateOf(false) }
    SettingsGroupCard {
        ToggleRow(
            label = stringResource(R.string.ha_advanced),
            subtitle = stringResource(R.string.ha_advanced_info),
            checked = advanced,
            onCheckedChange = { advanced = it }
        )
        if (advanced) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.50f))
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                SegmentTabButton(
                    label = stringResource(R.string.world_tab_mqtt),
                    selected = tab == WorldProtocolTab.MQTT,
                    onClick = { tab = WorldProtocolTab.MQTT },
                    modifier = Modifier.weight(0.85f)
                )
                SegmentTabButton(
                    label = stringResource(R.string.world_tab_webhook),
                    selected = tab == WorldProtocolTab.WEBHOOK,
                    onClick = { tab = WorldProtocolTab.WEBHOOK },
                    modifier = Modifier.weight(1.25f)
                )
                SegmentTabButton(
                    label = stringResource(R.string.world_tab_local),
                    selected = tab == WorldProtocolTab.LOCAL,
                    onClick = { tab = WorldProtocolTab.LOCAL },
                    modifier = Modifier.weight(1.3f)
                )
            }

            when (tab) {
                WorldProtocolTab.MQTT -> MqttForm(worldCfg = worldCfg, vm = vm)
                WorldProtocolTab.WEBHOOK -> WebhookForm(worldCfg = worldCfg, vm = vm)
                WorldProtocolTab.LOCAL -> {
                    var nfcTagId by remember(worldCfg.nfc.lastScannedTag) {
                        mutableStateOf(worldCfg.nfc.lastScannedTag.ifBlank { "night_desk" })
                    }
                    var nfcLabel by remember { mutableStateOf("") }

                    ToggleRow(
                        label = stringResource(R.string.toggle_ble_enable),
                        subtitle = stringResource(R.string.toggle_ble_subtitle),
                        checked = worldCfg.ble.enabled,
                        onCheckedChange = { enabled ->
                            if (enabled && !bleGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                blePermLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
                            } else {
                                vm.setBleEnabled(enabled)
                            }
                        }
                    )
                    if (!bleGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        PillButton(
                            text = stringResource(R.string.action_grant_ble),
                            onClick = { blePermLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    HairlineDivider()
                    ToggleRow(
                        label = stringResource(R.string.toggle_nfc_enable),
                        subtitle = stringResource(R.string.toggle_nfc_subtitle),
                        checked = worldCfg.nfc.enabled,
                        onCheckedChange = vm::setNfcEnabled
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = nfcTagId,
                            onValueChange = { nfcTagId = it },
                            placeholder = { Text(stringResource(R.string.hint_nfc_tag_id)) },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = nfcLabel,
                            onValueChange = { nfcLabel = it },
                            placeholder = { Text(stringResource(R.string.hint_nfc_label)) },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    PillButton(
                        text = stringResource(R.string.action_bind_nfc),
                        enabled = nfcTagId.isNotBlank(),
                        onClick = {
                            vm.bindNfcTag(nfcTagId.trim(), nfcLabel.trim())
                            nfcLabel = ""
                            vm.showBanner(context.getString(R.string.msg_world_saved))
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
        if (nodes.isEmpty() && !worldCfg.homeAssistant.enabled && !advanced) return@SettingsGroupCard
        HairlineDivider()
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.label_discovered_nodes, nodes.size),
                style = MaterialTheme.typography.labelMedium,
                color = visuals.muted
            )
            PillButton(
                text = stringResource(R.string.action_refresh_nodes),
                onClick = vm::refreshWorldNodes
            )
        }

        nodes.take(12).forEach { node ->
            val protocolLabel = node.protocolDisplayName()
            val duplicateSuffix = if (node.hasDuplicateNameIn(nodes)) uiString(R.string.ui_world_settings_section_duplicate_name) else ""
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = node.name.sanitizeForDisplay(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "$protocolLabel · ${node.id.sanitizeForDisplay()} · ${node.stateDisplayLabel()}$duplicateSuffix",
                        style = MaterialTheme.typography.labelSmall,
                        color = visuals.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                val verb = node.quickVerb()
                if (verb != null) {
                    PillButton(text = stringResource(R.string.action_trigger_node),
                        onClick = { vm.triggerWorldNode(node, verb) })
                } else {
                    Text(
                        text = when {
                            node.isOfflineOrUnavailable() -> uiString(R.string.ui_world_settings_section_offline)
                            node.kind == NodeKind.SENSOR -> uiString(R.string.ui_world_settings_section_read_only)
                            else -> uiString(R.string.ui_world_settings_section_unavailable)
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = visuals.muted
                    )
                }
            }
        }
    }
}
