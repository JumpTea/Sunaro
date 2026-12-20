// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.core.letters.*
import io.sunaro.app.ui.theme.*

/** Align the attachment with the incoming message, including on tablets. */
private fun Modifier.attachment() = padding(start = 40.dp, top = 6.dp)
    .fillMaxWidth(.95f).wrapContentWidth(Alignment.Start).widthIn(max = 520.dp).fillMaxWidth()

@Composable
private fun QueryLine(offer: ResearchOffer) {
    val site = stringResource(if (offer.query.papers) R.string.research_arxiv else R.string.research_wiki)
    val color = MaterialTheme.colorScheme.onSurface.copy(alpha = .76f)
    Row(horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
        SunaroIcon(SunaroIcons.Search, null, Modifier.padding(top = SunaroSpace.xxs), tint = color, size = SunaroSpace.lg)
        Text(stringResource(R.string.offer_query, site, offer.query.words), Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium, color = color)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ResearchInvitation(offer: ResearchOffer, review: () -> Unit, dismiss: () -> Unit) {
    val tap = rememberActionHaptic()
    val colors = MaterialTheme.colorScheme
    val materials = LocalSunaroVisuals.current.materials
    Surface(Modifier.attachment(), shape = SunaroRadius.Lg,
        color = lerp(colors.background, colors.onSurface, .055f), contentColor = colors.onSurface) {
        Column(Modifier.padding(horizontal = SunaroSpace.lg).padding(top = SunaroSpace.lg, bottom = SunaroSpace.sm)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
                SunaroIcon(SunaroIcons.Sparkle, null, tint = colors.primary, size = SunaroSpace.lg)
                Text(stringResource(R.string.offer_label), style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurface.copy(alpha = .76f))
            }
            Text(offer.goal, Modifier.padding(vertical = SunaroSpace.sm).semantics { heading() },
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            QueryLine(offer)
            FlowRow(Modifier.fillMaxWidth().padding(top = SunaroSpace.md),
                horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm),
                verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
                Button({ tap(); review() }, contentPadding = PaddingValues(horizontal = SunaroSpace.lg, vertical = SunaroSpace.sm),
                    colors = ButtonDefaults.buttonColors(containerColor = materials.ink, contentColor = materials.onInk)) {
                    Text(stringResource(R.string.offer_open))
                }
                TextButton({ tap(); dismiss() }, colors = ButtonDefaults.textButtonColors(contentColor = colors.onSurface)) {
                    Text(stringResource(R.string.offer_skip))
                }
            }
        }
    }
}

@Composable
internal fun SuggestedQuery(offer: ResearchOffer, use: () -> Unit) {
    val tap = rememberActionHaptic()
    Column(Modifier.fillMaxWidth().clip(SunaroRadius.Md).background(LocalSunaroVisuals.current.materials.chrome)
        .padding(horizontal = SunaroSpace.md).padding(top = SunaroSpace.md, bottom = SunaroSpace.xs)) {
        QueryLine(offer)
        TextButton({ tap(); use() }, colors = ButtonDefaults.textButtonColors(
            contentColor = MaterialTheme.colorScheme.onSurface)) {
            Text(stringResource(R.string.offer_use), Modifier.weight(1f, fill = false))
            SunaroIcon(SunaroIcons.ChevronRight, null, size = SunaroSpace.lg)
        }
    }
}

@Composable
internal fun CitationPreview(task: AgentTaskState, text: String, reported: List<Int>, inline: Boolean = false) {
    val refs = remember(text, task.evidence, reported) {
        Research.references(text, task.evidence).filter { reported.isEmpty() || it in reported }
    }
    SourceList(task, text, refs, inline)
}

/** Historical callers provide only the identifiers available when that draft was delivered. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SourceList(task: AgentTaskState, text: String, refs: List<Int>, inline: Boolean, version: String? = null) {
    if (refs.isEmpty()) return
    val tap = rememberActionHaptic()
    var open by remember(task.id, task.version, text) { mutableIntStateOf(0) }
    val visuals = LocalSunaroVisuals.current
    val materials = visuals.materials
    val resize = if (visuals.microFx.breathingGlow) Modifier.animateContentSize(SunaroMotion.fast()) else Modifier
    val frame = if (inline) Modifier.fillMaxWidth() else Modifier.attachment()
    Column(frame.then(resize)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm),
            verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
            for (id in refs) {
                val active = open == id
                val ink = if (active) materials.onInk else MaterialTheme.colorScheme.onSurface
                val status = stringResource(if (active) R.string.nim_ref_expanded else R.string.nim_ref_closed)
                val action = stringResource(if (active) R.string.nim_ref_hide_source else R.string.nim_ref_show_source)
                val label = stringResource(R.string.offer_source, id)
                val source = stringResource(R.string.nim_ref_named_source, label, task.evidence[id - 1].title)
                val spoken = if (version == null) source else stringResource(R.string.nim_ref_version_source, version, source)
                Box(Modifier.clip(SunaroRadius.Pill)
                    .semantics { stateDescription = status }
                    .clickable(role = Role.Button, onClickLabel = action) {
                        tap()
                        open = if (active) 0 else id
                    }.minimumInteractiveComponentSize(), contentAlignment = Alignment.Center) {
                    Row(Modifier.background(if (active) materials.ink else materials.chrome, SunaroRadius.Pill)
                        .padding(horizontal = SunaroSpace.md, vertical = SunaroSpace.sm),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
                        Text(label, Modifier.weight(1f, fill = false).clearAndSetSemantics { contentDescription = spoken },
                            style = MaterialTheme.typography.labelLarge, color = ink)
                        SunaroIcon(SunaroIcons.ChevronDown, null, Modifier.rotate(if (active) 180f else 0f),
                            tint = ink, size = SunaroSpace.lg)
                    }
                }
            }
        }
        if (open in refs) key(open) { SourceExcerpt(task.evidence[open - 1], text, open) }
    }
}

@Composable
private fun SourceExcerpt(item: Evidence, report: String, id: Int) {
    val match = remember(report, id, item.excerpt) { CitationMatch.find(report, id, item.excerpt) }
    val tap = rememberActionHaptic()
    val permalink = item.permalink
    val colors = MaterialTheme.colorScheme
    val handler = LocalUriHandler.current
    var expanded by remember(item) { mutableStateOf(false) }
    var cutoff by remember(item, match) { mutableStateOf<Int?>(null) }
    var failed by remember(item) { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().padding(vertical = SunaroSpace.sm).drawBehind {
            val inset = 1.5.dp.toPx()
            val x = if (layoutDirection == LayoutDirection.Ltr) inset else size.width - inset
            drawLine(colors.primary.copy(.64f), Offset(x, inset), Offset(x, size.height - inset),
                strokeWidth = 2 * inset, cap = StrokeCap.Round)
        }.padding(start = SunaroSpace.lg),
        verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)
    ) {
        Text(stringResource(R.string.nim_ref_named_source, stringResource(R.string.offer_source, id), item.title),
            Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall, color = colors.onSurface)
        val review = remember(report, id, item.excerpt) { assessCitation(report, id, item.excerpt) }
        Text(stringResource(when (review) {
            CitationReview.EXACT -> R.string.nt_exact
            CitationReview.MIXED -> R.string.nt_mixed
            CitationReview.NUMBER -> R.string.nt_number
            CitationReview.POLARITY -> R.string.nt_polarity
            CitationReview.REVIEW -> R.string.nt_review
        }), style = MaterialTheme.typography.bodySmall)
        if (match != null) {
            Text(stringResource(R.string.nim_ref_match), style = MaterialTheme.typography.labelMedium,
                color = colors.onSurface.copy(alpha = .76f))
        }
        val excerpt = buildAnnotatedString {
            append(if (expanded) item.excerpt else match ?: item.excerpt)
            if (expanded && match != null) {
                val start = item.excerpt.indexOf(match)
                if (start >= 0 && start == item.excerpt.lastIndexOf(match)) {
                    addStyle(SpanStyle(background = colors.primaryContainer,
                        color = colors.onPrimaryContainer, fontWeight = FontWeight.Medium), start, start + match.length)
                }
            }
        }
        if (expanded) {
            SelectionContainer { Text(excerpt, style = MaterialTheme.typography.bodyLarge, color = colors.onSurface) }
        } else {
            val preview = cutoff?.let { end ->
                Modifier.clearAndSetSemantics { text = excerpt.subSequence(0, end.coerceIn(0, excerpt.length)) }
            } ?: Modifier
            Text(excerpt, preview, style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurface.copy(alpha = .84f), maxLines = 4, overflow = TextOverflow.Ellipsis,
                onTextLayout = { cutoff = it.previewCutoff() })
        }
        if (cutoff != null || expanded || (match != null && match != item.excerpt)) {
            val status = stringResource(if (expanded) R.string.nim_ref_expanded else R.string.nim_ref_closed)
            TextButton({ tap(); expanded = !expanded }, Modifier.semantics { stateDescription = status },
                colors = ButtonDefaults.textButtonColors(contentColor = colors.onSurface)) {
                Text(stringResource(if (expanded) R.string.nim_ref_less else R.string.nim_ref_more),
                    Modifier.weight(1f, fill = false))
                SunaroIcon(SunaroIcons.ChevronDown, null, Modifier.rotate(if (expanded) 180f else 0f), size = SunaroSpace.lg)
            }
        }
        if (permalink.isNotBlank() && item.valid) {
            SelectionContainer {
                Text(permalink, style = MaterialTheme.typography.bodySmall, color = colors.onSurface.copy(alpha = .76f))
            }
            TextButton({ failed = runCatching { handler.openUri(permalink) }.isFailure },
                colors = ButtonDefaults.textButtonColors(contentColor = colors.onSurface)) {
                SunaroIcon(SunaroIcons.Link, null, size = SunaroSpace.lg)
                Spacer(Modifier.width(SunaroSpace.sm))
                Text(stringResource(R.string.research_open))
            }
            if (failed) Text(stringResource(R.string.research_browser_error),
                Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = colors.error)
        }
    }
}
