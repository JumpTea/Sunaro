// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.letters.*
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.shell.SunaroViewModel
import kotlinx.coroutines.*
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import io.sunaro.app.core.digest.InboxAccess

@Composable
internal fun ProjectInputs(vm: SunaroViewModel, goal: String, items: List<Evidence>, limit: MaterialLimit,
    project: String?, version: Long?, lookupSites: Int, append: (List<Evidence>) -> Unit) {
    var mode by remember { mutableIntStateOf(0) }
    val box by vm.core.letters.state.collectAsStateWithLifecycle()
    val titles = listOf(R.string.nt_pages, R.string.nt_image, R.string.nt_memory)
    titles.forEachIndexed { i, title ->
        TextButton({ mode = i + 1 }) { Text(stringResource(title)) }
    }
    if (mode == 0) return
    val title = stringResource(titles[mode - 1])
    val settings by vm.settings.collectAsStateWithLifecycle()
    fun snapshot() = MaterialContext(goal, items,
        ProjectRecipient.from(vm.settings.value.letters, vm.core.letters.target()), project, version, lookupSites)
    val initial = remember { snapshot() }
    val valid = initial.availableIn(box) && initial == snapshot() &&
        initial.recipient == ProjectRecipient.from(settings.letters, vm.core.letters.target())
    SunaroSheet(title, { mode = 0 }) {
        if (!valid) Text(stringResource(R.string.batch_changed))
        else {
            val collect: (List<Evidence>) -> Unit = { selection ->
                if (Research.valid(items + selection, limit) && initial == snapshot() &&
                    initial.availableIn(vm.core.letters.state.value)) {
                    append(items + selection)
                    mode = 0
                }
            }
            val add: (Evidence) -> Unit = { collect(listOf(it)) }
            when (mode) {
                1 -> PageSearch(vm.core.letters, goal, items, limit, collect) {
                    initial.availableIn(vm.core.letters.state.value)
                }
                2 -> PictureInput(vm, items, limit, add)
                3 -> MemoryInput(vm, items, limit, add)
            }
        }
        TextButton({ mode = 0 }) { Text(stringResource(R.string.setup_cancel)) }
    }
}

@Composable
internal fun PageSearch(service: LetterBox, goal: String, items: List<Evidence>, limit: MaterialLimit, add: (List<Evidence>) -> Unit,
    read: suspend (ArticleAddress) -> ArticlePreview = PublicArticle::read, authorized: () -> Boolean) {
    var input by remember { mutableStateOf("") }
    var question by remember { mutableStateOf(goal.take(600)) }
    var fallback by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<PageResearch.Result?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) job?.cancel()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); job?.cancel() }
    }
    val seeds = remember(input) { PageResearch.seeds(input) }
    val mailbox by service.state.collectAsStateWithLifecycle()
    val preference = mailbox.workflow.defaults[ChoiceKind.DEPTH]?.selected
    var budget by remember(preference) { mutableStateOf(preference?.takeIf { it in 1..6 }?.toString() ?: "4") }
    val count = budget.toIntOrNull() ?: 0
    DraftField(question, stringResource(R.string.nt_question), 600, enabled = job == null) { question = it; result = null }
    DraftField(fallback, stringResource(R.string.ni_fallback), 100, enabled = job == null) { fallback = it; result = null }
    DraftField(input, stringResource(R.string.ni_sites), 1922, maxLines = 5, enabled = job == null) { input = it; result = null }
    FlowRow {
        WebDiscovery(enabled = job == null)
        ImportLinks(input, job == null) { proposal ->
            input = proposal
            result = null
        }
    }
    if (seeds != null && count < seeds.size) Text(stringResource(R.string.ni_increase_budget, seeds.size))
    DraftField(budget, stringResource(R.string.ni_budget), 1, enabled = job == null) { budget = it; result = null }
    var stopOnMatch by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().toggleable(stopOnMatch, enabled = job == null,
        role = androidx.compose.ui.semantics.Role.Checkbox) { stopOnMatch = it; result = null }) {
        Checkbox(stopOnMatch, null, enabled = job == null)
        Text(stringResource(R.string.ni_stop_when_matched))
    }
    Text(stringResource(R.string.ni_sites_info))
    seeds?.forEach { Text(it.url.toString()) }
    if (job == null) Button({
        if (seeds != null && job == null) job = scope.launch {
            result = null
            val state = service.state.value.workflow
            try {
                val found = PageResearch.investigate(seeds, question, fallback, count, authorized, stopOnMatch, read)
                result = found
                if (state.learning && found.sources.isNotEmpty() && authorized())
                    service.tools.preference(ChoiceKind.DEPTH, DefaultAction.OBSERVE, count, state)
            }
            finally { job = null }
        }
    }, enabled = seeds != null && count in seeds.size..6 && question.isNotBlank() && question.length <= 600 && fallback.length <= 100) {
        Text(stringResource(R.string.nt_read))
    } else {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        TextButton({ job?.cancel() }) { Text(stringResource(R.string.ni_stop)) }
    }
    result?.let { found ->
        Text(stringResource(R.string.nt_results, found.sources.size, found.failures))
        Text(stringResource(when {
            found.stoppedEarly -> R.string.ni_stopped_early
            found.exhausted -> R.string.ni_limit
            else -> R.string.ni_done
        }, found.visits))
        if (found.fallbackTerms.isNotEmpty()) {
            Text(stringResource(R.string.ni_fallback_used, found.fallbackTerms.joinToString(" · ")))
        }
        val applied = found.terms + found.fallbackTerms
        if (applied.isNotEmpty()) {
            Text(stringResource(R.string.ni_terms, applied.joinToString(" · "), found.matched))
            if (found.matched == 0) Text(stringResource(R.string.ni_refine))
        }
        if (applied.isEmpty()) Text(stringResource(R.string.ni_no_terms))
        found.visitedUrls.forEachIndexed { i, url -> Text(stringResource(R.string.ni_visit, i + 1, url)) }
        if (found.leads.isNotEmpty()) {
            Text(stringResource(R.string.ni_leads))
            found.leads.forEach { lead ->
                Text(stringResource(R.string.ni_lead, lead.referringHost, lead.target.url.toString()))
                val proposal = (seeds.orEmpty().map { it.url.toString() } + lead.target.url.toString()).joinToString("\n")
                TextButton({
                    input = proposal
                    budget = maxOf(count, seeds.orEmpty().size + 1).toString()
                    result = null
                }, enabled = job == null && PageResearch.seeds(proposal) != null) {
                    Text(stringResource(R.string.ni_add_lead, lead.target.url.host))
                }
            }
        }
        found.errors.forEach { error ->
            Text(error.url)
            Text(stringResource(when (error.reason) {
                ArticleFailure.REDIRECT -> R.string.article_redirect
                ArticleFailure.STATUS -> R.string.article_status
                ArticleFailure.TYPE -> R.string.article_type
                ArticleFailure.SIZE -> R.string.article_big
                ArticleFailure.EMPTY -> R.string.article_empty
                ArticleFailure.ADDRESS -> R.string.article_invalid
                ArticleFailure.TIMEOUT -> R.string.article_timeout
                null -> R.string.ni_connection
            }))
        }
        found.sources.forEach { item ->
            Text(item.url)
            Text(item.excerpt)
            Button({ add(listOf(item)) }, enabled = Research.valid(items + item, limit)) { Text(stringResource(R.string.article_confirm)) }
        }
        if (found.sources.size > 1 && Research.valid(items + found.sources, limit))
            Button({ add(found.sources) }) { Text(stringResource(R.string.batch_add, found.sources.size)) }
    }
}

@Composable
private fun PictureInput(vm: SunaroViewModel, items: List<Evidence>, limit: MaterialLimit, add: (Evidence) -> Unit) {
    val resolver = LocalContext.current.contentResolver
    var uri by remember { mutableStateOf<android.net.Uri?>(null) }
    var index by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        if (it != null) { uri = it; index = 0; error = false }
    }
    val brain = vm.core.brain
    val scope = rememberCoroutineScope()
    var job by remember { mutableStateOf<Job?>(null) }
    val running = job != null
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) job?.cancel()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); job?.cancel() }
    }
    var selected by remember { mutableStateOf(listOf<VisualMaterial.Preview>()) }
    var lostAccess by remember { mutableStateOf(false) }
    Button({
        try { lostAccess = false; pick.launch(arrayOf("image/*", VisualMaterial.PDF)) }
        catch (_: RuntimeException) { error = true }
    }, enabled = !running) { Text(stringResource(R.string.nt_pick)) }
    if (error) Text(stringResource(R.string.nt_failed))
    if (lostAccess) Text(stringResource(R.string.nv_unavailable))
    val file = uri ?: return
    var preview by remember(file, index) { mutableStateOf<VisualMaterial.Preview?>(null) }
    LaunchedEffect(file, index) {
        error = false
        try { preview = withTimeout(15000) { VisualMaterial.preview(resolver, file, index) } }
        catch (_: Exception) { ensureActive(); error = true }
    }
    val picture = preview ?: return
    Image(picture.bitmap.asImageBitmap(), null, Modifier.fillMaxWidth().heightIn(max = 320.dp))
    if (picture.pages > 1) {
        Text(stringResource(R.string.nt_page, index + 1, picture.pages))
        Row {
            TextButton({ index-- }, enabled = !running && index > 0) { Text(stringResource(R.string.nt_prev)) }
            TextButton({ index++ }, enabled = !running && index + 1 < picture.pages) { Text(stringResource(R.string.nt_next)) }
        }
    }
    if (picture.number > 0) {
        var jump by remember(file) { mutableStateOf("") }
        DraftField(jump, stringResource(R.string.nv_jump), 6) { jump = it }
        val page = jump.toIntOrNull() ?: 0
        TextButton({ index = page - 1 }, enabled = !running && page in 1..picture.pages) {
            Text(stringResource(R.string.nv_go))
        }
    }
    val kept = selected.any { it.source == picture.source && it.number == picture.number }
    TextButton({ selected = selected + picture }, enabled = !running && !kept && selected.size < 4) {
        Text(stringResource(R.string.nv_keep))
    }
    val batch = selected.ifEmpty { listOf(picture) }
    if (selected.isNotEmpty()) {
        Text(stringResource(R.string.nv_selected))
        selected.forEachIndexed { i, item ->
            Image(item.bitmap.asImageBitmap(), null, Modifier.fillMaxWidth().heightIn(max = 160.dp))
            TextButton({ selected = selected - item }, enabled = !running) {
                Text(stringResource(R.string.nv_remove, i + 1,
                    if (item.number > 0) stringResource(R.string.nt_page, item.number, item.pages) else ""))
            }
        }
    }
    val target = brain.visionTarget()
    if (target == null) { Text(stringResource(R.string.nt_no_vision)); return }
    val prompt = stringResource(R.string.nt_describe)
    var question by remember { mutableStateOf(prompt) }
    var output by remember(batch, target.origin, target.model) { mutableStateOf("") }
    DraftField(question, stringResource(R.string.nt_question), 400) { if (!running) question = it }
    Text(stringResource(R.string.nt_vision, target.origin, target.model, batch.size))
    Button({
        if (job != null) return@Button
        error = false
        output = ""
        job = scope.launch {
            try {
                val answer = VisualMaterial.analyze(resolver, brain, target, batch, question)
                if (target.matches(brain.visionTarget())) output = answer else error = true
            } catch (_: VisualMaterial.SourceUnavailable) {
                ensureActive()
                uri = null
                selected = emptyList()
                lostAccess = true
            } catch (_: Exception) { ensureActive(); error = true }
            finally { job = null }
        }
    }, enabled = !running && question.isNotBlank() && question.length <= 400) { Text(stringResource(R.string.nt_analyze)) }
    if (running) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        TextButton({ job?.cancel() }) { Text(stringResource(R.string.setup_cancel)) }
    }
    if (output.isNotEmpty()) {
        DraftField(output, stringResource(R.string.research_excerpt), 4000, maxLines = 6) { output = it }
        val title = stringResource(R.string.nt_visual_source, batch.size) +
            batch.filter { it.number > 0 }.joinToString("") { " [PDF " + it.number + "]" }
        val item = Evidence(title, output)
        ChecklistInput(vm.core.letters, output)
        TextButton({ question = output.take(300) }) { Text(stringResource(R.string.nv_next)) }
        Button({ add(item) }, enabled = Research.valid(items + item, limit)) { Text(stringResource(R.string.article_confirm)) }
    }
}

@Composable
private fun MemoryInput(vm: SunaroViewModel, items: List<Evidence>, limit: MaterialLimit, add: (Evidence) -> Unit) {
    val context = LocalContext.current
    val service = vm.core.letters
    val box by service.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    Text(stringResource(R.string.ns_copy))
    val enabled = activePermit(box, NimTool.MEMORY)
    Button({ scope.launch { service.tools.grant(NimTool.MEMORY, !enabled) } }) {
        Text(stringResource(if (enabled) R.string.nt_revoke else R.string.nt_authorize))
    }
    if (!enabled) return
    val entries by vm.core.infoBuffer.itemsFlow.collectAsStateWithLifecycle()
    var query by remember { mutableStateOf("") }
    DraftField(query, stringResource(R.string.nt_filter), 60) { query = it }
    val currentSettings by vm.settings.collectAsStateWithLifecycle()
    val access = InboxAccess.read(context, currentSettings)
    val visible = entries.filter { access.allows(it) && !LetterPolicy.sensitive(it.title + it.body) &&
        SourceHints.matches(it, query) }.take(12)
    if (visible.isEmpty()) Text(stringResource(R.string.nt_empty))
    for (entry in visible) {
        val item = Evidence(entry.sourceLabel.take(100), (entry.title + "\n" + entry.body).trim().take(1500))
        Text(item.title)
        Text(item.excerpt)
        TextButton({
            if (!service.state.value.paused && service.state.value.permits(NimTool.MEMORY) && entry in vm.core.infoBuffer.all() &&
                InboxAccess.read(context, vm.settings.value).allows(entry)) add(item)
        }, enabled = Research.valid(items + item, limit)) { Text(stringResource(R.string.article_confirm)) }
    }
}
