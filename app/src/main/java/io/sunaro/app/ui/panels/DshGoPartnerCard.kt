// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.panels

import android.graphics.drawable.Drawable
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.graphics.drawable.toBitmap
import io.sunaro.app.R
import io.sunaro.app.ui.components.cardSurface
import io.sunaro.app.ui.fx.pressScale
import io.sunaro.app.ui.theme.SunaroIcon
import io.sunaro.app.ui.theme.SunaroIcons
import io.sunaro.app.ui.theme.SunaroRadius
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import kotlinx.coroutines.delay

@Composable
fun DshGoAppIcon(
    drawable: Drawable?,
    size: Dp,
    cornerRadius: Dp,
    modifier: Modifier = Modifier
) {
    val px = with(LocalDensity.current) { size.roundToPx().coerceAtLeast(48) }
    val bitmap = remember(drawable, px) {
        drawable?.let {
            runCatching { it.toBitmap(width = px, height = px).asImageBitmap() }.getOrNull()
        }
    }
    val shape = RoundedCornerShape(cornerRadius)
    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = stringResource(R.string.partner_dshgo_title),
            contentScale = ContentScale.Crop,
            modifier = modifier
                .size(size)
                .clip(shape)
        )
    } else {
        Image(
            painter = painterResource(R.drawable.ic_dshgo_logo),
            contentDescription = stringResource(R.string.partner_dshgo_title),
            contentScale = ContentScale.Crop,
            modifier = modifier
                .size(size)
                .clip(shape)
        )
    }
}

/**
 * Petite, luminous drawer capsule matching [HubFeatureRow] dimensions,
 * with one details action across the entire surface.
 */
@Composable
fun DshGoHubCapsuleRow(
    installed: Boolean,
    appIcon: Drawable?,
    onDetailClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val visuals = LocalSunaroVisuals.current
    val primary = MaterialTheme.colorScheme.primary
    val rowInteraction = remember { MutableInteractionSource() }

    val tintBrush = Brush.horizontalGradient(
        colors = listOf(
            primary.copy(alpha = if (visuals.isDark) 0.11f else 0.07f),
            Color.Transparent
        )
    )
    val luminousBorder = primary.copy(alpha = if (visuals.isDark) 0.34f else 0.24f)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .pressScale(rowInteraction, pressedScale = 0.98f)
            .cardSurface(SunaroRadius.Lg)
            .background(tintBrush, SunaroRadius.Lg)
            .border(0.75.dp, luminousBorder, SunaroRadius.Lg)
            .clickable(interactionSource = rowInteraction, indication = null, onClick = onDetailClick)
            .padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(primary.copy(alpha = if (visuals.isDark) 0.14f else 0.10f))
                .border(0.5.dp, primary.copy(alpha = 0.28f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            DshGoAppIcon(
                drawable = appIcon,
                size = 32.dp,
                cornerRadius = 16.dp
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = stringResource(R.string.hub_feature_dshgo_title),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = if (installed) {
                    stringResource(R.string.hub_feature_dshgo_sub_installed)
                } else {
                    stringResource(R.string.hub_feature_dshgo_sub_missing)
                },
                style = MaterialTheme.typography.bodySmall,
                color = visuals.muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(primary.copy(alpha = if (visuals.isDark) 0.16f else 0.10f))
                    .border(0.6.dp, primary.copy(alpha = if (visuals.isDark) 0.40f else 0.28f), CircleShape)
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = stringResource(R.string.action_detail),
                    style = MaterialTheme.typography.labelSmall,
                    color = primary
                )
            }

            SunaroIcon(
                icon = SunaroIcons.ChevronRight,
                contentDescription = null,
                tint = visuals.muted,
                size = 16.dp
            )
        }
    }
}

/**
 * Jewel-like detail card showing DSH-GO author's avatar and the DSH-GO icon
 * starting overlapped and smoothly separating when opened, plus GitHub link.
 */
@Composable
fun DshGoDetailDialog(
    installed: Boolean,
    appIcon: Drawable?,
    onOpenApp: () -> Unit,
    onOpenGitHub: () -> Unit,
    onDismiss: () -> Unit
) {
    val visuals = LocalSunaroVisuals.current
    val primary = MaterialTheme.colorScheme.primary
    val surface = MaterialTheme.colorScheme.surface
    val separateProgress = remember { Animatable(0f) }

    LaunchedEffect(Unit) {
        delay(120L)
        separateProgress.animateTo(
            targetValue = 1f,
            animationSpec = tween(
                durationMillis = 780,
                easing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
            )
        )
    }

    val p = separateProgress.value
    val density = LocalDensity.current
    val leftOffsetPx = with(density) { (-14f - 28f * p).dp.toPx() }
    val rightOffsetPx = with(density) { (14f + 28f * p).dp.toPx() }
    val linkAlpha = ((p - 0.45f) / 0.55f).coerceIn(0f, 1f)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 336.dp)
                    .fillMaxWidth()
                    .cardSurface(SunaroRadius.Xl)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                primary.copy(alpha = if (visuals.isDark) 0.12f else 0.07f),
                                Color.Transparent
                            )
                        ),
                        SunaroRadius.Xl
                    )
                    .border(
                        width = 0.75.dp,
                        color = primary.copy(alpha = if (visuals.isDark) 0.32f else 0.22f),
                        shape = SunaroRadius.Xl
                    )
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.partner_dshgo_badge),
                        style = MaterialTheme.typography.labelMedium,
                        color = primary
                    )
                    val closeInteraction = remember { MutableInteractionSource() }
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .pressScale(closeInteraction, pressedScale = 0.92f)
                            .clip(CircleShape)
                            .background(visuals.materials.chrome)
                            .clickable(interactionSource = closeInteraction, indication = null, onClick = onDismiss),
                        contentAlignment = Alignment.Center
                    ) {
                        SunaroIcon(
                            icon = SunaroIcons.Close,
                            contentDescription = stringResource(R.string.cd_dismiss),
                            tint = visuals.muted,
                            size = 15.dp
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Overlapping-to-separating dual icons: Author Avatar + DSH-GO Icon
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(72.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "×",
                        style = MaterialTheme.typography.titleMedium,
                        color = primary.copy(alpha = 0.75f * linkAlpha),
                        modifier = Modifier.graphicsLayer {
                            scaleX = 0.75f + 0.25f * linkAlpha
                            scaleY = 0.75f + 0.25f * linkAlpha
                        }
                    )

                    // Left: Author Avatar
                    Box(
                        modifier = Modifier
                            .graphicsLayer {
                                translationX = leftOffsetPx
                                rotationZ = -6f * (1f - p)
                            }
                            .size(60.dp)
                            .clip(CircleShape)
                            .background(surface)
                            .border(1.5.dp, surface, CircleShape)
                            .padding(2.5.dp)
                            .clip(CircleShape)
                            .border(0.75.dp, primary.copy(alpha = 0.35f), CircleShape)
                    ) {
                        Image(
                            painter = painterResource(R.drawable.ic_dshgo_author_avatar),
                            contentDescription = stringResource(R.string.dshgo_author_name),
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(CircleShape)
                        )
                    }

                    // Right: DSH-GO App Icon
                    Box(
                        modifier = Modifier
                            .graphicsLayer {
                                translationX = rightOffsetPx
                                rotationZ = 6f * (1f - p)
                            }
                            .size(60.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(surface)
                            .border(1.5.dp, surface, RoundedCornerShape(18.dp))
                            .padding(2.5.dp)
                            .clip(RoundedCornerShape(15.dp))
                            .border(0.75.dp, primary.copy(alpha = 0.35f), RoundedCornerShape(15.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        DshGoAppIcon(
                            drawable = appIcon,
                            size = 55.dp,
                            cornerRadius = 15.dp
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                Text(
                    text = stringResource(R.string.partner_dshgo_title),
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface
                )

                Spacer(modifier = Modifier.height(3.dp))

                Text(
                    text = "${stringResource(R.string.dshgo_author_name)} · ${stringResource(R.string.dshgo_author_handle)}",
                    style = MaterialTheme.typography.labelMedium,
                    color = visuals.muted
                )

                Spacer(modifier = Modifier.height(12.dp))

                Text(
                    text = stringResource(R.string.partner_dshgo_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = visuals.muted,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(18.dp))

                if (installed) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally)
                    ) {
                        PillButton(
                            text = stringResource(R.string.dshgo_action_github),
                            emphasized = false,
                            onClick = onOpenGitHub,
                            modifier = Modifier.weight(1f)
                        )
                        PillButton(
                            text = stringResource(R.string.partner_dshgo_open),
                            emphasized = true,
                            onClick = onOpenApp,
                            modifier = Modifier.weight(1f)
                        )
                    }
                } else {
                    PillButton(
                        text = stringResource(R.string.dshgo_action_github_download),
                        emphasized = true,
                        onClick = onOpenGitHub,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}
