// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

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
    speaker: String = if (mine) "我" else "Nim", first: Boolean = true, last: Boolean = true,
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
                    onLongClickLabel = "消息操作", onLongClick = { menu = true },
                    onClickLabel = "消息操作", onClick = { menu = true }) else Modifier)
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
        NimPlan.Brief -> SunaroIcons.Sun to "今日简报"
        NimPlan.Document -> SunaroIcons.Note to "文件"
        is NimPlan.External -> SunaroIcons.Link to plan.action.label
        NimPlan.Devices -> SunaroIcons.Home to "家居"
        NimPlan.Photo -> SunaroIcons.Photo to "照片"
        NimPlan.Agenda -> SunaroIcons.Check to "待办"
        is NimPlan.Search -> SunaroIcons.Search to "本机搜索"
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
            val tasks = if (chat.message == "当前没有待处理的提醒或清单。") "暂无待办" else chat.message
            val sections = listOf(
                Triple("日程", PreferenceIcons.Clock, chat.time.removePrefix("日历 · ").ifBlank { "未读取日历" }),
                Triple("来信", SunaroIcons.Envelope, chat.summary.ifBlank { "未查看来信" }),
                Triple("待办", SunaroIcons.Check, tasks)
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
        if (chat.rows.isNotEmpty()) add("看第1封" to "读第一封")
        add("明天空档" to "明天下午有哪些空档？")
        add("处理待办" to "还剩什么")
    }
    val briefTasks = chat.message
    val colors = MaterialTheme.colorScheme
    Column(Modifier.padding(start = 44.dp, end = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("接着问", Modifier.padding(start = 2.dp), style = MaterialTheme.typography.labelSmall,
            color = colors.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)) {
            actions.forEach { (label, command) ->
                LocalQuickChip(label, enabled = !chat.busy, onClickLabel = label) {
                    if (command == "还剩什么") {
                        chat.accept(command, null) { plan ->
                            if (plan == NimPlan.Agenda) briefTasks.ifBlank { "当前没有待处理的提醒或清单。" }
                            else "此功能暂不可用。"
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
            .semantics(mergeDescendants = true) { if (stage.isEmpty()) contentDescription = "Nim 正在思考" },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (stage.isNotBlank()) {
                val icon = when {
                    "文件" in stage -> SunaroIcons.Note
                    "日历" in stage -> PreferenceIcons.Clock
                    "提交" in stage -> SunaroIcons.ArrowUp
                    "拟写" in stage || "草稿" in stage -> SunaroIcons.Note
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
    label: String = "可以这样回",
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
                    label = { Text(command, style = MaterialTheme.typography.labelMedium) },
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
    val sourceLine = if (chat.sender != null) "新邮件 · 尚未发送" else selectedRow?.let { row ->
        "回复 · " + row.header.from.ifBlank { "原发件人" } + " · " + row.header.subject.ifBlank { "无主题" }
    } ?: "新邮件 · 尚未发送"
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
                        Text(if (chat.sender != null) "新邮件草稿" else "回复草稿",
                            style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
                        DraftBadge()
                    }
                    if (briefNote) Text("偏好：简短", style = MaterialTheme.typography.labelSmall, color = accentInk())
                    Text(sourceLine, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (chat.selected != null) TextButton(
                        onClick = { original = !original; if (original) expanded = false },
                        enabled = editable,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                    ) { Text(if (original) "收起" else "原信", style = MaterialTheme.typography.labelLarge) }
                    TextButton(
                        onClick = { expanded = !expanded; if (expanded) original = false },
                        enabled = editable,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                    ) { Text(if (expanded) "看预览" else "编辑", style = MaterialTheme.typography.labelLarge) }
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
                        DraftMetaLine("发件人", sender.address)
                        DraftMetaLine("收件人", draft.to.ifBlank { "说“收件人改成…”" }, muted = draft.to.isBlank(), strong = true)
                        Text(draft.subject.ifBlank { "说“主题改成…”" }, Modifier.padding(top = 4.dp),
                            style = MaterialTheme.typography.titleLarge,
                            color = if (draft.subject.isBlank()) colors.onSurfaceVariant else colors.onSurface)
                        HorizontalDivider(Modifier.padding(vertical = 2.dp),
                            color = colors.outlineVariant.copy(alpha = if (visuals.isDark) .55f else .75f))
                        SelectionContainer {
                            Text(draft.body.ifBlank { "告诉我想说什么，我来拟稿。" }, Modifier.fillMaxWidth(),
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
                            enabled = editable, label = { Text("收件人") }, singleLine = true, isError = invalidTo,
                            supportingText = if (invalidTo) {
                                { Text("请检查邮箱格式") }
                            } else null)
                    } else DraftMetaLine("收件人", draft.to, strong = true)
                    val invalidSubject = draft.subject.isNotEmpty() && !draft.validSubject
                    OutlinedTextField(draft.subject, { chat.revise(draft.copy(subject = it)) },
                        Modifier.fillMaxWidth(), enabled = editable, singleLine = true, label = { Text("主题") },
                        isError = invalidSubject,
                        supportingText = {
                            Text(if (invalidSubject) "主题不能为空或包含不支持的字符"
                            else "${draft.subject.length}/${MailDraft.SUBJECT_LIMIT}")
                        })
                    val invalidBody = draft.body.isNotEmpty() && !draft.validBody
                    OutlinedTextField(draft.body, { chat.revise(draft.copy(body = it)) }, Modifier.fillMaxWidth(),
                        enabled = editable, placeholder = { Text("输入正文，或说“改成…”") },
                        isError = invalidBody, minLines = 3, maxLines = 7,
                        supportingText = {
                            Text(if (invalidBody) "正文过长或包含不支持的字符（${draft.body.length}/${MailDraft.BODY_LIMIT}）"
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
                            Text("日期需要确认", style = MaterialTheme.typography.labelLarge, color = colors.onSurface)
                            Text(when {
                                decision.unclearHalfDay -> "时间没写明上午或下午。要补充日期和时段吗？"
                                decision.past -> "今天这个时间已过。要改为下面的日期吗？"
                                else -> "还没有写明日期，要补上吗？"
                            }, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalArrangement = Arrangement.spacedBy(0.dp)) {
                        if (decision.unclearHalfDay) {
                            TextButton({ original = false; expanded = true }) { Text("补充时间") }
                        } else {
                            TextButton({ chat.resolveDate(draft, decision, true) }) { Text("改为 " + decision.next) }
                        }
                        TextButton({ chat.resolveDate(draft, decision, false) }) { Text("保留原文") }
                    }
                }
            }
            if (!expanded && decision == null && !chat.replacing && draft.body.isNotBlank()) {
                ReplySuggestions(chat, label = "快捷改写")
            }
            val hint = when {
                !allowed && !chat.manage -> "Nim 已暂停，草稿暂存于当前页面。退出或切到后台会清除未保存内容。"
                chat.message.isNotBlank() -> chat.message
                chat.pending != null -> "先决定是否查看日历。"
                choice != null -> "选择日期后再核对发送。"
                !ready -> "请补全有效地址、主题和正文。"
                expanded -> "退出或切后台会清除未保存内容。"
                chat.canConfirmInChat -> "可说「确认发送」"
                else -> "请点「核对」查看完整内容"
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
                    TextButton(chat::closeDraft, enabled = !chat.busy) { Text("关闭") }
                    if (chat.sender != null) TextButton({ chat.save(draft) }, enabled = ready) { Text("保存") }
                }
                if (!expanded && chat.canConfirmInChat && ready) {
                    Button({ chat.confirmVisible(draft, sender) }) { Text("按此发送") }
                } else {
                    Button({ review = draft }, enabled = ready && chat.pending == null) { Text("核对") }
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
            title = { Text(if (complete) "确认发送邮件？" else "请滚动核对完整邮件") },
            text = {
                Text("发件人　" + sender.address + "\n收件人　" + draft.to + "\n主题　" +
                    draft.subject + "\n\n" + draft.body, Modifier.verticalScroll(scroll))
            },
            confirmButton = {
                Button({
                    chat.confirmDialog(draft, sender, complete)
                    review = null
                }, enabled = complete && ready && chat.pending == null && !chat.manage) { Text("确认发送") }
            }, dismissButton = { TextButton({ review = null }) { Text("继续修改") } })
    }
}

@Composable
private fun DraftBadge() {
    val visuals = LocalSunaroVisuals.current
    val ink = accentInk()
    Surface(shape = SunaroRadius.Pill, color = ink.copy(alpha = if (visuals.isDark) .14f else .09f),
        border = BorderStroke(.5.dp, ink.copy(alpha = if (visuals.isDark) .32f else .26f))) {
        Text("草稿 · 未发送", Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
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
        Text(row.header.subject.ifBlank { "无主题" }, style = MaterialTheme.typography.titleSmall,
            color = colors.onSurface)
        Text(listOf(row.header.from, row.header.date, "收件箱 · " + row.account.address)
            .filter { it.isNotBlank() }.joinToString("\n"),
            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        HorizontalDivider(color = visuals.materials.hairline)
        if (body == null) {
            Text("正文尚未读取或读取失败，可回到原信列表重新打开。",
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        } else {
            SelectionContainer {
                Text(body.text?.takeIf { it.isNotBlank() } ?: "没有可显示的正文。", Modifier.fillMaxWidth(),
                    style = MaterialTheme.typography.bodyLarge, color = colors.onSurface)
            }
            if (body.firstPartOnly) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SunaroIcon(SunaroIcons.Help, null, size = 14.dp, tint = colors.onSurfaceVariant.readable(),
                    modifier = Modifier.padding(top = 2.dp))
                Text("仅显示首段 MIME 正文，未读取其他部分。",
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
        }
    }
}

/** Only contiguous coverage counts. A jump to the end must not skip unseen lines. */
internal fun reviewedThrough(previous: Int, offset: Int, height: Int): Int =
    if (offset <= previous && height > 0) maxOf(previous, offset + height) else previous
