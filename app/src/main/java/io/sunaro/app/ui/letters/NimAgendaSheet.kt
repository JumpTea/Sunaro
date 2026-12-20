// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.letters.NimAgenda
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.theme.lensSecondary

@Composable
internal fun NimAgendaSheet(vm: SunaroViewModel, dismiss: () -> Unit) {
    val service = vm.core.letters
    val box by service.state.collectAsStateWithLifecycle()
    val active = remember(box.tasks) { NimAgenda.pending(box.tasks) }
    // Keep completed cards in place until dismissal so a mistaken tap can be undone.
    val visible = remember { mutableStateListOf<String>() }
    LaunchedEffect(active) { visible.addAll(active.map { it.id }.filterNot(visible::contains)) }
    val byId = remember(box.tasks) { box.tasks.associateBy { it.id } }
    var detail by remember { mutableStateOf<String?>(null) }
    detail?.let { id ->
        TaskActivity(vm, id, "", null) { detail = null }
        return
    }
    SunaroSheet(stringResource(R.string.nim_agenda), dismiss) {
        Text(stringResource(if (active.isEmpty()) R.string.nim_agenda_empty else R.string.nim_agenda_hint),
            style = MaterialTheme.typography.bodyMedium, color = lensSecondary())
        if (box.paused) Text(stringResource(R.string.task_pause_hint))
        visible.forEach { id ->
            val task = byId[id] ?: return@forEach
            key(id) {
                ErrandCard(service.tasks, task, box.paused) { detail = id }
            }
        }
    }
}
