// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.drawer

import androidx.annotation.StringRes
import io.sunaro.app.R
import io.sunaro.app.core.session.SessionMeta
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

internal enum class ConversationGroup(@param:StringRes val label: Int) {
    PINNED(R.string.drawer_pinned),
    TODAY(R.string.drawer_today),
    YESTERDAY(R.string.drawer_yesterday),
    WEEK(R.string.drawer_week),
    EARLIER(R.string.drawer_earlier)
}

internal fun groupConversations(
    sessions: List<SessionMeta>,
    zone: ZoneId = ZoneId.systemDefault(),
    today: LocalDate = LocalDate.now(zone)
): Map<ConversationGroup, List<SessionMeta>> =
    sessions.sortedByDescending { it.updatedAt }.groupBy {
        val day = Instant.ofEpochMilli(it.updatedAt).atZone(zone).toLocalDate()
        val age = ChronoUnit.DAYS.between(day, today)
        when {
            it.pinned -> ConversationGroup.PINNED
            age <= 0 -> ConversationGroup.TODAY
            age == 1L -> ConversationGroup.YESTERDAY
            age < 7 -> ConversationGroup.WEEK
            else -> ConversationGroup.EARLIER
        }
    }.toSortedMap()

internal enum class DrawerTool(private val terms: String) {
    HOME("智能家居 设备 场景 灯光 控灯 开灯 关灯 Home Assistant HA MQTT NFC 蓝牙"),
    MARKET("插件市场 社区 扩展 商店 模板 制作 导入 下载 GitHub Plugin Market Community"),
    NOTES("笔记本 随记 写作"),
    GALLERY("图库 相册 照片 视频"),
    GUIDE("引导 帮助 新手 教程 工具 加号 + ＋");

    fun matches(query: String): Boolean {
        if (query.isBlank()) return false
        val tokens = ArrayList<String>()
        val current = StringBuilder()
        for (ch in query) {
            if (ch.isWhitespace()) {
                if (current.isNotEmpty()) {
                    tokens += current.toString()
                    current.setLength(0)
                }
            } else {
                current.append(ch)
            }
        }
        if (current.isNotEmpty()) tokens += current.toString()
        return tokens.isNotEmpty() && tokens.all { terms.contains(it, ignoreCase = true) }
    }
}
