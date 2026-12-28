// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

import io.sunaro.app.uiString
import io.sunaro.app.R
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.sunaro.app.core.world.*
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.theme.*

@Composable
internal fun FeatureList(
    nodes: List<PhysicalNode>, onPanel: (HomePanel?) -> Unit,
    brief: () -> Unit, mail: () -> Unit, notebook: () -> Unit, gallery: () -> Unit,
    temporary: Boolean, toggleTemporary: (() -> Unit)?, history: () -> Unit,
    grouped: Boolean = false, plans: (() -> Unit)? = null
) {
        if (grouped) Text(stringResource(R.string.ui_home_tools_reading_messages), style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 10.dp))
        ToolRow(SunaroIcons.Note, stringResource(R.string.brief_title),
            stringResource(R.string.brief_manual), brief)
        ToolRow(SunaroIcons.Chat, stringResource(R.string.brief_mails),
            stringResource(R.string.brief_mail_hint), mail)
        if (grouped) Text(stringResource(R.string.ui_home_tools_devices_connections), style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 10.dp))
        ToolRow(SunaroIcons.Home, stringResource(R.string.item_world),
            if (nodes.isEmpty()) stringResource(R.string.house_discover)
            else stringResource(R.string.house_devices, nodes.size)) { onPanel(HomePanel.HOME) }
        if (grouped) Text(stringResource(R.string.ui_home_tools_personal_space), style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 10.dp))
        if (plans != null) ToolRow(SunaroIcons.Sparkle, uiString(R.string.ui_home_tools_plan_cards), uiString(R.string.ui_home_tools_browse_plans_quote_them_home), plans)
        ToolRow(SunaroIcons.Note, stringResource(R.string.home_tools_notes),
            stringResource(R.string.home_tools_notes_info), notebook)
        ToolRow(SunaroIcons.Photo, stringResource(R.string.home_tools_gallery),
            stringResource(R.string.home_tools_gallery_info), gallery)
        if (!temporary) ToolRow(SunaroIcons.History, stringResource(R.string.history_open),
            stringResource(R.string.history_tool_note), history)
        if (toggleTemporary != null) ToolRow(
            SunaroIcons.Incognito,
            stringResource(if (temporary) R.string.history_temporary_end else R.string.history_temporary),
            stringResource(if (temporary) R.string.history_temporary_exit else R.string.history_temporary_hint),
            toggleTemporary
        )
        ToolRow(SunaroIcons.Sparkle, stringResource(R.string.drawer_market),
            stringResource(R.string.home_tools_market_info)) { onPanel(HomePanel.MARKET) }
}

internal enum class HomePanel(val title: Int) {
    TOOLS(R.string.home_tools_title), HOME(R.string.item_world),
    MARKET(R.string.drawer_market), SAVED(R.string.house_saved), STUDIO(R.string.home_tools_studio)
}

@Composable
internal fun HomeTools(
    panel: HomePanel,
    nodes: List<PhysicalNode>, discovery: DiscoveryState, onPanel: (HomePanel?) -> Unit,
    connect: () -> Unit, notebook: () -> Unit, gallery: () -> Unit,
    brief: () -> Unit, mail: () -> Unit,
    temporary: Boolean, toggleTemporary: (() -> Unit)?, history: () -> Unit,
    plans: (() -> Unit)? = null, run: (PhysicalNode, String) -> Unit
) {
    if (panel == HomePanel.MARKET || panel == HomePanel.SAVED || panel == HomePanel.STUDIO) {
        val initialTab = when (panel) {
            HomePanel.SAVED -> 1
            HomePanel.STUDIO -> 2
            else -> 0
        }
        PluginMarket(nodes, connect, run, initialTab, discovery.loading, onClose = {
            onPanel(if (panel == HomePanel.MARKET) null else HomePanel.HOME)
        })
        return
    }
    key(panel) {
        SunaroSheet(stringResource(panel.title), onDismiss = { onPanel(null) }) {
            when (panel) {
                HomePanel.TOOLS -> {
                    FeatureList(nodes, onPanel, brief, mail, notebook, gallery, temporary, toggleTemporary, history, plans = plans)
                }
                HomePanel.HOME -> {
                    val tap = rememberActionHaptic()
                    discovery.homeAssistantMessage()?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    if (!discovery.loading) LampGuide(nodes)
                    val first = nodes.isEmpty() && discovery.failures.isEmpty()
                    ToolRow(SunaroIcons.Link, stringResource(if (first) R.string.house_connect else R.string.house_manage),
                        stringResource(if (first) R.string.house_setup else R.string.house_refresh)) { tap(); connect() }
                    val context = LocalContext.current
                    val savedCount = remember { extensionStore(context).getStringSet("lamps", emptySet()).orEmpty().size }
                    if (savedCount > 0) {
                        ToolRow(SunaroIcons.Sparkle, stringResource(R.string.house_saved),
                            stringResource(R.string.house_saved_count, savedCount)) {
                            tap()
                            onPanel(HomePanel.SAVED)
                        }
                    }
                    ToolRow(SunaroIcons.Sparkle, stringResource(R.string.house_template), stringResource(R.string.house_preview)) {
                        tap()
                        onPanel(HomePanel.STUDIO)
                    }
                    var limit by remember(nodes) { mutableIntStateOf(12) }
                    nodes.take(limit).forEach { node ->
                        val verb = node.lampAction()?.verb ?: node.quickVerb()
                        ListItem(headlineContent = { Text(node.name) },
                            supportingContent = { Text(listOfNotNull(node.id, node.deviceReport()).joinToString(" · ")) },
                            trailingContent = {
                                if (verb != null) TextButton(enabled = !discovery.loading, onClick = { tap(); run(node, verb) }) {
                                    Text(stringResource(when {
                                        node.kind == NodeKind.SCENE && verb == "on" -> R.string.house_start
                                        verb == "on" -> R.string.house_on
                                        verb == "off" -> R.string.house_off
                                        node.protocol == WorldProtocol.HOME_ASSISTANT -> R.string.house_toggle
                                        else -> R.string.house_trigger
                                    }))
                                }
                            })
                    }
                    if (nodes.size > limit) TextButton(onClick = { limit += 12 }) { Text(stringResource(R.string.house_more)) }
                }
                else -> Unit
            }
            if (panel != HomePanel.TOOLS) OutlinedButton(onClick = { onPanel(HomePanel.TOOLS) },
                modifier = Modifier.fillMaxWidth()) {
                SunaroIcon(SunaroIcons.Tiles, null, size = 18.dp)
                Spacer(Modifier.width(SunaroSpace.sm))
                Text(stringResource(R.string.home_tools_all))
            }
        }
    }
}

@Composable
private fun PhysicalNode.deviceReport(): String? = when (val reported = state["state"]) {
    "on" -> stringResource(R.string.house_report_on)
    "off" -> stringResource(R.string.house_report_off)
    "unavailable" -> stringResource(R.string.house_report_gone)
    "unknown" -> stringResource(R.string.house_report_unknown)
    else -> reported
}

@Composable
private fun LampGuide(nodes: List<PhysicalNode>) {
    if (nodes.none { it.kind == NodeKind.LIGHT }) {
        DemoLamp()
        return
    }
    val example = remember(nodes) { exampleLamp(nodes) }
    if (example == null) {
        Text(stringResource(if (nodes.any { it.canControlLight() }) R.string.house_pick_hint
            else R.string.house_unavailable), style = MaterialTheme.typography.bodyMedium)
        return
    }
    val operation = stringResource(if (example.lampAction() == LampOperation.OFF) R.string.house_off else R.string.house_on)
    Text(stringResource(R.string.house_try_named, operation, example.name), style = MaterialTheme.typography.titleMedium)
    Text(stringResource(R.string.house_direct_hint), style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** The demo deliberately has no access to a ViewModel, network or real device. */
@Composable
private fun DemoLamp(initial: LampOperation? = null) {
    var on by rememberSaveable(initial) { mutableStateOf(initial == LampOperation.ON) }
    var tried by rememberSaveable(initial) { mutableStateOf(initial != null) }
    val tap = rememberActionHaptic()
    val colors = MaterialTheme.colorScheme
    val visuals = LocalSunaroVisuals.current
    val target = if (on) lerp(colors.surface, visuals.comfortTint, .23f) else visuals.materials.chrome
    val surface = if (visuals.microFx.breathingGlow)
        androidx.compose.animation.animateColorAsState(target, SunaroMotion.medium(), label = "demo-light").value
    else target
    Column(Modifier.fillMaxWidth().clip(SunaroRadius.Lg).background(surface).padding(SunaroSpace.lg),
        verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
            SunaroIcon(SunaroIcons.Sun, null, tint = colors.onSurface, size = SunaroSpace.xl)
            Text(stringResource(R.string.house_sample), style = MaterialTheme.typography.labelLarge)
        }
        Text(stringResource(if (on) R.string.house_sample_on else R.string.house_sample_off),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.titleLarge)
        Text(stringResource(if (initial != null) R.string.lamp_demo_body
            else if (tried) R.string.house_sample_next else R.string.house_sample_hint),
            style = MaterialTheme.typography.bodyMedium)
        Button(onClick = { tap(); tried = true; on = !on }, modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = visuals.materials.ink,
                contentColor = visuals.materials.onInk)) {
            Text(stringResource(if (on) R.string.house_try_off else R.string.house_try_on))
        }
    }
}

@Composable
internal fun ToolRow(icon: ImageVector, title: String, detail: String, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().clip(SunaroRadius.Lg).background(colors.surfaceVariant.copy(alpha = 0.55f))
        .clickable(role = Role.Button, onClick = onClick).padding(16.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        SunaroIcon(icon, null, tint = colors.primary, size = 24.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        SunaroIcon(SunaroIcons.ChevronRight, null, tint = colors.onSurfaceVariant, size = 16.dp)
    }
}

@Composable
internal fun LightChoices(
    request: LightConfirmation,
    nodes: List<PhysicalNode>,
    refreshing: Boolean,
    connect: () -> Unit,
    resolve: (PhysicalNode?, Boolean) -> Unit
) {
    var filter by remember(request) { mutableStateOf("") }
    val tap = rememberActionHaptic()
    if (request.demo) {
        DemoLamp(request.operation)
        ToolRow(SunaroIcons.Home, stringResource(R.string.house_connect), stringResource(R.string.house_setup)) {
            tap()
            connect()
        }
        OutlinedButton({ tap(); resolve(null, false) }, Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.lamp_close))
        }
        return
    }
    val action = stringResource(if (request.operation == LampOperation.ON) R.string.house_on else R.string.house_off)
    val current = remember(nodes) { nodes.toSet() }
    val hasDuplicates = remember(request) {
        request.options.groupingBy { it.name.trim().lowercase() }.eachCount().values.any { it > 1 }
    }
    val choices = remember(request, filter) {
        val term = filter.trim()
        request.options.filter { it.name.contains(term, true) || it.id.contains(term, true) }
    }
    var limit by remember(request, filter) { mutableIntStateOf(8) }
    Text(stringResource(R.string.house_pick, action), style = MaterialTheme.typography.bodyMedium)
    if (hasDuplicates) {
        Text(
            uiString(R.string.ui_home_tools_several_lights_share_name_check),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error
        )
    }
    val eligible = remember(request, nodes) {
        if (request.allowDefault) request.options.filter { it.eligibleForDefault(nodes) }.toSet() else emptySet()
    }
    var makeDefault by remember(request, eligible) { mutableStateOf(false) }
    if (eligible.isNotEmpty()) {
        io.sunaro.app.ui.panels.ToggleRow(
            label = stringResource(R.string.lamp_default_set),
            subtitle = stringResource(R.string.lamp_default_hint),
            checked = makeDefault,
            onCheckedChange = { makeDefault = it }
        )
    }
    if (request.options.size > 8) {
        OutlinedTextField(filter, { filter = it }, singleLine = true, label = { Text(stringResource(R.string.house_filter)) },
            modifier = Modifier.fillMaxWidth())
    }
    when {
        refreshing -> Text(stringResource(R.string.house_check))
        choices.isEmpty() -> Text(stringResource(R.string.house_none))
        choices.none { it in current } -> Text(stringResource(R.string.house_changed))
    }
    choices.take(limit).forEach { node ->
        OutlinedButton(onClick = { tap(); resolve(node, makeDefault) },
            enabled = !refreshing && node in current && (!makeDefault || node in eligible),
            modifier = Modifier.fillMaxWidth(), shape = SunaroRadius.Md,
            contentPadding = PaddingValues(SunaroSpace.md)) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
                Text(stringResource(R.string.house_action, action, node.name.sanitizeForDisplay()), style = MaterialTheme.typography.titleSmall)
                Text(uiString(R.string.ui_home_tools_currently, node.protocolDisplayName(), node.id.sanitizeForDisplay(), node.stateDisplayLabel()), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    if (choices.size > limit) TextButton(onClick = { limit += 8 }) { Text(stringResource(R.string.house_more_lights)) }
    TextButton(onClick = { tap(); resolve(null, false) }) { Text(stringResource(R.string.house_cancel)) }
}
