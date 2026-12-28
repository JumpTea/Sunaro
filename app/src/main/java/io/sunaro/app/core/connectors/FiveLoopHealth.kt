// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.connectors

import io.sunaro.app.core.mail.MailAccount
import io.sunaro.app.core.mail.MailCheck
import io.sunaro.app.core.world.DiscoveryState
import io.sunaro.app.core.world.NodeKind
import io.sunaro.app.core.world.PhysicalNode
import io.sunaro.app.core.world.isOfflineOrUnavailable

internal enum class CoreLoopKind(val displayName: String) {
    MAIL("邮箱"), CALENDAR("日历"), NOTEBOOK("笔记本"), TASKS("待办"), SMART_HOME("智能家居")
}

internal enum class CoreLoopStatus(val label: String) {
    READY("就绪"), READ_ONLY("只读"), NEEDS_AUTH("待授权"), NEEDS_REAUTH("需重新授权"),
    PARTIAL_OFFLINE("部分离线"), UNCONFIGURED("未连接")
}

internal data class CoreLoopHealth(
    val loop: CoreLoopKind,
    val status: CoreLoopStatus,
    val summary: String,
    val nextStep: String,
    val label: String = status.label
)

internal data class FiveLoopHealthReport(val loops: List<CoreLoopHealth>, val paused: Boolean) {
    operator fun get(loop: CoreLoopKind) = loops.first { it.loop == loop }
    val readyCount get() = loops.count { it.status == CoreLoopStatus.READY }
    val attentionCount get() = loops.count {
        it.status == CoreLoopStatus.NEEDS_AUTH || it.status == CoreLoopStatus.NEEDS_REAUTH ||
            it.status == CoreLoopStatus.PARTIAL_OFFLINE
    }
}

/** Only aggregate counts and fixed copy leave this snapshot. No live probes, content or identifiers. */
internal object FiveLoopHealth {
    fun evaluate(
        mailAccounts: List<MailAccount>,
        calendarGranted: Boolean,
        noteCount: Int,
        pendingTaskCount: Int,
        worldNodes: List<PhysicalNode>,
        paused: Boolean = false,
        mailUnavailable: Int = 0,
        mailFailed: Boolean = false,
        homeEnabled: Boolean = false,
        homeDiscovery: DiscoveryState = DiscoveryState()
    ): FiveLoopHealthReport {
        if (paused) {
            val loops = CoreLoopKind.entries.map { loop ->
                CoreLoopHealth(loop, CoreLoopStatus.READ_ONLY, "Nim 已暂停。", "恢复 Nim 后再检查${loop.displayName}。", "已暂停")
            }
            return FiveLoopHealthReport(loops, paused = true)
        }
        val notes = noteCount.coerceAtLeast(0)
        val tasks = pendingTaskCount.coerceAtLeast(0)
        val calendar = if (calendarGranted) {
            CoreLoopHealth(CoreLoopKind.CALENDAR, CoreLoopStatus.READ_ONLY,
                "已获日历读权限，日程草稿需在系统日历保存。", "试试问“明天下午有哪些空档？”")
        } else {
            CoreLoopHealth(CoreLoopKind.CALENDAR, CoreLoopStatus.NEEDS_AUTH,
                "还不能读取系统日历。", "查询空档时，请允许读取日历。")
        }
        // An empty notebook or agenda is still usable without account setup.
        val notebook = CoreLoopHealth(CoreLoopKind.NOTEBOOK, CoreLoopStatus.READY,
            "本机有 $notes 条笔记。", if (notes == 0) "试试新建第一条笔记。" else "可在笔记本中按标题查找。")
        val agenda = CoreLoopHealth(CoreLoopKind.TASKS, CoreLoopStatus.READY,
            "本机有 $tasks 项未完成待办。", if (tasks == 0) "可从邮件整理待办。" else "试试问“还剩什么”。")
        return FiveLoopHealthReport(listOf(
            mail(mailAccounts, mailUnavailable.coerceAtLeast(0), mailFailed), calendar, notebook, agenda,
            home(worldNodes, homeEnabled, homeDiscovery)
        ), paused = false)
    }

    private fun mail(accounts: List<MailAccount>, unavailable: Int, failed: Boolean): CoreLoopHealth {
        val loop = CoreLoopKind.MAIL
        val scope = ConnectorScopes.mailScope(accounts, unavailable, failed)
        if (failed) return CoreLoopHealth(loop, CoreLoopStatus.NEEDS_REAUTH,
            "本机暂时无法读取账号凭证。", "请解锁设备后重试。")
        if (unavailable > 0) return CoreLoopHealth(loop, CoreLoopStatus.NEEDS_REAUTH,
            "有 $unavailable 个账号的凭证暂不可读。", "请解锁设备后重试或重新授权。")
        val active = accounts.filterNot { it.paused }
        val read = active.count { it.incoming == MailCheck.OK }
        val write = active.count { it.outgoing == MailCheck.OK }
        val checks = "上次验证，${accounts.size} 个账号中 $read 个可收信，$write 个可发信。"
        return when (scope.authState) {
            ConnectorAuthState.DISCONNECTED -> CoreLoopHealth(loop, CoreLoopStatus.UNCONFIGURED,
                "本机尚未绑定邮箱。", "选择“连接邮箱”添加账号。")
            ConnectorAuthState.PAUSED -> CoreLoopHealth(loop, CoreLoopStatus.READ_ONLY,
                "${accounts.size} 个账号均已暂停收发。", "请在“管理邮箱”中恢复账号。", "已暂停")
            ConnectorAuthState.NEEDS_REAUTH -> CoreLoopHealth(loop, CoreLoopStatus.NEEDS_REAUTH,
                checks, "请在“管理邮箱”中重新授权被拒的账号。")
            ConnectorAuthState.CONNECTED -> CoreLoopHealth(loop, CoreLoopStatus.READY,
                checks, "可查收邮件或起草邮件，发送前需确认。")
            ConnectorAuthState.LIMITED, ConnectorAuthState.OFFLINE -> when {
                read > 0 && write == 0 -> CoreLoopHealth(loop, CoreLoopStatus.READ_ONLY,
                    checks, "请在“管理邮箱”中检查发信设置。")
                else -> CoreLoopHealth(loop, CoreLoopStatus.PARTIAL_OFFLINE, checks,
                    if (active.size < accounts.size) "请在“管理邮箱”中检查暂停的账号。" else "请检查网络并重新验证账号。",
                    "部分受限")
            }
        }
    }

    private fun home(nodes: List<PhysicalNode>, enabled: Boolean, discovery: DiscoveryState): CoreLoopHealth {
        val loop = CoreLoopKind.SMART_HOME
        val scope = ConnectorScopes.smartHomeScope(enabled, nodes, discovery)
        val offline = nodes.count { it.isOfflineOrUnavailable() }
        val count = nodes.size
        return when {
            scope.authState == ConnectorAuthState.NEEDS_REAUTH -> CoreLoopHealth(loop, CoreLoopStatus.NEEDS_REAUTH,
                "家居授权失效，缓存了 $count 台设备。", "请在“智能家居”中重新授权。")
            discovery.failures.isNotEmpty() -> CoreLoopHealth(loop, CoreLoopStatus.PARTIAL_OFFLINE,
                "有 ${discovery.failures.size} 种连接刷新失败，本机有 $count 台设备记录。", "请检查家居连接后刷新。", "连接异常")
            discovery.loading -> CoreLoopHealth(loop, CoreLoopStatus.READ_ONLY,
                "正在刷新设备，本机有 $count 台设备记录。", "请等待刷新完成后再操作。", "刷新中")
            count == 0 -> CoreLoopHealth(loop, CoreLoopStatus.UNCONFIGURED, "本机尚未发现设备。",
                if (enabled) "请在“智能家居”中刷新设备。" else "请在“智能家居”中添加连接。",
                if (enabled) "待发现" else "未连接")
            offline > 0 -> CoreLoopHealth(loop, CoreLoopStatus.PARTIAL_OFFLINE,
                "上次发现 $count 台设备，$offline 台离线或状态未知。", "请检查设备供电和网络后刷新。",
                if (offline == count) "均不可用" else "部分离线")
            scope.authState == ConnectorAuthState.LIMITED -> CoreLoopHealth(loop, CoreLoopStatus.READ_ONLY,
                "上次发现 $count 台设备，存在同名设备。", "请先核对设备或重命名。", "有同名设备")
            nodes.none { it.kind == NodeKind.LIGHT || it.kind == NodeKind.SWITCH || it.kind == NodeKind.SCENE } ->
                CoreLoopHealth(loop, CoreLoopStatus.READ_ONLY,
                    "上次发现 $count 台设备，未发现灯光、开关或场景。", "可查看设备状态。")
            else -> CoreLoopHealth(loop, CoreLoopStatus.READY,
                "上次发现 $count 台设备。", "可刷新设备状态，控制前需确认。")
        }
    }
}
