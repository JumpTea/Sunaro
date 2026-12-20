// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.sunaro.app.core.letters.VisualMaterial
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.TextFieldValue
import io.sunaro.app.R
import io.sunaro.app.core.letters.ProjectDocument
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.theme.rememberActionHaptic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun LocalPdfPages(file: Uri, close: () -> Unit) {
    val resolver = LocalContext.current.contentResolver
    var index by remember(file) { mutableIntStateOf(0) }
    SunaroSheet(stringResource(R.string.material_pdf_title), close) {
        Text(stringResource(R.string.material_pdf_local))
        var page by remember(file, index) { mutableStateOf<VisualMaterial.Preview?>(null) }
        var failed by remember(file, index) { mutableStateOf(false) }
        LaunchedEffect(file, index) {
            try {
                page = withTimeout(15_000) { VisualMaterial.preview(resolver, file, index) }
            } catch (_: Exception) {
                ensureActive()
                failed = true
            }
        }
        val current = page
        if (current == null) {
            Text(stringResource(if (failed) R.string.material_failed else R.string.material_reading))
        } else {
            Image(current.bitmap.asImageBitmap(), null, Modifier.fillMaxWidth().heightIn(max = 420.dp))
            Text(stringResource(R.string.nt_page, current.number, current.pages))
            Row {
                TextButton({ index = current.number - 2 }, enabled = current.number > 1) {
                    Text(stringResource(R.string.nt_prev))
                }
                TextButton({ index = current.number }, enabled = current.number < current.pages) {
                    Text(stringResource(R.string.nt_next))
                }
            }
        }
    }
}

@Composable
internal fun MaterialPreview(
    document: ProjectDocument,
    current: String,
    close: () -> Unit,
    chooseSource: Boolean = false,
    append: (Int, Int, Int) -> Unit
) {
    val tap = rememberActionHaptic()
    var query by remember(document) { mutableStateOf("") }
    var page by remember(document, query) { mutableIntStateOf(0) }
    SunaroSheet(stringResource(R.string.material_title), close) {
        if (!chooseSource) Text(stringResource(R.string.material_info), style = MaterialTheme.typography.bodySmall)
        if (!document.matches(current)) {
            Text(stringResource(R.string.material_changed), color = MaterialTheme.colorScheme.error)
            TextButton({ tap(); close() }) { Text(stringResource(R.string.setup_cancel)) }
            return@SunaroSheet
        }
        Text(stringResource(if (chooseSource) R.string.batch_page else R.string.material_review),
            style = MaterialTheme.typography.bodySmall)
        if (document.missingTextPages.isNotEmpty()) {
            Text(stringResource(R.string.nv_missing, document.missingTextPages.joinToString("、")),
                style = MaterialTheme.typography.bodySmall)
        }
        if (document.sections.size > 1)
            OutlinedTextField(query, { if (it.length <= 80) query = it }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text(stringResource(R.string.material_find)) })
        val requested = query
        key(document, requested) {
            val matches by produceState<List<Int>?>(null) {
                value = withContext(Dispatchers.Default) { document.find(requested) }
            }
            val pages = matches
            val index = pages?.getOrNull(page)
            if (pages == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            else if (index == null) Text(stringResource(R.string.material_no_match))
            else {
                if (document.sections.size > 1) {
                    if (index >= document.sections.size) {
                        val left = index - document.sections.size + 1
                        Text(stringResource(R.string.material_boundary, left, left + 1, page + 1, pages.size))
                    } else Text(stringResource(R.string.material_position, index + 1, document.sections.size, page + 1, pages.size))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton({ tap(); page-- }, enabled = page > 0) { Text(stringResource(R.string.material_previous)) }
                        TextButton({ tap(); page++ }, enabled = page < pages.lastIndex) { Text(stringResource(R.string.material_next)) }
                    }
                }
                key(index) {
                    var selected by remember { mutableStateOf(TextFieldValue(requireNotNull(document.section(index)))) }
                    OutlinedTextField(selected, { selected = it }, Modifier.fillMaxWidth(), readOnly = true,
                        minLines = 3, maxLines = 8)
                    val range = selected.selection
                    val part = document.excerpt(index, range.min, range.max)
                    val proposal = document.proposal(current, index, range.min, range.max)
                    if (part != null) {
                        Text(stringResource(if (range.collapsed) R.string.material_full_page else R.string.material_part,
                            part.length), style = MaterialTheme.typography.titleSmall)
                        if (!range.collapsed) Text(part)
                    }
                    if (proposal != null) Button({
                        if (requested == query && range == selected.selection && pages.getOrNull(page) == index) {
                            tap()
                            append(index, range.min, range.max)
                        }
                    }) { Text(stringResource(if (chooseSource) R.string.batch_choose else R.string.material_append, proposal.length)) }
                    else Text(stringResource(R.string.material_over, current.length), color = MaterialTheme.colorScheme.error)
                }
            }
        }
        TextButton({ tap(); close() }) { Text(stringResource(R.string.setup_cancel)) }
    }
}
