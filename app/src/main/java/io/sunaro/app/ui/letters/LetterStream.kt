// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.stringArrayResource
import io.sunaro.app.core.letters.ResearchOffer
import io.sunaro.app.core.letters.offerAvailable
import androidx.annotation.StringRes
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import io.sunaro.app.R
import io.sunaro.app.core.letters.Letter
import io.sunaro.app.core.letters.Mailbox
import io.sunaro.app.core.letters.TaskBoard
import io.sunaro.app.ui.home.LiveVoiceButton
import io.sunaro.app.ui.home.AppendDictationButton
import io.sunaro.app.ui.shell.canOfferLiveCalls
import io.sunaro.app.ui.shell.LocalPageActive
import io.sunaro.app.ui.theme.*
import kotlinx.coroutines.launch
import io.sunaro.app.core.letters.visibleReceipts

private const val GROUP_WINDOW = 5 * 60_000L

internal fun Letter.follows(previous: Letter?) = previous != null &&
    time - previous.time in 0L until GROUP_WINDOW && mine == previous.mine && dispatch == previous.dispatch &&
    proactive == previous.proactive && thread == previous.thread && taskId.isBlank() && previous.taskId.isBlank() &&
    projectRef.isBlank() && previous.projectRef.isBlank() && previous.offer == null

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ColumnScope.LetterStream(
    box: Mailbox,
    shape: Int,
    read: ((Letter) -> Unit)?,
    inspect: (String) -> Unit,
    project: (String) -> Unit,
    reply: @Composable (io.sunaro.app.core.letters.AgentTaskState) -> Unit,
    research: (ResearchOffer) -> Unit,
    dismiss: (ResearchOffer) -> Unit,
    follow: (String) -> Unit,
    board: TaskBoard? = null,
    remind: ((Letter) -> Unit)? = null,
    stop: ((String) -> Unit)? = null,
    inline: List<InlineTurn> = emptyList(),
    anchor: String? = null,
    reveal: String? = null,
    jumpTo: Letter? = null,
    jumped: () -> Unit = {}
) {
    val messages = remember(box.messages) { box.messages.visibleReceipts() }
    val arrivals = remember { NimArrivals() }
    if (messages.isEmpty() && inline.isEmpty()) {
        SideEffect { arrivals.advance(emptyList()) }
        return
    }
    val tap = rememberActionHaptic()
    val focus = LocalFocusManager.current
    val phases = stringArrayResource(R.array.task_phases)
    val pulses = taskPulses(box.tasks)
    val tasks = remember(box.tasks) { box.tasks.associateBy { it.id } }
    val reports = remember(messages) { buildMap {
        messages.forEachIndexed { i, message ->
            if (message.taskId.isNotBlank() && !message.checklistCheck) put(message.taskId, i)
        }
    } }
    val state = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val tolerance = with(LocalDensity.current) { 72.dp.roundToPx() }
    val farFromBottom by remember(state, tolerance) { derivedStateOf {
        state.firstVisibleItemIndex > 0 || state.firstVisibleItemScrollOffset > tolerance
    } }
    val bottom by remember { derivedStateOf { !state.canScrollBackward } }
    val dragging by state.interactionSource.collectIsDraggedAsState()
    var reading by remember { mutableStateOf(false) }
    LaunchedEffect(dragging, state.isScrollInProgress, farFromBottom) {
        if (dragging) reading = true
        else if (!state.isScrollInProgress && !farFromBottom) reading = false
    }
    // Several bubbles can share a millisecond. Keep keys stable when an older message rolls off.
    val keys = remember(messages) {
        val seen = mutableMapOf<Long, Int>()
        messages.map { line ->
            val number = seen.getOrDefault(line.time, 0)
            seen[line.time] = number + 1
            "${line.time}-$number"
        }
    }
    // Local entries live only in Compose and are never appended to Mailbox or model history.
    val timeline = (messages.indices.map { Triple(messages[it].time, keys[it], it) } +
        inline.mapIndexed { i, turn -> Triple(turn.at, turn.key, -i - 1) }).sortedBy { it.first }.asReversed()
    LaunchedEffect(jumpTo) {
        if (jumpTo != null) {
            val target = messages.indexOfFirst { it === jumpTo }.takeIf { it >= 0 } ?: messages.indexOf(jumpTo)
            val position = timeline.indexOfFirst { it.third == target && target >= 0 }
            if (position >= 0) {
                reading = true
                state.scrollToItem(position)
            }
            jumped()
        }
    }
    val latest = keys.lastOrNull()
    val newest = timeline.first()
    val keyboardVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    // In reverse layout offset zero is the bottom. Never derive follow mode from a
    // transient position while Compose replaces pending → live → recorded rows.
    val followNewest = !reading && !dragging
    val viewport by remember { derivedStateOf { state.layoutInfo.viewportSize } }
    val receipt = inline.firstOrNull { it.key == reveal }?.let { it.key to it.at }
    var revealed by remember { mutableStateOf<Pair<String, Long>?>(null) }
    var alignedAnchor by remember { mutableStateOf<Pair<String?, Long>?>(null) }
    LaunchedEffect(anchor, newest.first, newest.second, latest, inline.size, keyboardVisible, viewport, followNewest,
        receipt, dragging, jumpTo) {
        if (jumpTo != null) {
            revealed = receipt
            return@LaunchedEffect
        }
        // Reveal the result of an explicit action once, even if it was requested while reading older rows.
        // Ordinary incoming messages still respect the reader's position and an active drag always wins.
        if (receipt != null && receipt != revealed && !dragging) {
            val index = timeline.indexOfFirst { it.second == receipt.first }
            if (index >= 0) {
                state.scrollToItem(index)
                revealed = receipt
                return@LaunchedEffect
            }
        }
        if (!followNewest) return@LaunchedEffect
        if (newest.third >= 0 || anchor == null || newest.second == "pending" || newest.second == "feedback" ||
            newest.second == "handoff" || newest.second == reveal ||
            newest.second.startsWith("call-") || newest.second.startsWith("audio-") ||
            newest.second.startsWith("live-") || newest.second.startsWith("personal-")) {
            state.scrollToItem(0)
            return@LaunchedEffect
        }
        if (keyboardVisible) return@LaunchedEffect
        // Explicit connector anchors keep the relevant review controls in view.
        val index = timeline.indexOfFirst { it.second == anchor }
        if (index < 0) return@LaunchedEffect
        val alignmentKey = anchor to newest.first
        if (anchor == "draft" && alignedAnchor == alignmentKey) return@LaunchedEffect
        withFrameNanos { }
        state.scrollToItem(index)
        val info = state.layoutInfo
        val item = info.visibleItemsInfo.find { it.key == anchor } ?: return@LaunchedEffect
        if (anchor != "draft" || item.size > info.viewportSize.height)
            state.scrollToItem(index, item.size - info.viewportSize.height + info.beforeContentPadding + info.afterContentPadding)
        alignedAnchor = alignmentKey
    }
    val visible by remember(state, latest) { derivedStateOf {
        state.layoutInfo.visibleItemsInfo.any { it.key == latest && it.size > 0 }
    } }
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    LaunchedEffect(bottom, visible, box.unread, latest, read != null, lifecycle) {
        if (latest != null && bottom && visible && box.unread && lifecycle.isAtLeast(Lifecycle.State.RESUMED))
            read?.invoke(messages.last())
    }
    // Own the spring above lazy items so recycling a row cannot restart it.
    val pulse = remember { Animatable(1f) }
    val enabled = LocalSunaroVisuals.current.microFx.breathingGlow
    var incoming by remember { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(keys, enabled, lifecycle) {
        incoming = arrivals.advance(keys)
        pulse.snapTo(1f)
        if (enabled && followNewest && lifecycle.isAtLeast(Lifecycle.State.RESUMED) &&
            incoming.isNotEmpty()) {
            pulse.snapTo(.955f)
            pulse.animateTo(1f, spring(dampingRatio = .48f, stiffness = 420f))
        }
    }
    Column(Modifier.weight(1f).fillMaxWidth()) {
        val surface = MaterialTheme.colorScheme.surface
        LazyColumn(Modifier.weight(1f).fillMaxWidth().clipToBounds().drawWithContent {
            drawContent()
            if (state.canScrollForward) {
                drawRect(Brush.verticalGradient(listOf(surface, surface.copy(alpha = 0f)), endY = 22.dp.toPx()))
            }
        }, state = state, reverseLayout = true,
            contentPadding = PaddingValues(top = 24.dp, bottom = 16.dp)) {
            items(timeline.size, key = { timeline[it].second }) { offset ->
                val index = timeline[offset].third
                // Connector rows move with the keyboard and the review anchor. Do not animate
                // their hit targets independently of the scroll offset.
                val placement = if (enabled && index >= 0) Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null,
                    placementSpec = spring(dampingRatio = .88f, stiffness = 510f)) else Modifier
                if (index < 0) {
                    Column(Modifier.fillMaxWidth().padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        val entry = inline[-index - 1]
                        CompositionLocalProvider(LocalMessageKey provides
                            (if (entry.key.startsWith("live-") || entry.key == "pending") null else entry.at.toString())) {
                            entry.content()
                        }
                    }
                    return@items
                }
                val line = messages[index]
                val previous = messages.getOrNull(index - 1)
                val first = !line.follows(previous)
                val last = messages.getOrNull(index + 1)?.follows(line) != true
                Column(placement.fillMaxWidth().padding(top = if (!line.mine || first) 12.dp else 3.dp)) {
                    if (first && (previous == null || line.time - previous.time >= GROUP_WINDOW || line.proactive)) {
                        val time = remember(line.time) {
                            errandTime(line.time)
                        }
                        val stamp = if (line.proactive) stringResource(R.string.nim_proactive_time, time) else time
                        val reason = if (line.proactive) stringResource(R.string.mail_reason) else null
                        Text(stamp,
                            Modifier.align(Alignment.CenterHorizontally).padding(bottom = 10.dp)
                                .semantics { if (reason != null) stateDescription = reason },
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    val taskId = line.taskId.ifBlank { line.projectRef }
                    val local = tasks[line.taskId]?.takeIf { !it.cloud && !it.offline }
                    if (local != null && board != null && reports[taskId] == index &&
                        (line.scheduledFor > 0 || line.time == local.latestReportAt)) {
                        ErrandCard(board, local, box.paused) { tap(); project(taskId) }
                        return@Column
                    }
                    CompositionLocalProvider(LocalMessageKey provides keys[index]) {
                        LetterBubble(line, shape, first, last,
                            if (keys[index] in incoming) Modifier.graphicsLayer {
                                if (line.mine) translationY = (1f - pulse.value) * 900.dp.toPx()
                                scaleX = pulse.value
                                scaleY = pulse.value
                            } else Modifier)
                    }
                    if (last && line.dispatch.isNotEmpty() && box.pending?.id == line.dispatch && stop != null) {
                        TextButton({ tap(); stop(line.dispatch) }, Modifier.padding(start = 40.dp)) {
                            SunaroIcon(SunaroIcons.Stop, null, size = 16.dp)
                            Text(stringResource(R.string.nim_cancel_rest))
                        }
                        return@Column
                    }
                    if (line.offer != null && box.offerAvailable(line)) {
                        ResearchInvitation(line.offer, { research(line.offer) }, { dismiss(line.offer) })
                        if (line.thread.isNotBlank()) TextButton({ focus.clearFocus(); inspect(line.thread) }, Modifier.padding(start = 40.dp)) {
                            ShortLabel(R.string.nim_reason_short, R.string.nim_why)
                        }
                    } else if (line.checklistCheck && local != null && reports[taskId] != null) {
                        val offsetToList = messages.lastIndex - reports.getValue(taskId)
                        FilledTonalButton({
                            tap()
                            focus.clearFocus()
                            scope.launch { state.animateScrollToItem(offsetToList) }
                        }, Modifier.padding(start = 40.dp)) {
                            SunaroIcon(SunaroIcons.Note, null, size = SunaroSpace.lg)
                            Spacer(Modifier.width(SunaroSpace.sm))
                            Text(stringResource(R.string.nim_return_list))
                        }
                    } else if (taskId.isNotBlank()) {
                        val task = tasks[taskId]
                        if (task != null && line.taskId.isNotBlank() && line.text.isNotBlank() &&
                            line.citedSources.isNotEmpty())
                            CitationPreview(task, line.text, line.citedSources)
                        if (task != null && task.latestReportAt > 0 && task.latestReportAt == line.time && reports[taskId] == index)
                            Column(Modifier.padding(start = 40.dp, end = 8.dp)) { reply(task) }
                        TextButton({ tap(); focus.clearFocus(); project(taskId) }, Modifier.padding(start = 40.dp),
                            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)) {
                            val phase = task?.let { it.displayPhase(phases) }
                            Text(if (phase == null) stringResource(R.string.task_details)
                                else stringResource(R.string.offer_status, phase), Modifier.weight(1f, fill = false))
                            SunaroIcon(SunaroIcons.ChevronRight, null, size = 16.dp)
                        }
                    } else if (last && line.proactive && line.thread.isNotEmpty() &&
                        box.thoughts.any { it.id == line.thread }) {
                        FlowRow(Modifier.padding(start = 40.dp)) {
                            TextButton({ tap(); focus.clearFocus(); inspect(line.thread) }) {
                                ShortLabel(R.string.nim_reason_short, R.string.nim_why)
                            }
                            if (!box.paused && !line.offerClosed && line.offer == null) TextButton({
                                tap()
                                focus.clearFocus()
                                var start = index
                                while (messages[start].follows(messages.getOrNull(start - 1))) start--
                                follow(messages.subList(start, index + 1).joinToString("\n") { it.text })
                            }) {
                                SunaroIcon(SunaroIcons.Plus, null, size = 16.dp)
                                ShortLabel(R.string.nim_follow_short, R.string.task_follow)
                            }
                        }
                    } else if (last && line.proactive && line.offer == null && !line.offerClosed &&
                        !box.paused && line.thread.isEmpty() && index == messages.lastIndex && remind != null) {
                        val list = line.suggestedList.isNotEmpty()
                        FilledTonalButton({ tap(); focus.clearFocus(); remind(line) },
                            Modifier.padding(start = 40.dp)) {
                            SunaroIcon(if (list) SunaroIcons.Note else SunaroIcons.Bell, null, size = 16.dp)
                            Spacer(Modifier.width(SunaroSpace.sm))
                            Text(stringResource(if (list) R.string.nim_list_start else R.string.nim_follow_later))
                        }
                    }
                }
            }
        }
        if (pulses.isNotEmpty()) {
            TaskPulseBar(
                pulses = pulses,
                modifier = Modifier.fillMaxWidth().padding(horizontal = SunaroSpace.sm, vertical = SunaroSpace.xxs),
                showCounts = false,
                onOpenTask = { id -> tap(); focus.clearFocus(); project(id) },
                onMore = { tap(); focus.clearFocus(); inspect("") }
            )
        }
        if (!bottom && (inline.isEmpty() || farFromBottom)) {
            val materials = LocalSunaroVisuals.current.materials
            TextButton({ tap(); scope.launch { state.animateScrollToItem(0) } },
                Modifier.align(Alignment.CenterHorizontally).semantics { liveRegion = LiveRegionMode.Polite },
                colors = ButtonDefaults.textButtonColors(
                    containerColor = if (box.unread) materials.ink else materials.chrome,
                    contentColor = if (box.unread) materials.onInk else MaterialTheme.colorScheme.onSurface
                )) {
                SunaroIcon(SunaroIcons.ChevronDown, null)
                Spacer(Modifier.width(SunaroSpace.xs))
                Text(stringResource(if (box.unread) R.string.nim_incoming else R.string.nim_bottom))
            }
        }
    }
}

@Composable
private fun ShortLabel(@StringRes short: Int, @StringRes full: Int) {
    val label = stringResource(full)
    Text(stringResource(short), Modifier.clearAndSetSemantics { contentDescription = label })
}

internal class NimArrivals {
    private var high = Long.MIN_VALUE
    private var count = 0
    private var ready = false
    fun advance(keys: List<String>): Set<String> {
        val initial = !ready
        ready = true
        val fresh = mutableSetOf<String>()
        for (key in keys) {
            val time = key.substringBeforeLast('-').toLong()
            val index = key.substringAfterLast('-').toInt()
            if (time > high || (time == high && index >= count)) {
                high = time
                count = index + 1
                if (!initial) fresh += key
            }
        }
        return fresh
    }
}

@Composable
private fun LetterBubble(line: Letter, shape: Int, first: Boolean, last: Boolean, modifier: Modifier) {
    val speaker = stringResource(if (line.mine) R.string.nim_sender_self else R.string.nim_name)
    if (line.mine && line.attachments.isNotEmpty()) {
        NimBubble(line.text, true, shape, modifier, speaker, first, last) {
            Column {
                io.sunaro.app.ui.components.SentAttachments(line.attachments)
                Text(line.text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onPrimary)
            }
        }
    } else NimBubble(line.text, line.mine, shape, modifier, speaker, first, last)
}

@Composable
internal fun LetterComposer(draft: String, edit: (String) -> Unit, busy: Boolean, send: () -> Unit) {
    LetterComposer(draft, edit, busy, send, tools = null)
}

@Composable
internal fun LetterComposer(
    draft: String,
    edit: (String) -> Unit,
    busy: Boolean,
    send: () -> Unit,
    tools: (() -> Unit)?,
    modifier: Modifier = Modifier,
    online: Boolean = true,
    attachment: Boolean = false,
    voice: (() -> Unit)? = null,
    liveVoice: (() -> Unit)? = null,
    liveVideo: (() -> Unit)? = null,
    canListen: Boolean = true,
    dictate: Boolean = false,
    dictated: () -> Unit = {},
    beforeListen: () -> Unit = {},
    listening: (Boolean) -> Unit = {}
) {
    val visuals = LocalSunaroVisuals.current
    val colors = MaterialTheme.colorScheme
    val prompt = stringResource(if (liveVoice != null) R.string.fusion_nim_hint
        else if (online) R.string.mail_prompt else R.string.nim_local_prompt)
    val active = LocalPageActive.current && canListen
    val typing = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val speechInput = LocalSpeechInput.current
    var route by remember { mutableStateOf<SpeechRoute?>(null) }
    var consent by remember { mutableStateOf<android.content.ComponentName?>(null) }
    androidx.lifecycle.compose.LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        consent = null
        route = null
        listening(false)
    }
    LaunchedEffect(dictate) {
        if (dictate) {
            dictated()
            if (active && !busy && draft.isEmpty() && route == null) {
                beforeListen()
                listening(true)
                route = speechInput.route(context)
            }
        }
    }
    route?.let { current ->
        if (!active || busy || draft.isNotEmpty()) {
            LaunchedEffect(Unit) { route = null; listening(false) }
        } else {
            InlineSpeech(current, current.component == null || current.component == consent,
                { consent = current.component }, { route = null; listening(false) }) { value ->
                if (active && route === current && !busy && draft.isEmpty()) edit(value.text)
            }
            return
        }
    }
    val gutter = if (typing) SunaroSpace.md else SunaroSpace.gutter
    val extra = if (tools == null) 0.dp else gutter - io.sunaro.app.ui.shell.ChatHeader.current().nimGutter
    Column(modifier.padding(horizontal = extra, vertical = if (typing) SunaroSpace.xs else SunaroSpace.sm)) {
        if (draft.length >= 540) {
            Text(stringResource(R.string.nim_draft_size, draft.length),
                Modifier.align(Alignment.End).padding(end = 12.dp, bottom = 4.dp),
                color = if (draft.length >= 600) colors.error else colors.onSurfaceVariant,
                style = MaterialTheme.typography.labelSmall)
        }
        Row(Modifier.fillMaxWidth().lensSurface(visuals.shapes.input)
            .heightIn(min = 60.dp).padding(start = if (tools == null) SunaroSpace.xl else 6.dp,
                end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (tools != null) {
                IconButton(tools, Modifier.size(48.dp),
                    colors = IconButtonDefaults.iconButtonColors(contentColor = colors.onSurface)) {
                    SunaroIcon(SunaroIcons.Plus, stringResource(if (liveVoice != null) R.string.fusion_nim_plus else R.string.nim_compose_tools))
                }
                Spacer(Modifier.width(SunaroSpace.xs))
            }
            BasicTextField(draft, { edit(it.take(600).dropLastWhile { c -> c.isHighSurrogate() }) },
                Modifier.weight(1f).heightIn(min = 48.dp).semantics { contentDescription = prompt },
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                    imeAction = androidx.compose.ui.text.input.ImeAction.Send),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSend = {
                    // The parent checks the latest text, including a same-frame IME commit.
                    if (!busy) send()
                }),
                maxLines = if (typing) 2 else 4,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
                cursorBrush = SolidColor(colors.primary), decorationBox = { field ->
                    Box(Modifier.padding(vertical = 6.dp), contentAlignment = Alignment.CenterStart) {
                        if (draft.isEmpty()) Text(prompt, color = colors.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.clearAndSetSemantics {})
                        field()
                    }
                })
            if (liveVoice != null && liveVideo != null && canOfferLiveCalls(draft, attachment, busy)) {
                LiveVoiceButton(liveVoice)
                FilledIconButton(liveVideo, Modifier.size(48.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = visuals.materials.ink,
                        contentColor = visuals.materials.onInk)) {
                    SunaroIcon(SunaroIcons.Camera, stringResource(R.string.fusion_video), size = 24.dp)
                }
                return@Row
            }
            if (draft.isNotEmpty() && !busy && voice != null) AppendDictationButton(voice)
            FilledIconButton(send, Modifier.size(48.dp), enabled = !busy && (attachment || draft.isNotBlank()),
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = visuals.materials.ink, contentColor = visuals.materials.onInk,
                    disabledContainerColor = if (busy) visuals.materials.ink else colors.surfaceContainerHigh,
                    disabledContentColor = if (busy) visuals.materials.onInk else colors.onSurfaceVariant
                )) {
                if (busy) {
                    val thinking = stringResource(R.string.mail_thinking)
                    CircularProgressIndicator(Modifier.size(20.dp).semantics { contentDescription = thinking },
                        strokeWidth = 2.dp, color = visuals.materials.onInk)
                } else SunaroIcon(SunaroIcons.ArrowUp, stringResource(R.string.action_send))
            }
        }
    }
}
