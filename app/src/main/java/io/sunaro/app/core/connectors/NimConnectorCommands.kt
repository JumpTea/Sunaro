// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.connectors

import io.sunaro.app.core.letters.isDirectRequest

object NimConnectorCommands {
    sealed interface ConnectorCommand {
        data object Overview : ConnectorCommand
        data object McpList : ConnectorCommand
        data class WorkspaceRecent(val providerId: String) : ConnectorCommand
        data object RemotePcStatus : ConnectorCommand
        data object ProxyMailStatus : ConnectorCommand
        data object DeviceSyncStatus : ConnectorCommand
        data object WorkflowStatus : ConnectorCommand
        data object ProactiveCheck : ConnectorCommand
        data object MorningBrief : ConnectorCommand
        data object ExtractForm : ConnectorCommand
        data object ExtractTrip : ConnectorCommand
    }

    private val commands = buildMap<String, ConnectorCommand> {
        fun register(command: ConnectorCommand, vararg phrases: String) {
            for (phrase in phrases) put(phrase, command)
        }
        fun workspace(id: String, vararg phrases: String) =
            register(ConnectorCommand.WorkspaceRecent(id), *phrases)

        register(ConnectorCommand.Overview, "连接器状态", "已连接应用", "查看连接器", "连接器总览")
        register(ConnectorCommand.McpList, "查看mcp", "mcp工具", "自定义mcp")
        workspace("feishu", "飞书消息", "飞书动态")
        workspace("dingtalk", "钉钉", "钉钉消息", "钉钉动态", "钉钉日程", "钉钉待办", "钉钉文档")
        workspace("google-gmail", "gmail", "gmail邮件", "谷歌邮箱")
        workspace("slack", "slack消息", "slack")
        workspace("notion", "notion笔记", "notion页面")
        workspace("google-calendar", "google日历", "googlecalendar")
        workspace("google-drive", "googledrive", "drive")
        workspace("wecom", "微信", "企业微信", "微信消息", "企业微信消息")
        workspace("github", "github", "github动态")
        workspace("linear", "linear", "linear动态")
        register(ConnectorCommand.RemotePcStatus, "远程电脑状态", "远程控制", "pc桥接")
        register(ConnectorCommand.ProxyMailStatus, "代理邮箱", "中转邮箱")
        register(ConnectorCommand.DeviceSyncStatus, "跨设备同步", "同步状态")
        register(ConnectorCommand.WorkflowStatus, "工作流状态", "进行中的任务", "并发任务", "workflowstatus")
        register(ConnectorCommand.ProactiveCheck, "主动跟进", "空档建议", "日历空档建议", "给待办找个空档",
            "给待办找个空档吧", "待办空档建议", "今天的空档建议")
        register(ConnectorCommand.ExtractForm, "预览表单", "提取表单", "分析报名表")
        register(ConnectorCommand.ExtractTrip, "提取行程", "行程摘要", "查看行程单")
    }

    private val politePrefixes = listOf("请", "帮我", "给我")
    private val queryPrefix = Regex("^(?:查看|看看|看一下|查询|显示|列出)")
    private val followupQuestion = Regex(
        "^(?:我)?(?:还)?(?:有(?:什么|哪些|没有)|哪些)(?:事|事情|任务|待办)?(?:我)?(?:要|需要|得)(?:我)?" +
            "跟进(?:的(?:事|事情|任务|待办)?)?(?:吗|呢)?$"
    )
    private val englishFollowup = Regex(
        """(?:please)?(?:(?:show(?:me)?|list|check)?(?:my|any)?follow-?ups?|whatneedsfollow-?up""" +
            """|(?:whatshouldi|whatdoineedto|anythingto)follow-?upon)"""
    )
    private val todoSlotRequest = Regex(
        """(?:给|帮)待办找(?:一个|个)?(?:今天|明天|后天|(?:下|这|本)?周[一二三四五六日天]|[0-9]{1,2}月[0-9]{1,2}[日号])?""" +
            """(?:早上|上午|中午|下午|晚上)?(?:半小时|一刻钟|[0-9一二两三四五六七八九十]{1,3}(?:分钟|个?半?小时))?的?(?:空档|空闲)吧?"""
    )
    private val todo = Regex(
        """(?:请)?(?:帮我|给我)?(?:看看|看一下|查看|查一下|列出|显示|看)?""" +
            """(?:(?:我?今天|今日)的?|我的|我)?(?:(?:还有|有)?(?:什么|哪些))?待办(?:事项|清单)?(?:有哪些|有什么)?[呢吗]?"""
    )
    private val englishTodo = Regex(
        """(?:(?:show(?: me)?|list|check) (?:my |today['’]s )?|what are my )(?:tasks|to-?dos|to-?do list)(?: today)?"""
    )
    private val morning = Regex("""(?:请)?(?:帮我|给我)?(?:打开|看看|看一下|查看|看|显示)?(?:今天的?|今日的?|本机)?晨报""")
    private val englishMorning = Regex("""(?:(?:show(?: me)?|open|view) )?(?:today['’]s |my )?morning brief(?:ing)?""")

    /** The same direct, read-only requests can be handed to Nim from home, chat or a call. */
    fun isTaskQuery(input: String) = input.length <= 80 && when (parseDirect(input)) {
        ConnectorCommand.ProactiveCheck, ConnectorCommand.WorkflowStatus -> true
        else -> false
    }

    /** The legacy catalog accepts whitespace between labels. Chat and voice must inspect the raw line first. */
    internal fun parseDirect(input: String): ConnectorCommand? =
        if (input.isDirectRequest()) parse(input) else null

    fun parse(input: String): ConnectorCommand? {
        if (input.length > 256 || '@' in input || '＠' in input) return null
        val direct = input.isDirectRequest()
        val query = input.trim().lowercase().trimEnd('。', '.', '?', '？', '!', '！')
        val english = query.removePrefix("please ")
        if (direct && (morning.matches(query) || englishMorning.matches(english))) return ConnectorCommand.MorningBrief
        if (direct && (todo.matches(query) || englishTodo.matches(english))) return ConnectorCommand.ProactiveCheck
        when (english) {
            "connected apps", "show connected apps", "list connected apps", "connector status", "list connectors" ->
                return ConnectorCommand.Overview
            "mcp status", "mcp tools", "list mcp tools" -> return ConnectorCommand.McpList
            "remote pc status" -> return ConnectorCommand.RemotePcStatus
            "device sync status" -> return ConnectorCommand.DeviceSyncStatus
            "proxy mail status" -> return ConnectorCommand.ProxyMailStatus
        }
        val text = input
            .filterNot { it.isWhitespace() || Character.isSpaceChar(it) }
            .lowercase()
            .trimEnd('。', '.', '?', '？', '!', '！')
        if (text.isEmpty()) return null
        var candidate = text
        while (candidate.isNotEmpty()) {
            commands[candidate]?.let { return it }
            if (followupQuestion.matches(candidate) || direct && (englishFollowup.matches(candidate) ||
                candidate.length <= 40 && todoSlotRequest.matches(candidate))) {
                return ConnectorCommand.ProactiveCheck
            }
            val next = stripLeadingPrefix(candidate)
            if (next == null || next == candidate) return null
            candidate = next
        }
        return null
    }

    private fun stripLeadingPrefix(value: String): String? {
        for (prefix in politePrefixes) {
            if (value.startsWith(prefix)) return value.removePrefix(prefix)
        }
        val match = queryPrefix.find(value) ?: return null
        return if (match.range.first == 0) value.substring(match.range.last + 1) else null
    }
}
