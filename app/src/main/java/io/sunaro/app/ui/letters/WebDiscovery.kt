// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import android.app.SearchManager
import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.sunaro.app.R
import io.sunaro.app.core.letters.PageResearch

internal fun discoveryIntent(input: String): Intent? {
    val query = PageResearch.publicQuery(input) ?: return null
    return Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, query)
}

@Composable
internal fun WebDiscovery(enabled: Boolean) {
    var open by remember { mutableStateOf(false) }
    val context = LocalContext.current
    TextButton({ open = true }, enabled = enabled) { Text(stringResource(R.string.ni_discover)) }
    if (!open || !enabled) return
    var value by remember { mutableStateOf("") }
    var failed by remember { mutableStateOf(false) }
    val query = PageResearch.publicQuery(value)
    AlertDialog(onDismissRequest = { open = false },
        title = { Text(stringResource(R.string.ni_discover)) },
        text = {
            androidx.compose.foundation.layout.Column(
                androidx.compose.ui.Modifier.verticalScroll(rememberScrollState())
            ) {
                Text(stringResource(R.string.ni_discover_info))
                DraftField(value, stringResource(R.string.research_words), 100,
                    invalid = value.isNotBlank() && query == null) {
                    value = it
                    failed = false
                }
                if (value.isNotBlank() && query == null) Text(stringResource(R.string.ni_discover_invalid),
                    color = MaterialTheme.colorScheme.error)
                if (failed) Text(stringResource(R.string.ni_discover_failed), color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton({
                val intent = discoveryIntent(value) ?: return@TextButton
                try {
                    context.startActivity(Intent.createChooser(intent, null))
                    open = false
                } catch (_: ActivityNotFoundException) {
                    failed = true
                } catch (_: SecurityException) {
                    failed = true
                }
            }, enabled = query != null) { Text(stringResource(R.string.ni_discover_choose)) }
        },
        dismissButton = { TextButton({ open = false }) { Text(stringResource(R.string.setup_cancel)) } }
    )
}
