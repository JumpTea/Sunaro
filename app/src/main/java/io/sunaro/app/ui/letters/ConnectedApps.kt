// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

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
        links.loading -> MailLinkStatus("检查中", "正在核对本机已保存的邮箱账号…", LinkTone.NEUTRAL)
        links.failed -> MailLinkStatus("受限", "暂时无法读取邮箱凭证，请解锁设备后重试或重新授权。", LinkTone.LIMITED)
        links.accounts.isEmpty() && links.unavailable > 0 -> MailLinkStatus("受限",
            "有 ${links.unavailable} 个账号凭证暂不可读，请解锁设备后重试。", LinkTone.LIMITED)
        links.accounts.isEmpty() -> MailLinkStatus("未连接",
            "还没有绑定真实邮箱账号。目前仅支持 QQ 邮箱和 163 邮箱。", LinkTone.NEUTRAL)
        links.accounts.all { !it.paused && it.incoming == MailCheck.OK && it.outgoing == MailCheck.OK } && links.unavailable == 0 ->
            MailLinkStatus("正常", "收信和发信验证均已通过；状态来自本机上次验证，不代表实时在线。", LinkTone.OK)
        else -> {
            val healthy = links.accounts.count { !it.paused && it.incoming == MailCheck.OK && it.outgoing == MailCheck.OK }
            val paused = links.accounts.count { it.paused }
            val detail = when {
                links.unavailable > 0 -> "有 ${links.unavailable} 个账号凭证暂不可读；其余可用账号仍可正常使用。"
                healthy > 0 -> "部分受限 · $healthy/${links.accounts.size} 个账号收信与发信均通过。"
                paused == links.accounts.size -> "邮箱已暂停，恢复后才能读取或发送。"
                else -> "存在未通过的收信或发信授权，请查看下方账号明细。"
            }
            MailLinkStatus("受限", detail, LinkTone.LIMITED)
        }
    }
    SunaroSheet("应用", dismiss) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(when {
                paused -> "Nim 已暂停，仍可管理例行任务。"
                canStart -> "直接发消息，Nim 会选用合适的应用。"
                else -> "先完成当前操作，再开始新任务。"
            },
                Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            IconButton(settings) { SunaroIcon(SunaroIcons.Settings, "Nim 设置") }
        }
        PreferenceGroup("连接状态") {
            Column(Modifier.fillMaxWidth()) {
                val statusInk = status.tone.tint().readable(colors, visuals.isDark)
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)
                    .semantics(mergeDescendants = true) {
                        stateDescription = "邮箱${status.label}"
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
                            Text("邮箱", Modifier.align(Alignment.CenterVertically),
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
                        Text(if (manage) "管理邮箱" else "连接邮箱")
                    }
                }
                HorizontalDivider(color = visuals.materials.hairline)
                ScopeSummaryRow(PreferenceIcons.Clock, ConnectorScopes.calendarScope(calendarGranted))
                HorizontalDivider(color = visuals.materials.hairline)
                ScopeSummaryRow(
                    SunaroIcons.Home,
                    ConnectorScopes.smartHomeScope(homeEnabled, homeNodes, homeDiscovery)
                )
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
        PreferenceGroup("常用") {
            if (onMorning != null) AppRow(PreferenceIcons.Clock, "本机晨报", "选择邮箱、日历和提醒时间", true) { onMorning() }
            AppRow(SunaroIcons.Sun, "今日简报", "一起看日程、来信和待办", canRead) { start("今天有什么要处理？") }
            AppRow(SunaroIcons.Envelope, "邮箱", when {
                links.loading -> "检查连接中…"
                links.failed || links.unavailable > 0 -> "检查邮箱授权"
                inbox == true -> "查看今天的邮件"
                links.accounts.any { it.paused } && links.accounts.none { !it.paused && it.incoming == MailCheck.OK } -> "邮箱已暂停"
                links.accounts.isNotEmpty() -> "检查收信授权"
                else -> "连接邮箱"
            }, if (inbox == true) canRead else canStart && inbox != null) { start(if (inbox == true) "今天有哪些邮件？" else "连接邮箱") }
            if (sender == true) AppRow(SunaroIcons.Note, "写邮件", "从一封新草稿开始", canStart) { start("写邮件") }
            else if (!links.loading && (links.accounts.isNotEmpty() || links.failed || links.unavailable > 0))
                AppRow(SunaroIcons.Note, "写邮件",
                    if (links.failed || links.unavailable > 0) "检查邮箱授权" else "需要发信授权", canStart) { start("连接邮箱") }
            AppRow(PreferenceIcons.Clock, "日历", "明天下午有哪些空档？", canRead) { start("明天下午有哪些空档？") }
            AppRow(SunaroIcons.Check, "待办", "还有什么没完成？", canRead) { start("还剩什么") }
            AppRow(SunaroIcons.History, "例行任务",
                if (paused) "查看流程或撤销授权" else "保存、试跑与管理重复流程",
                canStart || paused) { start("管理例行任务") }
        }
        if (hub != null) key(hub) {
            ConnectorGroups(hub, homeEnabled, homeNodes, homeDiscovery, onReconcileSync) { start("管理智能家居") }
        }
        PreferenceGroup("手机上的应用") {
            AppRow(SunaroIcons.Photo, "相册", "选择照片", canRead) { start("选择照片") }
            AppRow(SunaroIcons.Note, "文件", "预览文档、PDF 或文本", canRead) { start("选择文件") }
            AppRow(SunaroIcons.Search, "地图", "地图搜索 附近的咖啡店", canStart) { edit("地图搜索 附近的咖啡店") }
            AppRow(PreferenceIcons.Clock, "时钟", "倒计时 15 分钟", canStart) { edit("倒计时 15 分钟") }
            AppRow(SunaroIcons.Chat, "短信", "填写号码和内容，在短信应用发送", canStart) { edit("发短信给 ") }
            AppRow(SunaroIcons.Handset, "电话", "填写号码后打开拨号盘", canStart) { edit("拨号 ") }
            AppRow(SunaroIcons.Link, "更多工具", "任务与监测 · 本机授权，不是账号连接", true, click = more)
        }
        Text("状态来自本机已保存的账号与系统授权，不代表在线或消息已送达。",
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
    homeEnabled: Boolean,
    homeNodes: List<PhysicalNode>,
    homeDiscovery: DiscoveryState,
    onReconcileSync: (suspend () -> String)? = null,
    home: () -> Unit
) {
    val overview by hub.overview.collectAsStateWithLifecycle()
    var page by remember { mutableStateOf<ConnectorPage?>(null) }
    val close = { page = null }
    val homeScope = ConnectorScopes.smartHomeScope(homeEnabled, homeNodes, homeDiscovery)
    PreferenceGroup("应用连接器") {
        AppRow(
            SunaroIcons.Home,
            "智能家居",
            "${homeScope.readScope} · ${homeScope.writeScope}",
            true,
            homeScope.statusLabel,
            homeScope.authState == ConnectorAuthState.CONNECTED,
            click = home
        )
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
    PreferenceGroup("自定义 MCP 与远程能力") {
        val servers = overview.mcpServers
        val enabled = servers.filter { it.enabled }
        val healthy = enabled.count { it.healthy == true }
        val health = when {
            servers.isEmpty() -> "待配置"
            enabled.isEmpty() -> "已停用"
            enabled.all { it.healthy == null } -> "待检查"
            else -> "$healthy/${enabled.size} 健康"
        }
        AppRow(SunaroIcons.Tiles, "自定义 MCP 服务",
            "已配置 ${servers.size} 个 · 启用 ${enabled.size} 个\n能读/能写按服务端工具核验 · 写操作需审批",
            true, health, healthy > 0 && healthy == enabled.size) { page = ConnectorPage.Mcp }
        AppRow(SunaroIcons.Keyboard, "远程电脑桥接",
            "审计记录 ${overview.remotePcAuditCount} 条 · 仅配对后逐次审批执行",
            true, overview.remotePcState.bridgeLabel(), overview.remotePcState == RemotePcState.CONNECTED) {
            page = ConnectorPage.Remote
        }
        val mailbox = overview.proxyMailboxAddress
        AppRow(SunaroIcons.Envelope, "代理邮箱身份",
            listOfNotNull(mailbox, "独立发信身份 · 与私人邮箱严格隔离").joinToString("\n"),
            true, if (mailbox == null) "待配置" else "已配置", mailbox != null) { page = ConnectorPage.Proxy }
        AppRow(PreferenceIcons.Cloud, "跨设备加密同步",
            "端到端加密同步状态 · 不传邮件全文与私钥 · 待同步 ${overview.syncPendingCount} 条",
            true, if (overview.syncEnabled) "已开启" else "已关闭", overview.syncEnabled) { page = ConnectorPage.Sync }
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
            account.paused -> "已暂停"
            account.incoming == MailCheck.OK && account.outgoing == MailCheck.OK -> "收信和发信正常"
            account.incoming == MailCheck.OK -> "仅收信通过"
            account.outgoing == MailCheck.OK -> "仅发信通过"
            else -> "收信或发信受限"
        }
    }, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(account.address, Modifier.fillMaxWidth(), style = MaterialTheme.typography.titleSmall,
            color = colors.onSurface)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (account.paused) {
                InfoPill("已暂停", SunaroIcons.Pause, colors.onSurfaceVariant.readable(colors, visuals.isDark),
                    colors.surfaceVariant.copy(alpha = if (visuals.isDark) .55f else .7f),
                    colors.outlineVariant.copy(alpha = .5f))
            } else {
                ChannelPill("收信", account.incoming)
                ChannelPill("发信", account.outgoing)
            }
        }
        if (account.paused) Text("暂停中不读取或发送，恢复后再核对状态。",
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
    canStart: Boolean = true,
    canRead: Boolean = canStart,
    onAction: (CoreLoopKind) -> Unit = {}
) {
    val colors = MaterialTheme.colorScheme
    var selected by remember { mutableStateOf<CoreLoopKind?>(null) }
    val detail = selected?.let { report[it] } ?: report.loops.firstOrNull {
        it.status == CoreLoopStatus.NEEDS_REAUTH || it.status == CoreLoopStatus.PARTIAL_OFFLINE
    } ?: report.loops.firstOrNull { it.status == CoreLoopStatus.NEEDS_AUTH } ?: report[CoreLoopKind.MAIL]
    PreferenceGroup("核心五链路状态") {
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
            if (!report.paused) {
                val actionLabel = when (detail.loop) {
                    CoreLoopKind.MAIL -> "打开邮箱设置"
                    CoreLoopKind.CALENDAR -> "查看明天空档"
                    CoreLoopKind.NOTEBOOK -> "待办转笔记"
                    CoreLoopKind.TASKS -> "查看待办"
                    CoreLoopKind.SMART_HOME -> "打开智能家居"
                }
                val actionEnabled = when (detail.loop) {
                    CoreLoopKind.CALENDAR, CoreLoopKind.TASKS -> canRead
                    CoreLoopKind.MAIL, CoreLoopKind.NOTEBOOK, CoreLoopKind.SMART_HOME -> canStart
                }
                TextButton(
                    onClick = { onAction(detail.loop) },
                    enabled = actionEnabled,
                    modifier = Modifier.padding(top = 2.dp)
                ) { Text(actionLabel) }
            }
        }
    }
}
