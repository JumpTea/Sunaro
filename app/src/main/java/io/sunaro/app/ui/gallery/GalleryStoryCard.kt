// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.gallery

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.core.gallery.GalleryStoryDraft
import io.sunaro.app.ui.components.ChromeIconButton
import io.sunaro.app.ui.components.cardSurface
import io.sunaro.app.ui.panels.PillButton
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.theme.SunaroIcons
import io.sunaro.app.ui.theme.SunaroRadius

@Composable
internal fun GalleryStoryCard(
    draft: GalleryStoryDraft,
    busy: Boolean,
    onSave: () -> Unit,
    onDismiss: () -> Unit
) {
    var preview by remember(draft.id) { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 14.dp).cardSurface(SunaroRadius.Lg),
        verticalAlignment = Alignment.CenterVertically
    ) {
        TextButton(onClick = { preview = true }, modifier = Modifier.weight(1f)) {
            Text(stringResource(R.string.gallery_story_preview, draft.title),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        PillButton(stringResource(R.string.gallery_story_save_btn), { preview = true }, enabled = !busy, haptic = true)
        ChromeIconButton(SunaroIcons.Close, stringResource(R.string.gallery_story_dismiss), onDismiss)
    }
    if (preview) {
        SunaroSheet(stringResource(R.string.gallery_story_save_btn), { preview = false }) {
            Text(draft.title, style = MaterialTheme.typography.titleMedium)
            Text(draft.content, style = MaterialTheme.typography.bodyLarge)
            PillButton(stringResource(R.string.gallery_story_save_btn), {
                preview = false
                onSave()
            }, Modifier.fillMaxWidth(), enabled = !busy, emphasized = true, haptic = true)
        }
    }
}
