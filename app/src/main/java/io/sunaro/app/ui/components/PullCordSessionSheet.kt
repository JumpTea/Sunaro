// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.components

import io.sunaro.app.uiString
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import io.sunaro.app.ui.theme.rememberActionHaptic
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.core.session.SessionMeta
import io.sunaro.app.ui.theme.SunaroIcon
import io.sunaro.app.ui.theme.SunaroIcons
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import kotlinx.coroutines.launch

/**
 * Reusable top-right physics pull-cord + bouncy roll-down session scroll sheet
 * for scoped feature pages (World Hub, AI Notebook, Smart Gallery).
 */
@Composable
fun PullCordSessionHost(
    scopeTitle: String,
    sessions: List<SessionMeta>,
    activeSessionId: String,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onSelectSession: (SessionMeta) -> Unit,
    onNewSession: () -> Unit,
    onTogglePin: (SessionMeta) -> Unit,
    onRenameSession: (SessionMeta) -> Unit,
    onShareSession: (SessionMeta) -> Unit,
    onDeleteSession: (SessionMeta) -> Unit,
    modifier: Modifier = Modifier
) {
    val visuals = LocalSunaroVisuals.current
    val uniqueSessions = remember(sessions) { sessions.distinctBy { it.id } }
    val haptic by rememberUpdatedState(rememberActionHaptic())
    val cordLabel = stringResource(if (expanded) R.string.cord_collapse else R.string.cord_expand)
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val focus = LocalFocusManager.current

    val cordStretch = remember { Animatable(0f) }
    val sheetProgress = remember { Animatable(if (expanded) 1f else 0f) }
    var triggeredThreshold by remember { mutableStateOf(false) }

    val cordBaseLenPx = with(density) { 32.dp.toPx() }
    val triggerThresholdPx = with(density) { 48.dp.toPx() }

    LaunchedEffect(expanded) {
        if (expanded) focus.clearFocus()
        sheetProgress.animateTo(
            targetValue = if (expanded) 1f else 0f,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = Spring.StiffnessMediumLow
            )
        )
    }

    BackHandler(enabled = expanded) {
        onExpandedChange(false)
    }

    Box(modifier = modifier.fillMaxSize()) {
        if (sheetProgress.value > 0.01f) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background.copy(alpha = 0.55f * sheetProgress.value.coerceIn(0f, 1f)))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { onExpandedChange(false) }
                    )
            )

            val sheetShape = RoundedCornerShape(bottomStart = 28.dp, bottomEnd = 28.dp)
            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .safeDrawingPadding()
                    .padding(horizontal = 14.dp)
                    .graphicsLayer {
                        val p = sheetProgress.value.coerceIn(0f, 1f)
                        transformOrigin = TransformOrigin(0.5f, 0f)
                        scaleY = p
                        alpha = p
                    }
                    .clip(sheetShape)
                    .background(MaterialTheme.colorScheme.surface)
                    .border(0.6.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f), sheetShape)
                    .padding(horizontal = 18.dp, vertical = 16.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = scopeTitle,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary)
                                .clickable {
                                    onNewSession()
                                    onExpandedChange(false)
                                }
                                .padding(horizontal = 14.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.action_new_session),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                        }
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .clickable { onExpandedChange(false) }
                                .padding(7.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            SunaroIcon(
                                icon = SunaroIcons.Close,
                                contentDescription = stringResource(R.string.cd_dismiss),
                                tint = visuals.muted,
                                size = 18.dp
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                if (uniqueSessions.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = uiString(R.string.ui_pull_cord_session_sheet_no_past_chats),
                            style = MaterialTheme.typography.bodySmall,
                            color = visuals.muted
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(uniqueSessions, key = { it.id }) { meta ->
                            SessionListRow(
                                meta = meta,
                                active = meta.id == activeSessionId,
                                onClick = {
                                    onSelectSession(meta)
                                    onExpandedChange(false)
                                },
                                onTogglePin = { onTogglePin(meta) },
                                onRename = { onRenameSession(meta) },
                                onShare = { onShareSession(meta) },
                                onDelete = { onDeleteSession(meta) }
                            )
                        }
                    }
                }
            }
            // The sheet's close button occupies the cord's touch target.
            return@Box
        }

        // Fit the 56 dp end slot reserved by the narrowest host toolbar.
        val cordColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f)
        val tasselColor = visuals.comfortTint
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .windowInsetsPadding(
                    WindowInsets.systemBars.union(WindowInsets.displayCutout)
                        .only(WindowInsetsSides.Top + WindowInsetsSides.End)
                )
                .padding(end = 4.dp)
                .width(48.dp)
                .height(56.dp)
                .semantics {
                    contentDescription = cordLabel
                }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {
                        haptic()
                        onExpandedChange(!expanded)
                    }
                )
                .pointerInput(expanded, triggerThresholdPx) {
                    detectVerticalDragGestures(
                        onDragStart = { triggeredThreshold = false },
                        onDragCancel = {
                            scope.launch {
                                cordStretch.animateTo(0f, spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMedium))
                            }
                        },
                        onDragEnd = {
                            if (triggeredThreshold) {
                                onExpandedChange(!expanded)
                            }
                            scope.launch {
                                cordStretch.animateTo(0f, spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMedium))
                            }
                        },
                        onVerticalDrag = { change, dragAmount ->
                            change.consume()
                            val next = (cordStretch.value + dragAmount * 0.65f).coerceIn(0f, triggerThresholdPx * 1.4f)
                            if (next.isFinite()) {
                                if (!triggeredThreshold && next >= triggerThresholdPx) {
                                    triggeredThreshold = true
                                    haptic()
                                }
                                scope.launch { cordStretch.snapTo(next) }
                            }
                        }
                    )
                }
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val x = size.width * 0.5f
                // Draw past the initial hit area while dragging, without blocking the next row.
                val endY = cordBaseLenPx + cordStretch.value
                drawLine(
                    color = cordColor,
                    start = Offset(x, 0f),
                    end = Offset(x, endY),
                    strokeWidth = 2.dp.toPx(),
                    cap = StrokeCap.Round
                )
                drawCircle(cordColor, 8.dp.toPx(), Offset(x, endY))
                drawCircle(
                    color = tasselColor,
                    radius = 6.dp.toPx(),
                    center = Offset(x, endY)
                )
            }
        }
    }
}
