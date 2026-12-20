// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.digest

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.TextButton
import io.sunaro.app.ui.theme.rememberActionHaptic
import io.sunaro.app.ui.theme.SunaroSpace
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import io.sunaro.app.R
import io.sunaro.app.core.digest.InfoPriority
import io.sunaro.app.core.digest.InfoItem
import io.sunaro.app.core.digest.InfoSourceKind
import io.sunaro.app.core.digest.InboxAccess
import io.sunaro.app.ui.components.ChromeIconButton
import io.sunaro.app.ui.components.cardSurface
import io.sunaro.app.ui.panels.PillButton
import io.sunaro.app.ui.theme.SunaroIcons
import io.sunaro.app.ui.theme.SunaroRadius
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

fun isNotificationTapEnabled(context: Context): Boolean = InboxAccess.notificationsAllowed(context)

fun isCallLogGranted(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED

@Composable
fun PermissionGuidanceCard(
    notifEnabled: Boolean,
    callLogGranted: Boolean,
    onRequestCallLog: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (notifEnabled && callLogGranted) return
    val context = LocalContext.current
    val tap = rememberActionHaptic()
    val visuals = LocalSunaroVisuals.current

    Column(
        modifier = modifier
            .fillMaxWidth()
            .cardSurface(SunaroRadius.Lg)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = stringResource(R.string.info_perm_card_title),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = stringResource(R.string.info_perm_privacy_note),
            style = MaterialTheme.typography.bodyMedium,
            color = visuals.muted
        )
        Column(verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
            if (!notifEnabled) {
                PillButton(
                    text = stringResource(R.string.action_open_notif_settings),
                    emphasized = true,
                    onClick = {
                        runCatching {
                            context.startActivity(
                                Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(), haptic = true
                )
            }
            if (!callLogGranted) {
                PillButton(
                    text = stringResource(R.string.action_request_call_log),
                    onClick = onRequestCallLog,
                    modifier = Modifier.fillMaxWidth(), haptic = true
                )
            }
        }
        Text(
            text = stringResource(R.string.info_perm_app_details),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .clickable {
                    tap()
                    runCatching {
                        context.startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                data = Uri.fromParts("package", context.packageName, null)
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                        )
                    }
                }
                .heightIn(min = 48.dp).padding(vertical = SunaroSpace.sm)
        )
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun InfoTimelineItemCard(
    item: InfoItem,
    onToggleHandled: () -> Unit,
    onOpenSource: () -> Unit,
    priority: InfoPriority,
    onReset: () -> Unit,
    onImportant: () -> Unit,
    onLess: () -> Unit,
    onMuteApp: () -> Unit,
    modifier: Modifier = Modifier,
    stackedCount: Int = 1,
    groupHandled: Boolean = item.handled,
    expanded: Boolean = false,
    onToggleExpand: (() -> Unit)? = null
) {
    val visuals = LocalSunaroVisuals.current
    val tap = rememberActionHaptic()
    var menuExpanded by remember(item.id) { mutableStateOf(false) }
    val group = stackedCount > 1 && !expanded
    val done = if (group) groupHandled else item.handled
    val canRate = item.kind == InfoSourceKind.NOTIFICATION && item.sourcePkg.isNotBlank()
    val timeStr = remember(item.timestamp) {
        SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(item.timestamp))
    }
    val kindLabel = when (item.kind) {
        InfoSourceKind.NOTIFICATION -> stringResource(R.string.info_kind_notif)
        InfoSourceKind.CALL_LOG -> stringResource(R.string.info_kind_call)
        InfoSourceKind.TRANSCRIPT -> stringResource(R.string.info_kind_transcript)
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .cardSurface(SunaroRadius.Md)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.inbox_source, kindLabel, item.sourceLabel.ifBlank { item.sourcePkg }),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = timeStr,
                style = MaterialTheme.typography.labelSmall,
                color = visuals.muted
            )
        }

        if (canRate && priority != InfoPriority.NORMAL) {
            Text(stringResource(if (priority == InfoPriority.IMPORTANT) R.string.info_high else R.string.info_low),
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
        }

        if (item.title.isNotBlank()) {
            Text(
                text = item.displayTitle(),
                style = MaterialTheme.typography.titleSmall.copy(
                    fontWeight = if (done) FontWeight.Normal else FontWeight.SemiBold
                ),
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (done) 0.76f else 1f)
            )
        }
        if (item.body.isNotBlank()) {
            var showing by remember(item.id, item.body) { mutableStateOf(false) }
            var clipped by remember(item.id, item.body) { mutableStateOf(false) }
            Text(item.body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (done) .76f else .9f),
                maxLines = if (showing) Int.MAX_VALUE else 3,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = { if (!showing) clipped = it.hasVisualOverflow })
            if (showing || clipped) TextButton({ tap(); showing = !showing }) {
                Text(stringResource(if (showing) R.string.inbox_body_less else R.string.inbox_body_more))
            }
        }
        if (stackedCount > 1 && onToggleExpand != null) {
            TextButton({ tap(); onToggleExpand() }) {
                Text(if (expanded) stringResource(R.string.inbox_thread_less)
                    else stringResource(R.string.inbox_thread_more, stackedCount - 1))
            }
        }

        FlowRow(
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            PillButton(
                text = when {
                    group && done -> stringResource(R.string.info_reopen_group, stackedCount)
                    group -> stringResource(R.string.info_handle_group, stackedCount)
                    done -> stringResource(R.string.inbox_reopen)
                    else -> stringResource(R.string.inbox_done)
                },
                emphasized = !done,
                onClick = onToggleHandled, haptic = true
            )
            if (item.kind == InfoSourceKind.CALL_LOG || canRate) {
                PillButton(
                    text = if (item.kind == InfoSourceKind.CALL_LOG) stringResource(R.string.info_action_dial) else stringResource(R.string.info_action_open_app),
                    onClick = onOpenSource, haptic = true
                )
            }
            if (canRate) androidx.compose.foundation.layout.Box {
                ChromeIconButton(
                    icon = SunaroIcons.More,
                    contentDescription = stringResource(R.string.info_more),
                    onClick = { tap(); menuExpanded = true },
                    size = 48.dp,
                    iconSize = 18.dp
                )
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false }
                ) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.info_action_important)) },
                        onClick = { menuExpanded = false; tap(); onImportant() }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.info_action_less)) },
                        onClick = { menuExpanded = false; tap(); onLess() }
                    )
                    if (priority != InfoPriority.NORMAL) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.info_reset_priority)) },
                            onClick = { menuExpanded = false; tap(); onReset() }
                        )
                    }
                    if (canRate) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.info_action_mute), color = MaterialTheme.colorScheme.error) },
                            onClick = { menuExpanded = false; tap(); onMuteApp() }
                        )
                    }
                }
            }
        }
    }
}
