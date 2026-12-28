// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import io.sunaro.app.uiString
import io.sunaro.app.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.background
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.style.TextOverflow
import io.sunaro.app.ui.theme.SunaroIcon
import io.sunaro.app.ui.theme.SunaroIcons
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp

internal data class MessageKey(val id: String, val mine: Boolean, val text: String)
internal val LocalMessageKey = compositionLocalOf<String?> { null }
internal val LocalMessageActions = compositionLocalOf<NimMessageActions?> { null }

/** Feedback stays local to this foreground session. Never turn a reaction into a user command. */
internal class NimMessageActions {
    val marks = mutableStateMapOf<MessageKey, String>()
    val notes = mutableStateMapOf<MessageKey, String>()
    val replies = mutableStateMapOf<MessageKey, String>()
    val agent = mutableStateMapOf<MessageKey, String>()
    fun clear() {
        marks.clear()
        notes.clear()
        replies.clear()
        agent.clear()
    }
    fun toggle(key: MessageKey, value: String) {
        if (marks[key] == value) marks.remove(key) else marks[key] = value
    }
}

@Suppress("DEPRECATION")
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MessageActions(state: NimMessageActions, key: MessageKey, open: Boolean, dismiss: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    var editor by remember(key) { mutableStateOf<Int?>(null) }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_STOP) {
        editor = null
        dismiss()
    }
    val style = MaterialTheme.typography.bodySmall
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    val mine = state.marks[key]
    val theirs = state.agent[key]
    if (mine != null || theirs != null) {
        Row(Modifier.padding(horizontal = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (mine != null) ReactionBadge(uiString(R.string.ui_nim_bubbles_me), mine) { state.toggle(key, mine) }
            if (theirs != null) ReactionBadge("Nim", theirs) { state.agent.remove(key) }
        }
    }
    state.notes[key]?.let { Text(uiString(R.string.ui_nim_message_actions_comment, it), style = style, color = color) }
    state.replies[key]?.let { reply ->
        val preview = key.text.take(26).dropLastWhile(Char::isHighSurrogate)
        val suffix = if (key.text.length > preview.length) "…" else ""
        Text("↳ 「" + preview + suffix + "」", style = style, color = color)
        Text(reply, Modifier.padding(vertical = 4.dp))
    }
    val windowWidth = LocalWindowInfo.current.containerSize.width
    val menuWidth = with(LocalDensity.current) {
        (windowWidth.toDp() - 24.dp).coerceIn(1.dp, 264.dp)
    }
    val colors = MaterialTheme.colorScheme
    val itemPadding = PaddingValues(horizontal = 20.dp)
    val reactions = listOf(
        "👍" to uiString(R.string.ui_nim_message_actions_like), "❤️" to uiString(R.string.ui_nim_message_actions_love), "😄" to uiString(R.string.ui_nim_message_actions_laugh), "🎉" to uiString(R.string.ui_nim_message_actions_celebrate), "🤔" to uiString(R.string.ui_nim_message_actions_think)
    )
    DropdownMenu(open, dismiss, modifier = Modifier.width(menuWidth),
        shape = RoundedCornerShape(22.dp),
        containerColor = if (colors.surface.luminance() < .5f) colors.surfaceContainerHigh else colors.surface,
        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = .65f)),
        shadowElevation = 6.dp) {
        // Wrap against the popup's measured width, including when the window constrains it.
        FlowRow(Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.Center) {
            reactions.forEach { (emoji, label) ->
                val selected = mine == emoji
                Box(Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).clip(CircleShape)
                    .selectable(selected = selected, role = Role.RadioButton, onClick = {
                        state.toggle(key, emoji)
                        dismiss()
                    })
                    .semantics(mergeDescendants = true) { contentDescription = label },
                    contentAlignment = Alignment.Center) {
                    if (selected) {
                        Box(Modifier.matchParentSize().padding(3.dp)
                            .background(lerp(colors.primaryContainer, colors.primary, .16f), CircleShape)
                            .border(1.dp, colors.primary, CircleShape))
                    }
                    Text(emoji, style = MaterialTheme.typography.titleLarge)
                }
            }
        }
        HorizontalDivider(Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
            color = colors.outlineVariant.copy(alpha = .8f))
        listOf(R.string.ui_nim_message_actions_comment_2, R.string.ui_nim_message_actions_quote_reply).forEach { kind ->
            DropdownMenuItem({ Text(stringResource(kind), maxLines = 2, overflow = TextOverflow.Ellipsis) },
                { dismiss(); editor = kind },
                modifier = Modifier.heightIn(min = 48.dp), contentPadding = itemPadding,
                leadingIcon = { SunaroIcon(if (kind == R.string.ui_nim_message_actions_comment_2) SunaroIcons.Chat else SunaroIcons.Back, null, size = 24.dp) })
        }
        DropdownMenuItem({ Text(stringResource(R.string.ui_nim_message_actions_copy), maxLines = 2, overflow = TextOverflow.Ellipsis) },
            { clipboard.setText(AnnotatedString(key.text)); dismiss() },
            modifier = Modifier.heightIn(min = 48.dp), contentPadding = itemPadding,
            leadingIcon = { SunaroIcon(SunaroIcons.Note, null, size = 24.dp) })
    }
    editor?.let { kind ->
        val target = if (kind == R.string.ui_nim_message_actions_comment_2) state.notes else state.replies
        var input by remember { mutableStateOf(target[key].orEmpty()) }
        AlertDialog(onDismissRequest = { editor = null }, title = { Text(stringResource(kind)) }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(key.text, maxLines = 5, overflow = TextOverflow.Ellipsis, style = style, color = color)
                OutlinedTextField(input, { input = it.take(300).dropLastWhile(Char::isHighSurrogate) },
                    label = { Text(stringResource(if (kind == R.string.ui_nim_message_actions_comment_2)
                        R.string.ui_nim_message_actions_comment_text else R.string.ui_nim_message_actions_quoted_text)) }, maxLines = 5)
                Text(stringResource(R.string.ui_nim_message_actions_visible_session_only_cleared_background), style = style)
            }
        }, confirmButton = {
            TextButton({ target[key] = input.trim(); editor = null },
                modifier = Modifier.heightIn(min = 48.dp), enabled = input.isNotBlank()) { Text(stringResource(R.string.ui_nim_message_actions_add)) }
        }, dismissButton = {
            if (key in target) TextButton({ target.remove(key); editor = null },
                modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.ui_nim_message_actions_delete)) }
            else TextButton({ editor = null }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.ui_capture_sheet_cancel)) }
        })
    }
}

@Composable
private fun ReactionBadge(owner: String, emoji: String, remove: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).clip(CircleShape)
        .clickable(role = Role.Button, onClickLabel = uiString(R.string.ui_nim_message_actions_remove_reaction), onClick = remove)
        .semantics { contentDescription = uiString(R.string.ui_nim_message_actions_reacted, owner, emoji) },
        contentAlignment = Alignment.Center) {
        Text(emoji, Modifier.shadow(1.dp, CircleShape).clip(CircleShape)
            .background(if (owner == "Nim") colors.surfaceContainerHigh else colors.primaryContainer)
            .padding(horizontal = 9.dp, vertical = 3.dp), style = MaterialTheme.typography.bodyMedium)
    }
}
