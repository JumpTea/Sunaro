// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import io.sunaro.app.R
import io.sunaro.app.core.letters.*
import io.sunaro.app.ui.panels.PillButton
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.theme.*
import kotlinx.coroutines.*

private fun Intent.files(): List<Uri> {
    val clip = clipData
    val paths = if (clip == null) listOfNotNull(data) else {
        require(clip.itemCount in 1..MaterialBatch.MAX_FILES)
        List(clip.itemCount) { index ->
            val item = clip.getItemAt(index)
            require(item.intent == null)
            requireNotNull(item.uri)
        }.also { require(data == null || data in it) }
    }
    require(paths.isNotEmpty() && paths.all { it.scheme == "content" && !it.authority.isNullOrBlank() })
    require(paths.distinct().size == paths.size)
    return paths
}

private class BatchReview(val batch: MaterialBatch, val errors: List<Int?>)

@Composable
internal fun MaterialPicker(snapshot: () -> MaterialContext?, update: (List<Evidence>) -> Unit) {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    val current by rememberUpdatedState(snapshot)
    val tap = rememberActionHaptic()
    var pending by remember { mutableStateOf<MaterialContext?>(null) }
    var reading by remember { mutableStateOf<Job?>(null) }
    var review by remember { mutableStateOf<BatchReview?>(null) }
    var error by remember { mutableIntStateOf(0) }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val original = pending ?: return@rememberLauncherForActivityResult
        pending = null
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val paths = runCatching { result.data?.files() }.getOrNull()
        if (paths == null || current() != original) {
            error = if (paths == null) R.string.batch_bad_selection else R.string.batch_changed
            return@rememberLauncherForActivityResult
        }
        val work = scope.launch(start = CoroutineStart.LAZY) {
            val documents = mutableListOf<ProjectDocument?>()
            val errors = mutableListOf<Int?>()
            var handedOff = false
            try {
                for (uri in paths) {
                    ensureActive()
                    if (current() != original) {
                        error = R.string.batch_changed
                        return@launch
                    }
                    try {
                        documents += resolver.readMaterial(uri, "")
                        errors.add(null)
                    } catch (e: Exception) {
                        ensureActive()
                        if (e is CancellationException && e !is TimeoutCancellationException) throw e
                        documents.add(null)
                        errors += materialFailure(e)
                    }
                }
                ensureActive()
                if (current() == original && reading === coroutineContext.job) {
                    review = BatchReview(MaterialBatch(original, documents), errors)
                    handedOff = true
                } else error = R.string.batch_changed
            } finally {
                if (!handedOff) documents.forEach { it?.close() }
                if (reading === coroutineContext.job) reading = null
            }
        }
        reading = work
        work.start()
    }
    val available = pending == null && reading == null && review == null
    OutlinedButton({
        if (pending != null || reading != null || review != null) return@OutlinedButton
        val original = current()
        if (original == null) {
            error = R.string.batch_changed
            return@OutlinedButton
        }
        tap()
        pending = original
        error = 0
        try { open.launch(materialIntent(multiple = true)) }
        catch (_: RuntimeException) {
            pending = null
            error = R.string.material_failed
        }
    }, Modifier.fillMaxWidth(), enabled = available,
        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)) {
        Text(stringResource(R.string.batch_open))
    }
    Text(stringResource(R.string.batch_explain), style = MaterialTheme.typography.bodySmall)
    if (reading != null) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        TextButton({ tap(); reading?.cancel(); reading = null }) { Text(stringResource(R.string.batch_cancel)) }
    }
    if (error != 0) Text(stringResource(error), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        color = MaterialTheme.colorScheme.error)
    val shown = review ?: return
    DisposableEffect(shown) { onDispose { shown.batch.close() } }
    ReviewFiles(shown, current(), close = { review = null }) { choices ->
        if (shown !== review) return@ReviewFiles
        val next = shown.batch.confirm(choices, current())
        review = null
        if (next != null) update(next) else error = R.string.batch_changed
    }
}

@Composable
private fun ReviewFiles(
    review: BatchReview, current: MaterialContext?, close: () -> Unit, add: (List<MaterialChoice>) -> Unit
) {
    val batch = review.batch
    val context = LocalContext.current
    var choices by remember(batch) {
        mutableStateOf(batch.initial { context.getString(R.string.batch_name, it) })
    }
    var editing by remember(batch) { mutableIntStateOf(-1) }
    fun change(index: Int, next: MaterialChoice) {
        choices = choices.toMutableList().also { it[index] = next }
    }
    val issue = batch.issue(choices, current)
    val index = editing
    val document = batch.files.getOrNull(index)
    SunaroSheet(stringResource(R.string.batch_title), close, stableHeight = true) {
        Text(stringResource(R.string.batch_review), style = MaterialTheme.typography.bodyMedium)
        if (issue != BatchIssue.CHANGED) {
            for ((i, choice) in choices.withIndex()) {
                SourceChoice(i, batch, choice, review.errors[i], { editing = i }) { change(i, it) }
            }
        }
        val message = when (issue) {
            BatchIssue.CHANGED -> R.string.batch_changed
            BatchIssue.EMPTY -> R.string.batch_none
            BatchIssue.MISSING -> R.string.batch_missing
            BatchIssue.TITLE -> R.string.batch_title_error
            BatchIssue.DUPLICATE -> R.string.batch_duplicate
            BatchIssue.LIMIT -> R.string.research_over
            BatchIssue.RESERVED -> if (current?.lookupSites == 2) R.string.research_pair_room else R.string.research_room
            null -> null
        }
        if (message != null) Text(stringResource(message), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        val count = choices.count { it.included }
        if (issue != BatchIssue.CHANGED) PillButton(stringResource(R.string.batch_add, count),
            { if (issue == null) add(choices) }, Modifier.fillMaxWidth(), emphasized = true,
            enabled = issue == null, haptic = true)
        TextButton(close, Modifier.fillMaxWidth(),
            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)) {
            Text(stringResource(R.string.setup_cancel))
        }
    }
    if (document != null && issue != BatchIssue.CHANGED) {
        MaterialPreview(document, "", close = { editing = -1 }, chooseSource = true) { page, start, end ->
            change(index, choices[index].copy(range = MaterialRange(page, start, end), included = true))
            editing = -1
        }
    }
}

@Composable
private fun SourceChoice(
    index: Int, batch: MaterialBatch, choice: MaterialChoice, failure: Int?,
    edit: () -> Unit, change: (MaterialChoice) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val tap = rememberActionHaptic()
    Surface(Modifier.fillMaxWidth(), shape = SunaroRadius.Md,
        color = LocalSunaroVisuals.current.materials.chrome, contentColor = colors.onSurface) {
        Column(Modifier.padding(SunaroSpace.md), verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
            val part = batch.excerpt(index, choice)
            val label = stringResource(R.string.batch_file, index + 1)
            if (failure != null) {
                Text(label, style = MaterialTheme.typography.titleSmall)
                Text(stringResource(failure), style = MaterialTheme.typography.bodyMedium, color = colors.error)
                return@Column
            }
            Row(Modifier.fillMaxWidth().toggleable(choice.included, role = Role.Checkbox) {
                tap()
                change(choice.copy(included = it))
            }.minimumInteractiveComponentSize(), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(choice.included, onCheckedChange = null)
                Spacer(Modifier.width(SunaroSpace.sm))
                Text(if (part == null) label else stringResource(R.string.batch_size, label, part.length),
                    style = MaterialTheme.typography.titleSmall)
            }
            if (!choice.included) {
                Text(choice.title, style = MaterialTheme.typography.bodySmall)
                return@Column
            }
            OutlinedTextField(choice.title, { change(choice.copy(title = it)) },
                Modifier.fillMaxWidth(), singleLine = true, isError = !MaterialBatch.validTitle(choice.title),
                label = { Text(stringResource(R.string.research_label)) })
            if (part != null) Text(part, style = MaterialTheme.typography.bodyMedium,
                maxLines = 4, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            else Text(stringResource(R.string.batch_long), style = MaterialTheme.typography.bodyMedium)
            TextButton({ tap(); edit() }, colors = ButtonDefaults.textButtonColors(contentColor = colors.onSurface)) {
                Text(stringResource(if (part == null) R.string.batch_review_long else R.string.batch_edit))
            }
        }
    }
}
