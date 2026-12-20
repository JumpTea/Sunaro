// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.letters.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.time.*

class PageMonitorTest {
    private var now = LocalDate.now().atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private var box = Mailbox()
    private var notifications = 0
    private var scheduled = true
    private val delivery = object : MailDelivery {
        override fun notifyUser() { notifications++ }
        override fun dismiss() {}
        override fun schedule(time: Long) {}
        override fun monitor(enabled: Boolean) { scheduled = enabled }
    }
    private val tools = NimTools(Mutex(), { box }, { box = it; true }, delivery, { true }, { now })
    private fun entry(i: Int) = PageMonitor("https://site$i.example.org/", "", "", 0)
    private fun ArticleAddress.page(value: String) = ArticlePreview(this, value, false)

    @Test fun upgradePreservesOriginalAndDeletionPromotesNext() = runTest {
        box = Json.decodeFromString(Mailbox.serializer(),
            """{"monitor":{"url":"https://site1.example.org/","keyword":"","baseline":"old","checked":1}}""")
        val original = box.monitors.single()
        assertEquals(1, original.hours)
        assertFalse(tools.monitor(null, entry(1)))
        for (i in 2..5) assertTrue(tools.monitor(null, entry(i)))
        assertFalse(tools.monitor(null, entry(6)))
        box = Json.decodeFromString(Mailbox.serializer(), Json.encodeToString(Mailbox.serializer(), box))
        assertEquals(original, box.monitor)
        tools.check { it.page("updated") }
        assertTrue(tools.monitor(original, null))
        assertEquals(entry(2).url, box.monitor!!.url)
        assertEquals(4, box.monitors.size)
    }

    @Test fun separateIntervalsIsolateFailuresAndCoalesceAlerts() = runTest {
        for (i in 1..4) tools.monitor(null, entry(i).copy(hours = if (i == 4) 6 else 1))
        tools.check { it.page("initial") }
        assertEquals(0, notifications)
        now += PageMonitor.HOUR
        val baseline = box.monitor!!.baseline
        var calls = 0
        tools.check {
            calls++
            if (it.url.host.startsWith("site1.")) throw IOException()
            it.page("changed")
        }
        assertEquals(3, calls)
        assertTrue(box.monitor!!.failed)
        assertEquals(baseline, box.monitor!!.baseline)
        assertEquals(2, box.monitors.count { it.change == "changed" })
        assertEquals(1, notifications)
        tools.check { error("early") }
        now += PageMonitor.HOUR
        tools.check { it.page(if (it.url.host.startsWith("site1.")) "initial" else "changed") }
        assertFalse(box.monitor!!.failed)
        assertEquals(1, notifications)
    }

    @Test fun expiryDuringReadBlocksCommitAndNextRequest() = runTest {
        for (i in 1..2) tools.monitor(null, entry(i).copy(expires = now + 1))
        var calls = 0
        tools.check { calls++; now++; it.page("late") }
        assertEquals(1, calls)
        assertFalse(scheduled)
        assertTrue(box.monitors.all { it.checked == 0L })
        tools.check { error("expired") }
    }

    @Test fun interruptedReadSurvivesRestartWithoutEarlyNetworkOrFalseAlert() = runTest {
        tools.monitor(null, entry(1))
        tools.check { it.page("baseline") }
        now += PageMonitor.HOUR
        try {
            tools.check { throw kotlinx.coroutines.CancellationException() }
            fail()
        } catch (_: kotlinx.coroutines.CancellationException) { }
        box = Json.decodeFromString(Mailbox.serializer(), Json.encodeToString(Mailbox.serializer(), box))
        assertEquals(now, box.monitor!!.attempted)
        tools.check { error("repeat after interruption") }
        now += PageMonitor.HOUR
        tools.check { it.page("new") }
        assertEquals(1, notifications)
        assertEquals(0L, box.monitor!!.attempted)
    }

    @Test fun storageFailureBlocksNetwork() = runTest {
        tools.monitor(null, entry(1))
        NimTools(Mutex(), { box }, { false }, delivery, { true }, { now }).check { error("not persisted") }
        assertEquals(0L, box.monitor!!.attempted)
    }

    @Test fun queuedRevocationAndPauseAreRespected() = runTest {
        val second = entry(2)
        tools.monitor(null, entry(1))
        tools.monitor(null, second)
        tools.check {
            assertTrue(tools.monitor(second, null))
            it.page("first")
        }
        assertEquals(1, box.monitors.size)
        box = box.copy(paused = true)
        now += PageMonitor.HOUR
        tools.check { error("paused") }
        assertFalse(tools.monitor(null, entry(3)))
        assertTrue(tools.monitor(box.monitor, null))
    }

    @Test fun resultCrossingQuietHoursIsVisibleButNeverWakesUser() = runTest {
        now = LocalDate.now().atTime(21, 59, 59).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        tools.monitor(null, entry(1).copy(baseline = "old"))
        tools.monitor(null, entry(2))
        var reads = 0
        tools.check {
            reads++
            now += 1000
            it.page("late change")
        }
        assertEquals(1, reads)
        assertTrue(box.unread)
        assertEquals("late change", box.monitor!!.change)
        assertEquals(0, notifications)
        now += 10 * PageMonitor.HOUR
        tools.check { it.page("late change") }
        assertEquals(0, notifications)
        assertEquals(now, box.monitors.last().checked)
    }

    @Test fun reservationCrossingQuietHoursDoesNotStartNetwork() = runTest {
        now = LocalDate.now().atTime(21, 59, 59).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        tools.monitor(null, entry(1))
        NimTools(Mutex(), { box }, { box = it; now += 1000; true }, delivery, { true }, { now })
            .check { error("quiet hours") }
        assertEquals(0L, box.monitor!!.checked)
        assertTrue(box.monitor!!.attempted > 0)
    }

    @Test fun incompleteOrClippedPriceCannotReplaceBaselineOrTriggerAnAlert() = runTest {
        tools.monitor(null, entry(1).copy(summary = MonitorSummary(target = 10000)))
        tools.check { it.page("￥990") }
        val initial = box.monitor!!
        for (clipped in listOf(true, false)) {
            now += PageMonitor.HOUR
            tools.check { ArticlePreview(it, "￥99", clipped, incomplete = !clipped) }
            assertTrue(box.monitor!!.failed)
            assertEquals(initial.baseline, box.monitor!!.baseline)
            assertEquals(initial.summary, box.monitor!!.summary)
            assertEquals(0, notifications)
        }
        now += PageMonitor.HOUR
        tools.check { it.page("￥99") }
        assertFalse(box.monitor!!.failed)
        assertEquals(1, notifications)
    }

    @Test fun brokenExtractionCannotAnnounceRemovalButTextWindowStillWorks() = runTest {
        tools.monitor(null, entry(1).copy(keyword = "market"))
        tools.check { it.page("market data") }
        now += PageMonitor.HOUR
        tools.check { ArticlePreview(it, "start", false, incomplete = true) }
        assertTrue(box.monitor!!.failed)
        assertEquals("", box.monitor!!.change)
        now += PageMonitor.HOUR
        tools.check { ArticlePreview(it, "market update", true) }
        assertEquals("market update", box.monitor!!.change)
        assertEquals(1, notifications)
    }
}
