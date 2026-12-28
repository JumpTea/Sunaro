// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.ui.components.AttachmentAction
import io.sunaro.app.ui.components.AttachmentTiles
import io.sunaro.app.core.letters.DictationDraft
import io.sunaro.app.core.letters.LetterPolicy
import io.sunaro.app.core.letters.NimErrand
import io.sunaro.app.core.letters.TaskKind
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.theme.*

/** Pass only the selected draft to the review form. Null opens the project list. */
@Composable
internal fun ComposerProjects(
    draft: String,
    paused: Boolean,
    full: Boolean,
    connected: Boolean,
    temporary: Boolean,
    attach: ((AttachmentAction) -> Unit)?,
    dismiss: () -> Unit,
    append: (DictationDraft, String) -> Boolean,
    open: (String?) -> Unit,
    quick: (NimErrand) -> Unit,
    center: () -> Unit, conversation: () -> Unit,
    options: () -> Unit
) {
    var dictating by remember { mutableStateOf(false) }
    val tap = rememberActionHaptic()
    if (dictating) {
        NimDictationSheet(draft, dismiss, append)
        return
    }
    SunaroSheet(stringResource(R.string.nim_inbox_tools), dismiss) {
        if (attach != null) AttachmentTiles(temporary) { dismiss(); attach(it) }
        NimToolRow(SunaroIcons.Link, stringResource(R.string.nt_center), onClick = center)
        if (connected && !paused) NimToolRow(SunaroIcons.Handset, stringResource(R.string.nt_call), onClick = conversation)
        if (!connected && draft.isNotBlank()) Text(stringResource(R.string.nim_local_help),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (!paused && !full) {
            ProjectAction(SunaroIcons.Bell, stringResource(R.string.nim_quick_reminder),
                draft.ifBlank { stringResource(R.string.nim_quick_reminder_hint) }) {
                tap()
                quick(NimErrand(TaskKind.REMINDER, draft))
            }
            val focus = stringResource(R.string.nim_focus_done)
            ProjectAction(SunaroIcons.Bell, stringResource(R.string.nim_quick_focus),
                stringResource(R.string.nim_quick_focus_hint)) {
                tap()
                quick(NimErrand(TaskKind.REMINDER, focus, System.currentTimeMillis() + 25 * LetterPolicy.MINUTE))
            }
            ProjectAction(SunaroIcons.Note, stringResource(R.string.nim_quick_list),
                draft.ifBlank { stringResource(R.string.nim_quick_list_hint) }) {
                tap()
                quick(NimErrand(TaskKind.CHECKLIST, draft))
            }
        }
        ProjectAction(SunaroIcons.Mic, stringResource(R.string.nim_dictation),
            stringResource(R.string.nim_dictation_summary)) {
            tap()
            dictating = true
        }
        if (paused || full) {
            Text(stringResource(if (paused) R.string.task_pause_hint else R.string.task_full))
        } else {
            val hasDraft = connected && draft.isNotBlank()
            if (hasDraft) ProjectAction(SunaroIcons.Note, stringResource(R.string.nim_compose_draft), draft) {
                open(draft)
            }
            ProjectAction(SunaroIcons.Plus,
                stringResource(if (hasDraft) R.string.nim_compose_blank else R.string.nim_compose_new),
                stringResource(R.string.nim_compose_types)) { open("") }
            if (connected) Text(stringResource(R.string.nim_compose_review), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (!connected) FilledTonalButton({ tap(); options() }) { Text(stringResource(R.string.mail_settings)) }
        TextButton({ open(null) }, colors = ButtonDefaults.textButtonColors(
            contentColor = MaterialTheme.colorScheme.onSurface)) {
            Text(stringResource(R.string.task_all), Modifier.weight(1f, fill = false))
            SunaroIcon(SunaroIcons.ChevronRight, null, size = SunaroSpace.lg)
        }
    }
}

@Composable
private fun ProjectAction(icon: ImageVector, title: String, detail: String, action: () -> Unit) {
    Surface(onClick = action, modifier = Modifier.fillMaxWidth(), shape = SunaroRadius.Md,
        color = LocalSunaroVisuals.current.materials.card, contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(.5.dp, LocalSunaroVisuals.current.materials.hairline)) {
        Row(Modifier.padding(SunaroSpace.md), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
            Box(Modifier.size(40.dp).background(MaterialTheme.colorScheme.secondary.copy(alpha = .10f), CircleShape),
                contentAlignment = Alignment.Center) {
                SunaroIcon(icon, null, size = SunaroSpace.xl)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(detail, style = MaterialTheme.typography.bodySmall, maxLines = 2,
                    overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            SunaroIcon(SunaroIcons.ChevronRight, null, size = SunaroSpace.lg)
        }
    }
}

@Composable
internal fun ColumnScope.EmptyLetters(
    shape: Int,
    connected: Boolean,
    typing: Boolean,
    edit: (String) -> Unit,
    brief: (() -> Unit)? = null
) {
    val colors = MaterialTheme.colorScheme
    val visual = LocalSunaroVisuals.current
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(SunaroSpace.sm),
        verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally) {
        if (typing) {
            Text(stringResource(R.string.nim_try), style = MaterialTheme.typography.labelMedium,
                color = colors.onSurfaceVariant)
            listOf(R.string.nim_try_time, R.string.nim_try_items).forEach {
                val label = stringResource(it)
                FilledTonalButton({ edit(label) }) { Text(label) }
            }
            return@Column
        }
        val tint = visual.aurora.getOrNull(1) ?: colors.secondary
        Box(Modifier.fillMaxWidth().height(124.dp).background(Brush.radialGradient(
            listOf(tint.copy(alpha = .32f), tint.copy(alpha = 0f)))), contentAlignment = Alignment.Center) {
            Jelly(shape, Modifier.size(124.dp), lively = true, interactive = true)
        }
        Text(stringResource(R.string.nim_inbox_head), Modifier.semantics { heading() },
            style = MaterialTheme.typography.headlineSmall)
        Text(stringResource(if (connected) R.string.nim_inbox_cloud else R.string.nim_inbox_sub),
            Modifier.widthIn(max = 300.dp).padding(bottom = SunaroSpace.lg),
            color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
        brief?.let {
            FilledTonalButton(it, contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp)) {
                SunaroIcon(SunaroIcons.Sun, null, size = 18.dp)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.ui_composer_projects_what_needs_my_attention_today))
            }
        }
    }
}
