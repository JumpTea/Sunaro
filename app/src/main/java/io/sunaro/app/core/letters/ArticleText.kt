// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

internal fun isBidiControlChar(c: Char): Boolean =
    c == '\u061C' || c == '\u200E' || c == '\u200F' ||
        c in '\u202A'..'\u202E' || c in '\u2066'..'\u2069'

/** Extract inert, readable text. Never instantiate a renderer or request embedded resources. */
internal object ArticleText {
    private val breaks = setOf("main", "article", "section", "br", "p", "li", "blockquote", "pre",
        "td", "tr", "div", "h1", "h2", "h3", "h4", "h5", "h6", "hr")
    private val ignored = setOf("head", "svg", "form", "nav", "aside", "template",
        "noscript", "footer", "canvas", "audio", "video", "object")
    private val raw = setOf("style", "script", "iframe", "title", "textarea")
    private val entities = mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"",
        "apos" to "'", "nbsp" to " ", "lsquo" to "‘", "rsquo" to "’", "ldquo" to "“",
        "rdquo" to "”", "ndash" to "–", "mdash" to "—", "hellip" to "…", "copy" to "©")
    private val entity = Regex("""&(#(?:[xX][0-9a-fA-F]{1,6}|[0-9]{1,7})|[a-z]{2,8});""")

    private fun unescape(text: String): String = entity.replace(text) { found ->
        val key = found.groupValues[1]
        if (!key.startsWith('#')) return@replace entities[key] ?: found.value
        val point = if (key.startsWith("#x", true)) key.substring(2).toIntOrNull(16)
            else key.substring(1).toIntOrNull()
        if (point == null || !Character.isValidCodePoint(point) || point in 0xd800..0xdfff ||
            (point < 0x20 && point != 0x09 && point != 0x0A && point != 0x0D) || point in 0x7f..0x9f) ""
        else String(Character.toChars(point))
    }

    private fun sanitize(text: String): String {
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c.isHighSurrogate() -> {
                    if (i + 1 < text.length && text[i + 1].isLowSurrogate()) {
                        out.append(c).append(text[i + 1])
                        i += 2
                    } else {
                        i++
                    }
                }
                c.isLowSurrogate() -> i++
                isBidiControlChar(c) -> i++
                c.isISOControl() && c !in "\t\n\r" -> i++
                else -> {
                    out.append(c)
                    i++
                }
            }
        }
        return out.toString()
    }

    data class Extraction(val text: String, val incomplete: Boolean)

    /** Script and style bodies may contain less-than signs and end-tag prefixes. */
    private fun afterRawBody(html: String, name: String, from: Int): Int {
        val close = "</$name"
        var offset = from
        while (offset < html.length) {
            val tag = html.indexOf(close, offset, ignoreCase = true)
            if (tag < 0) return -1
            offset = tag + close.length
            val next = html.getOrNull(offset) ?: return -1
            if (next == '>' || next.isWhitespace() || next == '/') {
                val end = html.indexOf('>', offset)
                return if (end >= 0) end + 1 else -1
            }
        }
        return -1
    }

    fun extract(html: String, anchor: ((String) -> Unit)? = null): Extraction {
        val result = StringBuilder()
        val skip = ArrayDeque<String>()
        var incomplete = false
        var i = 0
        fun line() {
            if (result.isNotEmpty() && result.last() != '\n') result.append('\n')
        }
        while (i < html.length) {
            if (html.startsWith("<!--", i)) {
                val end = html.indexOf("-->", i + 4)
                if (end < 0) {
                    incomplete = true
                    break
                }
                i = end + 3
                continue
            }
            if (html[i] != '<' || html.getOrNull(i + 1)?.let { it.isLetter() || it in "/!?" } != true) {
                if (skip.isEmpty()) result.append(html[i])
                i++
                continue
            }
            val start = ++i
            var quote = ' '
            while (i < html.length) {
                val c = html[i]
                if (quote != ' ') {
                    if (c == quote) quote = ' '
                } else if (c == '"' || c == '\'') quote = c
                else if (c == '>') break
                i++
            }
            if (i == html.length) {
                incomplete = true
                break
            }
            val tag = html.substring(start, i++).trim()
            val name = tag.removePrefix("/").takeWhile { !it.isWhitespace() && it != '/' }.lowercase()
            val closing = tag.startsWith('/')
            if (!closing && name == "a" && skip.isEmpty()) anchor?.invoke(tag)
            // HTML permits an omitted closing head tag before the visible document.
            if (!closing && skip.lastOrNull() == "head" && (name == "body" || name in breaks)) {
                skip.removeLast()
            }
            if (!closing && name in raw) {
                val end = afterRawBody(html, name, i)
                if (end < 0) {
                    incomplete = true
                    break
                }
                i = end
                line()
            } else if (name in ignored) {
                if (closing && skip.lastOrNull() == name) skip.removeLast()
                else if (!closing && !tag.endsWith('/')) {
                    if (skip.size == 64) {
                        incomplete = true
                        break
                    }
                    skip.addLast(name)
                }
                line()
            } else if (name in breaks && skip.isEmpty()) line()
        }
        val spacing = Regex("""[\s\p{Zs}]+""")
        val text = sanitize(unescape(result.toString())).lineSequence().map { it.replace(spacing, " ").trim() }
            .filter { it.isNotEmpty() }.joinToString("\n")
        return Extraction(text, incomplete || skip.isNotEmpty())
    }
}
