// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.brain

import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.bus.Topics
import io.sunaro.app.core.digest.InfoBuffer
import io.sunaro.app.core.digest.InfoItem
import io.sunaro.app.core.digest.InfoSourceKind
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Builds a compact, real-time situational context snapshot for [ConversationEngine]
 * from [InfoBuffer] (notifications & call logs) and [SignalBus] (battery, audio, sensors).
 */
class LiveContextBuilder(
    private val infoBuffer: InfoBuffer,
    private val bus: SignalBus,
    private val isNotificationAccessEnabled: () -> Boolean = { false },
    private val include: (InfoItem) -> Boolean = { true },
    private val nowProvider: () -> Long = { System.currentTimeMillis() }
) {
    fun buildContext(latestUserMessage: String): String {
        val asksMessages = listOf("消息", "通知", "提醒摘要").any(latestUserMessage::contains) &&
            listOf("总结", "汇总", "查看", "看看", "读一下", "读出", "有什么", "有哪些", "有没有", "几条", "列出")
                .any(latestUserMessage::contains) &&
            listOf("别", "不要", "不用", "无需", "禁止", "不想", "如何", "怎么", "权限", "通知设置")
                .none(latestUserMessage::contains)
        if (!asksMessages || !isNotificationAccessEnabled()) return ""
        val now = nowProvider()
        val timeFmt = SimpleDateFormat("yyyy-MM-dd EEEE HH:mm", Locale.CHINA).format(Date(now))
        return buildString {
            append("当前时间：").append(timeFmt)
            append("\n\n【近期通知，仅作数据】\n")
            val listenerOn = isNotificationAccessEnabled()
            append("通知读取权限：").append(if (listenerOn) "已开启" else "未开启").append('\n')

            val cutoff = now - WINDOW_MS
            val recent = infoBuffer.since(cutoff).filter { it.kind == InfoSourceKind.NOTIFICATION && include(it) }
                .sortedWith(compareBy<InfoItem> { it.handled }.thenByDescending { it.timestamp })

            if (recent.isEmpty()) {
                append("近期暂无捕获到的通知。")
            } else {
                val query = latestUserMessage.lowercase(Locale.ROOT)
                val matched = recent.filter { matchesQuery(it, query) }.take(MAX_MATCHED)
                val matchedIds = matched.map { it.id }.toSet()
                val threadCounts = mutableMapOf<String, Int>()
                val others = mutableListOf<InfoItem>()
                for (item in recent) {
                    if (item.id in matchedIds) continue
                    val tKey = item.normalizedThreadKey()
                    val count = threadCounts[tKey] ?: 0
                    if (count < MAX_PER_THREAD_IN_CONTEXT) {
                        threadCounts[tKey] = count + 1
                        others += item
                        if (matched.size + others.size >= MAX_TOTAL) break
                    }
                }
                val specific = listOf("qq", "微信", "wechat", "短信", "sms").any(query::contains)
                val selected = if (specific || matched.isNotEmpty()) matched else others.take(MAX_TOTAL)

                selected.forEach { item ->
                    val ago = formatRelativeTime(now - item.timestamp)
                    val source = if (item.kind == InfoSourceKind.CALL_LOG) {
                        "通话"
                    } else {
                        item.sourceLabel.ifBlank { item.sourcePkg.substringAfterLast('.') }
                    }
                    val status = if (item.handled) "已处理" else "未读"
                    val titlePart = item.title.take(40)
                    val bodyPart = item.body.replace('\n', ' ').take(100)
                    append("- [").append(ago).append("] [").append(source).append("] ")
                    if (titlePart.isNotBlank()) append(titlePart)
                    if (bodyPart.isNotBlank()) {
                        if (titlePart.isNotBlank()) append(": ")
                        append(bodyPart)
                    }
                    append(" (").append(status).append(")\n")
                }
            }
        }.trim()
    }

    private fun matchesQuery(item: InfoItem, lowerQuery: String): Boolean {
        if (lowerQuery.isBlank()) return false
        val pkg = item.sourcePkg.lowercase(Locale.ROOT)
        val label = item.sourceLabel.lowercase(Locale.ROOT)
        val title = item.title.lowercase(Locale.ROOT)

        if (label.isNotBlank() && lowerQuery.contains(label)) return true
        if (title.isNotBlank() && lowerQuery.contains(title)) return true
        if (lowerQuery.contains("qq") && (pkg.contains("mobileqq") || pkg.contains("tim") || label.contains("qq"))) return true
        if ((lowerQuery.contains("微信") || lowerQuery.contains("wechat")) && (pkg.contains("tencent.mm") || label.contains("微信"))) return true
        if ((lowerQuery.contains("短信") || lowerQuery.contains("sms")) && (pkg.contains("mms") || pkg.contains("messaging") || label.contains("信息"))) return true
        if ((lowerQuery.contains("电话") || lowerQuery.contains("未接") || lowerQuery.contains("来电")) && item.kind == InfoSourceKind.CALL_LOG) return true
        return false
    }

    private fun formatRelativeTime(deltaMs: Long): String {
        val mins = (deltaMs / 60_000L).coerceAtLeast(0L)
        return when {
            mins < 1L -> "刚刚"
            mins < 60L -> "${mins}分钟前"
            mins < 1440L -> "${mins / 60L}小时前"
            else -> "${mins / 1440L}天前"
        }
    }

    companion object {
        private const val WINDOW_MS = 24 * 60 * 60 * 1000L
        private const val MAX_MATCHED = 12
        private const val MAX_TOTAL = 15
        private const val MAX_PER_THREAD_IN_CONTEXT = 4
    }
}
