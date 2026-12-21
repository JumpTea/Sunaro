// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.notebook

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import io.sunaro.app.R
import io.sunaro.app.core.notebook.NoteLoadIssue
import io.sunaro.app.ui.panels.PillButton
import io.sunaro.app.ui.theme.SunaroSpace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun NoteRecovery(issue: NoteLoadIssue, back: () -> Unit, retry: () -> Boolean) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    BackHandler(onBack = back)
    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))
            .verticalScroll(rememberScrollState()).padding(SunaroSpace.gutter),
        verticalArrangement = Arrangement.spacedBy(SunaroSpace.lg)
    ) {
        Text(stringResource(R.string.note_load_title), Modifier.semantics { heading() },
            style = MaterialTheme.typography.headlineSmall)
        Text(stringResource(when (issue) {
            NoteLoadIssue.INDEX -> R.string.note_load_index
            NoteLoadIssue.DOCUMENT -> R.string.note_load_body
        }), style = MaterialTheme.typography.bodyLarge)
        if (failed) Text(stringResource(R.string.note_load_still_failed),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
        PillButton(
            stringResource(R.string.note_load_retry), {
                busy = true
                failed = false
                scope.launch {
                    try {
                        failed = !withContext(Dispatchers.IO) { retry() }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        failed = true
                    } finally { busy = false }
                }
            }, Modifier.fillMaxWidth(), emphasized = true, enabled = !busy
        )
        PillButton(stringResource(R.string.note_load_back), back, Modifier.fillMaxWidth())
    }
}
