// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.ui.fx.MorphingLoader
import io.sunaro.app.ui.fx.pressScale
import io.sunaro.app.ui.theme.SunaroIcon
import io.sunaro.app.ui.theme.SunaroIcons
import io.sunaro.app.ui.theme.SunaroMotion
import io.sunaro.app.ui.theme.SunaroRadius
import io.sunaro.app.ui.theme.LocalSunaroVisuals

/**
 * Reusable floating glass bottom composer capsule for scoped feature worlds
 * (World Hub, AI Notebook, Smart Gallery). Shares the exact material & ink button
 * craft of Home's [io.sunaro.app.ui.home.InputBar].
 */
@Composable
fun ScopedInputBar(
    placeholder: String,
    busy: Boolean,
    onSend: (String) -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
    input: String? = null,
    onInputChange: ((String) -> Unit)? = null
) {
    val visuals = LocalSunaroVisuals.current
    val m = visuals.materials
    var localDraft by rememberSaveable { mutableStateOf("") }
    val draft = input ?: localDraft
    val canSend = draft.isNotBlank() && !busy

    val submit = {
        val text = draft.trim()
        if (text.isNotEmpty() && !busy) {
            onSend(text)
            if (input == null) localDraft = ""
        }
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .heightIn(min = 52.dp)
            .glassSurface(shape = SunaroRadius.Xl, elevation = 16.dp)
            .padding(start = 18.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .padding(vertical = 6.dp)
        ) {
            if (draft.isEmpty()) {
                Text(
                    text = placeholder,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.55f)
                )
            }
            BasicTextField(
                value = draft,
                onValueChange = onInputChange ?: { localDraft = it },
                textStyle = MaterialTheme.typography.bodyLarge.copy(
                    color = MaterialTheme.colorScheme.onSurface
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                maxLines = 4,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { submit() }),
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { contentDescription = placeholder }
            )
        }

        AnimatedVisibility(
            visible = busy || canSend,
            enter = fadeIn(SunaroMotion.fast()) + scaleIn(initialScale = 0.8f, animationSpec = SunaroMotion.fast()),
            exit = fadeOut(SunaroMotion.fast()) + scaleOut(targetScale = 0.8f, animationSpec = SunaroMotion.fast())
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Spacer(modifier = Modifier.width(6.dp))
                val interaction = remember { MutableInteractionSource() }
                val bg by animateColorAsState(
                    targetValue = if (busy) {
                        MaterialTheme.colorScheme.primary.copy(alpha = if (visuals.isDark) 0.22f else 0.16f)
                    } else {
                        m.ink
                    },
                    animationSpec = SunaroMotion.medium(),
                    label = "scoped_send_bg"
                )
                val sendDesc = stringResource(R.string.action_send)
                val stopDesc = stringResource(R.string.action_stop)
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .pressScale(interaction, pressedScale = 0.90f)
                        .clip(CircleShape)
                        .background(bg)
                        .semantics { contentDescription = if (busy) stopDesc else sendDesc }
                        .clickable(
                            interactionSource = interaction,
                            indication = null,
                            onClick = { if (busy) onStop() else submit() }
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    if (busy) {
                        if (visuals.microFx.morphLoader) {
                            MorphingLoader(
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp),
                                size = 16.dp
                            )
                        } else {
                            SunaroIcon(
                                icon = SunaroIcons.Stop,
                                contentDescription = stringResource(R.string.action_stop),
                                tint = MaterialTheme.colorScheme.primary,
                                size = 15.dp
                            )
                        }
                    } else {
                        SunaroIcon(
                            icon = SunaroIcons.ArrowUp,
                            contentDescription = stringResource(R.string.action_send),
                            tint = m.onInk,
                            size = 18.dp
                        )
                    }
                }
            }
        }
    }
}
