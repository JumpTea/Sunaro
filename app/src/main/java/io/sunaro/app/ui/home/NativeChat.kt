// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

import io.sunaro.app.ui.shell.navigationHandlePadding
import io.sunaro.app.uiString
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.core.brain.*
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.theme.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Reuse the main transcript and empty state without registering a second AI in the main session. */
@Composable
internal fun ColumnScope.NativeChat(
    vm: SunaroViewModel,
    book: NativeBook,
    onCopied: () -> Unit,
    empty: @Composable () -> Unit
) {
    val profile = book.selected ?: return
    val context = androidx.compose.ui.platform.LocalContext.current
    val editor = remember(profile.id) { vm.profileDrafts.Editor(profile.id) }
    DisposableEffect(editor) { onDispose { editor.close() } }
    var running by remember { mutableStateOf<Job?>(null) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val ink = LocalSunaroVisuals.current.materials
    val base by vm.core.profileBase.state.collectAsState()
    val session by vm.core.conversation.activeSessionId.collectAsState()
    val persona by vm.core.conversation.persona.collectAsState()
    val generation = base.generation
    // A profile-bearing answer belongs only to the visible request. Do not save it across recreation.
    var privateTurn by remember(book, generation, session, persona) { mutableStateOf(emptyList<ChatLine>()) }
    val transcript = remember(profile.history, profile.authors, profile.name) {
        profile.history.mapIndexed { index, turn ->
            val author = profile.authors.getOrNull(index / 2) ?: profile.name
            ChatLine(role = turn.role, text = turn.content,
                tags = if (turn.role == ChatRole.USER) emptyMap()
                    else mapOf("persona" to HomePersona.NATIVE.name, "companion" to author))
        }
    }
    val pending = remember(running) {
        if (running == null) emptyList() else listOf(
            ChatLine(role = ChatRole.USER, text = editor.text.trim()),
            ChatLine(role = ChatRole.ASSISTANT, text = "", thinking = true,
                tags = mapOf("persona" to HomePersona.NATIVE.name, "companion" to profile.name))
        )
    }
    ChatStream(transcript + privateTurn + pending, onFeedback = { _, _ -> }, onHandoff = {},
        modifier = Modifier.weight(1f), onCopied = onCopied, emptyContent = empty)
    if (failed) Text(stringResource(R.string.np_error), Modifier.padding(horizontal = SunaroSpace.gutter),
        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    Row(Modifier.fillMaxWidth().navigationHandlePadding().padding(horizontal = SunaroSpace.gutter, vertical = SunaroSpace.sm)
        .lensSurface(LocalSunaroVisuals.current.shapes.input).padding(6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        // Keep a retry copy in the profile editor until its private/persisted reply succeeds.
        TextField(if (running == null) editor.text else "", {
            if (running == null && it.length <= 8000) {
                editor.edit(it)
                failed = false
            }
        }, Modifier.weight(1f),
            readOnly = running != null, maxLines = 5, placeholder = { Text(stringResource(R.string.home_native_hint)) },
            colors = TextFieldDefaults.colors(
                focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent
            ))
        if (running != null) {
            FilledIconButton({ running?.cancel() },
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = ink.ink, contentColor = ink.onInk)) {
                SunaroIcon(SunaroIcons.Stop, stringResource(R.string.np_stop), size = 30.dp, tint = ink.onInk)
            }
        } else {
            FilledIconButton({
                val input = editor.text
                if (input.isBlank() || running != null) return@FilledIconButton
                when (NativeProfiles.isolationBlock(input.trim())) {
                    NativeBlockReason.PERSONAL_NIM -> {
                        vm.showBanner(context.getString(R.string.home_mail_personal))
                        return@FilledIconButton
                    }
                    NativeBlockReason.LOCAL_PRIVATE -> {
                        vm.showBanner(uiString(R.string.ui_home_screen_kept_device_text_saved))
                        return@FilledIconButton
                    }
                    null -> Unit
                }
                failed = false
                privateTurn = emptyList()
                val sessionId = session
                running = scope.launch {
                    try {
                        var preview: String? = null
                        val service = vm.core.nativeProfiles
                        failed = !service.reply(book, input.trim(), generation, sessionId) { preview = it }
                        if (!failed && editor.text == input) {
                            preview?.let { answer ->
                                if (service.book.value !== book || vm.core.profileBase.current.generation != generation ||
                                    vm.core.conversation.activeSessionId.value != sessionId ||
                                    vm.core.conversation.persona.value != HomePersona.NATIVE) return@launch
                                privateTurn = listOf(
                                    ChatLine(role = ChatRole.USER, text = input.trim()),
                                    ChatLine(role = ChatRole.ASSISTANT, text = answer,
                                        tags = mapOf("persona" to HomePersona.NATIVE.name, "companion" to profile.name))
                                )
                            }
                            editor.edit("")
                        }
                    } finally { running = null }
                }
            }, enabled = editor.text.isNotBlank(),
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = ink.ink, contentColor = ink.onInk)) {
                SunaroIcon(SunaroIcons.ArrowUp, stringResource(R.string.np_send))
            }
        }
    }
}
