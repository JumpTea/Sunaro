// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.sunaro.app.ui.theme.LocalSunaroVisuals

@Composable
fun SimpleMarkdownView(
    markdown: String,
    modifier: Modifier = Modifier,
    textColor: Color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.94f)
) {
    val visuals = LocalSunaroVisuals.current
    val primary = MaterialTheme.colorScheme.primary
    val onBg = MaterialTheme.colorScheme.onBackground
    val codeBg = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
    val lines = markdown.lines()
    val orderedRegex = ORDERED_LIST_REGEX

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        var idx = 0
        while (idx < lines.size) {
            val raw = lines[idx]
            val trimmed = raw.trim()

            when {
                trimmed.startsWith("```") -> {
                    val buf = StringBuilder()
                    idx++
                    while (idx < lines.size && !lines[idx].trim().startsWith("```")) {
                        if (buf.isNotEmpty()) buf.append('\n')
                        buf.append(lines[idx])
                        idx++
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(codeBg)
                            .padding(12.dp)
                    ) {
                        Text(
                            text = buf.toString(),
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 13.sp,
                                lineHeight = 19.sp
                            ),
                            color = onBg
                        )
                    }
                }
                trimmed == "---" || trimmed == "***" -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                            .height(0.6.dp)
                            .background(visuals.muted.copy(alpha = 0.28f))
                    )
                }
                trimmed.startsWith("### ") -> {
                    Text(
                        text = parseInlineMarkdown(trimmed.removePrefix("### "), primary, codeBg),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = onBg
                    )
                }
                trimmed.startsWith("## ") -> {
                    Text(
                        text = parseInlineMarkdown(trimmed.removePrefix("## "), primary, codeBg),
                        style = MaterialTheme.typography.titleLarge.copy(fontSize = 19.sp, fontWeight = FontWeight.SemiBold),
                        color = onBg
                    )
                }
                trimmed.startsWith("# ") -> {
                    Text(
                        text = parseInlineMarkdown(trimmed.removePrefix("# "), primary, codeBg),
                        style = MaterialTheme.typography.headlineSmall.copy(fontSize = 22.sp, fontWeight = FontWeight.SemiBold),
                        color = onBg
                    )
                }
                trimmed.startsWith("> ") -> {
                    val quoteColor = primary.copy(alpha = 0.65f)
                    Text(
                        text = parseInlineMarkdown(trimmed.removePrefix("> "), primary, codeBg),
                        style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp),
                        color = visuals.muted,
                        modifier = Modifier
                            .fillMaxWidth()
                            .drawBehind {
                                drawLine(
                                    color = quoteColor,
                                    start = Offset(0f, 3.dp.toPx()),
                                    end = Offset(0f, size.height - 3.dp.toPx()),
                                    strokeWidth = 2.5.dp.toPx()
                                )
                            }
                            .padding(start = 12.dp, top = 2.dp, bottom = 2.dp)
                    )
                }
                trimmed.startsWith("- [ ] ") || trimmed.startsWith("- [x] ") || trimmed.startsWith("- [X] ") -> {
                    val checked = trimmed.startsWith("- [x]", ignoreCase = true)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = if (checked) "☑" else "☐",
                            style = MaterialTheme.typography.bodyLarge,
                            color = if (checked) primary else visuals.muted
                        )
                        Text(
                            text = parseInlineMarkdown(trimmed.drop(6), primary, codeBg),
                            style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp),
                            color = if (checked) visuals.muted else textColor,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                trimmed.startsWith("- ") || trimmed.startsWith("* ") -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "•",
                            style = MaterialTheme.typography.bodyLarge,
                            color = primary
                        )
                        Text(
                            text = parseInlineMarkdown(trimmed.drop(2), primary, codeBg),
                            style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp),
                            color = textColor,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                orderedRegex.find(trimmed) != null -> {
                    val match = orderedRegex.find(trimmed)!!
                    val num = match.groupValues[1]
                    val rest = trimmed.substring(match.range.last + 1)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "$num.",
                            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                            color = primary
                        )
                        Text(
                            text = parseInlineMarkdown(rest, primary, codeBg),
                            style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp),
                            color = textColor,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                trimmed.isNotEmpty() -> {
                    Text(
                        text = parseInlineMarkdown(raw, primary, codeBg),
                        style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 25.sp),
                        color = textColor
                    )
                }
            }
            idx++
        }
    }
}

private fun parseInlineMarkdown(
    text: String,
    accent: Color,
    codeBg: Color
): AnnotatedString = buildAnnotatedString {
    // Search positions are non-decreasing per delimiter, so caching the last result keeps
    // unclosed delimiters linear instead of rescanning the rest of the text for every token.
    val searchFrom = HashMap<String, Int>(8)
    val searchResult = HashMap<String, Int>(8)
    fun nextIndex(needle: String, from: Int): Int {
        val cachedFrom = searchFrom[needle]
        val cached = searchResult[needle]
        if (cachedFrom != null && cached != null && from >= cachedFrom) {
            if (cached == -1) return -1
            if (cached >= from) return cached
        }
        val found = text.indexOf(needle, from)
        searchFrom[needle] = from
        searchResult[needle] = found
        return found
    }
    var i = 0
    while (i < text.length) {
        when {
            text.startsWith("**", i) -> {
                val end = nextIndex("**", i + 2)
                if (end != -1) {
                    pushStyle(SpanStyle(fontWeight = FontWeight.SemiBold))
                    append(text.substring(i + 2, end))
                    pop()
                    i = end + 2
                } else {
                    append(text[i]); i++
                }
            }
            text.startsWith("~~", i) -> {
                val end = nextIndex("~~", i + 2)
                if (end != -1) {
                    pushStyle(SpanStyle(textDecoration = TextDecoration.LineThrough))
                    append(text.substring(i + 2, end))
                    pop()
                    i = end + 2
                } else {
                    append(text[i]); i++
                }
            }
            text[i] == '[' -> {
                val closeBracket = nextIndex("]", i + 1)
                val openParen = if (closeBracket != -1 && closeBracket + 1 < text.length && text[closeBracket + 1] == '(') closeBracket + 1 else -1
                val closeParen = if (openParen != -1) nextIndex(")", openParen + 1) else -1
                val url = if (closeParen != -1) text.substring(openParen + 1, closeParen).trim() else ""
                if (closeParen != -1 && (url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true))) {
                    pushStyle(SpanStyle(color = accent, textDecoration = TextDecoration.Underline))
                    append(text.substring(i + 1, closeBracket))
                    pop()
                    i = closeParen + 1
                } else {
                    append(text[i]); i++
                }
            }
            text[i] == '`' -> {
                val end = nextIndex("`", i + 1)
                if (end != -1) {
                    pushStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = codeBg, color = accent))
                    append(text.substring(i + 1, end))
                    pop()
                    i = end + 1
                } else {
                    append(text[i]); i++
                }
            }
            text[i] == '*' -> {
                val end = nextIndex("*", i + 1)
                if (end != -1) {
                    pushStyle(SpanStyle(fontStyle = FontStyle.Italic))
                    append(text.substring(i + 1, end))
                    pop()
                    i = end + 1
                } else {
                    append(text[i]); i++
                }
            }
            else -> {
                append(text[i]); i++
            }
        }
    }
}

private val ORDERED_LIST_REGEX = Regex("^(\\d+)\\.\\s+")
