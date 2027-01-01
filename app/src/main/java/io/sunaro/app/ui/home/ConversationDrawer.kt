// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.theme.*

@Composable
internal fun ConversationDrawer(
    vm: SunaroViewModel,
    close: () -> Unit,
    history: (() -> Unit)?,
    plans: (() -> Unit)?,
    summary: (() -> Unit)?,
    features: () -> Unit,
    settings: () -> Unit,
    modifier: Modifier = Modifier,
    newChat: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val title = stringResource(R.string.app_name)
    val important = if (summary != null) {
        val items by vm.core.infoBuffer.itemsFlow.collectAsStateWithLifecycle()
        val tuning by vm.tunerState.collectAsStateWithLifecycle()
        vm.homeDrafts.summary.hasNew(items, tuning.pkgImportance)
    } else false
    Surface(modifier.fillMaxSize().semantics { paneTitle = title }, color = colors.background) {
        Box(Modifier.fillMaxSize()) {
            val config by vm.appearance.collectAsStateWithLifecycle()
            if (config.background.kind == io.sunaro.app.appearance.BackgroundKind.AMBIENT) {
                AmbientBackground(background = config.background, mood = io.sunaro.app.core.brain.Mood.CALM,
                    modifier = Modifier.fillMaxSize())
            }
            Column(Modifier.align(Alignment.TopCenter).safeDrawingPadding().widthIn(max = 720.dp)
                .fillMaxSize().padding(horizontal = SunaroSpace.lg, vertical = SunaroSpace.sm)) {
                Row(Modifier.fillMaxWidth().padding(start = SunaroSpace.sm), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge,
                        color = colors.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    IconButton(close, Modifier.size(48.dp)) {
                        SunaroIcon(SunaroIcons.Close, stringResource(R.string.fusion_close_drawer), tint = colors.onBackground)
                    }
                }
                Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 6.dp)) {
                    if (newChat != null) {
                        DrawerAction(SunaroIcons.Plus, stringResource(R.string.fusion_new), primary = true, open = newChat)
                        Spacer(Modifier.height(4.dp))
                    }
                    if (history != null) DrawerAction(SunaroIcons.History, stringResource(R.string.fusion_history), open = history)
                    if (plans != null) DrawerAction(SunaroIcons.Folder, stringResource(R.string.ui_home_tools_plan_cards), open = plans)
                    if (summary != null) DrawerAction(SunaroIcons.Envelope, stringResource(R.string.fusion_summary),
                        attention = if (important) stringResource(R.string.fusion_important) else null, open = summary)
                    DrawerAction(SunaroIcons.Tiles, stringResource(R.string.ui_home_screen_all_tools), open = features)
                    content()
                }
                DrawerAction(SunaroIcons.Settings, stringResource(R.string.settings_title), open = settings)
            }
        }
    }
}

@Composable
internal fun DrawerAction(
    icon: ImageVector,
    label: String,
    attention: String? = null,
    primary: Boolean = false,
    open: () -> Unit
) {
    val tap = rememberActionHaptic()
    val colors = MaterialTheme.colorScheme
    val shape = SunaroRadius.Md
    val backing = if (primary) Modifier.lensSurface(shape) else Modifier.clip(shape)
    Row(Modifier.fillMaxWidth().then(backing)
        .semantics { if (attention != null) stateDescription = attention }
        .clickable(role = Role.Button) { tap(); open() }
        .heightIn(min = 54.dp).padding(horizontal = SunaroSpace.md, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(SunaroSpace.md),
        verticalAlignment = Alignment.CenterVertically) {
        SunaroIcon(icon, null, tint = colors.onSurface, size = 21.dp)
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge,
            color = colors.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (attention != null) Box(Modifier.size(8.dp).background(colors.error, CircleShape))
        else if (!primary) SunaroIcon(SunaroIcons.ChevronRight, null, tint = lensSecondary(), size = 16.dp)
    }
}
