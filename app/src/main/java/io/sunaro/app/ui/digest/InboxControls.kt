// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.digest

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.core.digest.Digest
import io.sunaro.app.ui.components.ChromeIconButton
import io.sunaro.app.ui.components.cardSurface
import io.sunaro.app.ui.panels.PillButton
import io.sunaro.app.ui.panels.ToggleRow
import io.sunaro.app.ui.theme.*

@Composable
internal fun InboxHeader(
    searching: Boolean, query: String, edit: (String) -> Unit,
    search: () -> Unit, options: () -> Unit, back: () -> Unit
) {
    val tap = rememberActionHaptic()
    Row(Modifier.fillMaxWidth().padding(horizontal = SunaroSpace.md, vertical = SunaroSpace.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
        ChromeIconButton(SunaroIcons.Back, stringResource(R.string.cd_dismiss), { tap(); back() }, size = 48.dp)
        if (searching) {
            val requester = remember { FocusRequester() }
            val focus = LocalFocusManager.current
            OutlinedTextField(query, edit, Modifier.weight(1f).focusRequester(requester), singleLine = true,
                shape = SunaroRadius.Lg, placeholder = { Text(stringResource(R.string.inbox_query)) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                trailingIcon = if (query.isEmpty()) null else {
                    { IconButton({ tap(); edit("") }) {
                        SunaroIcon(SunaroIcons.Close, stringResource(R.string.inbox_clear_query))
                    } }
                })
            LaunchedEffect(requester) { requester.requestFocus() }
        } else {
            Text(stringResource(R.string.info_center_title), Modifier.weight(1f).semantics { heading() },
                style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onBackground)
            ChromeIconButton(SunaroIcons.Search, stringResource(R.string.inbox_search), { tap(); search() }, size = 48.dp)
            ChromeIconButton(SunaroIcons.Settings, stringResource(R.string.inbox_options), { tap(); options() }, size = 48.dp)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DigestOverview(digest: Digest, refreshing: Boolean, refresh: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val tap = rememberActionHaptic()
    var expanded by remember { mutableStateOf(true) }
    Column(Modifier.fillMaxWidth().cardSurface(SunaroRadius.Lg).padding(SunaroSpace.lg),
        verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
        val mode = if (digest.mode.equals("CLOUD", true)) R.string.inbox_cloud else R.string.inbox_local
        Text(stringResource(R.string.digest_count_fmt, digest.itemCount, stringResource(mode)),
            style = type.labelMedium, color = colors.onSurfaceVariant)
        Text(digest.headline, style = type.titleMedium, color = colors.onSurface)
        if (expanded) digest.bullets.forEach { Text(it, style = type.bodyMedium, color = colors.onSurface) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
            if (digest.bullets.isNotEmpty()) TextButton({ tap(); expanded = !expanded }) {
                Text(stringResource(if (expanded) R.string.inbox_digest_less else R.string.inbox_digest_more))
            }
            PillButton(stringResource(if (refreshing) R.string.inbox_refreshing else R.string.action_refresh_digest),
                refresh, enabled = !refreshing, haptic = true)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun InboxScope(tab: InfoTab, total: Int, pending: Int, searching: Boolean, mark: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(stringResource(if (searching) R.string.inbox_matches else R.string.inbox_count,
                stringResource(tab.label), total),
                Modifier.padding(vertical = SunaroSpace.md).semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.titleSmall, color = colors.onBackground)
            if (pending > 0) PillButton(stringResource(R.string.inbox_mark, pending), mark, haptic = true)
        }
        if (tab == InfoTab.UNHANDLED && !searching) Text(stringResource(R.string.info_priority_help),
            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
    }
}

@Composable
internal fun EmptyInbox(
    tab: InfoTab, searching: Boolean, empty: Boolean, missing: Boolean,
    clear: () -> Unit, showAll: () -> Unit, options: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val label = when {
        searching -> R.string.inbox_no_match
        empty -> R.string.inbox_empty
        tab == InfoTab.UNHANDLED -> R.string.inbox_complete
        else -> R.string.inbox_no_items
    }
    Column(Modifier.fillMaxWidth().padding(vertical = SunaroSpace.xxl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(SunaroSpace.md)) {
        SunaroIcon(when {
            searching -> SunaroIcons.Search
            label == R.string.inbox_complete -> SunaroIcons.Check
            else -> SunaroIcons.Bell
        }, null, size = SunaroSpace.xxxl, tint = colors.onSurfaceVariant)
        Text(stringResource(label), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center, color = colors.onBackground)
        if (searching) PillButton(stringResource(R.string.inbox_clear_query), clear, haptic = true)
        if (!empty && tab != InfoTab.ALL) PillButton(
            stringResource(if (searching) R.string.inbox_search_all else R.string.inbox_show_all), showAll, haptic = true)
        if (!searching && missing) PillButton(stringResource(R.string.inbox_options), options, haptic = true)
    }
}

@Composable
internal fun InboxSettings(block: Boolean, muted: List<String>, toggle: (Boolean) -> Unit, unmute: (String) -> Unit) {
    ToggleRow(stringResource(R.string.info_otp_filter_title), block, toggle,
        subtitle = stringResource(R.string.info_otp_filter_sub))
    if (muted.isNotEmpty()) {
        Text(stringResource(R.string.inbox_muted), style = MaterialTheme.typography.titleSmall)
        for (pkg in muted) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
            Text(pkg, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            PillButton(stringResource(R.string.inbox_unmute), { unmute(pkg) }, haptic = true)
        }
    }
}

@Composable
internal fun ClearHandled(ids: Set<String>, enabled: Boolean, clear: (Set<String>) -> Unit) {
    if (ids.isEmpty()) return
    val tap = rememberActionHaptic()
    var confirm by remember(ids) { mutableStateOf(false) }
    HorizontalDivider()
    PillButton(stringResource(R.string.inbox_clear, ids.size), { confirm = true }, enabled = enabled, haptic = true)
    if (confirm && enabled) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text(stringResource(R.string.inbox_clear, ids.size)) },
        text = { Text(stringResource(R.string.inbox_clear_scope)) },
        confirmButton = { TextButton({ tap(); confirm = false; clear(ids) }) {
            Text(stringResource(R.string.inbox_clear_confirm), color = MaterialTheme.colorScheme.error)
        } },
        dismissButton = { TextButton({ confirm = false }) { Text(stringResource(R.string.setup_cancel)) } }
    )
}
