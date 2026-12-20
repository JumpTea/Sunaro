// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.core.letters.ArticleAddress
import io.sunaro.app.core.letters.ReviewedLinks

@Composable
internal fun ImportLinks(existing: String, enabled: Boolean, apply: (String) -> Unit) {
    var open by remember(existing, enabled) { mutableStateOf(false) }
    TextButton({ open = true }, enabled = enabled) { Text(stringResource(R.string.ni_import)) }
    if (!open || !enabled) return
    var input by remember { mutableStateOf("") }
    val review = remember(input) { ReviewedLinks.parse(input) }
    var selected by remember(review) { mutableStateOf(emptyList<ArticleAddress>()) }
    val proposal = remember(existing, review, selected) { review?.merge(existing, selected) }
    AlertDialog(onDismissRequest = { open = false }, textContentColor = MaterialTheme.colorScheme.onSurface,
        title = { Text(stringResource(R.string.ni_import)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.ni_import_scope))
                DraftField(input, stringResource(R.string.ni_import_field), ReviewedLinks.MAX_INPUT,
                    maxLines = 4) { input = it }
                if (review != null && input.isNotBlank()) {
                    Text(stringResource(R.string.ni_import_count, review.candidates.size, review.omitted))
                    review.candidates.forEach { candidate ->
                        val checked = candidate in selected
                        val available = checked || review.merge(existing, selected + candidate) != null
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
                            value = checked, enabled = available, role = Role.Checkbox,
                            onValueChange = { on -> selected = if (on) selected + candidate else selected - candidate }
                        )) {
                            Checkbox(checked, null, enabled = available)
                            Text(candidate.url.toString(), color = MaterialTheme.colorScheme.onSurface)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton({
                if (proposal != null) {
                    open = false
                    apply(proposal)
                }
            }, enabled = proposal != null) { Text(stringResource(R.string.ni_import_add, selected.size)) }
        },
        dismissButton = { TextButton({ open = false }) { Text(stringResource(R.string.setup_cancel)) } }
    )
}
