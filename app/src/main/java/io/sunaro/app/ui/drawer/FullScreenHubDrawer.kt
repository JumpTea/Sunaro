// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.drawer

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.core.session.SessionMeta
import io.sunaro.app.ui.components.SessionListRow
import io.sunaro.app.ui.theme.*

@Composable
fun FullScreenHubDrawer(
    title: String,
    sessions: List<SessionMeta>,
    activeSessionId: String,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    onClose: () -> Unit,
    dshGoInstalled: Boolean,
    onShowDshGoDetail: () -> Unit,
    onOpenGuide: () -> Unit,
    onOpenHome: () -> Unit,
    onOpenMarket: () -> Unit,
    onOpenNotebook: () -> Unit,
    onOpenGallery: () -> Unit,
    onSelectSession: (SessionMeta) -> Unit,
    onTogglePin: (SessionMeta) -> Unit,
    onRenameSession: (SessionMeta) -> Unit,
    onShareSession: (SessionMeta) -> Unit,
    onDeleteSession: (SessionMeta) -> Unit,
    onOpenSettings: () -> Unit,
    onNewSession: () -> Unit,
    onOpenModels: () -> Unit,
    modifier: Modifier = Modifier,
    profileOnly: Boolean = false
) {
    val focus = LocalFocusManager.current
    val query = searchQuery.trim()
    var searching by remember { mutableStateOf(query.isNotEmpty()) }
    val history = rememberLazyListState()
    val results = rememberLazyListState()
    val groups = remember(sessions) { groupConversations(sessions) }
    val tools = remember(query) { if (query.isEmpty()) emptyList() else DrawerTool.entries.filter { it.matches(query) } }
    val tap = rememberActionHaptic()
    val window = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current
    val compact = window.height < with(density) { 480.dp.roundToPx() }
    val gutter = if (window.width < with(density) { 360.dp.roundToPx() }) {
        SunaroSpace.md + SunaroSpace.xxs
    } else SunaroSpace.gutter

    // The parent supplies filtered rows asynchronously. Reattach the history list after
    // clearing the query so an empty result set doesn't reset the original scroll position.
    var returning by remember { mutableStateOf(false) }
    fun exitSearch() {
        focus.clearFocus()
        returning = true
        onSearchQueryChange("")
    }
    BackHandler(enabled = searching, onBack = ::exitSearch)
    LaunchedEffect(returning, searchQuery) {
        if (returning && searchQuery.isEmpty()) {
            withFrameNanos { }
            searching = false
            returning = false
        }
    }
    LaunchedEffect(query, searching) {
        if (searching) results.scrollToItem(0)
    }

    val open: (DrawerTool) -> Unit = { tool ->
        focus.clearFocus()
        when (tool) {
            DrawerTool.HOME -> onOpenHome()
            DrawerTool.MARKET -> onOpenMarket()
            DrawerTool.NOTES -> onOpenNotebook()
            DrawerTool.GALLERY -> onOpenGallery()
            DrawerTool.GUIDE -> onOpenGuide()
        }
    }
    Column(
        modifier.fillMaxSize().semantics { paneTitle = title }
            .background(MaterialTheme.colorScheme.background).drawerGlow(!searching)
            .safeDrawingPadding()
            .padding(horizontal = gutter, vertical = if (compact) SunaroSpace.xs else SunaroSpace.sm),
        verticalArrangement = Arrangement.spacedBy(if (compact) SunaroSpace.xs else SunaroSpace.md)
    ) {
        if (!searching) DrawerHeader(title, onClose)
        if (!profileOnly) DrawerSearch(
            value = searchQuery,
            active = searching,
            start = { searching = true },
            change = { if (!returning) onSearchQueryChange(it) },
            back = ::exitSearch
        )

        LazyColumn(
            // Separate list states keep a search scroll independent from browsing.
            state = if (searching) results else history,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)
        ) {
            // Keep conversations first when browsing. The same shortcuts are
            // still available on entering the combined tool and chat search.
            if (searching && query.isEmpty()) {
                item("tips") {
                    Text(stringResource(R.string.drawer_search_tips), Modifier.padding(SunaroSpace.sm),
                        style = MaterialTheme.typography.bodySmall, color = lensSecondary())
                }
            }
            if (profileOnly || searching && query.isEmpty()) {
                item("shortcuts") {
                    androidx.compose.material3.TextButton(onClick = onOpenModels, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.spirit_title))
                    }
                    DrawerShortcuts(open)
                    Spacer(Modifier.height(SunaroSpace.md))
                    DrawerPartner(
                        installed = dshGoInstalled,
                        showDetails = { tap(); onShowDshGoDetail() }
                    )
                }
            } else if (searching) {
                if (tools.isNotEmpty()) {
                    item("tools") { SectionTitle(stringResource(R.string.drawer_tools_result, tools.size)) }
                    items(tools, key = { "tool-${it.name}" }) { tool ->
                        DrawerShortcut(tool, { open(tool) }, Modifier.fillMaxWidth(), result = true)
                    }
                }
                if (sessions.isNotEmpty()) {
                    item("results") { SectionTitle(stringResource(R.string.drawer_chats_result, sessions.size)) }
                }
            }

            if (profileOnly) {
                item("isolated") {
                    Text(stringResource(R.string.ui_full_screen_hub_drawer_each_separate_ai_keeps_its), Modifier.padding(SunaroSpace.sm),
                        style = MaterialTheme.typography.bodySmall, color = lensSecondary())
                }
            } else if (sessions.isEmpty() && tools.isEmpty() && (!searching || query.isNotEmpty())) {
                item("empty") { DrawerEmpty(searching && query.isNotEmpty()) }
            }
            groups.forEach { (group, conversations) ->
                if (!searching || query.isEmpty()) {
                    item("section-${group.name}") { SectionTitle(stringResource(group.label)) }
                }
                items(conversations, key = { it.id }) { meta ->
                    SessionListRow(
                        meta = meta,
                        active = meta.id == activeSessionId,
                        onClick = { focus.clearFocus(); onSelectSession(meta) },
                        onTogglePin = { onTogglePin(meta) },
                        onRename = { focus.clearFocus(); onRenameSession(meta) },
                        onShare = { focus.clearFocus(); onShareSession(meta) },
                        onDelete = { focus.clearFocus(); onDeleteSession(meta) },
                        drawerQuery = query
                    )
                }
            }
        }
        if (!searching) DrawerDock(onOpenSettings, onNewSession.takeUnless { profileOnly })
    }
}

@Composable
private fun SectionTitle(label: String) {
    Text(
        label, Modifier.padding(start = SunaroSpace.sm, top = SunaroSpace.md, bottom = SunaroSpace.xs)
            .semantics { heading() },
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.SemiBold, color = lensSecondary()
    )
}

@Composable
private fun DrawerEmpty(noMatches: Boolean) {
    val muted = lensSecondary()
    Row(
        Modifier.fillMaxWidth().padding(horizontal = SunaroSpace.sm, vertical = SunaroSpace.lg),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(SunaroSpace.md)
    ) {
        SunaroIcon(if (noMatches) SunaroIcons.Search else SunaroIcons.History, null, tint = muted)
        Column(verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
            Text(stringResource(if (noMatches) R.string.drawer_history_empty else R.string.drawer_empty),
                style = MaterialTheme.typography.titleSmall)
            Text(stringResource(if (noMatches) R.string.drawer_no_result_hint else R.string.drawer_empty_hint),
                style = MaterialTheme.typography.bodySmall, color = muted)
        }
    }
}

/** Fixed, low-contrast light under the dock. No continuous animation while browsing history. */
@Composable
private fun Modifier.drawerGlow(visible: Boolean): Modifier {
    val visuals = LocalSunaroVisuals.current
    val effects = visuals.microFx
    val opacity = (visuals.glow * effects.glowIntensity * effects.intensity).coerceIn(0f, 1f) * .18f
    if (!visible || !effects.breathingGlow || opacity == 0f) return this
    return drawWithCache {
        val radius = (size.width * .78f).coerceAtLeast(1f)
        val left = Offset(size.width * .16f, size.height * 1.03f)
        val right = Offset(size.width * .90f, size.height * 1.08f)
        fun wash(color: Color, center: Offset) = Brush.radialGradient(
            listOf(color.copy(alpha = opacity), color.copy(alpha = 0f)), center, radius
        )
        val cool = wash(visuals.edgeA, left)
        val warm = wash(visuals.edgeB, right)
        onDrawBehind {
            scale(1f, size.height * .26f / radius, left) { drawCircle(cool, radius, left) }
            scale(1f, size.height * .20f / radius, right) { drawCircle(warm, radius, right) }
        }
    }
}
