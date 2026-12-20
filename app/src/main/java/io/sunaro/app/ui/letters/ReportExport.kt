// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import android.app.Activity
import android.content.ContentResolver
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import io.sunaro.app.R
import io.sunaro.app.core.letters.*
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.theme.rememberActionHaptic
import kotlinx.coroutines.*

@Composable
internal fun ExportReviewedReport(task: AgentTaskState, letters: LetterBox, busy: Boolean) {
    if (!task.hasReviewedReport(null)) return
    val context = LocalContext.current
    val tap = rememberActionHaptic()
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var status by remember { mutableIntStateOf(0) }
    var preview by remember { mutableStateOf<ReportExport?>(null) }
    // An activity recreation must never restore authority to save a stale preview.
    var pending by remember { mutableStateOf<ReportExport?>(null) }
    var learning by remember { mutableStateOf<ToolWorkflow?>(null) }
    var writing by remember { mutableStateOf(false) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val approved = pending
        pending = null
        val uri = result.data?.data
        when {
            result.resultCode == Activity.RESULT_CANCELED -> status = R.string.report_export_cancelled
            approved == null -> status = R.string.report_export_stale
            result.resultCode != Activity.RESULT_OK || uri == null || uri.scheme != ContentResolver.SCHEME_CONTENT ->
                status = R.string.report_export_failed
            else -> {
                writing = true
                scope.launch {
                    try {
                        val saved = withContext(Dispatchers.IO) {
                            val job = currentCoroutineContext()
                            approved.saveAndVerify({ job.ensureActive(); letters.state.value.tasks }, {
                                requireNotNull(context.contentResolver.openOutputStream(uri, "wt"))
                            }) { context.contentResolver.openInputStream(uri) }
                        }
                        if (saved == ReportExport.SaveResult.VERIFIED) learning?.let {
                            letters.tools.preference(ChoiceKind.FORMAT, DefaultAction.OBSERVE, approved.format.ordinal, it)
                        }
                        learning = null
                        status = when (saved) {
                            ReportExport.SaveResult.VERIFIED -> R.string.report_export_done
                            ReportExport.SaveResult.UNVERIFIED -> R.string.nr_unverified
                            ReportExport.SaveResult.STALE -> R.string.report_export_stale
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        status = R.string.report_export_failed
                    } finally {
                        writing = false
                    }
                }
            }
        }
    }
    OutlinedButton({
        tap()
        preview = ReportExport.preview(task)
        status = if (preview == null) R.string.report_export_restricted else 0
    }, enabled = !busy && pending == null && !writing) {
        Text(stringResource(R.string.report_export_open))
    }
    if (writing) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (status != 0) Text(stringResource(status), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodyMedium)
    val shown = preview ?: return
    SunaroSheet(stringResource(R.string.report_export_title), onDismiss = { preview = null }) {
        Text(stringResource(R.string.report_export_scope), style = MaterialTheme.typography.bodyMedium)
        HorizontalDivider()
        val state = remember(shown) { letters.state.value.workflow }
        val selected = state.defaults[ChoiceKind.FORMAT]?.selected
        var format by remember(shown) {
            mutableStateOf(ReportFormat.entries.getOrNull(selected ?: -1) ?: ReportFormat.MARKDOWN)
        }
        var menu by remember { mutableStateOf(false) }
        val labels = stringArrayResource(R.array.nr_formats)
        androidx.compose.foundation.layout.Box {
            OutlinedButton({ menu = true }) { Text(stringResource(R.string.nr_format, labels[format.ordinal])) }
            DropdownMenu(menu, { menu = false }) {
                ReportFormat.entries.forEach { item ->
                    DropdownMenuItem(text = { Text(labels[item.ordinal]) }, onClick = { format = item; menu = false })
                }
            }
        }
        var body by remember(shown) { mutableStateOf(shown.body) }
        var include by remember(shown) { mutableStateOf(emptySet<Int>()) }
        val approved = remember(shown, task, body, format, include) { shown.edited(task, body, format, include) }
        DraftField(body, stringResource(R.string.nr_edit), 12000, maxLines = 10) { body = it }
        if (shown.webSources.isNotEmpty()) {
            Text(stringResource(R.string.nr_address_scope), style = MaterialTheme.typography.bodySmall)
            for ((id, url) in shown.webSources) {
                io.sunaro.app.ui.panels.ToggleRow(stringResource(R.string.nr_address, id), id in include,
                    { on -> include = if (on) include + id else include - id }, subtitle = url)
            }
        }
        if (approved == null) Text(stringResource(R.string.nr_invalid), color = colors.error)
        else Text(approved.markdown.removePrefix(body.trimEnd()).trim(), style = MaterialTheme.typography.bodyMedium)
        if (body != shown.body) TextButton({ body = shown.body }) { Text(stringResource(R.string.nr_restore)) }
        val bars = remember(approved) {
            if (format == ReportFormat.CHART && approved != null) ReportBars.parse(approved.markdown) else emptyList()
        }
        if (format == ReportFormat.CHART) {
            Text(stringResource(R.string.nr_chart))
            bars.forEach { bar ->
                Text(stringResource(R.string.nr_value, bar.label, bar.value))
                LinearProgressIndicator(progress = { bar.fraction }, modifier = Modifier.fillMaxWidth())
            }
        }
        if (format == ReportFormat.EXCEL || format == ReportFormat.JSON) Text(stringResource(R.string.nr_cells))
        HorizontalDivider()
        Text(stringResource(R.string.report_export_privacy), style = MaterialTheme.typography.bodyMedium)
        Button({
            if (pending != null || preview !== shown || approved == null) return@Button
            tap()
            preview = null
            if (!shown.current(letters.state.value.tasks)) {
                status = R.string.report_export_stale
                return@Button
            }
            learning = state.takeIf { it.learning }
            pending = approved
            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = format.mime
                putExtra(Intent.EXTRA_TITLE, "sunaro-report." + format.suffix)
                putExtra(Intent.EXTRA_LOCAL_ONLY, true)
            }
            try {
                save.launch(intent)
            } catch (_: RuntimeException) {
                pending = null
                status = R.string.report_export_picker_error
            }
        }, Modifier.fillMaxWidth(), enabled = !busy && approved != null && (format != ReportFormat.CHART || bars.isNotEmpty())) {
            Text(stringResource(R.string.report_export_confirm))
        }
        TextButton(
            { preview = null },
            Modifier.fillMaxWidth(),
            colors = ButtonDefaults.textButtonColors(contentColor = colors.onSurface)
        ) { Text(stringResource(R.string.setup_cancel)) }
    }
}
