// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.components

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.sunaro.app.R
import io.sunaro.app.core.emanator
import io.sunaro.app.core.vault.*
import io.sunaro.app.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun SentAttachments(items: List<SentAttachment>) {
    if (items.isEmpty()) return
    var open by remember(items) { mutableStateOf<SentAttachment?>(null) }
    val materials = LocalSunaroVisuals.current.materials
    val images = items.filter { it.image }
    val columns = when (images.size) {
        0, 1 -> 1
        2, 4 -> 2
        else -> 3
    }
    Column(Modifier.widthIn(max = 320.dp).padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        for (row in images.chunked(columns)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                for (item in row) key(item.id) {
                    Box(Modifier.weight(1f).aspectRatio(if (columns == 1) 1.22f else 1f)
                        .clip(SunaroRadius.Md).background(materials.chrome)
                        .clickable(role = Role.Button) { open = item }, contentAlignment = Alignment.Center) {
                        SentImage(item, full = false)
                    }
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        for (item in items.filterNot { it.image }) {
            Row(Modifier.clip(SunaroRadius.Md).background(materials.card).clickable(role = Role.Button) { open = item }
                .heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                SunaroIcon(SunaroIcons.Note, null, tint = materials.ink)
                Column(Modifier.weight(1f, fill = false)) {
                    Text(item.title, color = materials.ink, style = MaterialTheme.typography.labelLarge,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(fileSize(item.size), color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
    open?.let { item ->
        Dialog({ open = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                Column(Modifier.safeDrawingPadding()) {
                    Row(Modifier.fillMaxWidth().padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(item.title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        IconButton({ open = null }) {
                            SunaroIcon(SunaroIcons.Close, stringResource(R.string.action_close))
                        }
                    }
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        if (item.image) SentImage(item, full = true) else SentDocument(item)
                    }
                }
            }
        }
    }
}

@Composable
private fun SentImage(item: SentAttachment, full: Boolean) {
    val store = LocalContext.current.emanator().store
    var missing by remember(item) { mutableStateOf(false) }
    val image by produceState<ImageBitmap?>(null, item, full) {
        value = withContext(Dispatchers.IO) {
            val original = if (!full || item.temporary) null else runCatching {
                val vault = LocalVaultRepository(store)
                val entry = vault.list().first { it.image && it.sha256 == item.digest }
                vault.reuse(entry.id).bytes
            }.getOrNull()
            (original ?: store.thumbnails.read(item))?.let { data ->
                BitmapFactory.decodeByteArray(data, 0, data.size)?.asImageBitmap()
            }
        }
        missing = value == null
    }
    val bitmap = image
    if (bitmap != null) Image(bitmap, item.title, Modifier.fillMaxSize(),
        contentScale = if (full) ContentScale.Fit else ContentScale.Crop)
    else if (missing) Text(if (full) stringResource(R.string.ui_vault_preview_missing) else item.title,
        Modifier.padding(6.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun SentDocument(item: SentAttachment) {
    val context = LocalContext.current.applicationContext
    val store = context.emanator().store
    val body by produceState<String?>(null, item) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                if (item.temporary) store.thumbnails.read(item)?.decodeToString()
                else {
                    val vault = LocalVaultRepository(store)
                    val entry = vault.list().first { !it.image && it.sha256 == item.digest }
                    vault.reuse(entry.id, AttachmentReader(context.contentResolver, context.cacheDir)::pdf).excerpt
                }
            }.getOrNull().orEmpty()
        }
    }
    val text = body
    if (text == null) CircularProgressIndicator()
    else Text(text.ifBlank { stringResource(R.string.ui_vault_preview_missing) },
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp))
}
