// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.vision

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.session.ArchiveProblem
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.panels.ToggleRow
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun LiveDisclosure(vm: SunaroViewModel, dismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var enabled by remember { mutableStateOf(true) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    SunaroSheet(stringResource(R.string.history_intro), dismiss) {
        Text(stringResource(R.string.history_intro_note))
        ToggleRow(stringResource(R.string.history_media), enabled, { enabled = it },
            subtitle = stringResource(R.string.history_media_hint))
        Text(stringResource(R.string.history_choice), style = MaterialTheme.typography.bodySmall,
            color = LocalSunaroVisuals.current.muted)
        if (error) Text(stringResource(R.string.history_preference_failed), color = MaterialTheme.colorScheme.error)
        Button(
            onClick = {
                saving = true
                val selected = enabled
                scope.launch {
                    error = !withContext(Dispatchers.IO) { vm.core.settings.update { it.copy(saveLiveMedia = selected) } }
                    saving = false
                }
            }, enabled = !saving, modifier = Modifier.fillMaxWidth()
        ) { Text(stringResource(R.string.history_advance)) }
        TextButton(onClick = dismiss, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.action_cancel)) }
    }
}

@Composable
internal fun MediaPreference(vm: SunaroViewModel) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var failed by remember { mutableStateOf(false) }
    var writing by remember { mutableStateOf(false) }
    ToggleRow(
        stringResource(R.string.history_media), settings.saveLiveMedia == true,
        onCheckedChange = { value ->
            if (!writing) {
                writing = true
                scope.launch {
                    failed = !withContext(Dispatchers.IO) { vm.core.settings.update { it.copy(saveLiveMedia = value) } }
                    writing = false
                }
            }
        }, subtitle = stringResource(R.string.history_media_hint)
    )
    if (failed) Text(stringResource(R.string.history_preference_failed), color = MaterialTheme.colorScheme.error)
}

@Composable
internal fun LiveStorageNotice(vm: SunaroViewModel) {
    val archive = vm.core.liveArchive
    val problem by archive.problem.collectAsStateWithLifecycle()
    val store by vm.core.store.historyProblem.collectAsStateWithLifecycle()
    val result = when (problem) {
        ArchiveProblem.LOW_SPACE -> R.string.history_low
        ArchiveProblem.BUSY -> R.string.history_busy
        ArchiveProblem.READ -> R.string.history_error_read
        ArchiveProblem.WRITE -> R.string.history_error_write
        ArchiveProblem.DELETE -> R.string.history_error_delete
        null -> if (store) R.string.history_error_store else return
    }
    Surface(color = MaterialTheme.colorScheme.errorContainer, shape = RoundedCornerShape(20.dp)) {
        Row(Modifier.padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(result), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            IconButton(onClick = {
                if (problem != null) archive.dismissProblem() else vm.core.store.clearHistoryWarning()
            }) { SunaroIcon(SunaroIcons.Close, stringResource(R.string.action_cancel)) }
        }
    }
}

@Composable
internal fun TemporaryPill(end: () -> Unit, enabled: Boolean) {
    Surface(
        onClick = end, enabled = enabled, shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier.padding(horizontal = SunaroSpace.gutter, vertical = 4.dp)
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SunaroIcon(SunaroIcons.Incognito, null, size = 18.dp)
            Text(stringResource(R.string.history_temporary_label), style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.weight(1f))
            Text(stringResource(R.string.history_temporary_done), style = MaterialTheme.typography.labelMedium)
        }
    }
}
