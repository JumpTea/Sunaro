// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.panels

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import io.sunaro.app.R
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import io.sunaro.app.ui.theme.SunaroSpace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

@Composable
internal fun ThemePackageControls(vm: SunaroViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    fun transfer(uri: Uri?, importing: Boolean) {
        if (uri == null || busy) return
        busy = true
        message = null
        scope.launch {
            try {
                message = withContext(Dispatchers.IO) {
                    val resolver = context.contentResolver
                    if (!importing) {
                        val bytes = vm.exportThemePackage().toByteArray(Charsets.UTF_8)
                        resolver.openOutputStream(uri, "wt")?.use { it.write(bytes) } ?: throw IOException()
                        return@withContext context.getString(R.string.msg_export_ok)
                    }
                    val stream = resolver.openInputStream(uri) ?: throw IOException()
                    val raw = stream.use { readThemePackage(it) }
                        ?: return@withContext context.getString(R.string.appearance_file_too_large)
                    ensureActive()
                    vm.importThemePackage(raw).fold(
                        onSuccess = { count ->
                            if (count == 0) context.getString(R.string.appearance_import_options)
                            else context.getString(R.string.msg_import_ok, count)
                        },
                        onFailure = { error ->
                            if (error is CancellationException) throw error
                            context.getString(if (error is IOException) R.string.appearance_write_failed
                                else R.string.appearance_import_invalid)
                        }
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message = context.getString(if (importing) R.string.appearance_import_read else R.string.appearance_export_failed)
            } finally {
                busy = false
            }
        }
    }
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { transfer(it, false) }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { transfer(it, true) }

    SectionTitle(stringResource(R.string.section_package))
    Text(stringResource(R.string.appearance_package_scope), style = MaterialTheme.typography.bodySmall,
        color = LocalSunaroVisuals.current.muted)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
        PillButton(stringResource(R.string.action_export_theme),
            onClick = { exportLauncher.launch("sunaro-theme-package.json") },
            modifier = Modifier.weight(1f), enabled = !busy, haptic = true)
        PillButton(stringResource(R.string.action_import_theme),
            onClick = { importLauncher.launch(arrayOf("application/json", "text/plain")) },
            modifier = Modifier.weight(1f), enabled = !busy, haptic = true)
    }
    val status = if (busy) stringResource(R.string.appearance_file_busy) else message
    if (status != null) Text(status, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodyMedium)
}

/** Text-only theme files exclude media. A bounded read prevents buffering a whole unrelated document. */
internal suspend fun readThemePackage(input: InputStream): String? {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    while (true) {
        currentCoroutineContext().ensureActive()
        val count = input.read(buffer)
        if (count == -1) break
        if (count < 0 || count == 0 || count > buffer.size) throw IOException()
        if (count > 2 * 1024 * 1024 - output.size()) return null
        output.write(buffer, 0, count)
    }
    return output.toString("UTF-8")
}
