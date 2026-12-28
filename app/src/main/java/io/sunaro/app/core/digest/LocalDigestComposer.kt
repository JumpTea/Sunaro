// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.digest

import io.sunaro.app.R

/**
 * Zero-token deterministic digest composer used offline or as a fallback when cloud distillation fails.
 */
object LocalDigestComposer {

    /** The empty local digest carries setup guidance for other consumers, not an inbox key point. */
    internal fun forInbox(digest: Digest, unreadCount: Int): Digest {
        if (digest.itemCount > 0) return digest.copy(bullets = digest.bullets.filterNot(String::isBlank))
        val headline = if (unreadCount > 0) "最近 12 小时暂无新动态，下方有 $unreadCount 条更早待处理"
            else digest.headline
        return digest.copy(headline = headline, bullets = emptyList())
    }

    fun compose(
        items: List<InfoItem>,
        label: (Int) -> String = { "" },
        weights: Map<String, Double> = emptyMap()
    ): Digest {
        if (items.isEmpty()) {
            return Digest(
                headline = "最近 12 小时暂无可显示的动态",
                bullets = listOf(
                    "可按需授权通知或通话记录，再点刷新查看摘要"
                ),
                itemCount = 0,
                mode = "LOCAL"
            )
        }

        val unhandled = items.filterNot { it.handled }
        if (unhandled.isEmpty()) {
            return Digest(
                headline = "近期 ${items.size} 条动态均已处理",
                bullets = listOf("所有已捕捉的通知与记录都已归档，此刻可以安心专注"),
                itemCount = items.size,
                mode = "LOCAL"
            )
        }

        val notifItems = unhandled.filter { it.kind == InfoSourceKind.NOTIFICATION }
        val callItems = unhandled.filter { it.kind == InfoSourceKind.CALL_LOG }
        val transcriptItems = unhandled.filter { it.kind == InfoSourceKind.TRANSCRIPT }
        val missedCalls = callItems.filter { it.isMissedCall() }

        val headline = when {
            missedCalls.isNotEmpty() -> "有 ${missedCalls.size} 通未接来电，共整理 ${unhandled.size} 条待留心动态"
            transcriptItems.isNotEmpty() && notifItems.isEmpty() -> "已整理 ${transcriptItems.size} 段本地录音摘要"
            notifItems.isNotEmpty() -> "为你整理了近期 ${unhandled.size} 条待留心动态"
            else -> "有 ${unhandled.size} 条通话记录待处理"
        }

        val bullets = mutableListOf<String>()
        if (missedCalls.isNotEmpty()) {
            val topMissed = missedCalls.take(2).joinToString("、") {
                it.body.ifBlank { it.sourceLabel }.takeSafely(60)
            }
            bullets.add("未接来电：$topMissed")
        }
        // Keep room for missed calls and recordings. Rank actionable sentences across apps.
        val capacity = if (transcriptItems.isEmpty()) 3 else 2
        val noticesBegin = bullets.size
        val candidates = notifItems.take(30).mapNotNull { item ->
            val title = item.displayTitle().takeSafely(36)
            val body = item.body.takeSafely(720)
            val point = MessageBrief.summarize(listOf(title, body).filter(String::isNotBlank).joinToString("："))
            if (point.hidden) return@mapNotNull null
            val first = point.points.firstOrNull() ?: return@mapNotNull null
            val text = if (title.isBlank() || first.text.startsWith(title)) first.text else "$title：${first.text}"
            item.priority(weights) to first.copy(text = text)
        }
        val ranked = candidates.distinctBy { it.second.text }
            .sortedWith(compareBy<Pair<InfoPriority, MessageBrief.Point>> { it.first.ordinal }
                .thenBy { it.second.kind.ordinal }).map { it.second }
        for (point in ranked) {
            if (bullets.size >= capacity) break
            if (point.kind == MessageBrief.Kind.NOTE && bullets.size > noticesBegin) continue
            val kind = when (point.kind) {
                MessageBrief.Kind.CHANGE -> R.string.brief_change
                MessageBrief.Kind.REPLY -> R.string.brief_reply
                MessageBrief.Kind.TODO -> R.string.brief_todo
                MessageBrief.Kind.TIME -> R.string.brief_time
                MessageBrief.Kind.NOTE -> R.string.brief_other
            }
            val excerpt = if (point.text.length > 68) point.text.takeSafely(67) + "…"
                else point.text
            bullets.add(listOf(label(kind), excerpt).filter(String::isNotBlank).joinToString(" · "))
        }
        if (transcriptItems.isNotEmpty()) {
            val topNote = transcriptItems.first()
            val preview = topNote.body.ifBlank { topNote.title }.takeSafely(40)
            bullets.add("录音备忘（${transcriptItems.size}）：$preview")
        }
        if (notifItems.isNotEmpty() && bullets.size < 3) {
            val topApps = notifItems.map { it.sourceLabel.ifBlank { it.sourcePkg }.takeSafely(40) }
                .groupingBy { it }.eachCount().entries.take(3)
                .joinToString(" · ") { "${it.key}(${it.value})" }
            bullets.add("主要通知来源：$topApps")
        }
        if (callItems.isNotEmpty() && missedCalls.isEmpty() && bullets.size < 3) {
            bullets.add("近期通话记录 ${callItems.size} 条，无未接遗漏")
        }

        return Digest(
            headline = headline,
            bullets = bullets.take(3),
            itemCount = items.size,
            mode = "LOCAL"
        )
    }

    private fun String.takeSafely(max: Int): String = take(max).dropLastWhile(Char::isHighSurrogate)
}
