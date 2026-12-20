// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.session.SessionMeta
import io.sunaro.app.core.session.SessionScope
import io.sunaro.app.ui.drawer.DrawerTool
import io.sunaro.app.ui.drawer.ConversationGroup
import io.sunaro.app.ui.drawer.groupConversations
import io.sunaro.app.ui.drawer.shortcutColumns
import io.sunaro.app.ui.home.WindActivity
import io.sunaro.app.ui.home.windActivity
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class HomeNavigationTest {
    @Test fun phoneShortcutsUseTwoColumnsEvenWithLargeText() {
        assertEquals(2, shortcutColumns(280f, 1.3f))
        assertEquals(2, shortcutColumns(320f, 1f))
        assertEquals(2, shortcutColumns(840f, 1.3f))
        assertEquals(4, shortcutColumns(840f, 1f))
    }

    @Test fun groupsUseCalendarDaysAndShowPinnedOnlyOnce() {
        val zone = ZoneId.of("Asia/Shanghai")
        val today = LocalDate.of(2026, 1, 2)
        fun session(day: Long, pinned: Boolean = false) = SessionMeta(
            id = "$day-$pinned", scope = SessionScope.MAIN, title = "Test", pinned = pinned, createdAt = 0L,
            updatedAt = today.minusDays(day).atStartOfDay(zone).toInstant().toEpochMilli()
        )
        val sessions = listOf(session(7), session(1), session(6), session(0), session(2), session(12, true))
        val groups = groupConversations(sessions, zone, today)
        assertEquals(ConversationGroup.entries.toList(), groups.keys.toList())
        assertEquals(listOf(session(2), session(6)), groups[ConversationGroup.WEEK])
        assertEquals(listOf(session(12, true)), groups[ConversationGroup.PINNED])
        assertEquals(sessions.size, groups.values.flatten().distinct().size)
    }

    @Test fun commonNamesFindToolsEvenWithoutChats() {
        fun find(query: String) = DrawerTool.entries.filter { it.matches(query) }
        assertEquals(listOf(DrawerTool.MARKET), find("社区"))
        assertEquals(listOf(DrawerTool.MARKET), find("插件 模板"))
        assertEquals(listOf(DrawerTool.HOME), find("home assistant"))
        assertEquals(listOf(DrawerTool.GUIDE), find("加号"))
        assertEquals(emptyList<DrawerTool>(), find("  "))
    }

    @Test fun readingTakesPriorityOverNewReplies() {
        assertEquals(WindActivity.READING, windActivity(true, true, true, true))
        assertEquals(WindActivity.RESPONDING, windActivity(false, true, true, true))
        assertEquals(WindActivity.WAITING, windActivity(false, true, true, false))
        assertEquals(WindActivity.WRITING, windActivity(false, true, false, false))
        assertEquals(WindActivity.IDLE, windActivity(false, false, false, false))
    }
}
