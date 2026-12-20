// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.sunaro.app.R
import io.sunaro.app.core.letters.*
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.theme.*
import kotlinx.coroutines.*

@Composable
internal fun ArticlePicker(
    items: List<Evidence>,
    limit: MaterialLimit = MaterialLimit.FULL,
    read: suspend (ArticleAddress) -> ArticlePreview = PublicArticle::read,
    update: (List<Evidence>) -> Unit
) {
    var open by remember { mutableStateOf(false) }
    val tap = rememberActionHaptic()
    TextButton({ tap(); open = true }) { Text(stringResource(R.string.article_open)) }
    if (!open) return
    var page by remember { mutableStateOf<ArticlePreview?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var error by remember { mutableIntStateOf(0) }
    var input by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val owner = LocalLifecycleOwner.current
    fun cancel() {
        val current = job ?: return
        job = null
        current.cancel()
        error = R.string.article_cancelled
    }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) cancel() }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer); job?.cancel() }
    }
    SunaroSheet(stringResource(R.string.article_open), { cancel(); open = false }) {
        val current = page
        if (current == null) {
            val address = remember(input) { ArticleAddress.parse(input.trim()) }
            val waiting = job != null
            OutlinedTextField(input, { input = it; error = 0 }, Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.article_address)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                enabled = !waiting, maxLines = 5, isError = input.isNotBlank() && address == null)
            Text(stringResource(R.string.article_hint), style = MaterialTheme.typography.bodyMedium)
            if (address != null) {
                Text(stringResource(R.string.article_disclosure, address.url.host), style = MaterialTheme.typography.bodyMedium)
                SelectionContainer { Text(address.url.toString(), style = MaterialTheme.typography.bodySmall) }
            } else if (input.isNotBlank()) {
                Text(stringResource(R.string.article_invalid), color = MaterialTheme.colorScheme.error)
            }
            if (waiting) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                TextButton({ tap(); cancel() }) { Text(stringResource(R.string.article_stop)) }
            } else Button({
                if (!open || address == null || address.url != ArticleAddress.parse(input.trim())?.url ||
                    job != null || !owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
                    return@Button
                tap()
                error = 0
                val work = scope.launch(start = CoroutineStart.LAZY) {
                    try {
                        val result = read(address)
                        ensureActive()
                        if (result.address.url == address.url) page = result else error = R.string.article_network
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        ensureActive()
                        error = when ((e as? ArticleReadFailure)?.reason) {
                            ArticleFailure.REDIRECT -> R.string.article_redirect
                            ArticleFailure.STATUS -> R.string.article_status
                            ArticleFailure.TYPE -> R.string.article_type
                            ArticleFailure.SIZE -> R.string.article_big
                            ArticleFailure.EMPTY -> R.string.article_empty
                            ArticleFailure.ADDRESS -> R.string.article_invalid
                            ArticleFailure.TIMEOUT -> R.string.article_timeout
                            else -> R.string.article_network
                        }
                    } finally {
                        if (job == coroutineContext[Job]) job = null
                    }
                }
                job = work
                work.start()
            }, enabled = address != null) { Text(stringResource(R.string.article_allow)) }
            if (error != 0) Text(stringResource(error),
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        } else {
            TextButton({ tap(); page = null; input = "" }) { Text(stringResource(R.string.article_new)) }
            ArticleSelection(current, items, limit) { item ->
                if (open && Research.valid(items + item, limit)) {
                    tap()
                    update(items + item)
                    open = false
                }
            }
        }
        TextButton({ cancel(); open = false }) { Text(stringResource(R.string.setup_cancel)) }
    }
}

@Composable
private fun ArticleSelection(page: ArticlePreview, items: List<Evidence>, budget: MaterialLimit, add: (Evidence) -> Unit) {
    val limit = minOf(ProjectDocument.LIMIT, budget.remainingChars(items))
    var selected by remember(page) { mutableStateOf(TextFieldValue(page.text)) }
    var title by remember(page) { mutableStateOf(page.address.url.host) }
    val range = selected.selection
    val evidence = remember(page, range, title, limit) { page.select(range.min, range.max, title, limit) }
    val tap = rememberActionHaptic()
    val valid = MaterialBatch.validTitle(title) && evidence != null && Research.valid(items + evidence, budget)
    val type = MaterialTheme.typography
    Text(page.address.url.toString(), style = type.bodySmall)
    if (page.clipped) Text(stringResource(R.string.article_clipped), style = type.bodySmall)
    if (page.incomplete) Text(stringResource(R.string.article_incomplete), style = type.bodySmall,
        color = MaterialTheme.colorScheme.error)
    Text(stringResource(R.string.article_review, limit), style = type.bodyMedium)
    OutlinedTextField(selected, { selected = it }, Modifier.fillMaxWidth(), readOnly = true, maxLines = 7)
    if (page.text.length <= limit && range.length != page.text.length) {
        TextButton({
            tap()
            selected = selected.copy(selection = TextRange(0, page.text.length))
        }) { Text(stringResource(R.string.article_full)) }
    }
    if (range.collapsed && '\n' in page.text) {
        val paragraph = remember(page, range) { page.paragraph(range.start) }
        if (paragraph != null) {
            val length = paragraph.last + 1 - paragraph.first
            if (length <= limit) TextButton({
                tap()
                selected = selected.copy(selection = TextRange(paragraph.first, paragraph.last + 1))
            }) { Text(stringResource(R.string.article_paragraph, length)) }
            else Text(stringResource(R.string.article_long_paragraph, limit), style = type.bodySmall)
        }
    }
    if (range.collapsed) return
    DraftField(title, stringResource(R.string.article_label), MaterialBatch.TITLE_LIMIT,
        invalid = !MaterialBatch.validTitle(title)) { title = it }
    if (!MaterialBatch.validTitle(title)) return
    if (evidence == null) {
        if (title.isNotBlank()) Text(stringResource(R.string.article_limit, limit), color = MaterialTheme.colorScheme.error)
        return
    }
    Text(stringResource(R.string.article_selection, evidence.excerpt.length), style = type.titleSmall)
    SelectionContainer { Text(evidence.excerpt, style = type.bodyMedium) }
    Text(stringResource(R.string.article_privacy), style = type.bodySmall)
    if (!valid) Text(stringResource(R.string.research_over), color = MaterialTheme.colorScheme.error)
    Button({
        if (range == selected.selection && title.trim() == evidence.title) add(evidence)
    }, enabled = valid) { Text(stringResource(R.string.article_confirm)) }
}
