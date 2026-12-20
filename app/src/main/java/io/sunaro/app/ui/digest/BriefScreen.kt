// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.digest

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.core.digest.MessageBrief
import io.sunaro.app.core.letters.NimErrand
import io.sunaro.app.core.letters.TaskKind
import io.sunaro.app.ui.letters.ErrandSheet
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.ui.components.ChromeIconButton
import io.sunaro.app.ui.panels.PillButton
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun BriefStart(empty: Boolean, auto: Boolean, options: () -> Unit, open: () -> Unit, mail: () -> Unit) {
    val tap = rememberActionHaptic()
    val type = MaterialTheme.typography
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(SunaroSpace.md)) {
        if (empty) {
            Text(stringResource(R.string.brief_headline), style = type.headlineMedium)
            Text(stringResource(R.string.brief_hint), style = type.bodyMedium, color = lensSecondary())
        }
        Row(Modifier.fillMaxWidth().lensSurface(SunaroRadius.Lg)
            .clickable(role = Role.Button) { tap(); open() }.padding(SunaroSpace.lg),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(SunaroSpace.md)) {
            LifeGlyph(SunaroIcons.Note)
            Text(stringResource(R.string.brief_open), Modifier.weight(1f), style = type.titleMedium)
            SunaroIcon(SunaroIcons.ChevronRight, null, tint = lensSecondary())
        }
        Row(Modifier.fillMaxWidth().lensSurface(SunaroRadius.Lg)
            .clickable(role = Role.Button) { tap(); mail() }.padding(SunaroSpace.lg),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(SunaroSpace.md)) {
            LifeGlyph(SunaroIcons.Chat)
            Text(stringResource(R.string.brief_mail_hint), Modifier.weight(1f), style = type.titleMedium)
            SunaroIcon(SunaroIcons.ChevronRight, null, tint = lensSecondary())
        }
        if (empty) {
            Spacer(Modifier.height(SunaroSpace.sm))
            Text(stringResource(R.string.brief_auto), style = type.titleSmall)
            Text(stringResource(if (auto) R.string.brief_auto_on else R.string.brief_auto_detail),
                style = type.bodyMedium, color = lensSecondary())
            PillButton(stringResource(R.string.brief_more), options, haptic = true)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BriefScreen(vm: SunaroViewModel, initialText: String?, back: () -> Unit) {
    // Raw text is deliberately absent from the saved state, history, analytics, and model prompts.
    var text by remember(initialText) { mutableStateOf(initialText.orEmpty()) }
    var reviewing by remember(initialText) { mutableStateOf(!initialText.isNullOrBlank()) }
    val sample = stringResource(R.string.brief_sample_text)
    val tap = rememberActionHaptic()
    val type = MaterialTheme.typography
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    var status by remember(text) { mutableIntStateOf(R.string.brief_save) }
    var over by remember { mutableStateOf(false) }
    val result by produceState<MessageBrief.Result?>(null, text, reviewing) {
        value = if (reviewing && text.length <= MessageBrief.INPUT_LIMIT) {
            withContext(Dispatchers.Default) { MessageBrief.summarize(text) }
        } else null
    }
    var reminder by remember(text) { mutableStateOf<MessageBrief.Point?>(null) }
    var scheduled by remember(text) { mutableStateOf(setOf<MessageBrief.Point>()) }
    reminder?.let { point ->
        val inbox by vm.core.letters.state.collectAsStateWithLifecycle()
        val settings by vm.settings.collectAsStateWithLifecycle()
        ErrandSheet(vm.core.letters.tasks, NimErrand(TaskKind.REMINDER, point.text),
            settings.letters.notify, inbox.paused || inbox.tasks.size >= 24, dismiss = { reminder = null }) {
            scheduled = scheduled + point
            reminder = null
        }
    }
    val scroll = rememberScrollState()
    LaunchedEffect(reviewing) { scroll.scrollTo(0) }
    BackHandler { if (reviewing && initialText == null) reviewing = false else back() }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).dawnLight()
        .safeDrawingPadding().imePadding().wrapContentWidth().widthIn(max = 620.dp).padding(horizontal = SunaroSpace.lg)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ChromeIconButton(SunaroIcons.Back, stringResource(R.string.setup_back), {
                tap()
                if (reviewing && initialText == null) reviewing = false else back()
            }, size = 48.dp)
            Text(stringResource(R.string.brief_title), Modifier.weight(1f).padding(start = SunaroSpace.sm),
                style = type.titleLarge)
        }
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(scroll).padding(vertical = SunaroSpace.lg),
            verticalArrangement = Arrangement.spacedBy(SunaroSpace.md)) {
            if (!reviewing) {
                Text(stringResource(R.string.brief_no_data), color = lensSecondary(), style = type.bodyMedium)
                OutlinedTextField(
                    text, {
                        over = it.length > MessageBrief.INPUT_LIMIT
                        if (!over) text = it
                    }, Modifier.fillMaxWidth(), minLines = 4, maxLines = 12,
                    shape = SunaroRadius.Lg, placeholder = { Text(stringResource(R.string.brief_paste)) }
                )
                if (over) Text(stringResource(R.string.brief_over), color = MaterialTheme.colorScheme.error)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
                    PillButton(stringResource(R.string.brief_summarize), {
                        focus.clearFocus()
                        reviewing = true
                    }, emphasized = true, enabled = text.isNotBlank() && !over, haptic = true)
                    if (text.isBlank()) PillButton(stringResource(R.string.brief_sample), {
                        text = sample
                        over = false
                        focus.clearFocus()
                        reviewing = true
                    }, haptic = true)
                }
            } else result?.let { summary ->
                Text(if (text == sample) stringResource(R.string.brief_sample_result)
                    else stringResource(R.string.brief_real_result, summary.points.size), style = type.headlineSmall)
                SelectionContainer {
                    Column(verticalArrangement = Arrangement.spacedBy(SunaroSpace.md)) {
                        for (point in summary.points) {
                            Column(Modifier.fillMaxWidth().lensSurface(SunaroRadius.Lg).padding(SunaroSpace.lg),
                                verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
                                Text(stringResource(point.kind.title()), color = lensAccent(),
                                    style = type.labelLarge, fontWeight = FontWeight.Bold)
                                Text(point.text, style = type.bodyLarge)
                                if (text != sample && point.kind != MessageBrief.Kind.NOTE) {
                                    val created = point in scheduled
                                    PillButton(
                                        stringResource(if (created) R.string.brief_reminded else R.string.brief_remind),
                                        { reminder = point }, enabled = !created, haptic = true
                                    )
                                }
                            }
                        }
                    }
                }
                if (summary.hidden) Text(stringResource(R.string.brief_hidden), style = type.bodySmall)
                if (summary.points.isEmpty()) Text(stringResource(R.string.brief_empty))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
                    PillButton(stringResource(R.string.brief_edit), { reviewing = false },
                        haptic = true, enabled = status != R.string.brief_saving)
                    if (summary.points.isNotEmpty()) {
                        PillButton(stringResource(status), {
                            if (status == R.string.brief_saving || status == R.string.brief_saved) return@PillButton
                            status = R.string.brief_saving
                            val body = summary.points.joinToString("\n\n") { point ->
                                context.getString(point.kind.title()) + "\n" + point.text
                            }
                            scope.launch {
                                val ok = withContext(Dispatchers.IO) {
                                    vm.core.notes.importDraft(context.getString(R.string.brief_note), body)
                                }
                                status = if (ok) R.string.brief_saved else R.string.brief_failed
                            }
                        }, haptic = true, emphasized = true, enabled = status !in setOf(R.string.brief_saving, R.string.brief_saved))
                    }
                }
            }
        }
    }
}

private fun MessageBrief.Kind.title() = when (this) {
    MessageBrief.Kind.CHANGE -> R.string.brief_change
    MessageBrief.Kind.REPLY -> R.string.brief_reply
    MessageBrief.Kind.TODO -> R.string.brief_todo
    MessageBrief.Kind.TIME -> R.string.brief_time
    MessageBrief.Kind.NOTE -> R.string.brief_other
}
