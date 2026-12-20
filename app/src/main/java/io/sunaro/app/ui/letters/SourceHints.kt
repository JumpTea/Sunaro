// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.digest.InboxAccess
import io.sunaro.app.core.digest.InfoSourceKind
import io.sunaro.app.core.letters.*
import io.sunaro.app.ui.shell.SunaroViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun activePermit(box: Mailbox, tool: NimTool): Boolean {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val phase by lifecycle.currentStateFlow.collectAsState()
    val deadline = box.grantEnds[tool.name] ?: Long.MAX_VALUE
    var expired by remember(deadline, phase) { mutableStateOf(System.currentTimeMillis() >= deadline) }
    LaunchedEffect(deadline, phase) {
        if (deadline != Long.MAX_VALUE && phase.isAtLeast(Lifecycle.State.STARTED)) {
            delay((deadline - System.currentTimeMillis()).coerceAtLeast(0L))
            expired = true
        }
    }
    return !expired && box.permits(tool)
}

@Composable
internal fun SourceHintSettings(vm: SunaroViewModel) {
    val service = vm.core.letters
    val box by service.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val allowed = activePermit(box, NimTool.MEMORY)
    val existing = box.sourceHints
    if (!allowed && existing.isEmpty()) return
    var expanded by remember { mutableStateOf(false) }
    TextButton({ expanded = !expanded }) { Text(stringResource(R.string.ns_sources, existing.size)) }
    if (!expanded) return
    Text(stringResource(R.string.ns_source_info), style = MaterialTheme.typography.bodySmall)
    var selected by remember(existing, allowed) { mutableStateOf(existing.keys.toSet()) }
    var failure by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val settings by vm.settings.collectAsStateWithLifecycle()
    val access = InboxAccess.read(context, settings)
    if (allowed && !box.paused) {
        val items by vm.core.infoBuffer.itemsFlow.collectAsStateWithLifecycle()
        val candidates = items.filter { it.kind == InfoSourceKind.NOTIFICATION && access.allows(it) &&
            it.sourcePkg.isNotBlank() && it.sourcePkg != context.packageName }.associate { it.sourcePkg to it.sourceLabel }
        if (candidates.isEmpty()) Text(stringResource(R.string.nt_empty))
        for (pkg in existing.keys + candidates.keys) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    candidates[pkg]?.let { Text(it) }
                    Text(pkg, style = MaterialTheme.typography.bodySmall)
                }
                Checkbox(pkg in selected, { yes -> selected = if (yes) selected + pkg else selected - pkg },
                    enabled = pkg in selected || (selected.size < 32 && pkg in candidates))
            }
        }
        if (selected != existing.keys) Button({
            val chosen = selected
            scope.launch {
                val visible = InboxAccess.read(context, vm.settings.value)
                val current = vm.core.infoBuffer.all()
                failure = (chosen - existing.keys).any { pkg -> current.none {
                    it.kind == InfoSourceKind.NOTIFICATION && it.sourcePkg == pkg && visible.allows(it)
                } } || !service.setHintSources(existing, chosen)
                if (!failure) expanded = false
            }
        }) { Text(stringResource(R.string.ns_apply, selected.size)) }
    }
    if (existing.isNotEmpty()) TextButton({
        scope.launch { failure = !service.setHintSources(existing, emptySet()) }
    }) { Text(stringResource(R.string.ns_clear)) }
    if (failure) Text(stringResource(R.string.nt_save_failed), color = MaterialTheme.colorScheme.error)
}

@Composable
internal fun LocalSourceHints(vm: SunaroViewModel) {
    val service = vm.core.letters
    val box by service.state.collectAsStateWithLifecycle()
    if (box.sourceHints.isEmpty() || box.paused || !activePermit(box, NimTool.MEMORY)) return
    val settings by vm.settings.collectAsStateWithLifecycle()
    val items by vm.core.infoBuffer.itemsFlow.collectAsStateWithLifecycle()
    val access = InboxAccess.read(LocalContext.current, settings)
    if (!access.notifications) return
    var query by remember(box.sourceHints, access) { mutableStateOf("") }
    var search by remember(box.sourceHints, access) { mutableStateOf(false) }
    val digest by key(box.sourceHints, access, items, query) {
        produceState<SourceDigest?>(null) {
            while (true) {
                val now = System.currentTimeMillis()
                value = withContext(Dispatchers.Default) {
                    SourceHints.digest(box, items, access, now, query)
                }
                val oldest = items.asSequence().filter {
                    it.sourcePkg in box.sourceHints && now - it.timestamp in 0 until 24 * PageMonitor.HOUR
                }.minOfOrNull { it.timestamp } ?: break
                delay(oldest + 24 * PageMonitor.HOUR - now)
            }
        }
    }
    if (digest != null || search) {
        TextButton({ search = !search; query = "" }) {
            Text(stringResource(if (search) R.string.settings_back else R.string.ns_search_sources))
        }
        if (search) {
            DraftField(query, stringResource(R.string.ns_search_filter), 80) { query = it }
            if (digest == null) Text(stringResource(R.string.ns_no_match))
        }
    }
    digest?.let { counts ->
        var dismissed by remember(counts) { mutableStateOf(false) }
        if (!dismissed) TextButton({ dismissed = true }) {
            Text(stringResource(R.string.ns_digest, counts.tasks, counts.meetings, counts.changes, counts.sharedTimes))
        }
    }
}
