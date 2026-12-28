// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import io.sunaro.app.uiString
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.letters.*
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.theme.SunaroIcon
import io.sunaro.app.ui.theme.SunaroIcons
import io.sunaro.app.ui.theme.SunaroRadius
import kotlinx.coroutines.*
import androidx.compose.ui.res.stringArrayResource
import io.sunaro.app.ui.mail.MailAssistant
import java.text.DateFormat
import java.util.Date

@Composable
internal fun NimToolRow(icon: ImageVector, label: String, expanded: Boolean = false, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(onClick = onClick, modifier = Modifier.fillMaxWidth(), shape = SunaroRadius.Lg,
        color = colors.surfaceContainer, contentColor = colors.onSurface) {
        Row(Modifier.heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SunaroIcon(icon, null, size = 20.dp)
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            SunaroIcon(if (expanded) SunaroIcons.ChevronDown else SunaroIcons.ChevronRight,
                null, size = 16.dp, tint = colors.onSurfaceVariant)
        }
    }
}

@Composable
internal fun ToolCenter(vm: SunaroViewModel, draft: String, close: () -> Unit) {
    val service = vm.core.letters
    val box by service.state.collectAsStateWithLifecycle()
    var mode by remember { mutableIntStateOf(0) }
    val names = stringArrayResource(R.array.nt_tools)
    val scope = rememberCoroutineScope()
    var permissions by remember { mutableStateOf(false) }
    var days by remember { mutableStateOf("30") }
    when (mode) {
        5 -> RoutinePanel(vm) { mode = 0 }
        4 -> ChannelReplies(vm) { mode = 0 }
        1 -> AppSequence(vm, draft) { mode = 0 }
        2 -> SiteSession(vm, draft) { mode = 0 }
        3 -> androidx.compose.ui.window.Dialog({ mode = 0 },
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
            MailAssistant(vm, null) { mode = 0 }
        }
        else -> SunaroSheet(stringResource(R.string.nt_center), close) {
            if (!box.paused) {
                Button({ mode = 1 }) { Text(stringResource(R.string.nt_sequence)) }
                NimToolRow(SunaroIcons.Link, stringResource(R.string.nt_browser)) { mode = 2 }
                NimToolRow(SunaroIcons.Chat, stringResource(R.string.nt_direct)) { mode = 4 }
                NimToolRow(SunaroIcons.Envelope, stringResource(R.string.nt_mail)) { mode = 3 }
            } else Text(stringResource(R.string.task_pause_hint))
            NimToolRow(SunaroIcons.History, uiString(R.string.ui_connected_apps_routines)) { mode = 5 }
            NimToolRow(SunaroIcons.Settings, stringResource(R.string.nt_permissions), permissions) {
                permissions = !permissions
            }
            if (!permissions) {
                MonitorPanel(service, box)
                return@SunaroSheet
            }
            HorizontalDivider()
            DraftField(days, stringResource(R.string.nt_days), 3) { days = it }
            val duration = days.toIntOrNull() ?: 0
            Text(stringResource(R.string.nt_grant_info))
            NimTool.entries.forEach { tool ->
                if (tool !in listOf(NimTool.SLACK, NimTool.SMS, NimTool.MEMORY, NimTool.BROWSER) &&
                    tool.name !in box.grants) return@forEach
                val enabled = activePermit(box, tool)
                Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text(names[tool.ordinal], Modifier.weight(1f))
                    Switch(enabled, { next -> scope.launch { service.tools.grant(tool, next, duration) } },
                        enabled = enabled || !box.paused && duration in 1..365)
                }
                box.grantEnds[tool.name]?.let {
                    Text(if (enabled) DateFormat.getDateTimeInstance().format(Date(it))
                        else stringResource(R.string.nt_expired), style = MaterialTheme.typography.bodySmall)
                }
            }
            SourceHintSettings(vm)
            ToolHistory(service, box)
            TextButton(close) { Text(stringResource(R.string.settings_back)) }
        }
    }
}

@Composable
private fun MonitorPanel(service: LetterBox, box: Mailbox) {
    val scope = rememberCoroutineScope()
    Text(stringResource(R.string.nt_monitor), style = MaterialTheme.typography.titleMedium)
    var failed by remember { mutableStateOf(false) }
    val items = box.monitors
    if (failed) Text(stringResource(R.string.nt_save_failed), color = MaterialTheme.colorScheme.error)
    items.forEach { monitor ->
        HorizontalDivider()
        Text(monitor.url)
        if (monitor.keyword.isNotEmpty()) Text(monitor.keyword)
        val until = when {
            monitor.expires == Long.MAX_VALUE -> stringResource(R.string.nt_no_expiry)
            monitor.expires <= System.currentTimeMillis() -> stringResource(R.string.nt_expired)
            else -> DateFormat.getDateTimeInstance().format(Date(monitor.expires))
        }
        Text(stringResource(R.string.nt_schedule, monitor.hours, until))
        if (monitor.attempted != 0L) Text(stringResource(R.string.nt_pending_check,
            DateFormat.getDateTimeInstance().format(Date(monitor.attempted))))
        else if (monitor.checked == 0L) Text(stringResource(R.string.nt_wait))
        else Text(stringResource(if (monitor.failed) R.string.nt_check_failed else R.string.nt_checked,
            DateFormat.getDateTimeInstance().format(Date(monitor.checked))))
        val summary = monitor.summary
        summary.target?.let {
            Text(stringResource(R.string.nw_target, java.math.BigDecimal.valueOf(it, 2).toPlainString()))
            when {
                summary.uncertain -> Text(stringResource(R.string.nw_uncertain))
                summary.lastPrice != null -> Text(stringResource(R.string.nw_value,
                    java.math.BigDecimal.valueOf(summary.lastPrice, 2).toPlainString()))
            }
        }
        CadenceChoice(summary.cadence) { cadence ->
            scope.launch { failed = !service.tools.monitor(monitor, monitor.withCadence(cadence)) }
        }
        if (summary.count > 0) Text(stringResource(R.string.nw_count, summary.count))
        if (monitor.change.isNotEmpty()) {
            if (summary.before.isNotEmpty()) Text(stringResource(R.string.nw_before, summary.before))
            Text(stringResource(R.string.nw_after))
            Text(if (monitor.change == "−") stringResource(R.string.nt_removed) else monitor.change)
            Text(uiString(R.string.ui_tool_center_source, monitor.url), style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton({ scope.launch { failed = !service.tools.monitor(monitor, monitor.acknowledged()) } }) {
                Text(stringResource(R.string.nt_seen))
            }
        }
        TextButton({ scope.launch { failed = !service.tools.monitor(monitor, null) } }) {
            Text(stringResource(R.string.nt_stop))
        }
    }
    if (box.paused) return
    if (items.size >= PageMonitor.LIMIT) {
        Text(stringResource(R.string.nt_full, PageMonitor.LIMIT))
        return
    }
    var expand by remember { mutableStateOf(false) }
    OutlinedButton({ expand = !expand }, Modifier.fillMaxWidth()) {
        SunaroIcon(if (expand) SunaroIcons.ChevronDown else SunaroIcons.Plus, null, size = 18.dp)
        Spacer(Modifier.width(6.dp))
        Text(stringResource(R.string.nw_add_page))
    }
    if (!expand) return
    var price by remember { mutableStateOf("") }
    val default = box.workflow.defaults[ChoiceKind.ALERT]?.selected
    var cadence by remember { mutableStateOf(MonitorCadence.entries.getOrNull(default ?: -1) ?: MonitorCadence.EVENT) }
    var advanced by remember { mutableStateOf(false) }
    var url by remember { mutableStateOf("") }
    var keyword by remember { mutableStateOf("") }
    var interval by remember { mutableStateOf("1") }
    var days by remember { mutableStateOf("7") }
    DraftField(url, stringResource(R.string.article_address), 640) { url = it }
    DraftField(keyword, stringResource(R.string.nt_keyword), 80) { keyword = it }
    Text(
        uiString(R.string.ui_tool_center_quiet_from_22_00_08),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    @OptIn(ExperimentalLayoutApi::class)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(io.sunaro.app.ui.theme.SunaroSpace.xs)) {
        MonitorCadencePreset.entries.forEach { preset ->
            FilterChip(
                selected = interval == preset.hours.toString(),
                onClick = { interval = preset.hours.toString() },
                label = { Text(preset.label) }
            )
        }
    }
    val target = PagePrice.cents(price)
    TextButton({ advanced = !advanced }) { Text(stringResource(R.string.nw_options, interval, days)) }
    if (advanced) {
        DraftField(interval, stringResource(R.string.nt_interval), 3) { interval = it }
        DraftField(days, stringResource(R.string.nt_days), 3) { days = it }
        DraftField(price, stringResource(R.string.nw_price), 11, invalid = price.isNotEmpty() &&
            (target == null || target == 0L)) { price = it }
        if (price.isNotEmpty()) Text(stringResource(R.string.nw_price_hint))
    }
    if (advanced || cadence != MonitorCadence.EVENT) CadenceChoice(cadence) { cadence = it }
    if (target != null) Text(stringResource(R.string.nw_target, price))
    val address = ArticleAddress.parse(url.trim())?.url?.toString()
    val duplicate = items.any { it.url == address }
    val hours = interval.toIntOrNull() ?: 0
    val duration = days.toIntOrNull() ?: 0
    Text(stringResource(R.string.nt_monitor_info))
    if (duplicate) Text(stringResource(R.string.nt_duplicate))
    else if (address != null) Text(address)
    Button({
        if (address != null) {
            val entry = PageMonitor(address, keyword.trim(), "", 0, hours = hours,
                expires = System.currentTimeMillis() + duration * 24 * PageMonitor.HOUR,
                summary = MonitorSummary(cadence, target, retainPreview = true))
            scope.launch {
                failed = !service.tools.monitor(null, entry)
                if (!failed) {
                    expand = false
                    url = ""
                    keyword = ""
                }
            }
        }
    }, enabled = !duplicate && address != null && hours in 1..168 && duration in 1..365 &&
        (price.isEmpty() || target != null && target > 0)) {
        Text(stringResource(R.string.nt_watch))
    }
}

@Composable
private fun CadenceChoice(current: MonitorCadence, change: (MonitorCadence) -> Unit) {
    val labels = stringArrayResource(R.array.nw_cadence)
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton({ open = true }) { Text(labels[current.ordinal]) }
        DropdownMenu(open, { open = false }) {
            MonitorCadence.entries.forEach { option ->
                DropdownMenuItem({ Text(labels[option.ordinal]) }, {
                    open = false
                    if (option != current) change(option)
                })
            }
        }
    }
}
