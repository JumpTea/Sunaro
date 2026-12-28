// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.components

import android.graphics.BitmapFactory
import android.text.format.Formatter
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.uiString
import io.sunaro.app.core.letters.ProjectDocument
import io.sunaro.app.core.letters.VisualMaterial
import io.sunaro.app.core.vault.*
import io.sunaro.app.ui.home.HomeAttachments
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext

@Composable
internal fun fileSize(bytes: Int): String = Formatter.formatShortFileSize(LocalContext.current, bytes.toLong())

internal fun LocalAttachment.previewLabel(): String = when {
    image -> uiString(R.string.ui_home_attachments_images) + "1" + uiString(R.string.ui_home_attachments_selected)
    scanned -> uiString(R.string.ui_home_attachments_scanned_pdf) + pages + uiString(R.string.ui_home_attachments_pages)
    else -> uiString(R.string.ui_home_attachments_document) + excerpt.length +
        uiString(R.string.ui_home_attachments_characters) + if (truncated) uiString(R.string.ui_home_attachments_truncated) else ""
}

internal fun failureLabel(error: Exception) = when (error) {
    is ProjectDocument.ArchiveTooLarge -> R.string.ui_home_attachments_office_file_expands_too_much
    is ProjectDocument.Oversize, is VisualMaterial.PreviewTooLarge -> R.string.ui_vault_too_large
    is ProjectDocument.Unsupported, is java.nio.charset.CharacterCodingException -> R.string.ui_vault_unsupported
    is ProjectDocument.Empty -> R.string.material_empty
    is TimeoutCancellationException -> R.string.material_timeout
    else -> R.string.ui_home_attachments_file_damaged_unreadable_select_again
}

@Composable
internal fun AttachmentTray(state: HomeAttachments, modifier: Modifier = Modifier) {
    val slots = state.queue.slots
    val error = state.error
    if (!state.attached && error == null) return
    var review by remember(state) { mutableStateOf<AttachmentSlot?>(null) }
    val scroll = rememberScrollState()
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    LaunchedEffect(slots.size) { scroll.scrollTo(scroll.maxValue) }
    Column(modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (slots.isNotEmpty()) {
            Row(Modifier.horizontalScroll(scroll), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (slot in slots) key(slot) {
                    AttachmentCard(slot, open = { review = slot }, retry = { state.retry(slot) },
                        remove = { state.remove(slot) })
                }
            }
            val hint = when {
                state.loading -> stringResource(R.string.ui_vault_reading)
                slots.any { it.ready?.file?.scanned == true } -> stringResource(R.string.ui_vault_scan)
                else -> state.destination?.let { stringResource(R.string.ui_home_attachments_send) + it }
                    ?: stringResource(R.string.ui_home_attachments_set_up_an_analysis_model)
            }
            Text(hint, style = MaterialTheme.typography.bodySmall, color = muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (error != null) Text(error, Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            .clickable { state.error = null }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
    review?.takeIf { it in slots }?.ready?.file?.let { file ->
        SunaroSheet(file.title, { review = null }) {
            Text(details(file), style = MaterialTheme.typography.labelLarge)
            if (file.image) PreviewImage(file, true)
            else {
                if (file.scanned) Text(stringResource(R.string.ui_vault_scan))
                if (file.truncated) Text(stringResource(R.string.ui_vault_truncated, file.excerpt.length))
                if (file.partial && !file.scanned) Text(stringResource(R.string.ui_vault_partial))
                if (file.excerpt.isNotBlank()) Text(file.excerpt, style = MaterialTheme.typography.bodyMedium)
            }
            state.destination?.let { Text(stringResource(R.string.ui_home_attachments_send) + it) }
        }
    }
}

@Composable
private fun details(file: LocalAttachment): String {
    val pages = if (file.pages > 0) " · " + stringResource(R.string.ui_vault_pages, file.pages) else ""
    val type = if (file.image) "JPEG · " + file.dimensions else file.title.substringAfterLast('.').uppercase()
    return type + " · " + fileSize(file.size) + pages
}

@Composable
private fun AttachmentCard(slot: AttachmentSlot, open: () -> Unit, retry: () -> Unit, remove: () -> Unit) {
    val file = slot.ready?.file
    val visuals = LocalSunaroVisuals.current.materials
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val photo = file?.image == true
    val failure = slot.failure
    Surface(shape = SunaroRadius.Md, color = visuals.card, border = BorderStroke(.5.dp, visuals.hairline)) {
        Box(Modifier.width(if (photo) 94.dp else 230.dp).heightIn(min = 88.dp)) {
            when {
                failure != null -> Column(Modifier.padding(start = 12.dp, top = 6.dp, end = 38.dp)) {
                    Text(slot.name, style = type.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(stringResource(failureLabel(failure)), style = type.bodySmall, color = colors.error,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    AssistChip(onClick = retry, label = { Text(stringResource(R.string.ui_vault_retry)) })
                }
                file == null -> Row(Modifier.padding(12.dp).align(Alignment.CenterStart),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text(slot.name, Modifier.padding(end = 34.dp), style = type.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                else -> Box(Modifier.fillMaxWidth().semantics { contentDescription = file.previewLabel() }.clickable(role = Role.Button,
                    onClickLabel = stringResource(R.string.ui_home_attachments_preview_attachment), onClick = open)) {
                    if (photo) PreviewImage(file, false)
                    else Column(Modifier.padding(start = 12.dp, top = 9.dp, bottom = 9.dp, end = 38.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(file.title, style = type.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            Text(file.title.substringAfterLast('.').uppercase(),
                                Modifier.background(visuals.chrome, CircleShape).padding(horizontal = 7.dp, vertical = 2.dp),
                                style = type.labelSmall, color = visuals.ink)
                            Text(fileSize(file.size), style = type.bodySmall, color = colors.onSurfaceVariant)
                            if (file.pages > 0) Text(stringResource(R.string.ui_vault_pages, file.pages), style = type.bodySmall)
                        }
                        val summary = when {
                            file.scanned -> stringResource(R.string.ui_vault_scan)
                            file.truncated -> stringResource(R.string.ui_vault_truncated, file.excerpt.length)
                            file.partial -> stringResource(R.string.ui_vault_partial)
                            else -> file.summary
                        }
                        Text(summary, style = type.bodySmall, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            IconButton(remove, Modifier.align(Alignment.TopEnd).size(48.dp)) {
                Box(Modifier.size(26.dp).clip(CircleShape).background(visuals.chrome), contentAlignment = Alignment.Center) {
                    SunaroIcon(SunaroIcons.Close, stringResource(R.string.ui_home_attachments_remove_attachment),
                        tint = visuals.ink, size = 15.dp)
                }
            }
        }
    }
}

@Composable
private fun PreviewImage(file: LocalAttachment, full: Boolean) {
    val image by produceState<ImageBitmap?>(null, file, full) {
        value = withContext(Dispatchers.Default) {
            val options = BitmapFactory.Options()
            if (!full) {
                options.inJustDecodeBounds = true
                BitmapFactory.decodeByteArray(file.bytes, 0, file.size, options)
                options.inJustDecodeBounds = false
                options.inSampleSize = 1
                while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize >= 720)
                    options.inSampleSize *= 2
            }
            BitmapFactory.decodeByteArray(file.bytes, 0, file.size, options)?.asImageBitmap()
        }
    }
    val bitmap = image
    val box = if (full) Modifier.fillMaxWidth().heightIn(max = 540.dp) else Modifier.fillMaxWidth().height(88.dp)
    if (bitmap == null) Box(box, contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(20.dp)) }
    else Image(bitmap, file.title, box,
        contentScale = if (full) ContentScale.Fit else ContentScale.Crop)
}
