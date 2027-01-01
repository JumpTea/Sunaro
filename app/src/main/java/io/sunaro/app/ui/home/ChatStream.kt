// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

import io.sunaro.app.uiString
import androidx.compose.animation.animateContentSize
import io.sunaro.app.ui.shell.rememberReduceMotion
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import io.sunaro.app.ui.theme.rememberActionHaptic
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.core.agent.AgentTask
import io.sunaro.app.core.brain.ChatLine
import io.sunaro.app.core.brain.ChatLineKind
import io.sunaro.app.core.brain.ChatRole
import io.sunaro.app.core.brain.MoodTagParser
import io.sunaro.app.core.evolution.Feedback
import io.sunaro.app.ui.components.ChromeIconButton
import io.sunaro.app.core.live.visibleLiveDetail
import io.sunaro.app.ui.components.SimpleMarkdownView
import io.sunaro.app.ui.fx.pressScale
import io.sunaro.app.ui.theme.SunaroIcon
import io.sunaro.app.ui.theme.SunaroIcons
import io.sunaro.app.ui.theme.SunaroMotion
import io.sunaro.app.ui.theme.SunaroRadius
import io.sunaro.app.ui.theme.SunaroSpace
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.sin

@Composable
fun ChatStream(
    lines: List<ChatLine>,
    onFeedback: (paramKey: String?, feedback: Feedback) -> Unit,
    onHandoff: (AgentTask) -> Unit,
    modifier: Modifier = Modifier,
    onNoticeFeedback: ((lineId: String, paramKey: String?, feedback: Feedback) -> Unit)? = null,
    onRetry: ((lineId: String, prompt: String) -> Unit)? = null,
    emptyContent: (@Composable () -> Unit)? = null,
    onReadingChanged: (Boolean) -> Unit = {},
    onCopied: () -> Unit = {},
    onOlder: (() -> Unit)? = null,
    afterReply: (@Composable () -> Unit)? = null,
) {
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val dismissKeyboard: () -> Unit = {
        focus.clearFocus()
        keyboard?.hide()
    }
    val transcript = modifier.fillMaxWidth().pointerInput(focus, keyboard) {
        detectTapGestures(onTap = { dismissKeyboard() })
    }
    if (lines.isEmpty()) {
        LaunchedEffect(Unit) { onReadingChanged(false) }
        Box(modifier = transcript, contentAlignment = Alignment.BottomStart) {
            emptyContent?.invoke()
        }
        return
    }

    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val dragged by listState.interactionSource.collectIsDraggedAsState()
    var reading by remember { mutableStateOf(false) }
    val tolerance = with(LocalDensity.current) { 72.dp.roundToPx() }
    val nearBottom by remember(listState, tolerance) { derivedStateOf {
        val layout = listState.layoutInfo
        val last = layout.visibleItemsInfo.lastOrNull()
        !listState.canScrollForward || (last != null && last.index == layout.totalItemsCount - 1 &&
            last.offset + last.size + layout.afterContentPadding - layout.viewportEndOffset <= tolerance)
    } }
    val viewport by remember { derivedStateOf { listState.layoutInfo.viewportSize } }
    val tailHeight by remember(listState) { derivedStateOf {
        val layout = listState.layoutInfo
        layout.visibleItemsInfo.lastOrNull()?.takeIf { it.index == layout.totalItemsCount - 1 }?.size
    } }
    val showScrollToBottom = reading && !nearBottom
    val latestUser = lines.lastOrNull { it.role == ChatRole.USER }?.id

    // Only manual scrolling detaches the reader. Stream growth can also make canScrollForward true.
    LaunchedEffect(dragged) {
        if (dragged) {
            reading = true
            dismissKeyboard()
        }
    }
    LaunchedEffect(dragged, listState.isScrollInProgress, nearBottom) {
        if (!dragged && !listState.isScrollInProgress && nearBottom) reading = false
    }
    LaunchedEffect(latestUser) { reading = false }
    LaunchedEffect(reading) { onReadingChanged(reading) }
    val tail = lines.last()
    // The actual viewport follows IME animation, multiline input and the dock.
    LaunchedEffect(tail.id, tail.text, tail.tags["voiceExpanded"], tailHeight, tail.thinking, tail.streaming,
        afterReply != null, viewport, reading, dragged) {
        if (!reading && !dragged) listState.scrollToItem(lines.lastIndex, scrollOffset = Int.MAX_VALUE / 2)
    }

    Box(modifier = transcript) {
        LazyColumn(
            state = listState,
            // Keep the entire button hit area outside the scrollable viewport.
            modifier = Modifier.fillMaxSize().padding(bottom = if (showScrollToBottom) 60.dp else 0.dp),
            contentPadding = PaddingValues(start = SunaroSpace.gutter, end = SunaroSpace.gutter, top = SunaroSpace.lg, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(SunaroSpace.lg, Alignment.Bottom)
        ) {
            items(items = lines, key = { it.id }) { line ->
                if (onOlder != null && line.id == lines.first().id) {
                    androidx.compose.material3.TextButton(onClick = onOlder, modifier = Modifier.fillMaxWidth()) {
                        Text(androidx.compose.ui.res.stringResource(io.sunaro.app.R.string.history_older))
                    }
                }
                Box(
                    modifier = Modifier.animateItem(
                        fadeInSpec = SunaroMotion.enter(),
                        placementSpec = SunaroMotion.expressiveSpring(),
                        fadeOutSpec = SunaroMotion.exit()
                    )
                ) {
                    ChatBubble(
                        line = line,
                        onFeedback = { paramKey, fb ->
                            if (onNoticeFeedback != null) {
                                onNoticeFeedback(line.id, paramKey, fb)
                            } else {
                                onFeedback(paramKey, fb)
                            }
                        },
                        onRetry = onRetry,
                        onHandoff = onHandoff,
                        onTap = dismissKeyboard,
                        onCopied = onCopied
                    )
                }
                if (line.id == tail.id) afterReply?.invoke()
            }
        }

        if (listState.canScrollBackward) {
            val bgColor = MaterialTheme.colorScheme.background
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(24.dp)
                    .align(Alignment.TopCenter)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(bgColor.copy(alpha = 0.92f), bgColor.copy(alpha = 0f))
                        )
                    )
            )
        }

        if (showScrollToBottom) {
            ChromeIconButton(
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = SunaroSpace.gutter, bottom = 12.dp),
                icon = SunaroIcons.ChevronDown,
                contentDescription = stringResource(R.string.cd_scroll_to_bottom),
                container = LocalSunaroVisuals.current.materials.glass,
                onClick = {
                    scope.launch {
                        listState.animateScrollToItem(lines.lastIndex, scrollOffset = Int.MAX_VALUE / 2)
                        reading = false
                    }
                },
                size = 48.dp,
                iconSize = 20.dp
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChatBubble(
    line: ChatLine,
    onFeedback: (String?, Feedback) -> Unit,
    onHandoff: (AgentTask) -> Unit,
    onCopied: () -> Unit,
    onTap: () -> Unit,
    onRetry: ((lineId: String, prompt: String) -> Unit)? = null
) {
    val visuals = LocalSunaroVisuals.current
    val context = LocalContext.current
    val tap = rememberActionHaptic()
    val copyLabel = stringResource(R.string.home_copy_message)
    val isUser = line.role == ChatRole.USER

    val copyText: (String) -> Unit = { text ->
        if (text.isNotBlank()) {
            val cm = context.getSystemService(android.content.ClipboardManager::class.java)
            cm?.setPrimaryClip(android.content.ClipData.newPlainText("Sunaro", text))
            tap()
            onCopied()
        }
    }
    val expanded = MoodTagParser.stripAll(line.tags["voiceExpanded"].orEmpty()).second
        .visibleLiveDetail(line.streaming || line.tags["liveInterrupted"] == "true")
    val displayText = if (!isUser && line.kind == ChatLineKind.TEXT) MoodTagParser.stripAll(line.text).second else line.text
    val copyAction = { copyText(if (expanded.isBlank()) displayText else displayText + "\n\n" + expanded) }

    if (isUser) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Spacer(Modifier.fillMaxWidth(0.22f))
            Column(
                modifier = Modifier
                    .widthIn(max = 440.dp)
                    .clip(SunaroRadius.Lg)
                    .background(visuals.materials.userBubble)
                    .combinedClickable(onClick = onTap, onLongClickLabel = copyLabel, onLongClick = copyAction, hapticFeedbackEnabled = false)
                    .padding(horizontal = 16.dp, vertical = 10.dp)
            ) {
                val attachments = remember(line.tags["attachments"]) {
                    io.sunaro.app.core.vault.SentAttachment.from(line.tags["attachments"])
                }
                io.sunaro.app.ui.components.SentAttachments(attachments)
                val source = when (line.tags["source"]) {
                    "voice" -> R.string.history_live_source_voice
                    "vision" -> R.string.live_vision
                    else -> null
                }
                if (source != null) Text(
                    stringResource(source), style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = line.text,
                    style = MaterialTheme.typography.bodyLarge.copy(lineHeight = MaterialTheme.typography.bodyLarge.fontSize * 1.4f),
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
        return
    }

    if ((line.thinking || line.streaming) && line.text.isBlank() && expanded.isBlank()) {
        HumanTypingIndicator(modifier = Modifier.padding(vertical = 10.dp, horizontal = 2.dp))
        return
    }

    Column(
        modifier = Modifier
            .widthIn(max = 560.dp)
            .fillMaxWidth()
            .combinedClickable(onClick = onTap, onLongClickLabel = copyLabel, onLongClick = copyAction, hapticFeedbackEnabled = false)
    ) {
        val label = when (line.kind) {
            ChatLineKind.NOTICE -> stringResource(R.string.label_notice_badge)
            ChatLineKind.HANDOFF -> stringResource(R.string.label_handoff_badge)
            else -> null
        }
        if (label != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                SunaroIcon(
                    icon = SunaroIcons.Sparkle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    size = 14.dp
                )
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    color = visuals.muted
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
        } else {
            ChatByline(line)
        }

        val bodyColor = MaterialTheme.colorScheme.onBackground.copy(alpha = if (visuals.isDark) 0.92f else 1f)
        val voice = line.tags["source"] == "voice"
        val animate = voice && !rememberReduceMotion()
        val visible = if (animate && line.tags["realtime"] != "true")
            spokenText(line.id, displayText, line.streaming) else displayText
        Column(if (animate) Modifier.animateContentSize(animationSpec = SunaroMotion.expressiveSpring()) else Modifier) {
            if (visible.isNotBlank()) {
                if (line.kind == ChatLineKind.TEXT && !line.streaming && (!voice || visible == displayText)) {
                    SimpleMarkdownView(markdown = displayText, textColor = bodyColor)
                } else {
                    Text(visible, style = MaterialTheme.typography.bodyLarge.copy(
                        lineHeight = MaterialTheme.typography.bodyLarge.fontSize * 1.62f), color = bodyColor)
                }
                if (expanded.isNotBlank()) Spacer(Modifier.height(24.dp))
            }
        }
        if (expanded.isNotBlank()) {
            SimpleMarkdownView(markdown = expanded, textColor = bodyColor)
        }
        if (line.tags["liveInterrupted"] == "true") {
            Spacer(Modifier.height(8.dp))
            Text(stringResource(R.string.live_reply_interrupted), style = MaterialTheme.typography.labelMedium,
                color = visuals.muted)
        }

        val retryPrompt = line.tags["retryPrompt"]
        if (line.tags["error"] == "true" && !retryPrompt.isNullOrBlank() && onRetry != null) {
            Spacer(modifier = Modifier.height(10.dp))
            ActionChip(
                text = uiString(R.string.ui_chat_stream_retry),
                onClick = { onRetry(line.id, retryPrompt) }
            )
        }

        if (line.kind == ChatLineKind.NOTICE && !line.tags["param"].isNullOrBlank()) {
            Spacer(modifier = Modifier.height(12.dp))
            val recordedFb = line.tags["feedback"]
            if (recordedFb != null) {
                Text(
                    text = if (recordedFb == Feedback.ACCEPT.name) uiString(R.string.ui_chat_stream_preference_saved) else uiString(R.string.ui_chat_stream_trigger_sensitivity_reduced),
                    style = MaterialTheme.typography.labelMedium,
                    color = visuals.muted
                )
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ActionChip(
                        text = stringResource(R.string.chip_feedback_accept),
                        onClick = { onFeedback(line.tags["param"], Feedback.ACCEPT) }
                    )
                    ActionChip(
                        text = stringResource(R.string.chip_feedback_reject),
                        onClick = { onFeedback(line.tags["param"], Feedback.REJECT_TOO_EAGER) }
                    )
                }
            }
        }

        if (line.kind == ChatLineKind.HANDOFF && line.task != null) {
            Spacer(modifier = Modifier.height(12.dp))
            ActionChip(
                text = stringResource(R.string.action_handoff_dshgo),
                highlighted = true,
                onClick = { onHandoff(line.task) }
            )
        }
    }
}

/** Smooth batched tokens without delaying audio or replaying an already saved reply. */
@Composable
private fun spokenText(id: String, text: String, streaming: Boolean): String {
    var shown by remember(id) { mutableStateOf(if (streaming) "" else text) }
    LaunchedEffect(id, text) {
        if (!text.startsWith(shown)) shown = text
        while (shown.length < text.length) {
            var end = shown.length
            val minimum = end + 1 + (text.length - end) / 12
            while (end < minimum && end < text.length) {
                val first = text.codePointAt(end)
                end += Character.charCount(first)
                if (first in 33..126) while (end < text.length && text[end].code in 33..126) end++
                while (end < text.length && text[end].isWhitespace()) end++
            }
            shown = text.take(end)
            if (end < text.length) kotlinx.coroutines.delay(24)
        }
    }
    return shown
}

@Composable
private fun HumanTypingIndicator(modifier: Modifier = Modifier) {
    val visuals = LocalSunaroVisuals.current
    val transition = rememberInfiniteTransition(label = "human_typing")
    val phaseState = transition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "typing_phase"
    )

    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        for (i in 0..2) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .graphicsLayer {
                        val wave = (sin(phaseState.value - i * 0.9f) + 1f) * 0.5f
                        alpha = 0.25f + 0.6f * wave
                    }
                    .clip(CircleShape)
                    .background(visuals.muted)
            )
        }
    }
}

/** Suggestion / action pill. Neutral by default, ink-filled when [highlighted]. */
@Composable
internal fun ActionChip(
    text: String,
    highlighted: Boolean = false,
    onClick: () -> Unit
) {
    val visuals = LocalSunaroVisuals.current
    val m = visuals.materials
    val interaction = remember { MutableInteractionSource() }
    val bg = if (highlighted) m.ink else m.card
    val fg = if (highlighted) m.onInk else MaterialTheme.colorScheme.onSurface

    Box(
        modifier = Modifier
            .pressScale(interaction, pressedScale = 0.95f)
            .then(
                if (!visuals.isDark && !highlighted) {
                    Modifier.shadow(2.dp, SunaroRadius.Pill, ambientColor = m.shadow, spotColor = m.shadow)
                } else {
                    Modifier
                }
            )
            .clip(SunaroRadius.Pill)
            .background(bg)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            color = fg
        )
    }
}
