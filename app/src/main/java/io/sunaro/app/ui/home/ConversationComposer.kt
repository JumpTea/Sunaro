// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.ui.components.AttachmentAction
import io.sunaro.app.ui.theme.*

private val stillCamera = ImageVector.Builder("sunaro.stillCamera", 24.dp, 24.dp, 24f, 24f)
    .addPath(
        pathData = addPathNodes("M3 8a2 2 0 0 1 2-2h3l1.5-2h5L16 6h3a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z" +
            "M16 13a4 4 0 1 1-8 0a4 4 0 1 1 8 0"),
        stroke = SolidColor(Color.Black), strokeLineWidth = 1.75f,
        strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round
    ).build()

@Composable
internal fun ComposerAddActions(
    draft: String,
    temporary: Boolean,
    pick: ((AttachmentAction) -> Unit)?,
    dictate: (() -> Unit)?,
    record: (() -> Unit)? = null
) {
    val tap = rememberActionHaptic()
    @Composable fun action(icon: ImageVector, title: Int, hint: Int? = null, select: () -> Unit) {
        Row(Modifier.fillMaxWidth().clip(SunaroRadius.Md)
            .clickable(role = Role.Button) { tap(); select() }
            .heightIn(min = 52.dp).padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            SunaroIcon(icon, null, size = 22.dp)
            Text(stringResource(title), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            if (hint != null) Text(stringResource(hint), Modifier.widthIn(max = 104.dp),
                color = lensSecondary(), style = MaterialTheme.typography.labelMedium)
        }
    }
    Column(Modifier.fillMaxWidth()) {
        if (pick != null) {
            action(SunaroIcons.Photo, R.string.fusion_photos) { pick(AttachmentAction.PHOTOS) }
            action(stillCamera, R.string.fusion_take_photo) { pick(AttachmentAction.CAMERA) }
            action(SunaroIcons.Note, R.string.fusion_files) { pick(AttachmentAction.FILES) }
            action(SunaroIcons.Folder, R.string.ui_vault_title) { pick(AttachmentAction.VAULT) }
            HorizontalDivider(color = LocalSunaroVisuals.current.materials.hairline)
        }
        if (dictate != null) action(SunaroIcons.Mic, if (draft.isEmpty()) R.string.fusion_dictation
            else R.string.fusion_append, R.string.fusion_editable, dictate)
        if (record != null) action(SunaroIcons.Waveform, R.string.fusion_raw, R.string.fusion_raw_hint, record)
        if (pick != null) Text(stringResource(R.string.ui_vault_caption) + "\n" +
            stringResource(if (temporary) R.string.ui_vault_temporary else R.string.ui_vault_save_hint),
            Modifier.padding(8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
internal fun LiveVoiceButton(onClick: () -> Unit) {
    val tap = rememberActionHaptic()
    IconButton({ tap(); onClick() }, Modifier.size(48.dp)) {
        SunaroIcon(SunaroIcons.Waveform, stringResource(R.string.fusion_voice), size = 24.dp,
            tint = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
internal fun AppendDictationButton(onClick: () -> Unit) {
    val tap = rememberActionHaptic()
    IconButton({ tap(); onClick() }, Modifier.size(48.dp)) {
        SunaroIcon(SunaroIcons.Mic, stringResource(R.string.fusion_append), size = 22.dp, tint = lensSecondary())
    }
}
