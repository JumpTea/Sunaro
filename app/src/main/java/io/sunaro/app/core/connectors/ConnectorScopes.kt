// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.connectors

import io.sunaro.app.core.connectors.oauth.ConnectorSetupState
import io.sunaro.app.core.mail.MailAccount
import io.sunaro.app.core.mail.MailCheck
import io.sunaro.app.core.world.DiscoveryIssue
import io.sunaro.app.core.world.DiscoveryState
import io.sunaro.app.core.world.PhysicalNode
import io.sunaro.app.core.world.WorldProtocol
import io.sunaro.app.core.world.homeAssistantMessage
import io.sunaro.app.core.world.isOfflineOrUnavailable

enum class ConnectorAuthState {
    CONNECTED,
    LIMITED,
    NEEDS_REAUTH,
    PAUSED,
    OFFLINE,
    DISCONNECTED
}

data class ConnectorScopeInfo(
    val title: String,
    val authState: ConnectorAuthState,
    val statusLabel: String,
    val readScope: String,
    val writeScope: String,
    val reauthHint: String? = null
) {
    fun compactSummary(): String = listOfNotNull(readScope, writeScope, reauthHint).joinToString(" · ")
}

object ConnectorScopes {
    internal fun mailScope(
        accounts: List<MailAccount>,
        unavailable: Int = 0,
        failed: Boolean = false
    ): ConnectorScopeInfo {
        if (failed || (accounts.isEmpty() && unavailable > 0)) {
            return ConnectorScopeInfo(
                title = "邮箱",
                authState = ConnectorAuthState.NEEDS_REAUTH,
                statusLabel = "需重新授权",
                readScope = "能读：暂不可读",
                writeScope = "能写：暂不可写",
                reauthHint = "本机凭证暂不可读，请解锁设备后重试或重新授权。"
            )
        }
        if (accounts.isEmpty()) {
            return ConnectorScopeInfo(
                title = "邮箱",
                authState = ConnectorAuthState.DISCONNECTED,
                statusLabel = "未连接",
                readScope = "能读：未连接邮箱",
                writeScope = "能写：未开启发信"
            )
        }
        val active = accounts.filterNot { it.paused }
        if (active.isEmpty()) {
            return ConnectorScopeInfo(
                title = "邮箱",
                authState = ConnectorAuthState.PAUSED,
                statusLabel = "已暂停",
                readScope = "能读：已暂停读取",
                writeScope = "能写：已暂停发信"
            )
        }
        val canRead = active.any { it.incoming == MailCheck.OK }
        val canWrite = active.any { it.outgoing == MailCheck.OK }
        val rejected = active.any {
            it.incoming == MailCheck.REJECTED || it.outgoing == MailCheck.REJECTED
        } || unavailable > 0
        val networkIssue = !rejected && active.any {
            it.incoming != MailCheck.OK || it.outgoing != MailCheck.OK
        }
        val (authState, statusLabel) = when {
            rejected -> ConnectorAuthState.NEEDS_REAUTH to "需重新授权"
            canRead && canWrite && !networkIssue && active.size == accounts.size ->
                ConnectorAuthState.CONNECTED to "正常"
            else -> ConnectorAuthState.LIMITED to "部分受限"
        }
        return ConnectorScopeInfo(
            title = "邮箱",
            authState = authState,
            statusLabel = statusLabel,
            readScope = if (canRead) "能读：已验证收件箱" else "能读：收信未通过",
            writeScope = if (canWrite) "能写：发信草稿与逐次确认发送" else "能写：发信未授权",
            reauthHint = if (rejected) "存在授权被拒或不可读账号，请重新授权邮箱。" else null
        )
    }

    internal fun mailAccountScopeLabel(account: MailAccount): String {
        if (account.paused) return "已暂停 · 不可读/不可写"
        val incoming = when (account.incoming) {
            MailCheck.OK -> "可读收件箱"
            MailCheck.REJECTED -> "收信需重新授权"
            else -> "收信受限"
        }
        val outgoing = when (account.outgoing) {
            MailCheck.OK -> "可写发信(需确认)"
            MailCheck.REJECTED -> "发信需重新授权"
            else -> "发信受限"
        }
        return "$incoming · $outgoing"
    }

    fun calendarScope(hasReadPermission: Boolean): ConnectorScopeInfo = if (hasReadPermission) {
        ConnectorScopeInfo(
            title = "日历",
            authState = ConnectorAuthState.CONNECTED,
            statusLabel = "只读已授权",
            readScope = "能读：系统日历忙闲与日程",
            writeScope = "能写：仅跳转系统日历填草稿，由你保存"
        )
    } else {
        ConnectorScopeInfo(
            title = "日历",
            authState = ConnectorAuthState.NEEDS_REAUTH,
            statusLabel = "需授日历权限",
            readScope = "能读：未授系统日历读权限",
            writeScope = "能写：仅跳转系统日历填草稿",
            reauthHint = "查空档与防冲突前需先授予系统日历读权限。"
        )
    }

    fun smartHomeScope(
        homeEnabled: Boolean,
        nodes: List<PhysicalNode>,
        discovery: DiscoveryState
    ): ConnectorScopeInfo {
        val offline = nodes.count { it.isOfflineOrUnavailable() }
        val dupGroups = nodes.groupingBy { it.name.trim().lowercase() }.eachCount().count { it.value > 1 }
        val haFail = discovery.failures[WorldProtocol.HOME_ASSISTANT]
        return when {
            haFail in setOf(DiscoveryIssue.TOKEN, DiscoveryIssue.ACCESS) -> ConnectorScopeInfo(
                title = "智能家居",
                authState = ConnectorAuthState.NEEDS_REAUTH,
                statusLabel = "需重新授权",
                readScope = "能读：凭证失效，无法读取设备",
                writeScope = "能写：已锁定，重连后逐次确认控制",
                reauthHint = discovery.homeAssistantMessage()
            )
            haFail != null -> ConnectorScopeInfo(
                title = "智能家居",
                authState = ConnectorAuthState.OFFLINE,
                statusLabel = "连接异常",
                readScope = "能读：刷新失败（上次缓存 ${nodes.size} 台）",
                writeScope = "能写：离线期间不执行控制",
                reauthHint = discovery.homeAssistantMessage()
            )
            !homeEnabled && nodes.isEmpty() -> ConnectorScopeInfo(
                title = "智能家居",
                authState = ConnectorAuthState.DISCONNECTED,
                statusLabel = "未连接",
                readScope = "能读：未连接家居设备",
                writeScope = "能写：连接后逐次确认控制"
            )
            offline > 0 || dupGroups > 0 -> ConnectorScopeInfo(
                title = "智能家居",
                authState = ConnectorAuthState.LIMITED,
                statusLabel = if (offline > 0) "部分离线" else "有同名设备",
                readScope = "能读：已发现 ${nodes.size} 台（离线 $offline 台" +
                    (if (dupGroups > 0) " · 同名 $dupGroups 组" else "") + "）",
                writeScope = "能写：灯光/开关/场景逐次确认并回读校验"
            )
            else -> ConnectorScopeInfo(
                title = "智能家居",
                authState = ConnectorAuthState.CONNECTED,
                statusLabel = "已连接",
                readScope = "能读：已发现 ${nodes.size} 台设备状态",
                writeScope = "能写：灯光/开关/场景逐次确认并回读校验"
            )
        }
    }

    fun oauthScope(tile: OAuthAppTile): ConnectorScopeInfo {
        val authState = when {
            tile.needsReauth -> ConnectorAuthState.NEEDS_REAUTH
            tile.connected -> ConnectorAuthState.CONNECTED
            tile.statusLabel in setOf("等待授权", "正在刷新授权") -> ConnectorAuthState.LIMITED
            else -> ConnectorAuthState.DISCONNECTED
        }
        val statusLabel = when {
            tile.needsReauth -> "需重新授权"
            tile.connected -> "已连接"
            tile.statusLabel in setOf("等待授权", "正在刷新授权") -> tile.statusLabel
            tile.setupState == ConnectorSetupState.READY -> "可授权"
            tile.setupState == ConnectorSetupState.NEEDS_BROKER -> "需服务端代理"
            else -> "待配置"
        }
        val readScope = "能读：只读能力 ${tile.readOnlyCount.coerceAtLeast(0)} 项"
        val writeScope = if (tile.approvalCount > 0) "能写：${tile.approvalCount} 项（均需逐项审批）"
            else "能写：不含写入权限"
        val reauthHint = if (tile.needsReauth) "授权已过期或被吊销，请重新授权。" else null
        return ConnectorScopeInfo(
            title = tile.displayName,
            authState = authState,
            statusLabel = statusLabel,
            readScope = readScope,
            writeScope = writeScope,
            reauthHint = reauthHint
        )
    }
}
