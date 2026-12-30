// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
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
    val blocks = remember(markdown) { MarkdownBlocks.parse(markdown) }
    if (blocks.isNotEmpty() && blocks.all { it is MarkdownBlock.Paragraph }) {
        Text(
            text = parseInlineMarkdown(markdown, primary, codeBg),
            modifier = modifier.fillMaxWidth(),
            style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 25.sp),
            color = textColor
        )
        return
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        blocks.forEach { block ->
            when (block) {
                is MarkdownBlock.Code -> MarkdownCode(
                    block.code,
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(codeBg).padding(12.dp)
                )
                MarkdownBlock.Divider -> Box(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).height(0.6.dp)
                        .background(visuals.muted.copy(alpha = 0.28f))
                )
                is MarkdownBlock.Heading -> {
                    val style = when (block.level) {
                        1 -> MaterialTheme.typography.headlineSmall.copy(fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                        2 -> MaterialTheme.typography.titleLarge.copy(fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                        else -> MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
                    }
                    Text(parseInlineMarkdown(block.text, primary, codeBg), style = style, color = onBg)
                }
                is MarkdownBlock.Quote -> {
                    val quoteColor = primary.copy(alpha = 0.65f)
                    Text(
                        text = parseInlineMarkdown(block.text, primary, codeBg),
                        style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp),
                        color = visuals.muted,
                        modifier = Modifier.fillMaxWidth().drawBehind {
                            drawLine(quoteColor, Offset(0f, 3.dp.toPx()), Offset(0f, size.height - 3.dp.toPx()), 2.5.dp.toPx())
                        }.padding(start = 12.dp, top = 2.dp, bottom = 2.dp)
                    )
                }
                is MarkdownBlock.Checklist -> Row(
                    modifier = Modifier.fillMaxWidth().padding(start = (block.depth * 16).dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = if (block.checked) "☑" else "☐",
                        style = MaterialTheme.typography.bodyLarge,
                        color = if (block.checked) primary else visuals.muted
                    )
                    Text(
                        text = parseInlineMarkdown(block.text, primary, codeBg),
                        style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp),
                        color = if (block.checked) visuals.muted else textColor,
                        modifier = Modifier.weight(1f)
                    )
                }
                is MarkdownBlock.Bullet -> Row(
                    modifier = Modifier.fillMaxWidth().padding(start = (block.depth * 16).dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val marker = when (block.depth) {
                        0 -> "•"
                        1 -> "◦"
                        else -> "▪"
                    }
                    Text(marker, style = MaterialTheme.typography.bodyLarge, color = primary)
                    Text(
                        text = parseInlineMarkdown(block.text, primary, codeBg),
                        style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp),
                        color = textColor,
                        modifier = Modifier.weight(1f)
                    )
                }
                is MarkdownBlock.Ordered -> Row(
                    modifier = Modifier.fillMaxWidth().padding(start = (block.depth * 16).dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "${block.number}.",
                        style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                        color = primary
                    )
                    Text(
                        text = parseInlineMarkdown(block.text, primary, codeBg),
                        style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp),
                        color = textColor,
                        modifier = Modifier.weight(1f)
                    )
                }
                is MarkdownBlock.Table -> MarkdownTableView(block, primary, codeBg, textColor)
                is MarkdownBlock.Paragraph -> Text(
                    text = parseInlineMarkdown(block.text, primary, codeBg),
                    style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 25.sp),
                    color = textColor
                )
            }
        }
    }
}

@Composable
private fun MarkdownTableView(
    table: MarkdownBlock.Table,
    primary: Color,
    codeBg: Color,
    textColor: Color
) {
    val visuals = LocalSunaroVisuals.current
    val m = visuals.materials
    val scrollable = table.headers.size >= 3
    val shape = RoundedCornerShape(12.dp)
    val tableModifier = Modifier
        .clip(shape)
        .border(0.6.dp, m.hairline, shape)
        .background(m.card.copy(alpha = 0.72f))
    val inner: @Composable () -> Unit = {
        Column(if (scrollable) Modifier.width(IntrinsicSize.Max) else Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().background(m.chrome.copy(alpha = 0.65f))) {
                table.headers.forEach { header ->
                    Text(
                        text = parseInlineMarkdown(header, primary, codeBg),
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = m.ink,
                        modifier = (if (scrollable) Modifier.widthIn(min = 96.dp, max = 220.dp) else Modifier.weight(1f))
                            .padding(horizontal = 10.dp, vertical = 8.dp)
                    )
                }
            }
            table.rows.forEach { row ->
                HorizontalDivider(thickness = 0.5.dp, color = m.hairline)
                Row(Modifier.fillMaxWidth()) {
                    row.forEach { cell ->
                        Text(
                            text = parseInlineMarkdown(cell, primary, codeBg),
                            style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 20.sp),
                            color = textColor,
                            modifier = (if (scrollable) Modifier.widthIn(min = 96.dp, max = 220.dp) else Modifier.weight(1f))
                                .padding(horizontal = 10.dp, vertical = 8.dp)
                        )
                    }
                }
            }
        }
    }
    if (scrollable) {
        Box(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            Box(tableModifier) { inner() }
        }
    } else {
        Box(tableModifier.fillMaxWidth()) { inner() }
    }
}

@Composable
internal fun MarkdownCode(code: String, modifier: Modifier = Modifier) {
    Text(code, modifier,
        style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace,
            fontSize = 13.sp, lineHeight = 19.sp),
        color = MaterialTheme.colorScheme.onBackground)
}

internal fun parseInlineMarkdown(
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
