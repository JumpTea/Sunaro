// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.connectors.NimConnectorCommands.ConnectorCommand
import io.sunaro.app.core.connectors.NimConnectorCommands.parse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NimConnectorCommandsTest {
    private fun matches(expected: ConnectorCommand, vararg phrases: String) {
        for (phrase in phrases) assertEquals(phrase, expected, parse(phrase))
    }

    @Test fun overviewAndTools() {
        matches(ConnectorCommand.Overview, "连接器状态", "已连接应用", "查看连接器", "连接器总览")
        matches(ConnectorCommand.McpList, "查看 MCP", "MCP 工具", "自定义 MCP")
    }

    @Test fun workspaceProviderIds() {
        matches(ConnectorCommand.WorkspaceRecent("feishu"), "飞书消息", "飞书动态")
        matches(ConnectorCommand.WorkspaceRecent("slack"), "Slack 消息", "Slack")
        matches(ConnectorCommand.WorkspaceRecent("notion"), "Notion 笔记", "Notion 页面")
        matches(ConnectorCommand.WorkspaceRecent("google-calendar"), "Google 日历", "Google Calendar")
        matches(ConnectorCommand.WorkspaceRecent("google-drive"), "Drive", "Google Drive")
        matches(ConnectorCommand.WorkspaceRecent("wecom"), "微信", "企业微信")
        matches(ConnectorCommand.WorkspaceRecent("github"), "GitHub", "GitHub 动态")
        matches(ConnectorCommand.WorkspaceRecent("linear"), "Linear", "Linear 动态")
    }

    @Test fun statusQueries() {
        matches(ConnectorCommand.RemotePcStatus, "远程电脑状态", "远程控制", "PC 桥接")
        matches(ConnectorCommand.ProxyMailStatus, "代理邮箱", "中转邮箱")
        matches(ConnectorCommand.DeviceSyncStatus, "跨设备同步", "同步状态")
        matches(ConnectorCommand.WorkflowStatus, "工作流状态", "进行中的任务", "并发任务")
    }

    @Test fun followupAndExtraction() {
        matches(ConnectorCommand.ProactiveCheck, "主动跟进", "空档建议", "有什么要跟进", "我还有什么要跟进的？")
        matches(ConnectorCommand.ExtractForm, "预览表单", "提取表单", "分析报名表")
        matches(ConnectorCommand.ExtractTrip, "提取行程", "行程摘要", "查看行程单")
    }

    @Test fun onlyDirectReadOnlyTaskQueriesAreRoutedFromHomeAndVoice() {
        fun route(input: String) = io.sunaro.app.core.connectors.NimConnectorCommands.isTaskQuery(input)
        for (query in listOf("我还有什么要跟进的？", "请查看日历空档建议。", "看看工作流状态", "我有什么要跟进的",
            "还有什么要跟进的", "有哪些事要跟进", "哪些任务需要跟进", "请帮我看看还有哪些待办需要跟进？",
            "有没有需要我跟进的事情呢", "给待办找个空档", "还有什么事情要我跟进吗"))
            assertEquals(query, true, route(query))
        for (query in listOf("写邮件 标题：工作流状态", "帮我回复有什么要跟进的", "别主动跟进",
            "查看家居设备", "空档建议和发邮件", "请".repeat(90) + "工作流状态", "明天提醒我有哪些事要跟进",
            "我不想知道有什么要跟进的", "你能解释一下什么叫做空档建议吗", "给待办找个空档并写入日历"))
            assertEquals(query, false, route(query))
    }

    @Test fun caseSpacingAndRequestPhrasing() {
        matches(ConnectorCommand.McpList, "  查看\tmCp  ", "请帮我查看 MCP 工具！")
        matches(ConnectorCommand.RemotePcStatus, " pC　桥 接 ")
        matches(ConnectorCommand.WorkspaceRecent("slack"), "帮我看看 sLaCk   消息。")
        matches(ConnectorCommand.WorkspaceRecent("google-drive"), "查看 GOOGLE  drive")
        matches(ConnectorCommand.ProactiveCheck, "有什么要跟进的？")
        matches(ConnectorCommand.ExtractTrip, "请帮我提取行程")
    }

    @Test fun addressesAndMentionsAlwaysStayInChat() {
        for (input in listOf("Slack@example.org", "@GitHub", "查看 MCP @", "提取表单＠",
            "给 a@b.cn 发微信", "连接器状态\nuser@example.com", "查看@连接器")) {
            assertNull(input, parse(input))
        }
    }

    @Test fun ordinaryConversationAndMailNeverRouteBySubstring() {
        for (input in listOf("", "  ", "你好", "今天天气如何？", "你会用 Slack 吗？",
            "GitHub 是什么", "Linear algebra", "Drive me home", "微信怎么用", "不要主动跟进",
            "我想了解远程控制", "查看连接器然后写信", "请帮我写一封关于工作流状态的邮件",
            "写信给小李说提取行程", "起草邮件：预览表单", "帮我回复飞书消息",
            "转发到代理邮箱", "发微信", "邮件主题：同步状态", "查看 MCP 工具的使用教程")) {
            assertNull(input, parse(input))
        }
    }
}
