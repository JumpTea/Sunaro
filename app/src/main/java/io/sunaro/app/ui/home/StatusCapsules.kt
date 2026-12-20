// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.core.brain.Mood
import io.sunaro.app.ui.fx.pressScale
import io.sunaro.app.ui.theme.LocalSunaroVisuals

@Composable
fun StatusCapsules(
    mood: Mood,
    infoCount: Int,
    onOpenDigest: () -> Unit,
    onOpenCapability: () -> Unit,
    onOpenAppearance: () -> Unit,
    modifier: Modifier = Modifier
) {
    val visuals = LocalSunaroVisuals.current
    val moodColor = visuals.moodColor(mood)

    val pulse = rememberInfiniteTransition(label = "mood_dot")
    val dotAlpha by pulse.animateFloat(
        initialValue = 0.45f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1800, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "mood_dot_alpha"
    )

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        val digestLabel = if (infoCount > 0) {
            "${stringResource(R.string.capsule_digest)} $infoCount"
        } else {
            stringResource(R.string.capsule_digest)
        }
        CapsuleItem(
            label = digestLabel,
            dotColor = visuals.telemetry,
            onClick = onOpenDigest,
            modifier = Modifier.weight(1f)
        )
        CapsuleItem(
            label = stringResource(R.string.capsule_capability),
            dotColor = MaterialTheme.colorScheme.secondary,
            onClick = onOpenCapability,
            modifier = Modifier.weight(1f)
        )
        CapsuleItem(
            label = "${stringResource(R.string.capsule_appearance)} · ${mood.label}",
            dotColor = moodColor.copy(alpha = if (visuals.microFx.breathingGlow) dotAlpha else 1f),
            onClick = onOpenAppearance,
            modifier = Modifier.weight(1.25f)
        )
    }
}

@Composable
private fun CapsuleItem(
    label: String,
    dotColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val visuals = LocalSunaroVisuals.current
    val interaction = remember { MutableInteractionSource() }
    val shape = visuals.shapes.capsule

    Row(
        modifier = modifier
            .pressScale(interaction)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.72f))
            .border(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.65f),
                shape = shape
            )
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(dotColor)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
