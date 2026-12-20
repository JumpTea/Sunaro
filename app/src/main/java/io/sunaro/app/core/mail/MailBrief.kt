// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

/** Only local headers determine hints. A heading is not proof that someone expects a reply. */
internal fun mailBrief(period: MailPeriod?, rows: List<AccountHeader>, result: CombinedInbox): String {
    val scope = when (period) {
        MailPeriod.TODAY -> "今天"
        MailPeriod.YESTERDAY -> "昨天"
        MailPeriod.WEEK -> "近七天"
        null -> "最近"
    }
    val gaps = buildList {
        if (result.interrupted.isNotEmpty()) add("网络中断，结果不完整")
        else if (result.next.isNotEmpty() || result.limited.isNotEmpty()) add("仅部分结果")
        if (result.unavailable.isNotEmpty()) add("部分邮箱未读到")
        if (period != null && result.rows.any { it.sentAt == null }) add("已略过日期不明邮件")
    }
    val focus = rows.mapIndexedNotNull { index, row ->
        val header = row.header
        (index + 1).takeIf { !header.answeredFlag && !NimConnectors.likelyNotification(header) &&
            NimConnectors.category(header) in setOf("待回应", "日程") }
    }.take(2)
    return buildString {
        append(scope)
        if (rows.isEmpty()) append(if (gaps.isEmpty()) "没有找到匹配的邮件" else "暂未查到匹配邮件")
        else append("查到 ${rows.size} 封邮件")
        if (focus.isNotEmpty()) append("，建议先看第${focus.joinToString("、")}封")
        append("。")
        if (gaps.isNotEmpty()) append("\n" + gaps.joinToString(" · "))
    }
}
