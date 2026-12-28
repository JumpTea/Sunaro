// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.core.voice.VoiceRichCardParser
import io.sunaro.app.core.voice.VoiceRichCardParser.Card
import io.sunaro.app.core.voice.VoiceRichCardParser.Kind
import io.sunaro.app.ui.components.MarkdownCode
import io.sunaro.app.ui.components.SimpleMarkdownView
import io.sunaro.app.ui.components.parseInlineMarkdown
import io.sunaro.app.ui.theme.*

/** The saved answer is untouched. Each card takes the place of exactly one Markdown range. */
@Composable
internal fun VoiceStructuredCards(
    text: String, streaming: Boolean, color: Color, copy: (String) -> Unit
) {
    val cards = remember(text) { VoiceRichCardParser.parse(text) }
    if (cards.isEmpty()) {
        if (streaming) Text(text, style = MaterialTheme.typography.bodyLarge.copy(
            lineHeight = MaterialTheme.typography.bodyLarge.fontSize * 1.62f), color = color)
        else SimpleMarkdownView(text, textColor = color)
        return
    }
    val lines = remember(text) { text.lines() }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        var from = 0
        for (card in cards) {
            if (from < card.start) Prose(lines, from, card.start, color)
            key(card.start, card.kind) { HighlightCard(card, copy) }
            from = card.endExclusive
        }
        if (from < lines.size) Prose(lines, from, lines.size, color)
    }
}

@Composable
private fun Prose(lines: List<String>, start: Int, end: Int, color: Color) {
    val passage = lines.subList(start, end).joinToString("\n")
    if (passage.isNotBlank()) SimpleMarkdownView(passage, textColor = color)
}

@Composable
private fun HighlightCard(card: Card, copy: (String) -> Unit) {
    val m = LocalSunaroVisuals.current.materials
    val (title, icon) = when (card.kind) {
        Kind.BRIEFING -> R.string.ui_home_card_brief to SunaroIcons.Note
        Kind.PLAN -> R.string.ui_home_card_plan to SunaroIcons.Plans
        Kind.TABLE -> R.string.ui_home_card_table to SunaroIcons.Tiles
        Kind.CODE -> R.string.ui_home_card_code to SunaroIcons.Keyboard
    }
    var expanded by rememberSaveable { mutableStateOf(true) }
    Column(Modifier.fillMaxWidth().clip(SunaroRadius.Lg).background(horizonPaper())
        .border(.5.dp, m.hairline, SunaroRadius.Lg)) {
        Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically) {
            SunaroIcon(icon, null, Modifier.background(horizonAmber().copy(alpha = .18f), CircleShape)
                .padding(7.dp), tint = m.ink, size = 17.dp)
            Text(listOf(stringResource(title), card.language).filter { it.isNotBlank() }.joinToString(" · "),
                Modifier.weight(1f).padding(start = 10.dp), color = m.ink, style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            IconButton({ copy(card.copyText) }) {
                SunaroIcon(SunaroIcons.Copy, stringResource(R.string.ui_home_card_copy), tint = m.ink, size = 18.dp)
            }
            IconButton({ expanded = !expanded }) {
                SunaroIcon(SunaroIcons.ChevronDown,
                    stringResource(if (expanded) R.string.ui_home_card_fold else R.string.ui_home_card_unfold),
                    Modifier.rotate(if (expanded) 180f else 0f), tint = m.ink)
            }
        }
        if (expanded) {
            HorizontalDivider(thickness = .5.dp, color = m.hairline)
            when (card.kind) {
                Kind.CODE -> MarkdownCode(card.copyText, Modifier.fillMaxWidth().background(m.chrome)
                    .horizontalScroll(rememberScrollState()).padding(14.dp))
                Kind.TABLE -> Comparison(card.rows)
                Kind.PLAN, Kind.BRIEFING -> Points(card)
            }
        }
    }
}

@Composable
private fun Points(card: Card) {
    val m = LocalSunaroVisuals.current.materials
    val plan = card.kind == Kind.PLAN
    Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        card.points.forEachIndexed { index, (number, body) ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (plan || number != null) {
                    Box(Modifier.defaultMinSize(minWidth = 24.dp, minHeight = 24.dp).background(m.chrome, CircleShape),
                        contentAlignment = Alignment.Center) {
                        Text(number ?: (index + 1).toString(),
                            style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = m.ink)
                    }
                } else {
                    Box(Modifier.padding(top = 8.dp).size(6.dp).background(m.ink, CircleShape))
                }
                Text(parseInlineMarkdown(body, MaterialTheme.colorScheme.primary, m.chrome),
                    Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = m.ink,
                    fontWeight = if (body.length <= 36) FontWeight.SemiBold else FontWeight.Normal)
            }
        }
    }
}

@Composable
private fun Comparison(rows: List<List<String>>) {
    val m = LocalSunaroVisuals.current.materials
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val width = (maxWidth / rows.first().size).coerceAtLeast(112.dp)
        Column(Modifier.horizontalScroll(rememberScrollState())) {
            rows.forEachIndexed { index, cells ->
                val tint = when {
                    index == 0 -> horizonAmber().copy(alpha = .13f)
                    index % 2 == 0 -> m.chrome
                    else -> Color.Transparent
                }
                Row(Modifier.background(tint)) {
                    cells.forEachIndexed { column, cell ->
                        Text(parseInlineMarkdown(cell, MaterialTheme.colorScheme.primary, m.chrome),
                            Modifier.width(width).padding(horizontal = 12.dp, vertical = 9.dp),
                            style = MaterialTheme.typography.bodyMedium, color = m.ink,
                            fontWeight = if (index == 0 || column == 0) FontWeight.SemiBold else FontWeight.Normal)
                    }
                }
            }
        }
    }
}
