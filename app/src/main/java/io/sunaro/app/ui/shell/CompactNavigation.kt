// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.shell

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.draw.rotate
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.ui.theme.*
import io.sunaro.app.uiString

internal enum class MainTab(@param:androidx.annotation.StringRes val label: Int) {
    HOME(R.string.ui_compact_navigation_home), NIM(R.string.shortcut_nim_title), TOOLS(R.string.ui_compact_navigation_all_tools);
    val title get() = uiString(label)
    fun icon(active: Boolean) = when (this) {
        HOME -> if (active) SunaroIcons.NavHomeFilled else SunaroIcons.NavHome
        NIM -> if (active) SunaroIcons.NavNimFilled else SunaroIcons.NavNim
        TOOLS -> if (active) SunaroIcons.NavToolsFilled else SunaroIcons.NavTools
    }
}

internal data class MainNavigation(
    val tab: MainTab,
    val collapsed: Boolean,
    val toggle: () -> Unit,
    val homeDot: Boolean = false,
    val nimDot: Boolean = false,
    val select: (MainTab) -> Unit
) {
    val toggleLabel get() = if (collapsed) R.string.nav_expand else R.string.nav_collapse
    val chevronRotation get() = if (collapsed) 180f else 0f
    fun dotFor(item: MainTab) = item != tab && when (item) {
        MainTab.HOME -> homeDot
        MainTab.NIM -> nimDot
        MainTab.TOOLS -> false
    }
    val handleDot get() = collapsed && (dotFor(MainTab.HOME) || dotFor(MainTab.NIM))

    fun visible(showBar: Boolean, embedded: Boolean, imeVisible: Boolean) = showBar && !embedded && !imeVisible
}

internal val LocalNavigation = compositionLocalOf<MainNavigation?> { null }

/** Shared touch target and adaptive gutters for the two chat headers. */
internal enum class ChatHeader(val homeGutter: Dp, val nimGutter: Dp) {
    COMPACT(SunaroSpace.sm, SunaroSpace.sm),
    REGULAR(SunaroSpace.gutter, SunaroSpace.md);

    companion object {
        val action = 48.dp
        fun forSpace(width: Dp, fontScale: Float) =
            if (width < 380.dp || fontScale >= 1.25f) COMPACT else REGULAR

        @Composable
        fun current(): ChatHeader {
            val density = LocalDensity.current
            val width = with(density) { LocalWindowInfo.current.containerSize.width.toDp() }
            return forSpace(width, density.fontScale)
        }
    }
}

/** The bar owns the bottom inset while visible. Embedded mail inherits Home's insets. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MainPage(
    showBar: Boolean,
    modifier: Modifier = Modifier,
    gutter: Dp = 0.dp,
    embedded: Boolean = false,
    content: @Composable ColumnScope.(Modifier) -> Unit
) {
    val navigation = LocalNavigation.current
    val show = navigation?.visible(showBar, embedded, WindowInsets.isImeVisible ||
        WindowInsets.ime.getBottom(LocalDensity.current) > 0) == true
    val reduced = rememberReduceMotion()
    val expanded = show && navigation?.collapsed == false
    val inset = if (embedded) Modifier else Modifier.safeDrawingPadding()
    val composerHeight = remember { mutableIntStateOf(0) }
    val measureComposer = remember { Modifier.onSizeChanged { composerHeight.intValue = it.height } }
    Column(modifier.fillMaxSize().then(inset)) {
        val dock = updateTransition(expanded, label = "navigation")
        Box(Modifier.weight(1f).fillMaxWidth()) {
            Column(Modifier.fillMaxSize().padding(horizontal = gutter)) { content(measureComposer) }
            if (navigation != null && show) {
                // Measure height only. Even a multi-line draft keeps its full width and touch targets.
                val bottom = with(LocalDensity.current) { composerHeight.intValue.toDp() }
                val position = Modifier.align(Alignment.BottomEnd).padding(bottom = (bottom + 10.dp).coerceAtLeast(86.dp))
                if (reduced) {
                    if (!expanded) NavigationHandle(navigation, position)
                } else dock.AnimatedVisibility(visible = { !it }, modifier = position, enter = fadeIn(), exit = fadeOut()) {
                    NavigationHandle(navigation.copy(collapsed = true), enabled = !expanded)
                }
            }
        }
        if (navigation != null && show) {
            if (reduced) {
                if (expanded) CompactNavigation(navigation)
            } else {
                dock.AnimatedVisibility(
                    visible = { it },
                    enter = expandVertically(SunaroMotion.expressiveSpring()) + fadeIn(),
                    exit = shrinkVertically(SunaroMotion.expressiveSpring()) + fadeOut()
                ) { CompactNavigation(navigation.copy(collapsed = false), enabled = expanded) }
            }
        }
    }
}

@Composable
private fun NavigationHandle(nav: MainNavigation, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val tap = rememberActionHaptic()
    val materials = LocalSunaroVisuals.current.materials
    val activity = if (nav.handleDot) stringResource(R.string.ui_nav_new_activity) else null
    if (nav.collapsed) {
        val tabShape = RoundedCornerShape(topStart = 12.dp, bottomStart = 12.dp)
        Box(modifier.width(36.dp).height(48.dp)
            .semantics { if (activity != null) stateDescription = activity }
            .clickable(interactionSource = null, indication = null, enabled = enabled, role = Role.Button) {
                tap()
                nav.toggle()
            }, contentAlignment = Alignment.CenterEnd) {
            Box(Modifier.width(20.dp).height(38.dp)
                .background(materials.card.copy(alpha = 0.92f), tabShape)
                .border(0.5.dp, materials.hairline, tabShape),
                contentAlignment = Alignment.Center) {
                SunaroIcon(SunaroIcons.ChevronRight, stringResource(nav.toggleLabel),
                    Modifier.rotate(nav.chevronRotation), size = 16.dp, tint = LocalSunaroVisuals.current.muted)
                if (nav.handleDot) ActivityDot(5.dp)
            }
        }
        return
    }
    Box(modifier.size(ChatHeader.action)
        .semantics { if (activity != null) stateDescription = activity }
        .clickable(interactionSource = null, indication = null, enabled = enabled, role = Role.Button) {
            tap()
            nav.toggle()
        }, contentAlignment = Alignment.Center) {
        Box {
            SunaroIcon(SunaroIcons.ChevronRight, stringResource(nav.toggleLabel),
                Modifier.rotate(nav.chevronRotation), size = 18.dp, tint = LocalSunaroVisuals.current.muted)
            if (nav.handleDot) ActivityDot(5.dp)
        }
    }
}

@Composable
private fun BoxScope.ActivityDot(size: Dp) {
    Box(Modifier.align(Alignment.TopEnd).offset(x = size / 2, y = -size / 2)
        .size(size).background(MaterialTheme.colorScheme.tertiary, CircleShape))
}

@Composable
private fun CompactNavigation(nav: MainNavigation, enabled: Boolean = true) {
    val materials = LocalSunaroVisuals.current.materials
    val tap = rememberActionHaptic()
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Row(Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(horizontal = ChatHeader.action).selectableGroup()) {
            for (tab in MainTab.entries) {
                val active = nav.tab == tab
                val label = stringResource(tab.label)
                val dot = nav.dotFor(tab)
                val status = when (tab) {
                    MainTab.NIM -> stringResource(if (dot) R.string.nim_inbox_unread else R.string.nim_inbox_read)
                    else -> if (dot) stringResource(R.string.ui_nav_new_activity) else null
                }
                Box(Modifier.weight(1f).height(48.dp)
                    .semantics {
                        contentDescription = label
                        if (status != null) stateDescription = status
                    }
                    .selectable(active, enabled = enabled, role = Role.Tab) { if (!active) { tap(); nav.select(tab) } },
                    contentAlignment = Alignment.Center) {
                    Box(Modifier.size(56.dp, 36.dp)
                        .then(if (active) Modifier.background(materials.chrome, SunaroRadius.Pill) else Modifier),
                        contentAlignment = Alignment.Center) {
                        Box {
                            SunaroIcon(tab.icon(active), null, size = 24.dp,
                                tint = if (active) materials.ink else MaterialTheme.colorScheme.onSurfaceVariant)
                            if (dot) ActivityDot(7.dp)
                        }
                    }
                }
            }
        }
        NavigationHandle(nav, Modifier.align(Alignment.CenterEnd), enabled)
    }
}
