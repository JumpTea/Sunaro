// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import android.app.Activity
import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.sunaro.app.R
import io.sunaro.app.core.letters.*
import kotlinx.coroutines.*
import java.io.InputStream

@Composable
internal fun NimPreference(service: LetterBox, box: Mailbox, access: LetterAccess, target: LetterTarget?) {
    val current = box.currentGuidance()
    val destination = target?.takeIf { access.enabled && access.cloudSince > 0 && it.id == access.destination }
    if (destination == null && (!current.draft || current.text.isBlank())) return
    var text by remember(current, access.destination, access.cloudSince) { mutableStateOf(current.text) }
    OutlinedTextField(text, { if (it.length <= 600) text = it }, Modifier.fillMaxWidth(), maxLines = 5,
        label = { Text(stringResource(R.string.task_guide)) })
    if (current.draft && current.text.isNotBlank())
        Text(stringResource(R.string.nim_guidance_local), style = MaterialTheme.typography.bodySmall)
    if (destination != null)
        Text(stringResource(R.string.task_guide_info, destination.label), style = MaterialTheme.typography.bodySmall)
    val tap = io.sunaro.app.ui.theme.rememberActionHaptic()
    if (destination != null) TextButton({ tap(); service.rememberPreference(text, access, current) },
        enabled = text.isNotBlank() && (!current.approved(access) || text.trim() != current.text)) {
        Text(if (current.approved(access)) stringResource(R.string.task_guide_save)
            else stringResource(R.string.nim_guidance_confirm, destination.label))
    }
    if (current.draft && current.text.isNotBlank() && text.isNotBlank() && text.trim() != current.text) {
        TextButton({ tap(); service.rememberPreference(text, access, current, authorize = false) }) {
            Text(stringResource(R.string.nim_guidance_keep))
        }
    }
    if (current.text.isNotBlank()) {
        TextButton({ tap(); service.rememberPreference("", access, current) }) {
            Text(stringResource(R.string.nim_guidance_clear))
        }
    }
}

internal fun InputStream.limitedText(): String = use {
    val bytes = ByteArray(32769)
    var count = 0
    while (count < bytes.size) {
        val read = read(bytes, count, bytes.size - count)
        if (read < 0) break
        require(read > 0)
        count += read
    }
    require(count < bytes.size)
    bytes.decodeToString(0, count, throwOnInvalidSequence = true).also { require('\u0000' !in it) }
}

internal fun materialIntent(multiple: Boolean) = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
    addCategory(Intent.CATEGORY_OPENABLE)
    type = "*/*"
    putExtra(Intent.EXTRA_MIME_TYPES, (ProjectDocument.mediaTypes + OfficeText.types + VisualMaterial.PDF).toTypedArray())
    putExtra(Intent.EXTRA_LOCAL_ONLY, true)
    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, multiple)
}

internal suspend fun ContentResolver.readMaterial(uri: Uri, prior: String): ProjectDocument =
    withTimeout(15_000) {
        runInterruptible(Dispatchers.IO) {
            val type = getType(uri)?.substringBefore(';')?.trim()?.lowercase()
            if (type == VisualMaterial.PDF)
                return@runInterruptible VisualMaterial.pdfDocument(this@readMaterial, uri, prior)
            if (type in OfficeText.types) {
                val text = OfficeText.extract(requireNotNull(openInputStream(uri)), requireNotNull(type))
                return@runInterruptible ProjectDocument.read(text.byteInputStream(), "text/plain", prior)
            }
            if (type !in ProjectDocument.mediaTypes) throw ProjectDocument.Unsupported()
            val input = openInputStream(uri) ?: throw java.io.IOException()
            ProjectDocument.read(input, type, prior)
        }
    }

internal fun materialFailure(e: Exception) = when (e) {
    is TimeoutCancellationException -> R.string.material_timeout
    is ProjectDocument.Oversize -> R.string.material_size_error
    is ProjectDocument.Unsupported, is java.nio.charset.CharacterCodingException -> R.string.material_type_error
    is VisualMaterial.NeedsPagePreview -> R.string.material_pdf_hint
    is ProjectDocument.Empty -> R.string.material_empty
    else -> R.string.material_failed
}

@Composable
internal fun ImportMaterial(goal: String, append: (String) -> Unit) {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    val tap = io.sunaro.app.ui.theme.rememberActionHaptic()
    var error by remember { mutableStateOf<Int?>(null) }
    var original by remember { mutableStateOf<String?>(null) }
    var reading by remember { mutableStateOf<Job?>(null) }
    var pages by remember { mutableStateOf<Uri?>(null) }
    var document by remember { mutableStateOf<ProjectDocument?>(null) }
    val current by rememberUpdatedState(goal)
    val file = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val prior = original ?: return@rememberLauncherForActivityResult
        original = null
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val uri = result.data?.data
        if (uri == null || uri.scheme != "content" || result.data?.clipData != null) {
            error = R.string.material_type_error
            return@rememberLauncherForActivityResult
        }
        if (prior != current) {
            error = R.string.material_changed
            return@rememberLauncherForActivityResult
        }
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val preview = resolver.readMaterial(uri, prior)
                ensureActive()
                if (preview.matches(current)) document = preview else error = R.string.material_changed
            } catch (_: TimeoutCancellationException) {
                ensureActive()
                error = R.string.material_timeout
            } catch (cancel: CancellationException) { throw cancel }
            catch (e: Exception) {
                ensureActive()
                if (e is VisualMaterial.NeedsPagePreview) pages = uri
                else error = materialFailure(e)
            } finally {
                if (reading === coroutineContext.job) reading = null
            }
        }
        reading = job
        job.start()
    }
    TextButton({
        if (original != null || reading != null || document != null) return@TextButton
        tap()
        original = current
        error = null
        try { file.launch(materialIntent(multiple = false)) }
        catch (_: RuntimeException) {
            original = null
            error = R.string.material_failed
        }
    }, enabled = original == null && reading == null && document == null) {
        Text(stringResource(R.string.task_import))
    }
    Text(stringResource(R.string.material_info), style = MaterialTheme.typography.bodySmall)
    if (reading != null) {
        Text(stringResource(R.string.material_reading))
        TextButton({ tap(); reading?.cancel(); reading = null }) { Text(stringResource(R.string.setup_cancel)) }
    }
    error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
    pages?.let { file -> LocalPdfPages(file) { pages = null } }
    document?.let { preview ->
        MaterialPreview(preview, goal, close = { preview.close(); document = null }) { index, start, end ->
            if (preview === document) {
                val result = preview.confirm(current, index, start, end)
                document = null
                if (result != null) append(result) else error = R.string.material_changed
            }
        }
    }
}
