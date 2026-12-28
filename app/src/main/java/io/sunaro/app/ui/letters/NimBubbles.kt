// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import io.sunaro.app.uiString
import io.sunaro.app.R
import androidx.compose.ui.res.stringResource
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import io.sunaro.app.ui.theme.*
import io.sunaro.app.ui.panels.PreferenceIcons
import io.sunaro.app.ui.shell.rememberReduceMotion
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import io.sunaro.app.ui.components.SimpleMarkdownView
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import io.sunaro.app.core.mail.AccountHeader
import io.sunaro.app.core.mail.MailBody
import io.sunaro.app.core.mail.MailDraft
import io.sunaro.app.core.mail.NimPlan

@Composable
internal fun NimBubble(text: String, mine: Boolean, shape: Int, modifier: Modifier = Modifier,
    speaker: String = if (mine) uiString(R.string.ui_nim_bubbles_me) else "Nim", first: Boolean = true, last: Boolean = true,
    content: (@Composable () -> Unit)? = null) {
    val actions = LocalMessageActions.current
    val key = LocalMessageKey.current?.let { MessageKey(it, mine, text) }
    val c = MaterialTheme.colorScheme
    val corner = 22.dp
    val tip = if (first) 17.dp else 10.dp
    val tail = if (last) corner else 10.dp
    val outline = if (mine) RoundedCornerShape(corner, tip, tail, corner)
        else RoundedCornerShape(tip, corner, corner, tail)
    val ink = if (c.onPrimary.luminance() > .5f)
        androidx.compose.ui.graphics.Color.Black else androidx.compose.ui.graphics.Color.White
    val fill = if (LocalSunaroVisuals.current.warmInk) {
        if (mine) listOf(c.primary, lerp(c.primary, c.tertiary, .25f))
        else listOf(c.surface, lerp(c.surface, c.background, .12f))
    } else if (mine) listOf(lerp(c.primary, ink, .19f), lerp(lerp(c.primary, c.tertiary, .38f), ink, .22f))
        else listOf(c.surface, lerp(c.surface, c.secondaryContainer, .24f))
    Row(modifier.fillMaxWidth(), horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start) {
        if (!mine) {
            if (first) Jelly(shape, Modifier.size(36.dp), interactive = true) else Spacer(Modifier.width(36.dp))
            Spacer(Modifier.width(8.dp))
        }
        Column(horizontalAlignment = if (mine) Alignment.End else Alignment.Start) {
            var menu by remember(key) { mutableStateOf(false) }
            val interactive = actions != null && key != null
            Box(Modifier.fillMaxWidth(if (mine) .81f else .92f)
                .wrapContentWidth(if (mine) Alignment.End else Alignment.Start).widthIn(max = 520.dp)
                .shadow(if (mine) 0.dp else 1.dp, outline).clip(outline).background(Brush.linearGradient(fill))
                .border(.5.dp, c.outlineVariant.copy(alpha = .32f), outline)
                .then(if (interactive) Modifier.combinedClickable(
                    onLongClickLabel = uiString(R.string.ui_nim_bubbles_message_actions), onLongClick = { menu = true },
                    onClickLabel = uiString(R.string.ui_nim_bubbles_message_actions), onClick = { menu = true }) else Modifier)
                .padding(horizontal = 15.dp, vertical = 11.dp)) {
                if (content != null) {
                    Box(Modifier.semantics(mergeDescendants = true) { stateDescription = speaker }) { content() }
                } else if (mine) {
                    Text(text, Modifier.semantics { stateDescription = speaker },
                        style = MaterialTheme.typography.bodyLarge, color = c.onPrimary)
                } else {
                    SelectionContainer {
                        SimpleMarkdownView(markdown = text, textColor = c.onSurface,
                            modifier = Modifier.semantics { stateDescription = speaker })
                    }
                }
            }
            if (actions != null && key != null) {
                MessageActions(actions, key, menu) { menu = false }
            }
        }
    }
}

private sealed interface NimStatusStage {
    data class Working(val stage: String) : NimStatusStage
    data object Result : NimStatusStage
}

@Composable
internal fun NimStatus(chat: ConnectorChat, shape: Int) {
    if (!chat.busy && chat.message.isBlank()) return
    val stage: NimStatusStage = if (chat.busy) NimStatusStage.Working(chat.stage) else NimStatusStage.Result
    val motion = LocalSunaroVisuals.current.microFx.breathingGlow && !rememberReduceMotion()
    if (!motion) {
        if (chat.busy) NimWaiting(shape, chat.stage, motion = false) else NimStatusResult(chat, shape)
        return
    }
    val rise = with(LocalDensity.current) { 6.dp.roundToPx() }
    AnimatedContent(
        targetState = stage,
        modifier = Modifier.fillMaxWidth(),
        contentKey = { if (it is NimStatusStage.Working) "working" else "result" },
        transitionSpec = {
            ((fadeIn(tween(180)) + slideInVertically(tween(180)) { rise }) togetherWith
                fadeOut(tween(100))).using(SizeTransform { _, _ ->
                    tween(220, easing = SunaroMotion.Standard)
                })
        },
        label = "nimStatus"
    ) { target ->
        when (target) {
            is NimStatusStage.Working -> NimWaiting(shape, target.stage, motion = motion)
            NimStatusStage.Result -> NimStatusResult(chat, shape)
        }
    }
}

@Composable
private fun accentInk(): Color {
    val colors = MaterialTheme.colorScheme
    return if (LocalSunaroVisuals.current.isDark) colors.primary
    else lerp(colors.primary, colors.onSurface, .42f)
}

@Composable
private fun NimStatusResult(chat: ConnectorChat, shape: Int) {
    val tool = when (val plan = chat.tool) {
        NimPlan.Brief -> SunaroIcons.Sun to uiString(R.string.ui_connected_apps_daily_brief)
        NimPlan.Document -> SunaroIcons.Note to uiString(R.string.ui_connected_apps_files)
        is NimPlan.External -> SunaroIcons.Link to plan.action.label
        NimPlan.Devices -> SunaroIcons.Home to uiString(R.string.ui_nim_bubbles_home_devices)
        NimPlan.Photo -> SunaroIcons.Photo to uiString(R.string.ui_nim_bubbles_photo)
        NimPlan.Agenda -> SunaroIcons.Check to uiString(R.string.ui_connected_apps_tasks)
        is NimPlan.Search -> SunaroIcons.Search to uiString(R.string.ui_nim_bubbles_local_search)
        else -> null
    }
    val brief = chat.tool == NimPlan.Brief
    val ink = accentInk()
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(if (brief) 8.dp else 6.dp)) {
        if (tool != null) Row(Modifier.padding(start = 44.dp, end = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            SunaroIcon(tool.first, null, size = 15.dp, tint = ink)
            Text(tool.second, style = MaterialTheme.typography.labelMedium, color = ink)
        }
        if (brief) {
            val tasks = if (chat.message == uiString(R.string.ui_brief_empty)) uiString(R.string.ui_connector_chat_state_no_tasks) else chat.message
            val sections = listOf(
                Triple(uiString(R.string.ui_nim_bubbles_schedule), PreferenceIcons.Clock, chat.time.removePrefix(uiString(R.string.ui_agenda_calendar_prefix)).ifBlank { uiString(R.string.ui_connector_calendar_calendar_unread) }),
                Triple(uiString(R.string.ui_nim_bubbles_mail), SunaroIcons.Envelope, chat.summary.ifBlank { uiString(R.string.ui_connector_chat_state_mail_unchecked) }),
                Triple(uiString(R.string.ui_connected_apps_tasks), SunaroIcons.Check, tasks)
            )
            val text = sections.joinToString("\n") { (title, _, body) -> "$title · $body" }
            NimBubble(text, false, shape) {
                Column(Modifier.fillMaxWidth().padding(vertical = 2.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    sections.forEachIndexed { index, (title, icon, body) ->
                        if (index > 0) HorizontalDivider(thickness = .5.dp, color = LocalSunaroVisuals.current.materials.hairline)
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                SunaroIcon(icon, null, size = 15.dp, tint = ink)
                                Text(title, style = MaterialTheme.typography.labelMedium, color = ink)
                            }
                            Text(body, style = MaterialTheme.typography.bodyMedium, lineHeight = 1.55.em,
                                color = MaterialTheme.colorScheme.onSurface)
                        }
                    }
                }
            }
            BriefQuickFollowUps(chat)
        } else NimBubble(chat.message, false, shape)
    }
}

@Composable
private fun BriefQuickFollowUps(chat: ConnectorChat) {
    val actions = buildList {
        if (chat.rows.isNotEmpty()) add(uiString(R.string.ui_nim_bubbles_read_first_email) to "读第一封")
        add(uiString(R.string.ui_nim_bubbles_tomorrow_openings) to "明天下午有哪些空档？")
        add(uiString(R.string.ui_connector_chat_cards_review_tasks) to "还剩什么")
    }
    val briefTasks = chat.message
    val colors = MaterialTheme.colorScheme
    Column(Modifier.padding(start = 44.dp, end = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(stringResource(R.string.ui_nim_bubbles_follow_up), Modifier.padding(start = 2.dp), style = MaterialTheme.typography.labelSmall,
            color = colors.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)) {
            actions.forEach { (label, command) ->
                LocalQuickChip(label, enabled = !chat.busy, onClickLabel = label) {
                    if (command == "还剩什么") {
                        chat.accept(command, null) { plan ->
                            if (plan == NimPlan.Agenda) briefTasks.ifBlank { uiString(R.string.ui_nim_bubbles_no_pending_reminders_checklists) }
                            else uiString(R.string.ui_connector_chat_feature_unavailable)
                        }
                    } else chat.accept(command, null)
                }
            }
        }
    }
}

@Composable
private fun LocalQuickChip(
    label: String,
    enabled: Boolean = true,
    onClickLabel: String = label,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val visuals = LocalSunaroVisuals.current
    val ink = if (enabled) accentInk() else colors.onSurfaceVariant.copy(alpha = .55f)
    val shape = RoundedCornerShape(16.dp)
    Box(Modifier.clip(shape)
        .clickable(enabled = enabled, onClickLabel = onClickLabel, role = Role.Button, onClick = onClick)
        .sizeIn(minWidth = 48.dp, minHeight = 48.dp),
        contentAlignment = Alignment.Center) {
        Surface(shape = shape,
            color = if (enabled) lerp(colors.surface, colors.primaryContainer, .26f) else visuals.materials.chrome,
            border = BorderStroke(1.dp, if (enabled) ink.copy(alpha = .22f) else visuals.materials.hairline)) {
            Text(label, Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                style = MaterialTheme.typography.labelLarge, color = ink)
        }
    }
}

@Composable
internal fun NimWaiting(shape: Int, stage: String = "",
    motion: Boolean = LocalSunaroVisuals.current.microFx.breathingGlow && !rememberReduceMotion()) {
    val c = MaterialTheme.colorScheme
    val outline = RoundedCornerShape(17.dp, 22.dp, 22.dp, 22.dp)
    val fill = Brush.linearGradient(listOf(c.surface, lerp(c.surface, c.secondaryContainer, .24f)))
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Jelly(shape, Modifier.size(36.dp), lively = motion)
        Row(Modifier.clip(outline).background(fill)
            .border(.5.dp, c.outlineVariant.copy(alpha = .32f), outline)
            .padding(horizontal = 15.dp, vertical = 12.dp)
            .semantics(mergeDescendants = true) { if (stage.isEmpty()) contentDescription = uiString(R.string.ui_nim_bubbles_nim_thinking) },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (stage.isNotBlank()) {
                val icon = when (stage) {
                    uiString(R.string.ui_connector_chat_state_reading_file),
                    uiString(R.string.ui_connector_chat_reading_local_draft),
                    uiString(R.string.ui_connector_chat_save_local_draft),
                    uiString(R.string.ui_connector_chat_drafting_email) -> SunaroIcons.Note
                    uiString(R.string.ui_connector_chat_organizing_calendar_tasks_mail),
                    uiString(R.string.ui_connector_calendar_view_calendar) -> PreferenceIcons.Clock
                    uiString(R.string.ui_connector_chat_state_review_submit_email) -> SunaroIcons.ArrowUp
                    else -> SunaroIcons.Envelope
                }
                SunaroIcon(icon, null, size = 17.dp, tint = accentInk())
                Text(stage, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.labelLarge,
                    color = c.onSurface)
            }
            val phase = if (motion) rememberInfiniteTransition(label = "等待").animateFloat(
                0f, 3f, infiniteRepeatable(tween(1050, easing = LinearEasing)), label = "进度") else null
            repeat(3) { i ->
                val strength = if (phase == null) .65f else
                    .24f + .76f * (1f - kotlin.math.abs((phase.value + 3f - i) % 3f - 1f)).coerceIn(0f, 1f)
                Box(Modifier.size(6.dp).background(c.primary.copy(alpha = strength), CircleShape))
            }
        }
    }
}

@Composable
internal fun ReplySuggestions(
    chat: ConnectorChat,
    label: String = uiString(R.string.ui_nim_bubbles_suggested_replies),
    enabled: Boolean = !chat.busy && !chat.replacing
) {
    val suggestions = chat.suggestions
    if (suggestions.isEmpty()) return
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, Modifier.padding(start = 2.dp), style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(0.dp)) {
            suggestions.forEach { command ->
                SuggestionChip(
                    onClick = { chat.accept(command, null) },
                    label = { Text(replyLabel(command), style = MaterialTheme.typography.labelMedium) },
                    enabled = enabled
                )
            }
        }
    }
}

@Composable
internal fun DraftCard(chat: ConnectorChat, draft: MailDraft, avatar: Int) {
    val sender = chat.sender ?: chat.selected?.account ?: return
    var expanded by remember(chat.sender, chat.selected) { mutableStateOf(false) }
    var original by remember(chat.selected) { mutableStateOf(false) }
    val allowed = chat.captureAllowed()
    var review by remember(draft, chat.replacing, chat.captureAllowed) { mutableStateOf<MailDraft?>(null) }
    val colors = MaterialTheme.colorScheme
    val visuals = LocalSunaroVisuals.current
    val shape = RoundedCornerShape(22.dp)
    // The click handler also checks the device clock, even between frame updates.
    val currentChoice = chat.dateChoice
    val choice by produceState(currentChoice, draft, currentChoice) {
        value = currentChoice
        while (true) {
            kotlinx.coroutines.delay(15_000)
            value = chat.dateChoice
        }
    }
    val decision = choice.takeIf { allowed }
    val editable = allowed && !chat.busy && !chat.replacing
    val ready = editable && !chat.manage && choice == null && draft.validTo && draft.validSubject && draft.validBody && draft.body.isNotBlank()
    val windowWidth = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.width
    val lane = if (windowWidth >= with(androidx.compose.ui.platform.LocalDensity.current) { 360.dp.roundToPx() }) 44.dp else 4.dp
    val briefNote = chat.brief && chat.sender == null
    val selectedRow = chat.selected
    val sourceLine = if (chat.sender != null) uiString(R.string.ui_nim_bubbles_new_email_unsent) else selectedRow?.let { row ->
        uiString(R.string.ui_nim_bubbles_reply) + row.header.from.ifBlank { uiString(R.string.ui_nim_bubbles_original_sender) } + " · " + row.header.subject.ifBlank { uiString(R.string.ui_connector_chat_cards_no_subject) }
    } ?: uiString(R.string.ui_nim_bubbles_new_email_unsent)
    Box(Modifier.fillMaxWidth().padding(start = lane, end = 8.dp), contentAlignment = Alignment.TopStart) {
        Column(Modifier.widthIn(max = 520.dp).fillMaxWidth()
            .shadow(1.dp, shape).clip(shape)
            .background(Brush.linearGradient(listOf(
                lerp(colors.surface, colors.primaryContainer, if (visuals.isDark) .34f else .30f),
                colors.surface,
                lerp(colors.surface, colors.secondaryContainer, if (visuals.isDark) .18f else .14f)
            )))
            .border(1.dp, colors.primary.copy(alpha = if (visuals.isDark) .24f else .16f), shape)
            .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (chat.busy) Jelly(avatar, Modifier.size(32.dp), lively = true)
                else Box(Modifier.size(32.dp).background(colors.primaryContainer, CircleShape),
                    contentAlignment = Alignment.Center) {
                    SunaroIcon(SunaroIcons.Envelope, null, tint = colors.onPrimaryContainer, size = 17.dp)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(if (chat.sender != null) uiString(R.string.ui_nim_bubbles_new_draft) else uiString(R.string.ui_nim_bubbles_reply_draft),
                            style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
                        DraftBadge()
                    }
                    if (briefNote) Text(stringResource(R.string.ui_nim_bubbles_preference_brief), style = MaterialTheme.typography.labelSmall, color = accentInk())
                    Text(sourceLine, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (chat.selected != null) TextButton(
                        onClick = { original = !original; if (original) expanded = false },
                        enabled = editable,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                    ) { Text(if (original) uiString(R.string.ui_capture_sheet_collapse) else uiString(R.string.ui_capture_sheet_original_email), style = MaterialTheme.typography.labelLarge) }
                    TextButton(
                        onClick = { expanded = !expanded; if (expanded) original = false },
                        enabled = editable,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                    ) { Text(if (expanded) uiString(R.string.ui_nim_bubbles_preview) else uiString(R.string.ui_nim_bubbles_edit), style = MaterialTheme.typography.labelLarge) }
                }
            }
            AnimatedVisibility(original && chat.selected != null,
                enter = expandVertically(spring(.83f, 400f), expandFrom = Alignment.Top) + fadeIn(),
                exit = shrinkVertically(spring(stiffness = 520f), shrinkTowards = Alignment.Top) + fadeOut()) {
                chat.selected?.let { row -> DraftOriginalInset(row, chat.body) }
            }
            if (chat.time.isNotEmpty()) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SunaroIcon(PreferenceIcons.Clock, null, size = 14.dp, tint = accentInk(),
                    modifier = Modifier.padding(top = 2.dp))
                Text(chat.time, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant)
            }
            if (!expanded) {
                // A clipped preview requires the explicit review dialog. Bind approval to this exact revision.
                key(draft, chat.busy, chat.pending, chat.question) {
                    Column(Modifier.fillMaxWidth().onGloballyPositioned { layout ->
                        val visible = layout.boundsInWindow()
                        if (visible.height >= layout.size.height - 1 && visible.width >= layout.size.width - 1)
                            chat.previewed(draft, sender)
                    }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        DraftMetaLine(uiString(R.string.ui_nim_bubbles_from), sender.address)
                        DraftMetaLine(uiString(R.string.ui_nim_bubbles_to), draft.to.ifBlank { uiString(R.string.ui_nim_bubbles_enter_recipient) }, muted = draft.to.isBlank(), strong = true)
                        Text(draft.subject.ifBlank { uiString(R.string.ui_nim_bubbles_enter_subject) }, Modifier.padding(top = 4.dp),
                            style = MaterialTheme.typography.titleLarge,
                            color = if (draft.subject.isBlank()) colors.onSurfaceVariant else colors.onSurface)
                        HorizontalDivider(Modifier.padding(vertical = 2.dp),
                            color = colors.outlineVariant.copy(alpha = if (visuals.isDark) .55f else .75f))
                        SelectionContainer {
                            Text(draft.body.ifBlank { uiString(R.string.ui_nim_bubbles_tell_me_what_say_i) }, Modifier.fillMaxWidth(),
                                style = MaterialTheme.typography.bodyLarge,
                                color = if (draft.body.isBlank()) colors.onSurfaceVariant else colors.onSurface)
                        }
                    }
                }
            }
            AnimatedVisibility(expanded,
                enter = expandVertically(spring(.76f, 380f), expandFrom = Alignment.Top) + fadeIn(),
                exit = shrinkVertically(spring(.91f, 510f), shrinkTowards = Alignment.Top) + fadeOut()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (chat.sender != null) {
                        val invalidTo = draft.to.isNotEmpty() && !draft.validTo
                        OutlinedTextField(draft.to, { chat.revise(draft.copy(to = it.trim())) }, Modifier.fillMaxWidth(),
                            enabled = editable, label = { Text(stringResource(R.string.ui_nim_bubbles_to)) }, singleLine = true, isError = invalidTo,
                            supportingText = if (invalidTo) {
                                { Text(stringResource(R.string.ui_nim_bubbles_check_email_address)) }
                            } else null)
                    } else DraftMetaLine(uiString(R.string.ui_nim_bubbles_to), draft.to, strong = true)
                    val invalidSubject = draft.subject.isNotEmpty() && !draft.validSubject
                    OutlinedTextField(draft.subject, { chat.revise(draft.copy(subject = it)) },
                        Modifier.fillMaxWidth(), enabled = editable, singleLine = true, label = { Text(stringResource(R.string.ui_nim_bubbles_subject)) },
                        isError = invalidSubject,
                        supportingText = {
                            Text(if (invalidSubject) uiString(R.string.ui_nim_bubbles_enter_subject_using_supported_characters)
                            else "${draft.subject.length}/${MailDraft.SUBJECT_LIMIT}")
                        })
                    val invalidBody = draft.body.isNotEmpty() && !draft.validBody
                    OutlinedTextField(draft.body, { chat.revise(draft.copy(body = it)) }, Modifier.fillMaxWidth(),
                        enabled = editable, placeholder = { Text(stringResource(R.string.ui_nim_bubbles_enter_message)) },
                        isError = invalidBody, minLines = 3, maxLines = 7,
                        supportingText = {
                            Text(if (invalidBody) uiString(R.string.ui_nim_bubbles_body_too_long_contains_unsupported, draft.body.length, MailDraft.BODY_LIMIT)
                            else "${draft.body.length}/${MailDraft.BODY_LIMIT}")
                        })
                }
            }
            if (!expanded && decision != null && !chat.replacing) {
                val callout = RoundedCornerShape(14.dp)
                Column(Modifier.fillMaxWidth().clip(callout)
                    .background(colors.errorContainer.copy(alpha = if (visuals.isDark) .42f else .55f))
                    .border(.5.dp, colors.error.copy(alpha = if (visuals.isDark) .32f else .22f), callout)
                    .padding(start = 12.dp, end = 8.dp, top = 10.dp, bottom = 2.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(Modifier.padding(end = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SunaroIcon(if (decision.unclearHalfDay) PreferenceIcons.Clock else SunaroIcons.Help, null,
                            size = 16.dp, tint = colors.error.readable(), modifier = Modifier.padding(top = 2.dp))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(stringResource(R.string.ui_nim_bubbles_confirm_date), style = MaterialTheme.typography.labelLarge, color = colors.onSurface)
                            Text(when {
                                decision.unclearHalfDay -> uiString(R.string.ui_nim_bubbles_am_pm_missing_add_date)
                                decision.past -> uiString(R.string.ui_nim_bubbles_that_time_has_passed_today)
                                else -> uiString(R.string.ui_nim_bubbles_date_missing_add_one)
                            }, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalArrangement = Arrangement.spacedBy(0.dp)) {
                        if (decision.unclearHalfDay) {
                            TextButton({ original = false; expanded = true }) { Text(stringResource(R.string.ui_nim_bubbles_add_time)) }
                        } else {
                            TextButton({ chat.resolveDate(draft, decision, true) }) { Text(stringResource(R.string.ui_nim_bubbles_change) + decision.next) }
                        }
                        TextButton({ chat.resolveDate(draft, decision, false) }) { Text(stringResource(R.string.ui_nim_bubbles_keep_original)) }
                    }
                }
            }
            if (!expanded && decision == null && !chat.replacing && draft.body.isNotBlank()) {
                ReplySuggestions(chat, label = uiString(R.string.ui_nim_bubbles_quick_edits))
            }
            val hint = when {
                !allowed && !chat.manage -> uiString(R.string.ui_nim_bubbles_nim_paused_draft_stays_here)
                chat.message.isNotBlank() -> chat.message
                chat.pending != null -> uiString(R.string.ui_nim_bubbles_decide_whether_check_calendar_first)
                choice != null -> uiString(R.string.ui_nim_bubbles_choose_date_before_reviewing_email)
                !ready -> uiString(R.string.ui_nim_bubbles_enter_valid_address_subject_body)
                expanded -> uiString(R.string.ui_nim_bubbles_leaving_switching_apps_clears_unsaved)
                chat.canConfirmInChat -> uiString(R.string.ui_nim_bubbles_ready_confirmation)
                else -> uiString(R.string.ui_nim_bubbles_tap_review_see_full_message)
            }
            val confirmHint = chat.canConfirmInChat && chat.message.isBlank() && ready && !expanded && decision == null
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (confirmHint) SunaroIcon(SunaroIcons.Check, null, size = 14.dp, tint = accentInk(),
                    modifier = Modifier.padding(top = 2.dp))
                Text(hint, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                    color = if (confirmHint) colors.onSurface else colors.onSurfaceVariant)
            }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(chat::closeDraft, enabled = !chat.busy) { Text(stringResource(R.string.ui_connector_chat_cards_close)) }
                    if (chat.sender != null) TextButton({ chat.save(draft) }, enabled = ready) { Text(stringResource(R.string.ui_nim_bubbles_save)) }
                }
                if (!expanded && chat.canConfirmInChat && ready) {
                    Button({ chat.confirmVisible(draft, sender) }) { Text(stringResource(R.string.ui_nim_bubbles_send_as_shown)) }
                } else {
                    Button({ review = draft }, enabled = ready && chat.pending == null) { Text(stringResource(R.string.ui_nim_bubbles_review)) }
                }
            }
        }
    }
    if (allowed && review === draft && choice == null && !chat.replacing) {
        val scroll = rememberScrollState()
        val density = androidx.compose.ui.platform.LocalDensity.current
        var through by remember(scroll.viewportSize, scroll.maxValue, density.fontScale) { mutableIntStateOf(0) }
        LaunchedEffect(scroll, scroll.viewportSize, scroll.maxValue, density.fontScale) {
            snapshotFlow { scroll.value to scroll.viewportSize }.collect { (offset, height) ->
                through = reviewedThrough(through, offset, height)
            }
        }
        val complete = scroll.viewportSize > 0 && scroll.maxValue != Int.MAX_VALUE &&
            through >= scroll.maxValue + scroll.viewportSize
        AlertDialog(onDismissRequest = { review = null },
            title = { Text(if (complete) uiString(R.string.ui_nim_bubbles_send_email) else uiString(R.string.ui_nim_bubbles_scroll_review_entire_email)) },
            text = {
                Text(stringResource(R.string.ui_nim_bubbles_from_2) + sender.address + uiString(R.string.ui_nim_bubbles_nto) + draft.to + uiString(R.string.ui_nim_bubbles_nsubject) +
                    draft.subject + "\n\n" + draft.body, Modifier.verticalScroll(scroll))
            },
            confirmButton = {
                Button({
                    chat.confirmDialog(draft, sender, complete)
                    review = null
                }, enabled = complete && ready && chat.pending == null && !chat.manage) { Text(stringResource(R.string.ui_nim_bubbles_confirm_send)) }
            }, dismissButton = { TextButton({ review = null }) { Text(stringResource(R.string.ui_morning_review_keep_editing)) } })
    }
}

@Composable
private fun DraftBadge() {
    val visuals = LocalSunaroVisuals.current
    val ink = accentInk()
    Surface(shape = SunaroRadius.Pill, color = ink.copy(alpha = if (visuals.isDark) .14f else .09f),
        border = BorderStroke(.5.dp, ink.copy(alpha = if (visuals.isDark) .32f else .26f))) {
        Text(stringResource(R.string.ui_nim_bubbles_draft_unsent), Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall, color = ink)
    }
}

@Composable
private fun Color.readable(): Color {
    val colors = MaterialTheme.colorScheme
    return if (LocalSunaroVisuals.current.isDark) this else lerp(this, colors.onSurface, .28f)
}

@Composable
private fun DraftMetaLine(label: String, value: String, muted: Boolean = false, strong: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, Modifier.widthIn(min = 38.dp).padding(top = 2.dp),
            style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
        Text(value, Modifier.weight(1f),
            style = if (strong) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodySmall,
            color = if (muted) colors.onSurfaceVariant else colors.onSurface)
    }
}

@Composable
private fun DraftOriginalInset(row: AccountHeader, body: MailBody?) {
    val colors = MaterialTheme.colorScheme
    val visuals = LocalSunaroVisuals.current
    val inset = RoundedCornerShape(14.dp)
    Column(Modifier.fillMaxWidth().clip(inset)
        .background(colors.surfaceVariant.copy(alpha = if (visuals.isDark) .34f else .42f))
        .border(.5.dp, visuals.materials.hairline, inset)
        .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(row.header.subject.ifBlank { uiString(R.string.ui_connector_chat_cards_no_subject) }, style = MaterialTheme.typography.titleSmall,
            color = colors.onSurface)
        Text(listOf(row.header.from, row.header.date, uiString(R.string.ui_nim_bubbles_inbox) + row.account.address)
            .filter { it.isNotBlank() }.joinToString("\n"),
            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        HorizontalDivider(color = visuals.materials.hairline)
        if (body == null) {
            Text(stringResource(R.string.ui_nim_bubbles_body_unread_unavailable_reopen_email),
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        } else {
            SelectionContainer {
                Text(body.text?.takeIf { it.isNotBlank() } ?: uiString(R.string.ui_connector_chat_cards_no_body_display), Modifier.fillMaxWidth(),
                    style = MaterialTheme.typography.bodyLarge, color = colors.onSurface)
            }
            if (body.firstPartOnly) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SunaroIcon(SunaroIcons.Help, null, size = 14.dp, tint = colors.onSurfaceVariant.readable(),
                    modifier = Modifier.padding(top = 2.dp))
                Text(stringResource(R.string.ui_connector_chat_cards_only_first_mime_section_was),
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
        }
    }
}

/** Only contiguous coverage counts. A jump to the end must not skip unseen lines. */
internal fun reviewedThrough(previous: Int, offset: Int, height: Int): Int =
    if (offset <= previous && height > 0) maxOf(previous, offset + height) else previous

// These phrases are local parser inputs. Only the chip label follows the UI locale.
@Composable
private fun replyLabel(command: String) = when (command) {
    "以后回复简短些" -> stringResource(R.string.ui_reply_use_shorter_replies)
    "更礼貌些" -> stringResource(R.string.ui_reply_more_polite)
    "再简短些" -> stringResource(R.string.ui_reply_shorter)
    "稍后确认" -> stringResource(R.string.ui_reply_confirm_later)
    "委婉拒绝" -> stringResource(R.string.ui_reply_decline_politely)
    "请求改期" -> stringResource(R.string.ui_reply_reschedule)
    "确认收到" -> stringResource(R.string.ui_reply_acknowledge)
    "表达感谢" -> stringResource(R.string.ui_reply_say_thanks)
    "先不承诺" -> stringResource(R.string.ui_reply_make_no_commitment)
    else -> command
}
