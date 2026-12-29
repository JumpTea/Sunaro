// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

import io.sunaro.app.ui.shell.navigationHandlePadding
import io.sunaro.app.uiString
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import io.sunaro.app.ui.letters.InlineSpeech
import io.sunaro.app.ui.letters.LocalSpeechInput
import io.sunaro.app.ui.letters.SpeechRoute
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.core.brain.isTemporaryChat
import io.sunaro.app.core.brain.Mood
import io.sunaro.app.ui.shell.HomeDrafts
import io.sunaro.app.ui.shell.rememberReduceMotion
import io.sunaro.app.ui.theme.lensAccent
import io.sunaro.app.ui.theme.lensSecondary
import io.sunaro.app.ui.theme.lensSurface
import io.sunaro.app.ui.theme.SunaroSpace
import io.sunaro.app.ui.fx.pressScale
import io.sunaro.app.ui.theme.SunaroIcon
import io.sunaro.app.ui.theme.rememberActionHaptic
import androidx.compose.ui.semantics.clearAndSetSemantics
import io.sunaro.app.ui.theme.SunaroIcons
import io.sunaro.app.ui.theme.SunaroMotion
import io.sunaro.app.ui.theme.LocalSunaroVisuals

private enum class ComposerTrailingAction {
    VOICE,
    SEND,
    STOP
}

/**
 * Floating glass composer capsule:
 * - Shared [lensSurface] material with the floating navigation controls.
 * - Neutral ink trailing circle morphing smoothly between Voice Live, Send, and Stop.
 */
@Composable
internal fun InputBar(
    session: String,
    drafts: HomeDrafts,
    mood: Mood,
    busy: Boolean,
    onSend: (String) -> Boolean,
    onStop: () -> Unit,
    onOpenVoiceLive: () -> Unit,
    modifier: Modifier = Modifier,
    voice: HomeVoiceSession? = null,
    guide: Boolean = false,
    onWritingChange: (Boolean) -> Unit = {},
    attachments: HomeAttachments? = null,
    canListen: Boolean = true,
    onListening: (Boolean) -> Unit = {},
    onLeadingAction: (() -> Unit)? = null
) {
    val temporary = session.isTemporaryChat
    val attachment = attachments?.attached == true
    if (attachments != null) io.sunaro.app.ui.components.AttachmentTray(attachments, modifier)
    val editor = remember(drafts, session) { drafts.Editor(session) }
    DisposableEffect(editor) { onDispose { editor.close() } }
    val draft = editor.text

    val tap = rememberActionHaptic()
    val submit = {
        // The IME may commit its composing span immediately before Send, in the same frame.
        // Editor.submit still checks the live editor, session ownership and duplicate submissions.
        val input = editor.text
        if (!busy && (input.isNotBlank() || attachment)) {
            val accepted = if (attachments?.attached == true && input.isBlank() && input == draft) onSend("")
                else editor.submit(input, onSend)
            if (accepted) {
                if (input.isBlank() && editor.text == input) editor.edit("")
                tap()
                voice?.type(false)
            }
        }
    }

    val reduced = rememberReduceMotion()
    AnimatedContent(
        targetState = voice, modifier = modifier.navigationHandlePadding(), contentAlignment = Alignment.BottomCenter,
        transitionSpec = {
            if (reduced) (EnterTransition.None togetherWith ExitTransition.None).using(null)
            else (fadeIn(SunaroMotion.enter()) + scaleIn(SunaroMotion.enter(), initialScale = .97f))
                .togetherWith(fadeOut(SunaroMotion.exit()))
        }, label = "homeVoiceComposer"
    ) { live ->
        if (live != null) {
            HomeVoiceDock(live, editor, busy, attachment, onLeadingAction ?: {}, submit, onStop, reduced)
            return@AnimatedContent
        }
        TextComposer(editor, temporary, busy, attachment, canListen, guide, submit, onSend, onStop,
            onOpenVoiceLive, onWritingChange, onListening, onLeadingAction)
    }
}

@Composable
private fun TextComposer(
    editor: HomeDrafts.Editor, temporary: Boolean, busy: Boolean, attachment: Boolean, canListen: Boolean,
    guide: Boolean, submit: () -> Unit, onSend: (String) -> Boolean, onStop: () -> Unit, onOpenVoiceLive: () -> Unit,
    onWritingChange: (Boolean) -> Unit, onListening: (Boolean) -> Unit, onLeadingAction: (() -> Unit)?
) {
    val visuals = LocalSunaroVisuals.current
    val m = visuals.materials
    val tap = rememberActionHaptic()
    val draft = editor.text
    val canSend = (draft.isNotBlank() || attachment) && !busy
    val actionState = when {
        busy -> ComposerTrailingAction.STOP
        canSend -> ComposerTrailingAction.SEND
        else -> ComposerTrailingAction.VOICE
    }

    // Android keeps text focus when Back dismisses the keyboard.
    var focused by remember { mutableStateOf(false) }
    val editing = !guide && focused && WindowInsets.ime.getBottom(LocalDensity.current) > 0
    // The companion receives only activity, never the contents of an unsent draft.
    androidx.compose.runtime.LaunchedEffect(draft, focused, busy, guide) {
        val writing = !guide && focused && draft.isNotBlank() && !busy
        onWritingChange(writing)
        if (writing) {
            kotlinx.coroutines.delay(1500L)
            onWritingChange(false)
        }
    }
    val gutter by animateDpAsState(
        targetValue = if (editing) SunaroSpace.md else SunaroSpace.gutter,
        animationSpec = SunaroMotion.expressiveSpring(),
        label = "composer_gutter"
    )

    val rim by animateColorAsState(
        targetValue = lensAccent().copy(alpha = if (!editing) 0f else if (visuals.isDark) .46f else .40f),
        animationSpec = SunaroMotion.fast(),
        label = "composer_focus"
    )
    val bottom by animateDpAsState(
        targetValue = if (editing) SunaroSpace.xs else SunaroSpace.sm,
        animationSpec = SunaroMotion.medium(),
        label = "composer_ime_space"
    )
    val context = LocalContext.current.applicationContext
    val speech = LocalSpeechInput.current
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var route by remember(editor) { mutableStateOf<SpeechRoute?>(null) }
    var consent by remember(editor) { mutableStateOf<android.content.ComponentName?>(null) }
    var dictationBase by remember(editor) { mutableStateOf("") }
    fun closeVoice() {
        route = null
        dictationBase = ""
        onListening(false)
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        consent = null
        closeVoice()
    }
    route?.let { current ->
        if (busy || attachment || !canListen || guide) {
            androidx.compose.runtime.LaunchedEffect(Unit) { closeVoice() }
        } else {
            // InlineSpeech already supplies 8dp above and below the capsule.
            Box(Modifier.fillMaxWidth().padding(start = gutter, end = gutter, bottom = 8.dp)) {
                InlineSpeech(current, current.component == null || consent == current.component,
                    { consent = current.component }, ::closeVoice, allowPause = false,
                    appendToDraft = dictationBase.isNotEmpty()) { result ->
                    if (route === current && !busy && !attachment && canListen) {
                        val currentText = editor.text
                        // Append after the user's existing draft; never replace what they already typed.
                        val combined = appendDictation(currentText, result.text)
                        val onlyVoice = dictationBase.isEmpty() && currentText.isEmpty()
                        editor.edit(combined)
                        // Auto-submit only when the editor started empty and the VoiceDraft
                        // explicitly allowed sending (it rejects mail confirmation phrases).
                        if (result.send && onlyVoice) editor.submit(combined, onSend)
                    }
                }
            }
            return
        }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = gutter, end = gutter, top = 8.dp, bottom = bottom)
            .heightIn(min = 60.dp)
            .lensSurface(visuals.shapes.input)
            .border(1.dp, rim, visuals.shapes.input)
            .animateContentSize(animationSpec = SunaroMotion.expressiveSpring(), alignment = Alignment.BottomCenter)
            .padding(6.dp),
        verticalAlignment = Alignment.Bottom
    ) {
        if (onLeadingAction != null) {
            val plusInteraction = remember { MutableInteractionSource() }
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clickable(
                        interactionSource = plusInteraction,
                        indication = null,
                        role = Role.Button,
                        onClick = { tap(); onLeadingAction() }
                    )
                    .pressScale(plusInteraction, pressedScale = 0.94f)
                    .clip(CircleShape)
                    .background(if (guide) MaterialTheme.colorScheme.primary else m.chrome),
                contentAlignment = Alignment.Center
            ) {
                SunaroIcon(
                    icon = SunaroIcons.Plus,
                    contentDescription = stringResource(R.string.cd_attach),
                    tint = if (guide) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                    size = SunaroSpace.xxl
                )
            }
            Spacer(modifier = Modifier.width(SunaroSpace.sm))
        } else {
            Spacer(modifier = Modifier.width(10.dp))
        }

        if (guide) {
            Box(
                modifier = Modifier.weight(1f).align(Alignment.CenterVertically)
                    .clickable(enabled = onLeadingAction != null, role = Role.Button) {
                        tap()
                        onLeadingAction?.invoke()
                    }.heightIn(min = 48.dp).padding(end = 6.dp, top = 6.dp, bottom = 6.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                Text(stringResource(R.string.home_input_guide), style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface)
            }
            return@Row
        }

        val name = LocalSunaroVisuals.current.chatLabel
        val placeholderText = when {
            attachment -> uiString(R.string.ui_input_bar_what_would_you_like_know)
            temporary -> stringResource(R.string.home_temporary_hint)
            visuals.nativeMode -> stringResource(R.string.home_native_hint)
            else -> stringResource(R.string.input_placeholder, name)
        }
        BasicTextField(
            value = draft,
            onValueChange = editor::edit,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
            cursorBrush = SolidColor(lensAccent()),
            maxLines = 4,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { submit() }),
            modifier = Modifier
                .weight(1f)
                .onFocusChanged { focused = it.isFocused }
                .semantics { contentDescription = placeholderText },
            decorationBox = { innerTextField ->
                Box(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(vertical = 6.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    if (draft.isEmpty()) {
                        BoxWithConstraints(Modifier.clearAndSetSemantics {}) {
                            val style = MaterialTheme.typography.bodyLarge
                            val width = rememberTextMeasurer().measure(placeholderText, style).size.width
                            val short = !temporary && !visuals.nativeMode && width > constraints.maxWidth
                            Text(
                                text = if (short) stringResource(R.string.home_compose_short) else placeholderText,
                                style = style, color = lensSecondary(),
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    innerTextField()
                }
            }
        )

        val showDictation = canListen && !attachment && actionState != ComposerTrailingAction.STOP
        // Keep dictation available when a draft already exists: the result is appended, not substituted.
        // A compact gap keeps the 48dp touch target while preserving text width on narrow screens.
        Spacer(modifier = Modifier.width(if (showDictation) 4.dp else SunaroSpace.sm))
        if (showDictation) {
            androidx.compose.material3.IconButton({
                tap()
                dictationBase = editor.text
                focus.clearFocus()
                keyboard?.hide()
                onListening(true)
                route = speech.route(context)
            }, modifier = Modifier.size(48.dp)) {
                SunaroIcon(SunaroIcons.Mic, uiString(R.string.ui_input_bar_voice_input_home), size = 22.dp, tint = lensSecondary())
            }
        }
        val actionInteraction = remember { MutableInteractionSource() }
        val voiceDesc = stringResource(R.string.cd_open_voice_live)
        val sendDesc = stringResource(R.string.action_send)
        val stopDesc = stringResource(R.string.action_stop)

        Box(
            modifier = Modifier
                .size(48.dp)
                .semantics {
                    contentDescription = when (actionState) {
                        ComposerTrailingAction.VOICE -> voiceDesc
                        ComposerTrailingAction.SEND -> sendDesc
                        ComposerTrailingAction.STOP -> stopDesc
                    }
                }
                .clickable(
                    interactionSource = actionInteraction,
                    indication = null,
                    role = Role.Button,
                    onClick = {
                        when (actionState) {
                            ComposerTrailingAction.VOICE -> onOpenVoiceLive()
                            ComposerTrailingAction.SEND -> submit()
                            ComposerTrailingAction.STOP -> {
                                onStop()
                                tap()
                            }
                        }
                    }
                )
                .pressScale(actionInteraction, pressedScale = 0.94f)
                .clip(CircleShape)
                .background(m.ink),
            contentAlignment = Alignment.Center
        ) {
            AnimatedContent(
                targetState = actionState,
                contentAlignment = Alignment.Center,
                transitionSpec = {
                    (fadeIn(SunaroMotion.fast()) + scaleIn(initialScale = 0.80f, animationSpec = SunaroMotion.fast()))
                        .togetherWith(fadeOut(SunaroMotion.fast()) + scaleOut(targetScale = 0.80f, animationSpec = SunaroMotion.fast()))
                },
                label = "composer_trailing_icon"
            ) { state ->
                when (state) {
                    ComposerTrailingAction.STOP -> SunaroIcon(
                        icon = SunaroIcons.Stop,
                        contentDescription = null,
                        tint = m.onInk,
                        size = 30.dp
                    )
                    ComposerTrailingAction.SEND -> SunaroIcon(
                        icon = SunaroIcons.ArrowUp,
                        contentDescription = null,
                        tint = m.onInk,
                        size = SunaroSpace.xxl
                    )
                    ComposerTrailingAction.VOICE -> SunaroIcon(
                        icon = SunaroIcons.Waveform,
                        contentDescription = null,
                        tint = m.onInk,
                        size = SunaroSpace.xxl
                    )
                }
            }
        }
    }
}

/** Appends a dictation result after the existing draft without overwriting the user's text. */
internal fun appendDictation(existing: String, transcript: String): String {
    val addition = transcript.trim()
    if (addition.isEmpty()) return existing
    if (existing.isEmpty()) return addition
    // Preserve an existing trailing space/newline; otherwise start the dictation on a new line.
    val separator = if (existing.last().isWhitespace()) "" else "\n"
    return existing + separator + addition
}
