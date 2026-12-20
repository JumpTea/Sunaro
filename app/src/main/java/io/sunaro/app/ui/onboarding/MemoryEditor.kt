// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.onboarding

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.ui.panels.ToggleRow
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.core.evolution.LongTermFact
import kotlinx.coroutines.*

@Composable
internal fun MemoryEditor(vm: SunaroViewModel, fact: LongTermFact?) {
    var editing by remember { mutableStateOf(false) }
    var draft by remember(fact) { mutableStateOf(fact?.summary.orEmpty()) }
    val scope = rememberCoroutineScope()
    val title = if (fact == null) stringResource(R.string.setup_add) else stringResource(R.string.setup_edit)
    val failed = stringResource(R.string.setup_edit_failed)
    TextButton(onClick = { draft = fact?.summary.orEmpty(); editing = true }) { Text(title) }
    if (editing) AlertDialog(onDismissRequest = { editing = false }, title = { Text(title) },
        text = {
            OutlinedTextField(draft, { draft = it.take(160) },
                supportingText = { Text(stringResource(R.string.setup_manual)) })
        },
        confirmButton = {
            TextButton(enabled = draft.isNotBlank(), onClick = {
                scope.launch {
                    if (withContext(Dispatchers.IO) { vm.core.memory.editFact(fact?.id, draft) }) editing = false
                    else vm.showBanner(failed)
                }
            }) { Text(stringResource(R.string.setup_keep)) }
        },
        dismissButton = { TextButton({ editing = false }) { Text(stringResource(R.string.setup_cancel)) } })
}
