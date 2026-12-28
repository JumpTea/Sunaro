// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.digest

import android.Manifest
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import io.sunaro.app.R
import io.sunaro.app.core.digest.inPriorityOrder
import io.sunaro.app.core.digest.priority
import io.sunaro.app.core.digest.isMissedCall
import io.sunaro.app.core.digest.InfoItem
import io.sunaro.app.core.digest.InfoSourceKind
import io.sunaro.app.core.digest.LocalDigestComposer
import io.sunaro.app.ui.panels.PillButton
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.shell.clearHandledInfo
import io.sunaro.app.ui.shell.infoItems
import io.sunaro.app.ui.shell.markVisibleInfo
import io.sunaro.app.ui.shell.markInfoHandled
import io.sunaro.app.ui.shell.muteNotificationPackage
import io.sunaro.app.ui.shell.rateInfoSource
import io.sunaro.app.ui.shell.setBlockOtpCodes
import io.sunaro.app.ui.shell.unmuteNotificationPackage
import io.sunaro.app.ui.theme.*

internal enum class InfoTab(val label: Int) {
    UNHANDLED(R.string.info_tab_unhandled),
    ALL(R.string.info_tab_all),
    CALLS(R.string.info_tab_calls),
    NOTIFICATIONS(R.string.info_tab_notifs),
    BY_APP(R.string.info_tab_by_app)
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun InfoCenterScreen(
    vm: SunaroViewModel,
    onBrief: () -> Unit,
    onMail: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val visuals = LocalSunaroVisuals.current
    val tap = rememberActionHaptic()
    var settingsOpen by remember { mutableStateOf(false) }
    val list = rememberLazyListState()

    val digest by vm.digest.collectAsStateWithLifecycle()
    val refreshing by vm.digestRefreshing.collectAsStateWithLifecycle()
    val captured by vm.infoItems.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val tuning by vm.tunerState.collectAsStateWithLifecycle()
    val weights = tuning.pkgImportance
    val accessScope = rememberCoroutineScope()
    var accessChecked by remember { mutableStateOf(false) }
    val items = if (accessChecked) captured else emptyList()

    var notifEnabled by remember { mutableStateOf(isNotificationTapEnabled(context)) }
    var callLogGranted by remember { mutableStateOf(isCallLogGranted(context)) }
    var activeTab by remember { mutableStateOf(InfoTab.UNHANDLED) }
    var expandedApps by remember { mutableStateOf(setOf<String>()) }
    var expandedThreads by remember { mutableStateOf(setOf<String>()) }
    var searchExpanded by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }

    val callLogLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        callLogGranted = granted
        if (granted) vm.refreshDigest()
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                notifEnabled = isNotificationTapEnabled(context)
                callLogGranted = isCallLogGranted(context)
                accessScope.launch {
                    vm.core.digest.reconcile()
                    accessChecked = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                }
            }
            if (event == Lifecycle.Event.ON_PAUSE) accessChecked = false
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun closeOrBack() {
        if (searchExpanded) {
            searchQuery = ""
            searchExpanded = false
        } else onBack()
    }
    BackHandler(onBack = ::closeOrBack)

    val unhandledCount = remember(items) { items.count { !it.handled } }
    val filtered = remember(items, activeTab, searchQuery, weights) {
        val tabFiltered = when (activeTab) {
            InfoTab.ALL, InfoTab.BY_APP -> items
            InfoTab.UNHANDLED -> items.filterNot { it.handled }.inPriorityOrder(weights)
            InfoTab.CALLS -> items.filter { it.isMissedCall() }
            InfoTab.NOTIFICATIONS -> items.filter { it.kind == InfoSourceKind.NOTIFICATION }
        }
        val q = searchQuery.trim()
        if (q.isEmpty()) tabFiltered
        else tabFiltered.filter {
            it.title.contains(q, ignoreCase = true) ||
                it.body.contains(q, ignoreCase = true) ||
                it.sourceLabel.contains(q, ignoreCase = true)
        }
    }
    val fallback = stringResource(R.string.inbox_system)
    val groupedByApp = remember(filtered, fallback) {
        filtered.groupBy { it.sourceLabel.ifBlank { it.sourcePkg.ifBlank { fallback } } }
    }
    val groupedByThread = remember(filtered) {
        filtered.groupBy { it.normalizedThreadKey() }.entries.toList()
    }

    val handledIds = remember(items) { items.filter { it.handled }.mapTo(mutableSetOf()) { it.id } }
    val pending = remember(filtered) { filtered.count { !it.handled } }
    LaunchedEffect(activeTab, searchQuery, searchExpanded) { list.scrollToItem(0) }
    if (settingsOpen) SunaroSheet(stringResource(R.string.inbox_options), { settingsOpen = false }) {
        PermissionGuidanceCard(notifEnabled, callLogGranted, { callLogLauncher.launch(Manifest.permission.READ_CALL_LOG) })
        InboxSettings(settings.notifFilter.blockOtpCodes, settings.notifFilter.mutedPackages.toList(),
            vm::setBlockOtpCodes, vm::unmuteNotificationPackage)
        ClearHandled(handledIds, searchQuery.isBlank()) { vm.clearHandledInfo(it) }
    }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
        .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout)).imePadding()) {
        InboxHeader(searchExpanded, searchQuery, { searchQuery = it }, { searchExpanded = true },
            { settingsOpen = true }, ::closeOrBack)
        if (items.isNotEmpty() || searchExpanded) LazyRow(contentPadding = PaddingValues(horizontal = SunaroSpace.lg, vertical = SunaroSpace.xs),
            horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
            items(InfoTab.entries) { tab ->
                val label = stringResource(tab.label)
                val active = activeTab == tab
                PillButton(
                    text = if (tab == InfoTab.UNHANDLED && unhandledCount > 0 && searchQuery.isBlank())
                        stringResource(R.string.inbox_count, label, unhandledCount) else label,
                    modifier = Modifier.semantics { selected = active },
                    emphasized = active,
                    haptic = !active,
                    onClick = { activeTab = tab }
                )
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list,
            contentPadding = PaddingValues(horizontal = SunaroSpace.lg, vertical = SunaroSpace.sm),
            verticalArrangement = Arrangement.spacedBy(SunaroSpace.md)) {
            if (accessChecked && !searchExpanded && (activeTab == InfoTab.UNHANDLED || items.isEmpty())) {
                if (items.isNotEmpty()) item {
                    DigestOverview(LocalDigestComposer.forInbox(digest, unhandledCount), refreshing, vm::refreshDigest)
                }
                item {
                    BriefStart(items.isEmpty(), notifEnabled, { settingsOpen = true }, onBrief, onMail)
                }
                if (items.isEmpty()) return@LazyColumn
            }
            if (filtered.isNotEmpty()) item {
                InboxScope(activeTab, filtered.size, pending, searchQuery.isNotBlank()) {
                    vm.markVisibleInfo(filtered.mapTo(mutableSetOf()) { it.id }, true)
                }
            }
            if (!accessChecked) return@LazyColumn
            if (filtered.isEmpty()) {
                item {
                    EmptyInbox(activeTab, searchQuery.isNotBlank(), items.isEmpty(),
                        !notifEnabled || !callLogGranted, { searchQuery = "" },
                        { activeTab = InfoTab.ALL }, { settingsOpen = true })
                }
            } else if (activeTab == InfoTab.BY_APP) {
                groupedByApp.forEach { (appName, appItems) ->
                    val expanded = appName in expandedApps
                    item(key = "hdr_$appName") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(visuals.shapes.card)
                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.38f))
                                .clickable(role = Role.Button) {
                                    tap()
                                    expandedApps = if (expanded) expandedApps - appName else expandedApps + appName
                                }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = stringResource(R.string.inbox_count, appName, appItems.size),
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            SunaroIcon(SunaroIcons.ChevronDown,
                                stringResource(if (expanded) R.string.inbox_app_less else R.string.inbox_app_more),
                                Modifier.rotate(if (expanded) 180f else 0f))
                        }
                    }
                    if (expanded) {
                        items(appItems, key = { it.id }) { item ->
                            InfoTimelineItemCard(
                                item = item,
                                onToggleHandled = { vm.markInfoHandled(item.id, !item.handled) },
                                onOpenSource = { openInfoSource(context, item) },
                                priority = item.priority(weights),
                                onReset = { vm.rateInfoSource(item.sourcePkg, null) },
                                onImportant = { vm.rateInfoSource(item.sourcePkg, true) },
                                onLess = { vm.rateInfoSource(item.sourcePkg, false) },
                                onMuteApp = { vm.muteNotificationPackage(item.sourcePkg) }
                            )
                        }
                    }
                }
            } else if (activeTab == InfoTab.UNHANDLED || activeTab == InfoTab.ALL || activeTab == InfoTab.NOTIFICATIONS) {
                groupedByThread.forEach { (threadKey, threadItems) ->
                    val lead = threadItems.first()
                    val expanded = threadKey in expandedThreads
                    item(key = "thread_$threadKey") {
                        InfoTimelineItemCard(
                            item = lead,
                            stackedCount = threadItems.size,
                            groupHandled = threadItems.all { it.handled },
                            expanded = expanded,
                            onToggleExpand = if (threadItems.size > 1) {
                                {
                                    expandedThreads = if (expanded) expandedThreads - threadKey else expandedThreads + threadKey
                                }
                            } else null,
                            onToggleHandled = {
                                if (threadItems.size > 1 && !expanded) {
                                    vm.markVisibleInfo(threadItems.mapTo(mutableSetOf()) { it.id },
                                        threadItems.any { !it.handled })
                                } else {
                                    vm.markInfoHandled(lead.id, !lead.handled)
                                }
                            },
                            onOpenSource = { openInfoSource(context, lead) },
                            priority = lead.priority(weights),
                            onReset = { vm.rateInfoSource(lead.sourcePkg, null) },
                            onImportant = { vm.rateInfoSource(lead.sourcePkg, true) },
                            onLess = { vm.rateInfoSource(lead.sourcePkg, false) },
                            onMuteApp = { vm.muteNotificationPackage(lead.sourcePkg) }
                        )
                    }
                    if (expanded && threadItems.size > 1) {
                        items(threadItems.drop(1), key = { it.id }) { subItem ->
                            InfoTimelineItemCard(
                                item = subItem,
                                onToggleHandled = { vm.markInfoHandled(subItem.id, !subItem.handled) },
                                onOpenSource = { openInfoSource(context, subItem) },
                                priority = subItem.priority(weights),
                                onReset = { vm.rateInfoSource(subItem.sourcePkg, null) },
                                onImportant = { vm.rateInfoSource(subItem.sourcePkg, true) },
                                onLess = { vm.rateInfoSource(subItem.sourcePkg, false) },
                                onMuteApp = { vm.muteNotificationPackage(subItem.sourcePkg) },
                                modifier = Modifier.padding(start = 14.dp)
                            )
                        }
                    }
                }
            } else {
                items(filtered, key = { it.id }) { item ->
                    InfoTimelineItemCard(
                        item = item,
                        onToggleHandled = { vm.markInfoHandled(item.id, !item.handled) },
                        onOpenSource = { openInfoSource(context, item) },
                        priority = item.priority(weights),
                        onReset = { vm.rateInfoSource(item.sourcePkg, null) },
                        onImportant = { vm.rateInfoSource(item.sourcePkg, true) },
                        onLess = { vm.rateInfoSource(item.sourcePkg, false) },
                        onMuteApp = { vm.muteNotificationPackage(item.sourcePkg) }
                    )
                }
            }
        }
    }
}

private fun openInfoSource(context: Context, item: InfoItem) {
    runCatching {
        val intent = if (item.kind == InfoSourceKind.CALL_LOG) Intent(Intent.ACTION_DIAL)
            else requireNotNull(context.packageManager.getLaunchIntentForPackage(item.sourcePkg))
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.onFailure {
        Toast.makeText(context, R.string.inbox_open_failed, Toast.LENGTH_SHORT).show()
    }
}
