// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.components

/** Linear-time, bounded Markdown block model (supports pipe tables and nested lists safely during streaming). */
internal sealed interface MarkdownBlock {
    data class Code(val code: String) : MarkdownBlock
    data object Divider : MarkdownBlock
    data class Heading(val level: Int, val text: String) : MarkdownBlock
    data class Quote(val text: String) : MarkdownBlock
    data class Checklist(val depth: Int, val checked: Boolean, val text: String) : MarkdownBlock
    data class Bullet(val depth: Int, val text: String) : MarkdownBlock
    data class Ordered(val depth: Int, val number: String, val text: String) : MarkdownBlock
    data class Table(val headers: List<String>, val rows: List<List<String>>) : MarkdownBlock
    data class Paragraph(val text: String) : MarkdownBlock
}

internal object MarkdownBlocks {
    private const val MAX_TABLE_COLUMNS = 12
    private const val MAX_TABLE_ROWS = 200
    private const val MAX_LIST_DEPTH = 3

    fun parse(markdown: String): List<MarkdownBlock> {
        val lines = markdown.lines()
        val out = ArrayList<MarkdownBlock>(lines.size.coerceAtMost(64))
        var idx = 0
        while (idx < lines.size) {
            val raw = lines[idx]
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) {
                idx++
                continue
            }
            if (trimmed.startsWith("```")) {
                val buf = StringBuilder()
                idx++
                while (idx < lines.size && !lines[idx].trim().startsWith("```")) {
                    if (buf.isNotEmpty()) buf.append('\n')
                    buf.append(lines[idx])
                    idx++
                }
                out += MarkdownBlock.Code(buf.toString())
                idx++
                continue
            }
            // Pipe table: header line followed by a valid alignment/separator row.
            if (idx + 1 < lines.size && '|' in trimmed) {
                val headers = splitTableRow(trimmed)
                val sep = splitTableRow(lines[idx + 1].trim())
                if (headers != null && sep != null && headers.size >= 2 && sep.size >= 2 && sep.all(::isSeparatorCell)) {
                    val colCount = headers.size.coerceAtMost(MAX_TABLE_COLUMNS)
                    val normHeaders = headers.take(colCount)
                    val rows = ArrayList<List<String>>()
                    idx += 2
                    while (idx < lines.size && rows.size < MAX_TABLE_ROWS) {
                        val rowTrim = lines[idx].trim()
                        if (rowTrim.isEmpty() || '|' !in rowTrim) break
                        val cells = splitTableRow(rowTrim) ?: break
                        if (cells.all(::isSeparatorCell)) break
                        rows += normalizeRow(cells, colCount)
                        idx++
                    }
                    out += MarkdownBlock.Table(normHeaders, rows)
                    continue
                }
            }
            val depth = indentDepth(raw)
            when {
                trimmed == "---" || trimmed == "***" -> out += MarkdownBlock.Divider
                trimmed.startsWith("### ") -> out += MarkdownBlock.Heading(3, trimmed.removePrefix("### "))
                trimmed.startsWith("## ") -> out += MarkdownBlock.Heading(2, trimmed.removePrefix("## "))
                trimmed.startsWith("# ") -> out += MarkdownBlock.Heading(1, trimmed.removePrefix("# "))
                trimmed.startsWith("> ") -> out += MarkdownBlock.Quote(trimmed.removePrefix("> "))
                trimmed.startsWith("- [ ] ") || trimmed.startsWith("- [x] ") || trimmed.startsWith("- [X] ") ->
                    out += MarkdownBlock.Checklist(depth, trimmed.startsWith("- [x]", ignoreCase = true), trimmed.drop(6))
                trimmed.startsWith("- ") || trimmed.startsWith("* ") ->
                    out += MarkdownBlock.Bullet(depth, trimmed.drop(2))
                else -> {
                    val ordered = parseOrderedPrefix(trimmed)
                    if (ordered != null) out += MarkdownBlock.Ordered(depth, ordered.first, ordered.second)
                    else out += MarkdownBlock.Paragraph(raw)
                }
            }
            idx++
        }
        return out
    }

    private fun indentDepth(raw: String): Int {
        var spaces = 0
        for (ch in raw) {
            when (ch) {
                ' ' -> spaces++
                '\t' -> spaces += 2
                else -> break
            }
            if (spaces >= MAX_LIST_DEPTH * 2) break
        }
        return (spaces / 2).coerceAtMost(MAX_LIST_DEPTH)
    }

    private fun parseOrderedPrefix(trimmed: String): Pair<String, String>? {
        var i = 0
        while (i < trimmed.length && i < 6 && trimmed[i].isDigit()) i++
        if (i == 0 || i + 1 >= trimmed.length || trimmed[i] != '.') return null
        var j = i + 1
        if (!trimmed[j].isWhitespace()) return null
        while (j < trimmed.length && trimmed[j].isWhitespace()) j++
        return trimmed.substring(0, i) to trimmed.substring(j)
    }

    private fun splitTableRow(line: String): List<String>? {
        if ('|' !in line || line.length > 4096) return null
        val start = if (line.startsWith("|")) 1 else 0
        val end = if (line.endsWith("|") && !isEscaped(line, line.lastIndex)) line.length - 1 else line.length
        if (start >= end) return null
        val cells = ArrayList<String>(4)
        val cell = StringBuilder()
        var i = start
        while (i < end) {
            val ch = line[i]
            if (ch == '\\' && i + 1 < end && line[i + 1] == '|') {
                cell.append('|')
                i += 2
            } else if (ch == '|') {
                cells += cell.toString().trim()
                cell.setLength(0)
                if (cells.size >= MAX_TABLE_COLUMNS) return cells
                i++
            } else {
                cell.append(ch)
                i++
            }
        }
        cells += cell.toString().trim()
        return if (cells.size >= 2) cells else null
    }

    private fun isEscaped(line: String, index: Int): Boolean {
        var slashes = 0
        var i = index - 1
        while (i >= 0 && line[i] == '\\') {
            slashes++
            i--
        }
        return slashes % 2 == 1
    }

    private fun isSeparatorCell(cell: String): Boolean {
        if (cell.length !in 1..64) return false
        var start = 0
        var end = cell.length
        if (cell[start] == ':') start++
        if (end > start && cell[end - 1] == ':') end--
        if (end - start < 1) return false
        for (i in start until end) if (cell[i] != '-') return false
        return true
    }

    private fun normalizeRow(cells: List<String>, colCount: Int): List<String> =
        if (cells.size == colCount) cells
        else if (cells.size > colCount) cells.take(colCount)
        else cells + List(colCount - cells.size) { "" }
}
