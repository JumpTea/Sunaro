// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.mail

import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.sunaro.app.R
import io.sunaro.app.core.mail.DraftAttachment
import kotlinx.coroutines.*

@Composable
internal fun AttachmentSummary(file: DraftAttachment) {
    Text(stringResource(R.string.mail_file_summary, file.name, file.size), style = MaterialTheme.typography.titleSmall)
    Text(file.text, style = MaterialTheme.typography.bodySmall)
}

@Composable
internal fun DraftFilePicker(file: DraftAttachment?, editable: Boolean, picking: (Boolean) -> Unit,
    busy: (Boolean) -> Unit, change: (DraftAttachment?) -> Unit) {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var failed by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        picking(false)
        if (uri == null) return@rememberLauncherForActivityResult
        busy(true)
        scope.launch {
            try {
                val selected = withContext(Dispatchers.IO) {
                    require(uri.scheme == "content")
                    val column = OpenableColumns.DISPLAY_NAME
                    val name = resolver.query(uri, arrayOf(column), null, null, null)?.use {
                        if (it.moveToFirst()) it.getString(it.getColumnIndexOrThrow(column)) else null
                    }
                    requireNotNull(name)
                    requireNotNull(resolver.openInputStream(uri)).use { DraftAttachment.read(name, it) }
                }
                ensureActive()
                change(selected)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed = true
            } finally {
                busy(false)
            }
        }
    }
    if (file != null) {
        AttachmentSummary(file)
        if (editable) TextButton({ change(null) }) { Text(stringResource(R.string.mail_file_remove)) }
    } else if (editable) {
        Text(stringResource(R.string.mail_file_scope), style = MaterialTheme.typography.bodySmall)
        TextButton({
            failed = false
            picking(true)
            try {
                launcher.launch(arrayOf("text/plain", "text/csv", "text/comma-separated-values"))
            } catch (_: android.content.ActivityNotFoundException) {
                picking(false)
                failed = true
            }
        }) { Text(stringResource(R.string.mail_file_add)) }
        if (failed) Text(stringResource(R.string.mail_file_failed), color = MaterialTheme.colorScheme.error)
    }
}
