// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import io.sunaro.app.uiString
import io.sunaro.app.R
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.Manifest
import android.content.pm.PackageManager
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import io.sunaro.app.core.connectors.ConnectorAuthState
import io.sunaro.app.core.connectors.ConnectorScopeInfo
import io.sunaro.app.core.connectors.ConnectorScopes
import io.sunaro.app.core.connectors.CoreLoopKind
import io.sunaro.app.core.connectors.CoreLoopStatus
import io.sunaro.app.core.connectors.FiveLoopHealth
import io.sunaro.app.core.connectors.FiveLoopHealthReport
import io.sunaro.app.core.connectors.NimConnectorHub
import io.sunaro.app.core.world.DiscoveryState
import io.sunaro.app.core.world.PhysicalNode
import io.sunaro.app.core.connectors.oauth.ConnectorCatalog
import io.sunaro.app.core.connectors.remote.RemotePcState
import io.sunaro.app.core.emanator
import io.sunaro.app.core.letters.NimAgenda
import io.sunaro.app.core.mail.MailAccount
import io.sunaro.app.core.mail.MailCheck
import io.sunaro.app.ui.mail.checkLabel
import io.sunaro.app.ui.panels.PreferenceGroup
import io.sunaro.app.ui.panels.PreferenceIcons
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.theme.*
import kotlinx.coroutines.CancellationException

private data class AppsAccounts(
    val loading: Boolean = true,
    val accounts: List<MailAccount> = emptyList(),
    val unavailable: Int = 0,
    val failed: Boolean = false
)

private enum class LinkTone { NEUTRAL, OK, LIMITED }
private data class MailLinkStatus(val label: String, val detail: String, val tone: LinkTone)

/** Examples which hand control to another app stay editable. A read or picker can start here. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ConnectedApps(chat: ConnectorChat, canStart: Boolean, dismiss: () -> Unit,
    start: (String) -> Unit, edit: (String) -> Unit, more: () -> Unit, settings: () -> Unit,
    hub: NimConnectorHub? = null, homeDevices: Int = 0,
    homeEnabled: Boolean = false, homeNodes: List<PhysicalNode> = emptyList(),
    homeDiscovery: DiscoveryState = DiscoveryState(),
    noteCount: Int = LocalContext.current.emanator().notes.index.collectAsStateWithLifecycle().value.notes.size,
    pendingTaskCount: Int = NimAgenda.pending(chat.pendingTasks()).size,
    paused: Boolean = !chat.captureAllowed(),
    canRead: Boolean = canStart,
    onMorning: (() -> Unit)? = null,
    onReconcileSync: (suspend () -> String)? = null) {
    val context = LocalContext.current
    var links by remember(chat) { mutableStateOf(AppsAccounts()) }
    var refresh by remember(chat) { mutableIntStateOf(0) }
    var resumed by remember(chat) { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (resumed) refresh++ else resumed = true
    }
    val calendarGranted = remember(context, refresh) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) ==
            PackageManager.PERMISSION_GRANTED
    }
    LaunchedEffect(chat, refresh) {
        if (refresh == 0) links = AppsAccounts(loading = true)
        try {
            val directory = chat.accounts.directory()
            links = AppsAccounts(loading = false, accounts = directory.accounts, unavailable = directory.unavailable)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            // A failed refresh cannot confirm the previous account badges or channel availability.
            links = AppsAccounts(loading = false, failed = true)
        }
    }
    val inbox: Boolean? = if (links.loading) null
        else links.accounts.any { !it.paused && it.incoming == MailCheck.OK }
    val sender: Boolean? = if (links.loading) null
        else links.accounts.any { !it.paused && it.outgoing == MailCheck.OK }
    val colors = MaterialTheme.colorScheme
    val visuals = LocalSunaroVisuals.current
    val status = when {
        links.loading -> MailLinkStatus(uiString(R.string.ui_connected_apps_checking), uiString(R.string.ui_connected_apps_checking_saved_mail_accounts_device), LinkTone.NEUTRAL)
        links.failed -> MailLinkStatus(uiString(R.string.ui_connected_apps_limited), uiString(R.string.ui_connected_apps_cannot_read_mail_credentials_unlock), LinkTone.LIMITED)
        links.accounts.isEmpty() && links.unavailable > 0 -> MailLinkStatus(uiString(R.string.ui_connected_apps_limited),
            uiString(R.string.ui_connected_apps_cannot_read_credentials_accounts_unlock, links.unavailable), LinkTone.LIMITED)
        links.accounts.isEmpty() -> MailLinkStatus(uiString(R.string.ui_connected_apps_disconnected),
            uiString(R.string.ui_connected_apps_no_mail_accounts_linked_qq), LinkTone.NEUTRAL)
        links.accounts.all { !it.paused && it.incoming == MailCheck.OK && it.outgoing == MailCheck.OK } && links.unavailable == 0 ->
            MailLinkStatus(uiString(R.string.ui_connected_apps_ready), uiString(R.string.ui_connected_apps_sending_receiving_passed_last_local), LinkTone.OK)
        else -> {
            val healthy = links.accounts.count { !it.paused && it.incoming == MailCheck.OK && it.outgoing == MailCheck.OK }
            val paused = links.accounts.count { it.paused }
            val detail = when {
                links.unavailable > 0 -> uiString(R.string.ui_connected_apps_credentials_unavailable_accounts_other_accounts, links.unavailable)
                healthy > 0 -> uiString(R.string.ui_connected_apps_limited_accounts_passed_both_mail, healthy, links.accounts.size)
                paused == links.accounts.size -> uiString(R.string.ui_connected_apps_mail_paused_resume_read_send)
                else -> uiString(R.string.ui_connected_apps_some_accounts_lack_permission_send)
            }
            MailLinkStatus(uiString(R.string.ui_connected_apps_limited), detail, LinkTone.LIMITED)
        }
    }
    SunaroSheet(uiString(R.string.ui_connected_apps_apps), dismiss) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(when {
                paused -> uiString(R.string.ui_connected_apps_nim_paused_you_can_still)
                canStart -> uiString(R.string.ui_connected_apps_send_message_nim_will_pick)
                else -> uiString(R.string.ui_connected_apps_finish_current_action_before_starting)
            },
                Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            IconButton(settings) { SunaroIcon(SunaroIcons.Settings, uiString(R.string.ui_connected_apps_nim_settings)) }
        }
        PreferenceGroup(uiString(R.string.ui_connected_apps_connection_status)) {
            Column(Modifier.fillMaxWidth()) {
                val statusInk = status.tone.tint().readable(colors, visuals.isDark)
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)
                    .semantics(mergeDescendants = true) {
                        stateDescription = uiString(R.string.ui_connected_apps_mail, status.label)
                        liveRegion = LiveRegionMode.Polite
                    },
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.size(36.dp)
                        .background(statusInk.copy(alpha = if (visuals.isDark) .16f else .10f), CircleShape)
                        .border(.5.dp, statusInk.copy(alpha = if (visuals.isDark) .28f else .18f), CircleShape),
                        contentAlignment = Alignment.Center) {
                        SunaroIcon(SunaroIcons.Envelope, null, size = 18.dp, tint = statusInk)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(stringResource(R.string.ui_connected_apps_mail_2), Modifier.align(Alignment.CenterVertically),
                                style = MaterialTheme.typography.titleSmall, color = colors.onSurface)
                            Box(Modifier.align(Alignment.CenterVertically)) {
                                StatusPill(status.label, status.tone, statusInk)
                            }
                        }
                        Text(status.detail, style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant.readable(colors, visuals.isDark))
                        if (!links.loading) {
                            val mailScope = ConnectorScopes.mailScope(links.accounts, links.unavailable, links.failed)
                            Text("${mailScope.readScope} · ${mailScope.writeScope}",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.onSurfaceVariant.readable(colors, visuals.isDark))
                        }
                    }
                }
                if (!links.loading && links.accounts.isNotEmpty()) {
                    HorizontalDivider(color = visuals.materials.hairline)
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        links.accounts.forEachIndexed { index, account ->
                            if (index > 0) HorizontalDivider(color = visuals.materials.hairline)
                            AccountLinkRow(account)
                        }
                    }
                }
                if (!links.loading) {
                    val manage = links.accounts.isNotEmpty() || links.failed || links.unavailable > 0
                    OutlinedButton(
                        { start(if (manage) "管理邮箱" else "连接邮箱") },
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)
                            .heightIn(min = 48.dp),
                        enabled = canStart
                    ) {
                        SunaroIcon(SunaroIcons.Envelope, null, size = 16.dp)
                        Spacer(Modifier.width(SunaroSpace.sm))
                        Text(if (manage) uiString(R.string.ui_connected_apps_manage_mail) else uiString(R.string.ui_connected_apps_connect_mail))
                    }
                }
                HorizontalDivider(color = visuals.materials.hairline)
                ScopeSummaryRow(PreferenceIcons.Clock, ConnectorScopes.calendarScope(calendarGranted))
            }
        }
        if (!links.loading) {
            FiveLoopHealthCard(
                FiveLoopHealth.evaluate(
                    mailAccounts = links.accounts,
                    calendarGranted = calendarGranted,
                    noteCount = noteCount,
                    pendingTaskCount = pendingTaskCount,
                    worldNodes = homeNodes,
                    paused = paused,
                    mailUnavailable = links.unavailable,
                    mailFailed = links.failed,
                    homeEnabled = homeEnabled,
                    homeDiscovery = homeDiscovery
                ),
                canStart = canStart,
                canRead = canRead,
                homeScope = ConnectorScopes.smartHomeScope(homeEnabled, homeNodes, homeDiscovery),
                onAction = { loop ->
                    when (loop) {
                        CoreLoopKind.MAIL -> start(if (links.accounts.isNotEmpty() || links.failed || links.unavailable > 0) "管理邮箱" else "连接邮箱")
                        CoreLoopKind.CALENDAR -> start("明天下午有哪些空档？")
                        CoreLoopKind.NOTEBOOK -> start("把没完成的事存成笔记")
                        CoreLoopKind.TASKS -> start("还剩什么")
                        CoreLoopKind.SMART_HOME -> start("管理智能家居")
                    }
                }
            )
        }
        PreferenceGroup(uiString(R.string.ui_connected_apps_frequently_used)) {
            if (onMorning != null) AppRow(PreferenceIcons.Clock, uiString(R.string.ui_connected_apps_morning_brief), uiString(R.string.ui_connected_apps_choose_mail_accounts_calendars_reminder), true) { onMorning() }
            AppRow(SunaroIcons.Sun, uiString(R.string.ui_connected_apps_daily_brief), uiString(R.string.ui_connected_apps_see_schedule_mail_tasks_together), canRead) { start("今天有什么要处理？") }
            AppRow(SunaroIcons.Envelope, uiString(R.string.ui_connected_apps_mail_2), when {
                links.loading -> uiString(R.string.ui_connected_apps_checking_connection)
                links.failed || links.unavailable > 0 -> uiString(R.string.ui_connected_apps_check_mail_access)
                inbox == true -> uiString(R.string.ui_connected_apps_view_today_emails)
                links.accounts.any { it.paused } && links.accounts.none { !it.paused && it.incoming == MailCheck.OK } -> uiString(R.string.ui_connected_apps_mail_paused)
                links.accounts.isNotEmpty() -> uiString(R.string.ui_connected_apps_check_inbox_access)
                else -> uiString(R.string.ui_connected_apps_connect_mail)
            }, if (inbox == true) canRead else canStart && inbox != null) { start(if (inbox == true) "今天有哪些邮件？" else "连接邮箱") }
            if (sender == true) AppRow(SunaroIcons.Note, uiString(R.string.ui_connected_apps_compose_email), uiString(R.string.ui_connected_apps_start_new_draft), canStart) { start("写邮件") }
            else if (!links.loading && (links.accounts.isNotEmpty() || links.failed || links.unavailable > 0))
                AppRow(SunaroIcons.Note, uiString(R.string.ui_connected_apps_compose_email),
                    if (links.failed || links.unavailable > 0) uiString(R.string.ui_connected_apps_check_mail_access) else uiString(R.string.ui_connected_apps_sending_permission_required), canStart) { start("连接邮箱") }
            AppRow(PreferenceIcons.Clock, uiString(R.string.ui_connected_apps_calendar), uiString(R.string.ui_connected_apps_when_am_i_free_tomorrow), canRead) { start("明天下午有哪些空档？") }
            AppRow(SunaroIcons.Check, uiString(R.string.ui_connected_apps_tasks), uiString(R.string.ui_connected_apps_what_still_unfinished), canRead) { start("还剩什么") }
            AppRow(SunaroIcons.History, uiString(R.string.ui_connected_apps_routines),
                if (paused) uiString(R.string.ui_connected_apps_view_workflows_revoke_access) else uiString(R.string.ui_connected_apps_save_test_manage_recurring_workflows),
                canStart || paused) { start("管理例行任务") }
        }
        if (hub != null) key(hub) {
            ConnectorGroups(hub, onReconcileSync)
        }
        PreferenceGroup(uiString(R.string.ui_connected_apps_apps_phone)) {
            AppRow(SunaroIcons.Photo, uiString(R.string.ui_connected_apps_photos), uiString(R.string.ui_connected_apps_choose_photo), canRead) { start("选择照片") }
            AppRow(SunaroIcons.Note, uiString(R.string.ui_connected_apps_files), uiString(R.string.ui_connected_apps_preview_documents_pdfs_text), canRead) { start("选择文件") }
            AppRow(SunaroIcons.Search, uiString(R.string.ui_connected_apps_maps), uiString(R.string.ui_connected_apps_find_nearby_coffee_shops), canStart) { edit("地图搜索 附近的咖啡店") }
            AppRow(PreferenceIcons.Clock, uiString(R.string.ui_connected_apps_clock), uiString(R.string.ui_connected_apps_set_15_minute_timer), canStart) { edit("倒计时 15 分钟") }
            AppRow(SunaroIcons.Chat, uiString(R.string.ui_connected_apps_messages), uiString(R.string.ui_connected_apps_enter_number_message_then_send), canStart) { edit("发短信给 ") }
            AppRow(SunaroIcons.Handset, uiString(R.string.ui_connected_apps_phone), uiString(R.string.ui_connected_apps_enter_number_open_dialer), canStart) { edit("拨号 ") }
            AppRow(SunaroIcons.Link, uiString(R.string.ui_connected_apps_more_tools), uiString(R.string.ui_connected_apps_tasks_monitoring_local_permissions_only), true, click = more)
        }
        Text(stringResource(R.string.ui_connected_apps_status_reflects_saved_accounts_system),
            Modifier.padding(horizontal = SunaroSpace.xs),
            style = MaterialTheme.typography.labelSmall,
            color = colors.onSurfaceVariant.readable(colors, visuals.isDark))
    }
}

private sealed interface ConnectorPage {
    data class OAuth(val id: String) : ConnectorPage
    object Mcp : ConnectorPage
    object Remote : ConnectorPage
    object Proxy : ConnectorPage
    object Sync : ConnectorPage
}

@Composable
private fun ConnectorGroups(
    hub: NimConnectorHub,
    onReconcileSync: (suspend () -> String)? = null
) {
    val overview by hub.overview.collectAsStateWithLifecycle()
    var page by remember { mutableStateOf<ConnectorPage?>(null) }
    val close = { page = null }
    PreferenceGroup(uiString(R.string.ui_connected_apps_app_connectors)) {
        overview.oauthApps.forEach { app ->
            val icon = when (app.id) {
                ConnectorCatalog.FEISHU, ConnectorCatalog.SLACK -> SunaroIcons.Meet
                ConnectorCatalog.WECHAT_OPEN, ConnectorCatalog.WECOM -> SunaroIcons.Chat
                ConnectorCatalog.GOOGLE_GMAIL -> SunaroIcons.Envelope
                ConnectorCatalog.GOOGLE_CALENDAR -> PreferenceIcons.Clock
                ConnectorCatalog.GOOGLE_DRIVE -> PreferenceIcons.Cloud
                ConnectorCatalog.NOTION -> SunaroIcons.Note
                else -> SunaroIcons.Link
            }
            val scope = ConnectorScopes.oauthScope(app)
            val detail = listOfNotNull(
                "${scope.readScope} · ${scope.writeScope}",
                scope.reauthHint,
                app.summary
            ).joinToString("\n")
            AppRow(
                icon,
                app.displayName,
                detail,
                true,
                scope.statusLabel,
                scope.authState == ConnectorAuthState.CONNECTED
            ) {
                page = ConnectorPage.OAuth(app.id)
            }
        }
    }
    PreferenceGroup(uiString(R.string.ui_connected_apps_custom_mcp_remote_access)) {
        val servers = overview.mcpServers
        val enabled = servers.filter { it.enabled }
        val healthy = enabled.count { it.healthy == true }
        val health = when {
            servers.isEmpty() -> uiString(R.string.ui_connected_apps_setup_needed)
            enabled.isEmpty() -> uiString(R.string.ui_connected_apps_disabled)
            enabled.all { it.healthy == null } -> uiString(R.string.ui_connected_apps_unchecked)
            else -> uiString(R.string.ui_connected_apps_healthy, healthy, enabled.size)
        }
        AppRow(SunaroIcons.Tiles, uiString(R.string.ui_connected_apps_custom_mcp_servers),
            uiString(R.string.ui_connected_apps_configured_enabled_nread_write_access, servers.size, enabled.size),
            true, health, healthy > 0 && healthy == enabled.size) { page = ConnectorPage.Mcp }
        AppRow(SunaroIcons.Keyboard, uiString(R.string.ui_connected_apps_remote_pc_bridge),
            uiString(R.string.ui_connected_apps_audit_entries_pair_first_approve, overview.remotePcAuditCount),
            true, overview.remotePcState.bridgeLabel(), overview.remotePcState == RemotePcState.CONNECTED) {
            page = ConnectorPage.Remote
        }
        val mailbox = overview.proxyMailboxAddress
        AppRow(SunaroIcons.Envelope, uiString(R.string.ui_connected_apps_proxy_mail_identity),
            listOfNotNull(mailbox, uiString(R.string.ui_connected_apps_separate_sending_identity_isolated_from)).joinToString("\n"),
            true, if (mailbox == null) uiString(R.string.ui_connected_apps_setup_needed) else uiString(R.string.ui_connected_apps_configured), mailbox != null) { page = ConnectorPage.Proxy }
        AppRow(PreferenceIcons.Cloud, uiString(R.string.ui_connected_apps_encrypted_device_sync),
            uiString(R.string.ui_connected_apps_end_end_encrypted_status_sync, overview.syncPendingCount),
            true, if (overview.syncEnabled) uiString(R.string.ui_connected_apps_on) else uiString(R.string.ui_connected_apps_off), overview.syncEnabled) { page = ConnectorPage.Sync }
    }
    when (val current = page) {
        is ConnectorPage.OAuth -> {
            val app = overview.oauthApps.find { it.id == current.id }
            if (app != null) OAuthConnectorDetailSheet(hub, app, close)
            else LaunchedEffect(current) { close() }
        }
        ConnectorPage.Mcp -> McpManagerSheet(hub, overview.mcpServers, close)
        ConnectorPage.Remote -> RemotePcSheet(hub, overview, close)
        ConnectorPage.Proxy -> ProxyMailboxSheet(hub, overview, close)
        ConnectorPage.Sync -> DeviceSyncSheet(hub, overview, close, onReconcile = onReconcileSync)
        null -> Unit
    }
}

@Composable
private fun LinkTone.tint(): Color = when (this) {
    LinkTone.NEUTRAL -> MaterialTheme.colorScheme.onSurfaceVariant
    LinkTone.OK -> MaterialTheme.colorScheme.primary
    LinkTone.LIMITED -> MaterialTheme.colorScheme.error
}

private fun Color.readable(colors: ColorScheme, dark: Boolean): Color =
    if (dark) this else lerp(this, colors.onSurface, .42f)

@Composable
private fun StatusPill(label: String, tone: LinkTone, ink: Color) {
    val visuals = LocalSunaroVisuals.current
    val icon = when (tone) {
        LinkTone.OK -> SunaroIcons.Check
        LinkTone.LIMITED -> SunaroIcons.Help
        LinkTone.NEUTRAL -> SunaroIcons.Envelope
    }
    InfoPill(label, icon, ink, ink.copy(alpha = if (visuals.isDark) .12f else .07f),
        ink.copy(alpha = if (visuals.isDark) .34f else .24f))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AccountLinkRow(account: MailAccount) {
    val colors = MaterialTheme.colorScheme
    val visuals = LocalSunaroVisuals.current
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {
        stateDescription = when {
            account.paused -> uiString(R.string.ui_connected_apps_paused)
            account.incoming == MailCheck.OK && account.outgoing == MailCheck.OK -> uiString(R.string.ui_connected_apps_sending_receiving_verified)
            account.incoming == MailCheck.OK -> uiString(R.string.ui_connected_apps_receiving_only)
            account.outgoing == MailCheck.OK -> uiString(R.string.ui_connected_apps_sending_only)
            else -> uiString(R.string.ui_connected_apps_limited_mail_access)
        }
    }, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(account.address, Modifier.fillMaxWidth(), style = MaterialTheme.typography.titleSmall,
            color = colors.onSurface)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (account.paused) {
                InfoPill(uiString(R.string.ui_connected_apps_paused), SunaroIcons.Pause, colors.onSurfaceVariant.readable(colors, visuals.isDark),
                    colors.surfaceVariant.copy(alpha = if (visuals.isDark) .55f else .7f),
                    colors.outlineVariant.copy(alpha = .5f))
            } else {
                ChannelPill(uiString(R.string.ui_connected_apps_incoming), account.incoming)
                ChannelPill(uiString(R.string.ui_connected_apps_outgoing), account.outgoing)
            }
        }
        if (account.paused) Text(stringResource(R.string.ui_connected_apps_mail_stays_paused_until_you),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant.readable(colors, visuals.isDark))
        else Text(ConnectorScopes.mailAccountScopeLabel(account),
            style = MaterialTheme.typography.labelSmall,
            color = colors.onSurfaceVariant.readable(colors, visuals.isDark))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ScopeSummaryRow(icon: ImageVector, info: ConnectorScopeInfo) {
    val colors = MaterialTheme.colorScheme
    val visuals = LocalSunaroVisuals.current
    val tone = when (info.authState) {
        ConnectorAuthState.CONNECTED -> LinkTone.OK
        ConnectorAuthState.NEEDS_REAUTH, ConnectorAuthState.OFFLINE, ConnectorAuthState.LIMITED -> LinkTone.LIMITED
        ConnectorAuthState.PAUSED, ConnectorAuthState.DISCONNECTED -> LinkTone.NEUTRAL
    }
    val statusInk = tone.tint().readable(colors, visuals.isDark)
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)
            .semantics(mergeDescendants = true) {
                stateDescription = "${info.title}${info.statusLabel}"
            },
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            Modifier.size(36.dp)
                .background(statusInk.copy(alpha = if (visuals.isDark) .16f else .10f), CircleShape)
                .border(.5.dp, statusInk.copy(alpha = if (visuals.isDark) .28f else .18f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            SunaroIcon(icon, null, size = 18.dp, tint = statusInk)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(info.title, Modifier.align(Alignment.CenterVertically),
                    style = MaterialTheme.typography.titleSmall, color = colors.onSurface)
                Box(Modifier.align(Alignment.CenterVertically)) {
                    StatusPill(info.statusLabel, tone, statusInk)
                }
            }
            Text("${info.readScope} · ${info.writeScope}",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant.readable(colors, visuals.isDark))
            info.reauthHint?.let {
                Text(it, style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant.readable(colors, visuals.isDark))
            }
        }
    }
}

@Composable
private fun ChannelPill(label: String, check: MailCheck) {
    val colors = MaterialTheme.colorScheme
    val visuals = LocalSunaroVisuals.current
    val ok = check == MailCheck.OK
    val reason = stringResource(checkLabel(check))
    val ink = if (ok) colors.primary.readable(colors, visuals.isDark) else colors.onErrorContainer
    val fill = if (ok) ink.copy(alpha = if (visuals.isDark) .14f else .08f)
        else colors.errorContainer
    val border = if (ok) ink.copy(alpha = if (visuals.isDark) .28f else .20f)
        else colors.error.copy(alpha = .28f)
    InfoPill("$label · $reason", if (ok) SunaroIcons.Check else SunaroIcons.Close, ink, fill, border)
}

@Composable
private fun InfoPill(label: String, icon: ImageVector, ink: Color, fill: Color, border: Color) {
    Surface(shape = SunaroRadius.Pill, color = fill, contentColor = ink, border = BorderStroke(.5.dp, border)) {
        Row(Modifier.heightIn(min = 28.dp).padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            SunaroIcon(icon, null, size = 14.dp, tint = ink)
            Text(label, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppRow(icon: ImageVector, title: String, hint: String, enabled: Boolean,
    badge: String? = null, active: Boolean = false, click: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val ink = if (enabled) scheme.onSurface else scheme.onSurfaceVariant.copy(alpha = .5f)
    Row(Modifier.fillMaxWidth().clickable(enabled, role = Role.Button, onClick = click)
        .heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(36.dp).background(scheme.primary.copy(alpha = .09f), CircleShape),
            contentAlignment = Alignment.Center) {
            SunaroIcon(icon, null, size = 19.dp, tint = if (enabled) scheme.primary else ink)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (badge == null) Text(title, style = MaterialTheme.typography.titleSmall, color = ink)
            else FlowRow(horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm),
                verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
                Text(title, Modifier.align(Alignment.CenterVertically),
                    style = MaterialTheme.typography.titleSmall, color = ink)
                val dark = LocalSunaroVisuals.current.isDark
                val tint = (if (active) scheme.primary else scheme.onSurfaceVariant).readable(scheme, dark)
                InfoPill(badge, if (active) SunaroIcons.Check else PreferenceIcons.Clock,
                    tint, tint.copy(alpha = if (dark) .12f else .07f), tint.copy(alpha = if (dark) .34f else .24f))
            }
            Text(hint, style = MaterialTheme.typography.bodySmall, color = if (badge == null)
                scheme.onSurfaceVariant else scheme.onSurfaceVariant.readable(scheme, LocalSunaroVisuals.current.isDark))
        }
        SunaroIcon(SunaroIcons.ChevronRight, null, size = 18.dp, tint = if (enabled) scheme.onSurfaceVariant else ink)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FiveLoopHealthCard(
    report: FiveLoopHealthReport,
    homeScope: ConnectorScopeInfo,
    canStart: Boolean = true,
    canRead: Boolean = canStart,
    onAction: (CoreLoopKind) -> Unit = {}
) {
    val colors = MaterialTheme.colorScheme
    var selected by remember { mutableStateOf<CoreLoopKind?>(null) }
    val detail = selected?.let { report[it] } ?: report.loops.firstOrNull {
        it.status == CoreLoopStatus.NEEDS_REAUTH || it.status == CoreLoopStatus.PARTIAL_OFFLINE
    } ?: report.loops.firstOrNull { it.status == CoreLoopStatus.NEEDS_AUTH } ?: report[CoreLoopKind.MAIL]
    PreferenceGroup(uiString(R.string.ui_connected_apps_core_feature_status)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                report.loops.forEach { item ->
                    FilterChip(
                        selected = detail.loop == item.loop,
                        onClick = { selected = item.loop },
                        shape = SunaroRadius.Pill,
                        label = {
                            Text("${item.loop.displayName} · ${item.label}", style = MaterialTheme.typography.labelMedium)
                        }
                    )
                }
            }
            Text("${detail.summary}${detail.nextStep}", Modifier.fillMaxWidth().padding(top = 4.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant.readable(colors, LocalSunaroVisuals.current.isDark))
            val managingHome = detail.loop == CoreLoopKind.SMART_HOME
            if (managingHome) {
                Text("${homeScope.readScope} · ${homeScope.writeScope}", style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant)
            }
            // Device settings were always available independently of Nim's execution grants.
            if (!report.paused || managingHome) {
                val actionLabel = when (detail.loop) {
                    CoreLoopKind.MAIL -> uiString(R.string.ui_connected_apps_open_mail_settings)
                    CoreLoopKind.CALENDAR -> uiString(R.string.ui_connected_apps_tomorrow_openings)
                    CoreLoopKind.NOTEBOOK -> uiString(R.string.ui_connected_apps_save_tasks_as_note)
                    CoreLoopKind.TASKS -> uiString(R.string.ui_connected_apps_view_tasks)
                    CoreLoopKind.SMART_HOME -> uiString(R.string.ui_connected_apps_manage_devices)
                }
                val actionEnabled = when (detail.loop) {
                    CoreLoopKind.CALENDAR, CoreLoopKind.TASKS -> canRead
                    CoreLoopKind.MAIL, CoreLoopKind.NOTEBOOK -> canStart
                    CoreLoopKind.SMART_HOME -> true
                }
                FilledTonalButton(
                    onClick = { onAction(detail.loop) },
                    enabled = actionEnabled,
                    modifier = Modifier.padding(top = 2.dp)
                ) {
                    Text(actionLabel)
                    Spacer(Modifier.width(6.dp))
                    SunaroIcon(SunaroIcons.ChevronRight, null, size = 16.dp)
                }
            }
        }
    }
}
