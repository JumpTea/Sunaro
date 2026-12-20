// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.hub

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.emanator
import io.sunaro.app.core.hub.*
import io.sunaro.app.ui.theme.*
import kotlinx.coroutines.launch

private enum class Page(val label: Int) {
    NOW(R.string.hub_now), SETTINGS(R.string.hub_settings), STUDY(R.string.hub_study)
}

@Composable
internal fun MobileHubEntry() {
    val hub = LocalContext.current.emanator().mobileHub
    val state by hub.state.collectAsStateWithLifecycle()
    var open by rememberSaveable { mutableStateOf(false) }
    val colors = LocalSunaroVisuals.current.materials
    val tap = rememberActionHaptic()
    Surface(
        onClick = { tap(); open = true },
        shape = SunaroRadius.Lg,
        color = colors.card,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(SunaroSpace.lg),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(SunaroSpace.md)
        ) {
            SunaroIcon(SunaroIcons.Waveform, null)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
                Text(stringResource(R.string.hub_title), style = MaterialTheme.typography.titleMedium)
                Small(when {
                    state.config.paused -> stringResource(R.string.hub_paused)
                    state.config.grants.isEmpty() -> stringResource(R.string.hub_enter)
                    else -> stringResource(R.string.hub_status, state.config.grants.size, state.brief.total)
                })
            }
            SunaroIcon(SunaroIcons.ChevronRight, null)
        }
    }
    if (open) Dialog(
        onDismissRequest = { open = false },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        HubPanel(hub, state) { open = false }
    }
}

@Composable
private fun HubPanel(hub: MobileHub, state: HubView, dismiss: () -> Unit) {
    var page by rememberSaveable { mutableStateOf(Page.NOW) }
    val colors = LocalSunaroVisuals.current.materials
    val tap = rememberActionHaptic()
    val scope = rememberCoroutineScope()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { scope.launch { hub.refresh() } }
    val view = LocalView.current
    val dark = LocalSunaroVisuals.current.isDark
    SideEffect {
        val window = (view.parent as? DialogWindowProvider)?.window ?: return@SideEffect
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.safeDrawingPadding()) {
            Row(
                Modifier.fillMaxWidth().padding(start = SunaroSpace.gutter, end = SunaroSpace.md),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(stringResource(R.string.hub_title), Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.headlineSmall)
                IconButton(onClick = dismiss) { SunaroIcon(SunaroIcons.Close, stringResource(R.string.action_close)) }
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = SunaroSpace.gutter, vertical = SunaroSpace.sm)
                    .clip(SunaroRadius.Md).background(colors.chrome).padding(SunaroSpace.xs).selectableGroup()
            ) {
                Page.entries.forEach { item ->
                    val active = page == item
                    Box(
                        Modifier.weight(1f).clip(SunaroRadius.Sm)
                            .then(if (active) Modifier.background(colors.ink) else Modifier)
                            .selectable(active, role = Role.Tab) { if (!active) { tap(); page = item } }
                            .minimumInteractiveComponentSize().padding(vertical = SunaroSpace.sm),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(stringResource(item.label), style = MaterialTheme.typography.titleSmall,
                            color = if (active) colors.onInk else MaterialTheme.colorScheme.onBackground)
                    }
                }
            }
            key(page) {
                Column(
                    modifier = Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
                        .padding(horizontal = SunaroSpace.gutter, vertical = SunaroSpace.md),
                    verticalArrangement = Arrangement.spacedBy(SunaroSpace.lg)
                ) {
                    if (state.writeFailed) {
                        Text(stringResource(R.string.hub_write_error), color = MaterialTheme.colorScheme.error)
                        TextButton(onClick = { scope.launch { hub.retrySave() } }) {
                            Text(stringResource(R.string.hub_retry_save))
                        }
                    }
                    if (!state.ready) LinearProgressIndicator(Modifier.fillMaxWidth()) else when (page) {
                        Page.NOW -> HubNow(state, hub) { page = Page.SETTINGS }
                        Page.SETTINGS -> HubSettings(state, hub)
                        Page.STUDY -> HubStudy(state, hub)
                    }
                    Spacer(Modifier.height(SunaroSpace.xxl))
                }
            }
        }
    }
}

@Composable
internal fun Group(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        shape = SunaroRadius.Lg, color = LocalSunaroVisuals.current.materials.card,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(SunaroSpace.lg), verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm),
            content = content)
    }
}

@Composable
internal fun Section(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
}

@Composable
internal fun Small(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.78f))
}

@Composable
internal fun Primary(label: Int, onClick: () -> Unit) {
    val colors = LocalSunaroVisuals.current.materials
    val tap = rememberActionHaptic()
    Button(onClick = { tap(); onClick() }, modifier = Modifier.fillMaxWidth(),
        colors = ButtonDefaults.buttonColors(containerColor = colors.ink, contentColor = colors.onInk)) {
        Text(stringResource(label))
    }
}

@Composable
internal fun Confirm(title: String, details: String, action: Int, cancel: () -> Unit, proceed: () -> Unit) {
    val tap = rememberActionHaptic()
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { cancel() }
    AlertDialog(
        onDismissRequest = cancel,
        title = { Text(title) },
        text = { Text(details, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { TextButton(onClick = { tap(); proceed() }) { Text(stringResource(action)) } },
        dismissButton = { TextButton(onClick = cancel) { Text(stringResource(R.string.hub_cancel)) } }
    )
}
