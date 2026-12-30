// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.connectors

import io.sunaro.app.R
import io.sunaro.app.core.connectors.oauth.ConnectorCatalog
import io.sunaro.app.core.connectors.remote.RemotePcState
import io.sunaro.app.core.letters.NimErrand
import io.sunaro.app.core.letters.TaskKind
import io.sunaro.app.core.letters.isDirectRequest
import io.sunaro.app.core.mail.NimConnectors
import io.sunaro.app.core.world.planLights
import io.sunaro.app.uiString
import java.time.LocalDate
import java.time.ZoneId

internal enum class HubCategory(val label: Int) {
    ALL(R.string.ui_cap_all), DOMESTIC(R.string.ui_cap_domestic),
    GLOBAL(R.string.ui_cap_global), OTHER(R.string.ui_cap_other)
}

internal sealed interface Capability {
    val title: Int
    val reason: Int
}

internal enum class DeviceCapability(override val title: Int, override val reason: Int) : Capability {
    CALENDAR(R.string.ui_cap_calendar, R.string.ui_cap_calendar_why),
    ALARM(R.string.ui_cap_alarm, R.string.ui_cap_alarm_why),
    MEDIA(R.string.ui_cap_media, R.string.ui_cap_media_why),
    NOTIFICATIONS(R.string.ui_cap_notifications, R.string.ui_cap_notifications_why),
    HOME(R.string.ui_cap_home, R.string.ui_cap_home_why),
    DIAL(R.string.ui_cap_dial, R.string.ui_cap_dial_why),
    CALLS(R.string.ui_cap_calls, R.string.ui_cap_calls_why)
}

/** Discovery metadata only. Authorization, scopes and live sessions belong to the connector hub. */
internal enum class HubApp(
    val oauthId: String?, val category: HubCategory, override val title: Int, val description: Int,
    private val examples: List<Int>, vararg val names: String
) : Capability {
    FEISHU(ConnectorCatalog.FEISHU, HubCategory.DOMESTIC, R.string.ui_cap_feishu, R.string.ui_cap_feishu_desc,
        listOf(R.string.ui_cap_feishu_0, R.string.ui_cap_feishu_1, R.string.ui_cap_feishu_2),
        "飞书", "Feishu", "Lark"),
    DINGTALK(ConnectorCatalog.DINGTALK, HubCategory.DOMESTIC, R.string.ui_cap_dingtalk, R.string.ui_cap_dingtalk_desc,
        listOf(R.string.ui_cap_dingtalk_0, R.string.ui_cap_dingtalk_1, R.string.ui_cap_dingtalk_2),
        "钉钉", "DingTalk"),
    WECOM(ConnectorCatalog.WECOM, HubCategory.DOMESTIC, R.string.ui_cap_wecom, R.string.ui_cap_wecom_desc,
        listOf(R.string.ui_cap_wecom_0, R.string.ui_cap_wecom_1, R.string.ui_cap_wecom_2),
        "企业微信", "WeCom", "企微"),
    WECHAT(ConnectorCatalog.WECHAT_OPEN, HubCategory.DOMESTIC, R.string.ui_cap_wechat, R.string.ui_cap_wechat_desc,
        listOf(R.string.ui_cap_wechat_0, R.string.ui_cap_wechat_1, R.string.ui_cap_wechat_2),
        "微信开放平台", "WeChat Open Platform", "WeChat"),
    GMAIL(ConnectorCatalog.GOOGLE_GMAIL, HubCategory.GLOBAL, R.string.ui_cap_gmail, R.string.ui_cap_gmail_desc,
        listOf(R.string.ui_cap_gmail_0, R.string.ui_cap_gmail_1, R.string.ui_cap_gmail_2),
        "Gmail", "Google Mail", "谷歌邮箱"),
    CALENDAR(ConnectorCatalog.GOOGLE_CALENDAR, HubCategory.GLOBAL, R.string.ui_cap_gcal, R.string.ui_cap_gcal_desc,
        listOf(R.string.ui_cap_gcal_0, R.string.ui_cap_gcal_1, R.string.ui_cap_gcal_2),
        "Google Calendar", "Google 日历", "谷歌日历"),
    DRIVE(ConnectorCatalog.GOOGLE_DRIVE, HubCategory.GLOBAL, R.string.ui_cap_drive, R.string.ui_cap_drive_desc,
        listOf(R.string.ui_cap_drive_0, R.string.ui_cap_drive_1, R.string.ui_cap_drive_2),
        "Google Drive", "Google 云端硬盘", "谷歌云盘"),
    SLACK(ConnectorCatalog.SLACK, HubCategory.GLOBAL, R.string.ui_cap_slack, R.string.ui_cap_slack_desc,
        listOf(R.string.ui_cap_slack_0, R.string.ui_cap_slack_1, R.string.ui_cap_slack_2),
        "Slack"),
    NOTION(ConnectorCatalog.NOTION, HubCategory.GLOBAL, R.string.ui_cap_notion, R.string.ui_cap_notion_desc,
        listOf(R.string.ui_cap_notion_0, R.string.ui_cap_notion_1, R.string.ui_cap_notion_2),
        "Notion"),
    GITHUB(ConnectorCatalog.GITHUB, HubCategory.GLOBAL, R.string.ui_cap_github, R.string.ui_cap_github_desc,
        listOf(R.string.ui_cap_github_0, R.string.ui_cap_github_1, R.string.ui_cap_github_2),
        "GitHub"),
    LINEAR(ConnectorCatalog.LINEAR, HubCategory.GLOBAL, R.string.ui_cap_linear, R.string.ui_cap_linear_desc,
        listOf(R.string.ui_cap_linear_0, R.string.ui_cap_linear_1, R.string.ui_cap_linear_2),
        "Linear"),
    MCP(null, HubCategory.OTHER, R.string.ui_cap_mcp, R.string.ui_cap_mcp_desc,
        listOf(R.string.ui_cap_mcp_0, R.string.ui_cap_mcp_1, R.string.ui_cap_mcp_2),
        "MCP", "自定义 MCP", "Custom MCP"),
    PROXY(null, HubCategory.OTHER, R.string.ui_cap_proxy, R.string.ui_cap_proxy_desc,
        listOf(R.string.ui_cap_proxy_0, R.string.ui_cap_proxy_1, R.string.ui_cap_proxy_2),
        "代理邮箱", "ProxyMail", "Proxy Mail"),
    SYNC(null, HubCategory.OTHER, R.string.ui_cap_sync, R.string.ui_cap_sync_desc,
        listOf(R.string.ui_cap_sync_0, R.string.ui_cap_sync_1, R.string.ui_cap_sync_2),
        "加密同步", "Encrypted sync", "跨设备同步"),
    PC(null, HubCategory.OTHER, R.string.ui_cap_pc, R.string.ui_cap_pc_desc,
        listOf(R.string.ui_cap_pc_0, R.string.ui_cap_pc_1, R.string.ui_cap_pc_2),
        "远程电脑", "Remote PC");

    val hasWrites get() = when (this) {
        WECOM, WECHAT -> false
        else -> true
    }
    override val reason get() = when {
        this == DINGTALK -> R.string.ui_cap_ding_help
        category == HubCategory.OTHER -> R.string.ui_cap_local_only
        hasWrites -> R.string.ui_cap_write_why
        else -> R.string.ui_cap_read_why
    }

    fun prompts(): List<String> {
        val mention = when (this) {
            FEISHU -> uiString(title).substringBefore(" /")
            MCP -> "MCP"
            else -> uiString(title)
        }
        return examples.map { "@$mention " + uiString(it) }
    }

    fun connected(state: ConnectorHubOverview) = when (this) {
        MCP -> state.mcpServers.any { it.enabled && it.healthy != false }
        PROXY -> state.proxyMailboxAddress != null
        SYNC -> state.syncEnabled
        PC -> state.remotePcState == RemotePcState.CONNECTED
        else -> state.oauthApps.any { it.id == oauthId && it.connected }
    }

    companion object {
        fun filter(category: HubCategory, query: String): List<HubApp> {
            val term = query.trim().removePrefix("@")
            return entries.filter { app ->
                (category == HubCategory.ALL || app.category == category) &&
                    (term.isBlank() || app.names.any { it.contains(term, true) } ||
                        uiString(app.title).contains(term, true) ||
                        app.oauthId?.let { ConnectorCatalog.find(it)?.provider?.contains(term, true) } == true)
            }
        }
    }
}

/** Only short, direct requests. Never extract names from mail addresses, quoted text or pasted bodies. */
internal object CapabilityRequests {
    private val prefix = Regex(
        """^(?:请|帮我|给我|please +)?\s*(?:(?:查一下|查查|查看|查|看看|看一下|看|打开|检查|汇总|列出|搜索|找|连接|用|读|整理|显示)\s*(?:我的?)?\s*|(?:check|open|read|show|list|find|summarize|connect|use) +(?:me +)?(?:my +)?(?:messages? (?:on|in|from) +)?)""",
        RegexOption.IGNORE_CASE
    )
    private val calendar = Regex("""(?:日历|日程)(?:空档|安排|冲突|有空吗)?|(?:calendar|schedule)(?: gaps?| availability)?""")
    private val reminder = Regex("""(?:请|帮我|麻烦)?(?:提醒我|提醒一下我|今天|明天|明早|今晚|每天|[零一二两三四五六七八九十\d]+分钟后)|(?:please +)?remind me """)
    private val suffix = Regex("""(?:的|里|上|中|最近|今天|未读|消息|邮件|来信|收件箱|动态|文件|文档|笔记|页面|日历|日程|空档|状态|工具|权限|提醒|会议|群聊|更新|一下|吧|呢|吗|有哪些|重要|工作|新| )++""")
    private val englishSuffix = Regex("""(?:unread |recent |new |important )?(?:messages|mail|inbox|updates|files|events|notes|pages|status|tools)(?: today)?""")

    fun match(raw: String): Capability? {
        if (!raw.isDirectRequest()) return null
        val zone = ZoneId.systemDefault()
        if (NimConnectors.directWindow(raw, LocalDate.now(zone), zone) != null) return DeviceCapability.CALENDAR
        if (NimErrand.wakeUp(raw, System.currentTimeMillis(), zone) != null) return DeviceCapability.ALARM
        if (':' in raw || '：' in raw) return null
        val text = raw.trim().lowercase().trimEnd('?', '？', '。', '!', '！', '.')
        val mention = text.startsWith('@') || text.startsWith('＠')
        val subject = if (mention) text.drop(1) else text.replaceFirst(prefix, "")
        if ('@' in subject || '＠' in subject) return null
        for (app in HubApp.entries) for (name in app.names) {
            if (!subject.startsWith(name, ignoreCase = true)) continue
            val tail = subject.drop(name.length)
            if (mention && (tail.isEmpty() || tail.first().isWhitespace())) return app
            if (tail.isBlank() || suffix.matches(tail) || englishSuffix.matches(tail.trim())) return app
        }
        if (mention) return null
        return when {
            planLights(raw, emptyList()) != null -> DeviceCapability.HOME
            calendar.matches(subject) -> DeviceCapability.CALENDAR
            subject in setOf("相册", "照片", "最近的照片", "媒体库", "gallery", "photos", "recent photos", "photo library") -> DeviceCapability.MEDIA
            subject in setOf("通知摘要", "通知", "未读通知", "今天的通知", "最近的通知", "notifications", "notification digest", "unread notifications") -> DeviceCapability.NOTIFICATIONS
            subject in setOf("通话记录", "最近通话", "call log", "call history") -> DeviceCapability.CALLS
            subject in setOf("提醒通知", "闹钟", "闹钟与提醒", "提醒", "alarms", "reminders", "reminder notifications") -> DeviceCapability.ALARM
            reminder.matchesAt(text, 0) && NimErrand.from(raw, System.currentTimeMillis())?.kind == TaskKind.REMINDER ->
                DeviceCapability.ALARM
            subject in setOf("联系人", "通讯录", "contacts") -> DeviceCapability.DIAL
            else -> null
        }
    }
}
