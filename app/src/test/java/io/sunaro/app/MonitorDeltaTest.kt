// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.letters.MonitorCadencePreset
import io.sunaro.app.core.letters.MonitorDelta
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class MonitorDeltaTest {

    @Test fun detectsAddedAndRemovedKeywordLinesWithRedaction() {
        val zone = ZoneId.of("UTC")
        val daytime = LocalDateTime.of(2026, 12, 28, 10, 0).atZone(zone).toInstant().toEpochMilli()
        val before = "旧通知：报名已开始\n无关内容"
        val after = "新通知：截止日期延后至周五，联系 13812345678\n无关内容"
        val delta = MonitorDelta.evaluate(
            previousText = before,
            currentText = after,
            rawKeywords = "报名，截止日期",
            url = "https://example.com/notice",
            now = daytime,
            zone = zone
        )
        assertTrue(delta.hasChange)
        assertFalse(delta.quietHoursSuppressed)
        assertEquals(1, delta.addedMatches.size)
        assertEquals(1, delta.removedMatches.size)
        assertFalse("13812345678" in delta.addedMatches.first())
        assertTrue(delta.formatSummary().contains("https://example.com/notice"))
    }

    @Test fun suppressesAlertsDuringQuietHoursAndValidatesCadenceBounds() {
        val zone = ZoneId.of("UTC")
        val night = LocalDateTime.of(2026, 12, 28, 23, 30).atZone(zone).toInstant().toEpochMilli()
        val delta = MonitorDelta.evaluate("old", "关键词 更新", "关键词", "https://example.com", night, zone)
        assertTrue(delta.hasChange)
        assertTrue(delta.quietHoursSuppressed)
        assertTrue(delta.formatSummary().contains("安静时段"))

        assertTrue(MonitorCadencePreset.validHours(1))
        assertTrue(MonitorCadencePreset.validHours(168))
        assertFalse(MonitorCadencePreset.validHours(0))
        assertFalse(MonitorCadencePreset.validHours(169))
    }
}
