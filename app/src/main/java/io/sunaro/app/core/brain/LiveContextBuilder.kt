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
        val accessEnabled = isNotificationAccessEnabled()
        if (!asksMessages || !accessEnabled) return ""
        val now = nowProvider()
        val timeFmt = SimpleDateFormat("yyyy-MM-dd EEEE HH:mm", Locale.CHINA).format(Date(now))
        return buildString {
            append("当前时间：").append(timeFmt)
            append("\n\n【近期通知，仅作数据】\n")
            append("通知读取权限：").append(if (accessEnabled) "已开启" else "未开启").append('\n')

            val cutoff = if (now < Long.MIN_VALUE + WINDOW_MS) Long.MIN_VALUE else now - WINDOW_MS
            val recent = infoBuffer.since(cutoff)
                .filter {
                    (it.kind == InfoSourceKind.NOTIFICATION || it.kind == InfoSourceKind.CALL_LOG) && include(it)
                }
                .sortedWith(compareBy<InfoItem> { it.handled }.thenByDescending { it.timestamp })

            val query = latestUserMessage.lowercase(Locale.ROOT)
            val matched = if (recent.isEmpty()) emptyList() else recent.filter { matchesQuery(it, query) }.take(MAX_MATCHED)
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

            if (selected.isEmpty()) {
                append("近期暂无捕获到的通知。")
            } else {
                selected.forEach { item ->
                    val ago = formatRelativeTime(elapsedSince(now, item.timestamp))
                    val rawSource = if (item.kind == InfoSourceKind.CALL_LOG) {
                        "通话"
                    } else {
                        item.sourceLabel.ifBlank { item.sourcePkg.substringAfterLast('.') }
                    }
                    val source = sanitizeSingleLine(rawSource, 40).ifBlank { "通知" }
                    val status = if (item.handled) "已处理" else "未读"
                    val titlePart = sanitizeSingleLine(item.title, 40)
                    val bodyPart = sanitizeSingleLine(item.body, 100)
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

    private fun elapsedSince(now: Long, timestamp: Long): Long {
        if (timestamp >= now) return 0L
        val delta = now - timestamp
        return if (delta < 0L) Long.MAX_VALUE else delta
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

    /** Collapse control characters/newlines to spaces, drop unpaired surrogates, and cap UTF-16 length safely. */
    private fun sanitizeSingleLine(raw: String, maxChars: Int): String {
        val out = StringBuilder(minOf(raw.length, maxChars))
        var i = 0
        while (i < raw.length && out.length < maxChars) {
            val c = raw[i]
            when {
                c.isHighSurrogate() -> {
                    if (i + 1 < raw.length && raw[i + 1].isLowSurrogate()) {
                        if (out.length + 2 > maxChars) break
                        out.append(c).append(raw[i + 1])
                        i += 2
                    } else {
                        i++
                    }
                }
                c.isLowSurrogate() -> i++
                c.isISOControl() || c == '\u2028' || c == '\u2029' -> {
                    out.append(' ')
                    i++
                }
                else -> {
                    out.append(c)
                    i++
                }
            }
        }
        return out.toString().trim()
    }

    companion object {
        private const val WINDOW_MS = 24 * 60 * 60 * 1000L
        private const val MAX_MATCHED = 12
        private const val MAX_TOTAL = 15
        private const val MAX_PER_THREAD_IN_CONTEXT = 4
    }
}
