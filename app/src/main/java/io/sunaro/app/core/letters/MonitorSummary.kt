// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import kotlinx.serialization.Serializable

@Serializable
internal enum class MonitorCadence(val days: Int) { EVENT(0), DAILY(1), WEEKLY(7), SILENT(-1) }

internal object PagePrice {
    private const val amount = """(?:0|[1-9]\d{0,7})(?:\.\d{1,2})?"""
    private val input = Regex(amount)
    private val marked = Regex("""(?:[¥￥]\s*($amount)(?![\d.,，万千折%–~至-])|(?<![\d.,，-])($amount)\s*元(?!起|/|每))""")
    fun cents(value: String) = value.takeIf(input::matches)?.toBigDecimalOrNull()?.movePointRight(2)?.longValueExact()
    fun extract(text: String): Long? {
        if (listOf("元起", "每月", "分期", "起售", "折起", "起步", "万", "千", "约", "券", "定金", "预付")
                .any { it in text }) return null
        val m = marked.findAll(text).singleOrNull() ?: return null
        if (Regex("""[¥￥元]""").findAll(text).count() != 1 ||
            text.removeRange(m.range).any(Char::isDigit)) return null
        return cents(m.groupValues[1].ifEmpty { m.groupValues[2] })
    }
}

@Serializable
internal data class MonitorSummary(
    val cadence: MonitorCadence = MonitorCadence.EVENT,
    val target: Long? = null,
    val retainPreview: Boolean = false,
    val lastPrice: Long? = null,
    val uncertain: Boolean = false,
    val sample: String = "",
    val before: String = "",
    val count: Int = 0,
    val waiting: Int = 0,
    val since: Long = 0,
    val reported: Long = 0
) {
    fun observe(text: String, changed: Boolean, now: Long): MonitorSummary {
        val price = if (target == null) null else PagePrice.extract(text)
        val important = if (target == null) changed
            else price != null && price <= target && (lastPrice == null || lastPrice > target)
        val total = (waiting.coerceAtLeast(0).toLong() + if (important) 1 else 0)
            .coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val anchor = since.takeIf { it > 0 } ?: now
        val period = cadence.days.toLong() * 24L * PageMonitor.HOUR
        val elapsed = if (now <= anchor) false else {
            val diff = now - anchor
            diff < 0 || diff >= period
        }
        val report = total > 0 && (cadence == MonitorCadence.EVENT ||
            cadence.days > 0 && elapsed)
        return copy(
            lastPrice = price ?: lastPrice,
            uncertain = target != null && price == null,
            sample = if (retainPreview) text.take(380).dropLastWhile(Char::isHighSurrogate) else "",
            before = if (important) sample else before,
            count = if (report) total else count,
            waiting = if (report || cadence == MonitorCadence.SILENT) 0 else total,
            since = if (report || total == 0) now else anchor,
            reported = if (report) now else reported
        )
    }
}
