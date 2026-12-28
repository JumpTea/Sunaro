// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.voice

/** Presentation only. Line ranges replace just the structured passage, never its surrounding prose. */
internal object VoiceRichCardParser {
    enum class Kind { BRIEFING, PLAN, TABLE, CODE }
    data class Point(val number: String?, val text: String, val timed: Boolean)

    data class Card(
        val kind: Kind,
        val start: Int,
        val endExclusive: Int,
        val source: String,
        val rows: List<List<String>> = emptyList(),
        val points: List<Point> = emptyList(),
        val language: String = ""
    ) {
        val copyText get() = if (kind == Kind.CODE) source.substringAfter('\n').substringBeforeLast('\n') else source
    }

    private val bullet = Regex("""^(?:[-*+]\s+|[•●·]\s*)""")
    private val number = Regex("""^(?:\d{1,3}[.．](?=\s|[\u3400-\u9FFF])|\d{1,3}[、)）]|[（(]\d{1,3}[）)]|[一二三四五六七八九十]+、)""")
    private val timeline = Regex(
        """^(?:(?:上午|下午|晚上|早上|中午|傍晚)?\s*(?:[01]?\d|2[0-3])[:：][0-5]\d(?!\d)|""" +
            """(?:Mon(?:day)?|Tue(?:sday)?|Wed(?:nesday)?|Thu(?:rsday)?|Fri(?:day)?|Sat(?:urday)?|Sun(?:day)?)\b|""" +
            """(?:step|day)\s+\d+\b|第[一二三四五六七八九十\d]+(?:步|天|阶段)|(?:星期|周)[一二三四五六日天])""",
        RegexOption.IGNORE_CASE
    )
    private val planTitle = Regex("""日程|安排|步骤|计划|行程|流程|时间线|\b(?:steps|agenda|schedule|timeline|plan)\b""",
        RegexOption.IGNORE_CASE)
    private val keyTitle = Regex("""要点|概览|亮点|重点|\b(?:key points|highlights|summary)\b""", RegexOption.IGNORE_CASE)
    private val divider = Regex(""":?-+:?""")

    fun parse(text: String): List<Card> {
        if (text.length > 48_000 || ('\n' !in text && '\r' !in text)) return emptyList()
        return parseLines(text.lines())
    }

    // Cap work and layout for untrusted model output. Unmatched text still uses the regular renderer.
    private fun parseLines(lines: List<String>): List<Card> = buildList {
        var i = 0
        while (i < lines.size && size < 16) {
            val line = lines[i].trim()
            if (line.startsWith("```") || line.startsWith("~~~")) {
                val fence = line.takeWhile { it == line.first() }
                var end = i + 1
                while (end < lines.size) {
                    val candidate = lines[end].trim()
                    if (candidate.startsWith(fence) && candidate.all { it == fence.first() }) break
                    end++
                }
                // Never reinterpret an unfinished example as a real plan while streaming.
                if (end == lines.size) break
                if ((i + 1 until end).any { lines[it].isNotBlank() }) {
                    add(Card(Kind.CODE, i, end + 1, lines.sliceText(i, end + 1),
                        language = line.drop(fence.length).trim().substringBefore(' ').take(24)))
                }
                i = end + 1
                continue
            }
            val table = if ('|' in line) table(lines, i) else null
            if (table != null) {
                add(table)
                i = table.endExclusive
                continue
            }
            val first = point(line)
            val start = i++
            if (first == null) continue
            val points = mutableListOf(first)
            var end = i
            while (i < lines.size) {
                val item = lines[i].trim()
                if (item.isEmpty()) { i++; continue }
                points.add(point(item) ?: break)
                end = ++i
            }
            if (points.size !in 2..80) continue
            val title = (start - 1 downTo maxOf(0, start - 2)).firstOrNull { lines[it].isNotBlank() }
                ?.let { lines[it].trim() }.orEmpty().takeIf { it.length <= 80 }.orEmpty()
            val titled = title.startsWith('#') || title.endsWith(':') || title.endsWith('：') ||
                (title.startsWith("**") && title.endsWith("**")) || keyTitle.containsMatchIn(title)
            val kind = when {
                points.count { it.timed } >= 2 || planTitle.containsMatchIn(title) -> Kind.PLAN
                points.count { it.number != null } >= 2 && !keyTitle.containsMatchIn(title) -> Kind.PLAN
                points.size >= 3 || titled -> Kind.BRIEFING
                else -> continue
            }
            add(Card(kind, start, end, lines.sliceText(start, end), points = points))
        }
    }

    private fun point(line: String): Point? {
        if (line.isEmpty()) return null
        val ordinal = number.find(line)?.value
        val marker = ordinal ?: bullet.find(line)?.value.orEmpty()
        val content = line.drop(marker.length).trim()
        val timed = timeline.containsMatchIn(content.trimStart('*', '_'))
        if (content.isEmpty() || (marker.isEmpty() && !timed)) return null
        return Point(ordinal?.trim('(', ')', '（', '）', '.', '、', '．'), content, timed)
    }

    private fun table(lines: List<String>, start: Int): Card? {
        if (start + 2 >= lines.size || '|' !in lines[start + 1]) return null
        val rule = cells(lines[start + 1])
        if (rule.size !in 2..12 || !rule.all(divider::matches)) return null
        val header = cells(lines[start])
        if (header.size != rule.size || header.all(String::isBlank)) return null
        val rows = mutableListOf(header)
        var end = start + 2
        while (end < lines.size && '|' in lines[end]) {
            val row = cells(lines[end])
            if (row.size != header.size) break
            if (rows.size >= 64) return null
            rows.add(row)
            end++
        }
        if (rows.size < 2) return null
        return Card(Kind.TABLE, start, end, lines.sliceText(start, end), rows)
    }

    private fun cells(raw: String): List<String> {
        val line = raw.trim().removePrefix("|")
        val cells = mutableListOf<String>()
        val cell = StringBuilder()
        var i = 0
        while (i < line.length) {
            if (cells.size > 12) return emptyList()
            val c = line[i++]
            when {
                c == '\\' && line.getOrNull(i) == '|' -> cell.append(line[i++])
                c == '|' -> { cells.add(cell.toString().trim()); cell.clear() }
                else -> cell.append(c)
            }
        }
        if (cell.isNotEmpty()) cells.add(cell.toString().trim())
        return cells
    }

    private fun List<String>.sliceText(start: Int, end: Int) = subList(start, end).joinToString("\n")
}
