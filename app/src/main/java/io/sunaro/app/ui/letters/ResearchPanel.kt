// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.letters.*
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.theme.*
import kotlinx.coroutines.*

@Composable
internal fun ResearchPanel(
    vm: SunaroViewModel,
    goal: String,
    items: List<Evidence>,
    existing: List<Evidence> = emptyList(),
    currentProject: String? = null,
    version: Long? = null,
    lookupSites: Int = 0,
    update: (List<Evidence>) -> Unit
) {
    val tap = rememberActionHaptic()
    var open by remember { mutableStateOf(false) }
    var label by remember { mutableStateOf("") }
    var excerpt by remember { mutableStateOf("") }
    var origin by remember(currentProject) { mutableStateOf<ReportOrigin?>(null) }
    val all = existing + items
    val status = stringResource(if (open) R.string.nim_ref_expanded else R.string.nim_ref_closed)
    TextButton({ tap(); open = !open }, Modifier.fillMaxWidth().semantics { stateDescription = status },
        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)) {
        SunaroIcon(SunaroIcons.Note, null, tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(SunaroSpace.sm))
        Text(stringResource(if (existing.isEmpty()) R.string.research_title else R.string.research_append, items.size),
            Modifier.weight(1f))
        SunaroIcon(SunaroIcons.ChevronDown, null, Modifier.rotate(if (open) 180f else 0f))
    }
    if (!open) return
    val limit = MaterialLimit.forSites(lookupSites)
    val left = limit.remainingCount(all)
    val remaining = limit.remainingChars(all)
    Text(stringResource(R.string.research_info, limit.count, limit.characters), style = MaterialTheme.typography.bodySmall)
    if (lookupSites > 0) Text(stringResource(R.string.research_reserved, lookupSites,
        MaterialLimit.FULL.characters - limit.characters), style = MaterialTheme.typography.bodySmall)
    val statusText = when {
        !limit.fits(all) -> stringResource(R.string.research_exceeded)
        left == 0 || remaining == 0 -> stringResource(R.string.research_full)
        else -> stringResource(R.string.research_remaining, left, remaining)
    }
    Text(statusText, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.labelMedium)
    EvidenceList(items, existing.size) { update(items - it) }
    if (left == 0 || remaining == 0) return
    val appended: (List<Evidence>) -> Unit = { next ->
        if (Research.valid(next, limit)) update(next.drop(existing.size))
    }
    MaterialPicker(snapshot = {
        val service = vm.core.letters
        val recipient = ProjectRecipient.from(vm.settings.value.letters, service.target())
        MaterialContext(goal, all, recipient, currentProject, version, lookupSites)
            .takeIf { it.availableIn(service.state.value) }
    }, update = appended)
    ProjectInputs(vm, goal, all, limit, currentProject, version, lookupSites, appended)
    ArticlePicker(all, limit = limit, update = appended)
    ProjectMemories(vm, goal, all, limit, appended)
    NoteSource(vm.core.notes, label.isNotEmpty() || excerpt.isNotEmpty()) { title, text ->
        origin = null
        label = title
        excerpt = text
    }
    ReportSource(vm.core.letters, currentProject, label.isNotEmpty() || excerpt.isNotEmpty()) { item ->
        origin = item.origin
        label = item.title
        excerpt = item.excerpt
    }
    if (origin != null) {
        val recipientLabel = if (goal.isBlank()) stringResource(R.string.ni_current) else goal
        Text(stringResource(R.string.ni_recipient, recipientLabel), style = MaterialTheme.typography.labelLarge)
        Text(stringResource(R.string.ni_copy), style = MaterialTheme.typography.bodySmall)
    }
    DraftField(label, stringResource(R.string.research_label), MaterialBatch.TITLE_LIMIT) { label = it }
    DraftField(excerpt, stringResource(R.string.research_excerpt), ProjectDocument.LIMIT, maxLines = 5) { excerpt = it }
    ImportMaterial(excerpt) { origin = null; excerpt = it }
    val local = Evidence(label.trim(), excerpt.trim(), origin = origin)
    val valid = Research.valid(all + local, limit)
    OutlinedButton({
        tap()
        update(items + local)
        origin = null
        label = ""
        excerpt = ""
    }, enabled = MaterialBatch.validTitle(label) && excerpt.length <= ProjectDocument.LIMIT && valid) {
        Text(stringResource(R.string.research_add))
    }
    if (local.valid && !valid) {
        Text(stringResource(R.string.research_over), color = MaterialTheme.colorScheme.error)
    }
    SearchSources(all, limit, appended)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SearchSources(items: List<Evidence>, limit: MaterialLimit, update: (List<Evidence>) -> Unit) {
    val scope = rememberCoroutineScope()
    val tap = rememberActionHaptic()
    var words by remember { mutableStateOf("") }
    var wiki by remember { mutableStateOf(true) }
    var papers by remember { mutableStateOf(false) }
    var found by remember { mutableStateOf(emptyList<Evidence>()) }
    var job by remember { mutableStateOf<Job?>(null) }
    var errors by remember { mutableStateOf(emptyList<String>()) }
    var searched by remember { mutableStateOf(false) }
    val names = listOf(stringResource(R.string.research_wiki), stringResource(R.string.research_arxiv))
    fun selections() = buildList {
        if (wiki) add(Lookup(words.trim(), false))
        if (papers) add(Lookup(words.trim(), true))
    }
    val queries = selections()
    val allowed = words.length <= 100 && queries.all { it.allowed() }
    val invalid = words.isNotBlank() && !allowed
    fun resetResults() {
        found = emptyList()
        errors = emptyList()
        searched = false
    }
    HorizontalDivider()
    Text(stringResource(R.string.research_scope), style = MaterialTheme.typography.bodySmall)
    DraftField(words, stringResource(R.string.research_words), 100, invalid = invalid, enabled = job == null) {
        words = it
        resetResults()
    }
    if (invalid && words.length <= 100) Text(stringResource(R.string.research_private), color = MaterialTheme.colorScheme.error,
        style = MaterialTheme.typography.bodySmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
        FilterChip(wiki, { wiki = !wiki; resetResults() }, { Text(names[0]) }, enabled = job == null)
        FilterChip(papers, { papers = !papers; resetResults() }, { Text(names[1]) }, enabled = job == null)
    }
    val running = job
    if (running == null) Button({
        if (job != null || queries != selections()) return@Button
        tap()
        resetResults()
        val request = scope.launch(start = CoroutineStart.LAZY) {
            for (query in queries) {
                ensureActive()
                try {
                    val results = PublicResearch.search(query.words, query.papers)
                    ensureActive()
                    found = found + results
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { errors = errors + names[if (query.papers) 1 else 0] }
            }
            searched = true
        }
        job = request
        request.invokeOnCompletion { if (job === request) job = null }
        request.start()
    }, enabled = queries.isNotEmpty() && allowed) { Text(stringResource(R.string.research_search)) }
    else TextButton({ if (running.isActive) { tap(); running.cancel() } }) { Text(stringResource(R.string.research_stop)) }
    if (errors.isNotEmpty()) Text(stringResource(R.string.research_error, errors.joinToString()),
        color = MaterialTheme.colorScheme.error)
    if (searched && found.isEmpty() && errors.isEmpty()) Text(stringResource(R.string.research_empty))
    for (item in found.filter { it !in items }) {
        EvidenceCard(item, item.title)
        OutlinedButton({ update(items + item) }, enabled = Research.valid(items + item, limit)) {
            Text(stringResource(R.string.research_add))
        }
    }
}

@Composable
internal fun EvidenceList(items: List<Evidence>, offset: Int = 0, remove: ((Evidence) -> Unit)? = null) {
    if (items.isEmpty()) return
    val tap = rememberActionHaptic()
    Text(stringResource(R.string.research_verify), style = MaterialTheme.typography.bodySmall)
    items.forEachIndexed { index, item ->
        EvidenceCard(item, "[S" + (offset + index + 1) + "] " + item.title)
        if (remove != null) TextButton({ tap(); remove(item) }) { Text(stringResource(R.string.research_remove)) }
    }
}

@Composable
internal fun EvidenceCard(item: Evidence, title: String) {
    val handler = LocalUriHandler.current
    val tap = rememberActionHaptic()
    val colors = MaterialTheme.colorScheme
    val visuals = LocalSunaroVisuals.current
    val permalink = remember(item) { item.permalink }
    var expanded by remember(item) { mutableStateOf(false) }
    var failed by remember(item) { mutableStateOf(false) }
    val status = stringResource(if (expanded) R.string.nim_ref_expanded else R.string.nim_ref_closed)
    val toggle: () -> Unit = {
        tap()
        expanded = !expanded
    }
    val resize = if (visuals.microFx.breathingGlow) Modifier.animateContentSize(SunaroMotion.fast()) else Modifier
    Surface(Modifier.fillMaxWidth(), shape = SunaroRadius.Md,
        color = visuals.materials.chrome, contentColor = colors.onSurface) {
        Column(Modifier.then(resize)) {
            Column(
                Modifier.fillMaxWidth().semantics { stateDescription = status }
                    .clickable(role = Role.Button, onClick = toggle)
                    .heightIn(min = 48.dp).padding(SunaroSpace.md),
                verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
                    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall,
                        maxLines = if (expanded) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis)
                    SunaroIcon(SunaroIcons.ChevronDown, null, Modifier.rotate(if (expanded) 180f else 0f),
                        size = SunaroSpace.lg)
                }
                if (!expanded) Text(item.excerpt, style = MaterialTheme.typography.bodyMedium,
                    maxLines = 3, overflow = TextOverflow.Ellipsis, color = colors.onSurface.copy(alpha = .76f))
            }
            if (expanded) {
                SelectionContainer {
                    Text(item.excerpt, Modifier.padding(horizontal = SunaroSpace.md),
                        style = MaterialTheme.typography.bodyLarge)
                }
                TextButton(toggle) { Text(stringResource(R.string.nim_ref_less)) }
            }
            if (permalink.isNotBlank() && item.valid) {
                SelectionContainer {
                    Text(permalink, Modifier.padding(horizontal = SunaroSpace.md),
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurface.copy(alpha = .76f))
                }
                TextButton(
                    onClick = { failed = runCatching { handler.openUri(permalink) }.isFailure },
                    colors = ButtonDefaults.textButtonColors(contentColor = colors.onSurface)
                ) {
                    SunaroIcon(SunaroIcons.Link, null, size = SunaroSpace.lg)
                    Spacer(Modifier.width(SunaroSpace.sm))
                    Text(stringResource(R.string.research_open))
                }
                if (failed) Text(stringResource(R.string.research_browser_error),
                    Modifier.padding(SunaroSpace.md).semantics { liveRegion = LiveRegionMode.Polite },
                    color = colors.error, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LookupPermission(lookup: Lookup?, second: Lookup?, changeSecond: (Lookup?) -> Unit, update: (Lookup?) -> Unit) {
    FilterChip(lookup != null, { update(if (lookup == null) Lookup("", false) else null) },
        { Text(stringResource(R.string.research_grant)) })
    if (lookup == null) return
    Text(stringResource(R.string.research_grant_info), style = MaterialTheme.typography.bodySmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
        FilterChip(!lookup.papers, { update(lookup.copy(papers = false)) },
            { Text(stringResource(R.string.research_wiki)) })
        FilterChip(lookup.papers, { update(lookup.copy(papers = true)) },
            { Text(stringResource(R.string.research_arxiv)) })
    }
    DraftField(lookup.words, stringResource(R.string.research_words), 100) { update(lookup.copy(words = it)) }
    val other = stringResource(if (lookup.papers) R.string.research_wiki else R.string.research_arxiv)
    io.sunaro.app.ui.panels.ToggleRow(stringResource(R.string.research_pair, other), second != null,
        { changeSecond(if (it) Lookup("", !lookup.papers) else null) },
        subtitle = stringResource(R.string.research_pair_info))
    if (second != null) DraftField(second.words, stringResource(R.string.research_site_words, other), 100) {
        changeSecond(second.copy(words = it))
    }
}

@Composable
internal fun SourceResults(checks: List<SourceCheck>) {
    Text(stringResource(R.string.research_report), style = MaterialTheme.typography.titleSmall)
    for (check in checks) {
        val site = stringResource(if (check.query.papers) R.string.research_arxiv else R.string.research_wiki)
        val status = when {
            check.failed -> stringResource(R.string.research_failed_site)
            check.ids.isEmpty() -> stringResource(R.string.research_empty_site)
            else -> check.ids.joinToString(" ") { "[S$it]" }
        }
        Text(stringResource(R.string.research_site_result, site, check.query.words, status),
            style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun ProjectMemories(vm: SunaroViewModel, goal: String, items: List<Evidence>, limit: MaterialLimit,
    update: (List<Evidence>) -> Unit) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val box by vm.core.letters.state.collectAsStateWithLifecycle()
    val book = box.memory
    if (!book.active(settings.letters) || !book.enabled || goal.isBlank()) return
    val profile by vm.core.memory.profile.collectAsStateWithLifecycle()
    val matches = remember(book, profile, settings.access, settings.letters, goal) {
        book.select(goal, if (CrossEntityLookup.permitted(settings, book)) profile.facts else emptyList())
    }
    val title = stringResource(R.string.nim_memory_source)
    val available = matches.filter { text -> items.none { it.excerpt == text } }
    if (available.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    TextButton({ open = !open }) { Text(stringResource(R.string.nim_memory_matches, available.size)) }
    if (!open) return
    Text(stringResource(R.string.nim_memory_snapshot), style = MaterialTheme.typography.bodySmall)
    available.forEach { summary ->
        val next = items + Evidence(title, summary)
        Text(summary)
        OutlinedButton({ update(next) }, enabled = Research.valid(next, limit)) {
            Text(stringResource(R.string.research_add))
        }
    }
}
