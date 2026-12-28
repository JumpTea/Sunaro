// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.share

import io.sunaro.app.uiString
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.core.brain.ChatLine
import io.sunaro.app.core.session.SessionMeta
import io.sunaro.app.ui.fx.pressScale
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SessionShareSheet(
    meta: SessionMeta,
    lines: List<ChatLine>,
    onResultMessage: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val visuals = LocalSunaroVisuals.current
    val colorScheme = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var exporting by remember { mutableStateOf(false) }
    val palette = remember(colorScheme, visuals) {
        ShareImagePalette(
            backgroundArgb = colorScheme.background.toArgb(),
            surfaceArgb = colorScheme.surface.toArgb(),
            userBubbleArgb = colorScheme.surfaceVariant.toArgb(),
            onBackgroundArgb = colorScheme.onBackground.toArgb(),
            mutedArgb = visuals.muted.toArgb(),
            primaryArgb = colorScheme.primary.toArgb(),
            accentArgb = visuals.edgeA.toArgb()
        )
    }

    val copiedMsg = stringResource(R.string.share_copied_msg)
    val failPrefix = stringResource(R.string.share_failed_prefix)

    SunaroSheet(
        title = stringResource(R.string.share_sheet_title, meta.title),
        onDismiss = onDismiss
    ) {
        ShareOptionRow(
            title = stringResource(R.string.share_option_image),
            subtitle = stringResource(R.string.share_option_image_sub),
            enabled = !exporting,
            onClick = {
                if (exporting) return@ShareOptionRow
                exporting = true
                scope.launch {
                    try {
                        val prep = withContext(Dispatchers.Default) {
                            runCatching { SessionShareExporter.prepareStyledLongImage(context, meta, lines, palette) }
                        }
                        val failure = prep.exceptionOrNull()
                        if (failure != null) {
                            onResultMessage("$failPrefix${failure.message.orEmpty()}")
                        } else {
                            val launchFailure = withContext(Dispatchers.Main) {
                                runCatching { context.startActivity(prep.getOrThrow()) }.exceptionOrNull()
                            }
                            if (launchFailure != null) {
                                onResultMessage("$failPrefix${launchFailure.message.orEmpty()}")
                            }
                        }
                    } finally {
                        exporting = false
                    }
                    onDismiss()
                }
            }
        )
        ShareOptionRow(
            title = stringResource(R.string.share_option_markdown),
            subtitle = stringResource(R.string.share_option_markdown_sub),
            enabled = !exporting,
            onClick = {
                if (exporting) return@ShareOptionRow
                exporting = true
                scope.launch {
                    try {
                        val prep = withContext(Dispatchers.IO) {
                            runCatching { SessionShareExporter.prepareMarkdownShare(context, meta, lines) }
                        }
                        val failure = prep.exceptionOrNull()
                        if (failure != null) {
                            onResultMessage("$failPrefix${failure.message.orEmpty()}")
                        } else {
                            val launchFailure = withContext(Dispatchers.Main) {
                                runCatching { context.startActivity(prep.getOrThrow()) }.exceptionOrNull()
                            }
                            if (launchFailure != null) {
                                onResultMessage("$failPrefix${launchFailure.message.orEmpty()}")
                            }
                        }
                    } finally {
                        exporting = false
                    }
                    onDismiss()
                }
            }
        )
        ShareOptionRow(
            title = stringResource(R.string.share_option_text),
            subtitle = stringResource(R.string.share_option_text_sub),
            enabled = !exporting,
            onClick = {
                if (exporting) return@ShareOptionRow
                exporting = true
                scope.launch {
                    try {
                        val textRes = withContext(Dispatchers.Default) {
                            runCatching { SessionShareExporter.plainTextFor(meta, lines) }
                        }
                        val failure = textRes.exceptionOrNull()
                        if (failure != null) {
                            onResultMessage("$failPrefix${failure.message.orEmpty()}")
                        } else {
                            val res = withContext(Dispatchers.Main) {
                                SessionShareExporter.putPlainTextOnClipboard(
                                    context,
                                    meta.title,
                                    textRes.getOrThrow()
                                )
                            }
                            res.onSuccess { onResultMessage(copiedMsg) }
                                .onFailure { onResultMessage("$failPrefix${it.message.orEmpty()}") }
                        }
                    } finally {
                        exporting = false
                    }
                    onDismiss()
                }
            }
        )
        if (exporting) {
            Text(
                text = uiString(R.string.ui_session_share_sheet_preparing_share_file),
                style = MaterialTheme.typography.labelMedium,
                color = visuals.muted
            )
        }
    }
}

@Composable
private fun ShareOptionRow(
    title: String,
    subtitle: String,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val visuals = LocalSunaroVisuals.current
    val interaction = remember { MutableInteractionSource() }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.55f)
            .pressScale(interaction, pressedScale = 0.98f)
            .clip(visuals.shapes.card)
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                onClick = onClick
            )
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = visuals.muted
        )
    }
}
