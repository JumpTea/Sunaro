// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.components

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import io.sunaro.app.R
import io.sunaro.app.core.vault.AttachmentQueue
import io.sunaro.app.ui.home.HomeAttachments
import io.sunaro.app.ui.home.HomeVoiceSession
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.theme.*
import io.sunaro.app.ui.vault.DataVaultScreen
import io.sunaro.app.uiString
import java.io.File

internal enum class AttachmentAction { PHOTOS, CAMERA, FILES, VAULT }

private fun Intent.selection(): List<Uri> {
    val clip = clipData ?: return listOfNotNull(data)
    require(clip.itemCount in 1..(AttachmentQueue.MAX_IMAGES + AttachmentQueue.MAX_DOCUMENTS))
    return List(clip.itemCount) { i ->
        val item = clip.getItemAt(i)
        require(item.intent == null)
        requireNotNull(item.uri)
    }.also { require(data == null || data in it) }
}

/** Launchers outlive the sheet. A result from a different conversation cannot enter this one. */
@Composable
internal fun attachmentPicker(state: HomeAttachments, voice: HomeVoiceSession? = null): (AttachmentAction) -> Unit =
    key(state) {
        val context = LocalContext.current
        var awaiting by remember { mutableStateOf(false) }
        fun returned(): Boolean {
            voice?.pickerReturned()
            val wasWaiting = awaiting
            awaiting = false
            return wasWaiting && state.current()
        }
        val photos = rememberLauncherForActivityResult(PickMultipleVisualMedia(AttachmentQueue.MAX_IMAGES)) {
            if (returned()) state.select(it, photo = true)
        }
        val files = rememberLauncherForActivityResult(StartActivityForResult()) { result ->
            if (returned() && result.resultCode == Activity.RESULT_OK) {
                val paths = runCatching { result.data?.selection() }.getOrNull()
                if (paths.isNullOrEmpty()) state.error = uiString(R.string.ui_vault_limits)
                else state.select(paths, photo = false)
            }
        }
        fun uri(file: File) = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
        val camera = rememberLauncherForActivityResult(TakePicture()) { ok ->
            val file = state.pending
            state.pending = null
            if (returned() && ok && file != null && file.length() > 0)
                state.select(listOf(uri(file)), photo = true, capture = file)
            else {
                file?.delete()
                if (ok) state.error = uiString(R.string.ui_home_attachments_file_damaged_unreadable_select_again)
            }
        }
        fun capture() {
            if (!state.current() || !awaiting) return
            try {
                val dir = File(context.cacheDir, "chat-captures").apply { mkdirs() }
                dir.listFiles()?.filter { it.name.startsWith("capture-") && it.extension == "jpg" &&
                    System.currentTimeMillis() - it.lastModified() > 86400000L }?.forEach { it.delete() }
                val file = File.createTempFile("capture-", ".jpg", dir)
                state.pending = file
                camera.launch(uri(file))
            } catch (_: Exception) {
                returned()
                state.pending?.delete()
                state.pending = null
                state.error = uiString(R.string.ui_home_attachments_could_not_open_system_camera)
            }
        }
        val permission = rememberLauncherForActivityResult(RequestPermission()) {
            if (it) capture() else if (returned())
                state.error = uiString(R.string.ui_home_attachments_camera_access_denied_you_can)
        }
        val open: (AttachmentAction) -> Unit = { action ->
            if (state.current() && !awaiting) {
                state.error = null
                if (action == AttachmentAction.VAULT) state.vaultOpen = true
                else try {
                    voice?.pickerOpening()
                    awaiting = true
                    when (action) {
                        AttachmentAction.PHOTOS -> photos.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
                        AttachmentAction.CAMERA -> if (context.checkSelfPermission(Manifest.permission.CAMERA) ==
                            PackageManager.PERMISSION_GRANTED) capture() else permission.launch(Manifest.permission.CAMERA)
                        AttachmentAction.FILES -> files.launch(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = "*/*" // Several providers advertise source files as application/octet-stream.
                            putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                        })
                        AttachmentAction.VAULT -> Unit
                    }
                } catch (_: RuntimeException) {
                    returned()
                    state.error = uiString(R.string.ui_home_attachments_no_system_picker_available)
                }
            }
        }
        if (state.vaultOpen) DataVaultScreen(state.vault, { state.vaultOpen = false }) {
            state.reuse(it).also { added -> if (added) state.vaultOpen = false }
        }
        if (state.menu) SunaroSheet(stringResource(R.string.ui_home_attachments_add_attachment), { state.menu = false }) {
            AttachmentTiles(state.temporary) { state.menu = false; open(it) }
        }
        open
    }

@Composable
internal fun AttachmentTiles(temporary: Boolean, select: (AttachmentAction) -> Unit) {
    val materials = LocalSunaroVisuals.current.materials
    val tap = rememberActionHaptic()
    val scale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = if (maxWidth < 304.dp * scale.coerceAtLeast(1f)) 2 else 4
        @Composable fun RowScope.Tile(action: AttachmentAction, icon: ImageVector, title: Int) {
            Surface({ tap(); select(action) }, Modifier.weight(1f), shape = SunaroRadius.Md,
                color = materials.card, contentColor = materials.ink, border = BorderStroke(.5.dp, materials.hairline)) {
                Column(Modifier.padding(vertical = 14.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SunaroIcon(icon, null, size = 24.dp)
                    Text(stringResource(title), textAlign = TextAlign.Center, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
        FlowRow(Modifier.fillMaxWidth(), maxItemsInEachRow = columns,
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Tile(AttachmentAction.PHOTOS, SunaroIcons.Photo, R.string.ui_home_attachments_photos)
            Tile(AttachmentAction.CAMERA, SunaroIcons.Camera, R.string.ui_home_attachments_camera)
            Tile(AttachmentAction.FILES, SunaroIcons.Note, R.string.ui_home_attachments_files)
            Tile(AttachmentAction.VAULT, SunaroIcons.Folder, R.string.ui_vault_title)
        }
    }
    Text(stringResource(R.string.ui_vault_caption) + "\n" +
        stringResource(if (temporary) R.string.ui_vault_temporary else R.string.ui_vault_save_hint),
        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
}
