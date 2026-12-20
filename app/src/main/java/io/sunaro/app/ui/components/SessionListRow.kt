// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.core.brain.ConversationEngine
import io.sunaro.app.core.session.SessionMeta
import io.sunaro.app.ui.theme.SunaroIcon
import io.sunaro.app.ui.theme.SunaroIcons
import io.sunaro.app.ui.theme.SunaroRadius
import io.sunaro.app.ui.theme.SunaroSpace
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import io.sunaro.app.ui.theme.lensSecondary
import io.sunaro.app.ui.theme.rememberActionHaptic

@Composable
fun SessionListRow(
    meta: SessionMeta,
    active: Boolean,
    onClick: () -> Unit,
    onTogglePin: () -> Unit,
    onRename: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
    drawerQuery: String? = null
) {
    val visuals = LocalSunaroVisuals.current
    val m = visuals.materials
    val inDrawer = drawerQuery != null
    val muted = if (inDrawer) lensSecondary() else visuals.muted
    // The drawer groups pinned rows. Search results also need the badge and a matching excerpt.
    val browsing = inDrawer && drawerQuery.isNullOrEmpty()
    var menuExpanded by remember(meta.id, drawerQuery) { mutableStateOf(false) }
    val haptic = rememberActionHaptic()
    fun tap() { if (inDrawer) haptic() }
    val more = stringResource(R.string.drawer_more)
    val current = stringResource(R.string.drawer_current)
    val highlight = SpanStyle(
        background = MaterialTheme.colorScheme.primaryContainer,
        color = MaterialTheme.colorScheme.onPrimaryContainer,
        fontWeight = FontWeight.SemiBold
    )
    fun marked(value: String) = buildAnnotatedString {
        append(value)
        if (!drawerQuery.isNullOrEmpty()) {
            var index = value.indexOf(drawerQuery, ignoreCase = true)
            while (index >= 0) {
                addStyle(highlight, index, index + drawerQuery.length)
                index = value.indexOf(drawerQuery, index + drawerQuery.length, ignoreCase = true)
            }
        }
    }
    fun choose(action: () -> Unit) {
        menuExpanded = false
        tap()
        action()
    }
    val bgColor = if (active) m.card else Color.Transparent

    Box(modifier = modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(SunaroRadius.Md)
                .background(bgColor)
                .then(
                    if (active && !inDrawer) Modifier.border(0.5.dp, m.hairline, SunaroRadius.Md)
                    else Modifier
                )
                .combinedClickable(
                    onClick = { tap(); onClick() },
                    onLongClickLabel = more,
                    hapticFeedbackEnabled = !inDrawer,
                    onLongClick = { tap(); menuExpanded = true }
                )
                .semantics {
                    if (inDrawer) {
                        selected = active
                        if (active) stateDescription = current
                    }
                }
                .then(if (inDrawer) Modifier.heightIn(min = 52.dp).padding(start = SunaroSpace.sm)
                    else Modifier.padding(horizontal = 14.dp, vertical = 11.dp)),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(modifier = Modifier.weight(1f).padding(vertical = if (inDrawer) 10.dp else 0.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (meta.pinned && !browsing) {
                        Text(
                            text = stringResource(R.string.session_pinned_badge),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (inDrawer) muted else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(
                        text = marked(meta.title),
                        style = if (inDrawer) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = if (inDrawer) 2 else 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                val isGreeting = meta.messageCount == 1 &&
                    ConversationEngine.isDefaultGreeting(meta.preview)
                if (!browsing && meta.preview.isNotBlank() && !isGreeting) {
                    Text(
                        text = marked(meta.preview),
                        style = MaterialTheme.typography.bodySmall,
                        color = muted,
                        maxLines = if (drawerQuery.isNullOrEmpty()) 1 else 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Box {
                Box(
                    modifier = Modifier
                        .then(if (inDrawer) Modifier.size(48.dp) else Modifier)
                        .clip(CircleShape)
                        .clickable(role = Role.Button) { tap(); menuExpanded = true }
                        .padding(8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    SunaroIcon(
                        icon = SunaroIcons.More,
                        contentDescription = if (inDrawer) stringResource(R.string.drawer_more_for, meta.title) else more,
                        tint = muted,
                        size = if (inDrawer) 21.dp else 18.dp
                    )
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false }
                ) {
                    DropdownMenuItem(
                        text = {
                            Text(
                                if (meta.pinned) stringResource(R.string.session_unpin)
                                else stringResource(R.string.session_pin)
                            )
                        },
                        onClick = { choose(onTogglePin) }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.session_rename)) },
                        onClick = { choose(onRename) }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.session_share)) },
                        onClick = { choose(onShare) }
                    )
                    if (inDrawer) HorizontalDivider(color = m.hairline)
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error) },
                        onClick = { choose(onDelete) }
                    )
                }
            }
        }
    }
}
