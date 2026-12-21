// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.notebook

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.core.notebook.NoteDocument
import io.sunaro.app.core.notebook.NoteSaveState
import io.sunaro.app.ui.components.ChromeIconButton
import io.sunaro.app.ui.components.SimpleMarkdownView
import io.sunaro.app.ui.panels.PillButton
import io.sunaro.app.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
internal fun NotebookHeader(
    title: String, count: Int, preview: Boolean, chat: Boolean, back: () -> Unit,
    list: () -> Unit, mode: () -> Unit
) {
    val tap = rememberActionHaptic()
    val label = stringResource(R.string.notebook_list_title, count)
    Row(
        Modifier.fillMaxWidth().padding(start = SunaroSpace.md, end = 60.dp, top = SunaroSpace.sm),
        horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ChromeIconButton(SunaroIcons.Back, stringResource(R.string.cd_dismiss), { tap(); back() }, size = 48.dp)
        Row(
            Modifier.weight(1f).clip(SunaroRadius.Pill).background(LocalSunaroVisuals.current.materials.chrome)
                .clickable(role = Role.Button, onClickLabel = label) { tap(); list() }
                .heightIn(min = 48.dp).padding(horizontal = SunaroSpace.md),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(title.ifBlank { stringResource(R.string.notebook_untitled) }, Modifier.weight(1f),
                style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            SunaroIcon(SunaroIcons.ChevronDown, label, size = SunaroSpace.lg)
        }
        val returnLabel = stringResource(R.string.note_return)
        PillButton(
            text = stringResource(when {
                chat && preview -> R.string.notebook_preview_mode
                chat -> R.string.note_body
                preview -> R.string.notebook_edit_mode
                else -> R.string.notebook_preview_mode
            }),
            modifier = if (chat && !preview) Modifier.semantics { contentDescription = returnLabel } else Modifier,
            onClick = mode, haptic = true
        )
    }
}

@Composable
internal fun NotebookActions(
    canUndo: Boolean, canRedo: Boolean, undo: () -> Unit, redo: () -> Unit,
    lines: Int, skills: Int, chat: Boolean, onChat: () -> Unit, onSkills: () -> Unit, onExport: () -> Unit
) {
    val tap = rememberActionHaptic()
    val colors = MaterialTheme.colorScheme
    val materials = LocalSunaroVisuals.current.materials
    Row(Modifier.fillMaxWidth().padding(horizontal = SunaroSpace.sm, vertical = SunaroSpace.xs),
        verticalAlignment = Alignment.CenterVertically) {
        IconButton({ tap(); undo() }, enabled = canUndo) {
            SunaroIcon(SunaroIcons.Undo, stringResource(R.string.cd_undo))
        }
        IconButton({ tap(); redo() }, enabled = canRedo) {
            SunaroIcon(SunaroIcons.Redo, stringResource(R.string.cd_redo))
        }
        BoxWithConstraints(Modifier.weight(1f)) {
            val compact = maxWidth < 192.dp * LocalDensity.current.fontScale
            val chatText = stringResource(R.string.notebook_ai_thread_btn, lines)
            val skillText = stringResource(R.string.notebook_skills_btn, skills)
            Row {
                TextButton(
                    { tap(); onChat() },
                    Modifier.weight(1.28f).semantics { selected = chat; contentDescription = chatText },
                    contentPadding = PaddingValues(SunaroSpace.xs),
                    colors = ButtonDefaults.textButtonColors(
                        containerColor = if (chat) materials.ink else materials.chrome,
                        contentColor = if (chat) materials.onInk else colors.onSurface
                    )
                ) {
                    Text(if (compact) stringResource(R.string.note_chat_compact) else chatText,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                TextButton(
                    { tap(); onSkills() }, Modifier.weight(1f).semantics { contentDescription = skillText },
                    contentPadding = PaddingValues(SunaroSpace.xs),
                    colors = ButtonDefaults.textButtonColors(contentColor = colors.onSurface)
                ) {
                    Text(if (compact) stringResource(R.string.note_skills_compact) else skillText,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        IconButton({ tap(); onExport() }) {
            SunaroIcon(SunaroIcons.Share, stringResource(R.string.notebook_export_btn))
        }
    }
}

/** Keep selections while the editor leaves composition. Never put the note in saved instance state. */
internal class NotebookCursors {
    val title = NoteCursor()
    val body = NoteCursor()
}

internal class NoteCursor {
    private var selection by mutableStateOf(TextRange.Zero)
    private var composition by mutableStateOf<TextRange?>(null)

    fun value(text: String) = TextFieldValue(text, selection, composition)
    fun move(value: TextFieldValue) {
        selection = value.selection
        composition = value.composition
    }
    fun finishComposing() {
        composition = null
    }
}

@Composable
internal fun NotebookEditor(
    doc: NoteDocument, cursors: NotebookCursors, scroll: ScrollState, previewScroll: LazyListState,
    preview: Boolean, saveState: NoteSaveState,
    enabled: Boolean, edit: (String?, String?) -> Unit, focused: (Boolean) -> Unit
) {
    val visuals = LocalSunaroVisuals.current
    val colors = MaterialTheme.colorScheme
    val cursor = SolidColor(colors.onSurface)
    val focusBody = remember { FocusRequester() }
    val titleHint = stringResource(R.string.notebook_title_hint)
    val bodyHint = stringResource(R.string.notebook_body_hint)
    var tooLong by remember(doc.id) { mutableStateOf(false) }
    val count by produceState<Int?>(null, doc.content) {
        value = if (doc.content.length > 2000) {
            delay(180)
            withContext(Dispatchers.Default) { doc.content.count { !it.isWhitespace() } }
        } else {
            doc.content.count { !it.isWhitespace() }
        }
    }
    val words = count
    val stats = when {
        saveState == NoteSaveState.PENDING -> stringResource(R.string.note_status_saving)
        words == null -> null
        else -> stringResource(R.string.note_word_count, words, ((words + 299) / 300).coerceAtLeast(1))
    }
    if (preview) {
        NotebookPreview(doc, previewScroll, stats)
        return
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(scroll)
            .padding(horizontal = SunaroSpace.gutter, vertical = SunaroSpace.md),
        verticalArrangement = Arrangement.spacedBy(SunaroSpace.md)
    ) {
        Text(
            stringResource(R.string.notebook_body_label),
            Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleMedium,
            color = colors.onBackground
        )
        Text(
            stringResource(R.string.notebook_body_help),
            style = MaterialTheme.typography.bodySmall,
            color = visuals.muted
        )
        BasicTextField(
            value = cursors.title.value(doc.title),
            onValueChange = {
                tooLong = it.text.length > 64
                if (!tooLong) {
                    val title = it.text.replace('\r', ' ').replace('\n', ' ')
                    cursors.title.move(it)
                    if (title != doc.title) edit(title, null)
                } else {
                    cursors.title.finishComposing()
                }
            },
            textStyle = MaterialTheme.typography.headlineSmall.copy(color = colors.onBackground),
            cursorBrush = cursor, singleLine = true, readOnly = !enabled,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            keyboardActions = KeyboardActions(onNext = { focusBody.requestFocus() }),
            modifier = Modifier.fillMaxWidth().onFocusChanged {
                if (!it.isFocused) cursors.title.finishComposing()
                focused(it.isFocused)
            }
                .semantics { contentDescription = titleHint },
            decorationBox = { inner ->
                Box {
                    if (doc.title.isEmpty()) Text(titleHint, style = MaterialTheme.typography.headlineSmall,
                        color = visuals.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    inner()
                }
            }
        )
        if (tooLong) Text(stringResource(R.string.note_max_title), color = colors.error,
            style = MaterialTheme.typography.bodySmall)
        if (stats != null) Text(stats, style = MaterialTheme.typography.labelMedium, color = visuals.muted)
        BasicTextField(
            value = cursors.body.value(doc.content),
            onValueChange = {
                cursors.body.move(it)
                if (it.text != doc.content) edit(null, it.text)
            },
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onBackground),
            cursorBrush = cursor, readOnly = !enabled,
            modifier = Modifier.fillMaxWidth().heightIn(min = 240.dp).focusRequester(focusBody)
                .onFocusChanged {
                    if (!it.isFocused) cursors.body.finishComposing()
                    focused(it.isFocused)
                }.semantics { contentDescription = bodyHint },
            decorationBox = { inner ->
                Box {
                    if (doc.content.isEmpty()) Column(verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
                        Text(bodyHint, style = MaterialTheme.typography.bodyLarge, color = visuals.muted)
                        Text(stringResource(R.string.note_start), style = MaterialTheme.typography.bodySmall, color = visuals.muted)
                    }
                    inner()
                }
            }
        )
        Spacer(Modifier.height(SunaroSpace.xxl))
    }
}

@Composable
private fun NotebookPreview(doc: NoteDocument, scroll: LazyListState, stats: String?) {
    val chunks by key(doc.content) {
        produceState<List<String>?>(null) {
            value = if (doc.content.length <= 2048) listOf(doc.content)
            else withContext(Dispatchers.Default) { notePreviewChunks(doc.content) }
        }
    }
    val parts = chunks
    if (parts == null) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        return
    }
    LazyColumn(
        state = scroll,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = SunaroSpace.gutter, vertical = SunaroSpace.lg),
        verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)
    ) {
        item {
            Text(doc.title.ifBlank { stringResource(R.string.notebook_untitled) },
                Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
            if (stats != null) Text(stats, style = MaterialTheme.typography.labelMedium,
                color = LocalSunaroVisuals.current.muted)
        }
        if (parts.isEmpty() || parts.size == 1 && parts.first().isBlank()) {
            item { Text(stringResource(R.string.notebook_empty_preview)) }
        } else items(parts) { SimpleMarkdownView(it) }
    }
}

private const val PREVIEW_CHUNK_LINES = 24
private const val PREVIEW_CHUNK_CHARS = 2048

/** SimpleMarkdownView renders by line, except inside a fenced code block. */
internal fun notePreviewChunks(markdown: String): List<String> {
    val chunks = ArrayList<String>(24)
    val buffer = ArrayList<String>(PREVIEW_CHUNK_LINES)
    var bufferChars = 0
    var fenced = false

    fun flush() {
        if (buffer.any { it.isNotBlank() }) chunks.add(buffer.joinToString("\n"))
        buffer.clear()
        bufferChars = 0
    }

    for (line in markdown.lineSequence()) {
        val fenceLine = line.trimStart().startsWith("```")
        if (!fenced && !fenceLine) {
            if (line.length > PREVIEW_CHUNK_CHARS) {
                flush()
                if (line.isNotBlank()) {
                    var start = 0
                    while (start < line.length) {
                        val end = safePreviewSplit(line, start, PREVIEW_CHUNK_CHARS)
                        val part = line.substring(start, end)
                        if (part.isNotBlank()) chunks.add(part)
                        start = end
                    }
                }
                continue
            }
            if (buffer.isNotEmpty() && bufferChars + 1 + line.length > PREVIEW_CHUNK_CHARS) flush()
        }
        if (fenceLine) fenced = !fenced
        buffer.add(line)
        bufferChars += line.length + if (buffer.size > 1) 1 else 0
        if (!fenced && (buffer.size >= PREVIEW_CHUNK_LINES || bufferChars > PREVIEW_CHUNK_CHARS)) flush()
    }
    flush()
    return chunks
}

private fun safePreviewSplit(text: String, start: Int, maxChars: Int): Int {
    var end = minOf(start + maxChars, text.length)
    if (end >= text.length) return end
    if (text[end - 1].isHighSurrogate() && text[end].isLowSurrogate()) end--
    val minEnd = start + maxChars / 2
    var candidate = end
    while (candidate > minEnd && startsFenceLine(text, candidate)) {
        if (text[candidate].isWhitespace()) {
            var runStart = candidate
            while (runStart > minEnd && text[runStart - 1].isWhitespace()) runStart--
            candidate = runStart - 1
        } else {
            candidate--
        }
        if (candidate > start && text[candidate - 1].isHighSurrogate() && text[candidate].isLowSurrogate()) candidate--
    }
    if (candidate > minEnd) end = candidate
    return end.coerceAtLeast(start + 1)
}

/** True when the substring at [index] would start a fenced code block after trimming leading blanks. */
private fun startsFenceLine(text: String, index: Int): Boolean {
    var i = index
    while (i < text.length && text[i].isWhitespace()) i++
    return text.startsWith("```", i)
}
