// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.shell

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDp
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.draw.rotate
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
    val select: (MainTab) -> Unit
) {
    val toggleLabel get() = if (collapsed) R.string.nav_expand else R.string.nav_collapse

    fun visible(showBar: Boolean, embedded: Boolean, imeVisible: Boolean) = showBar && !embedded && !imeVisible
}

// Only the bottom input needs room for the handle. The header and timeline keep their full width.
private val LocalHandleSpace = compositionLocalOf { 0.dp }

@Composable
internal fun Modifier.navigationHandlePadding() = padding(end = LocalHandleSpace.current)

internal val LocalNavigation = compositionLocalOf<MainNavigation?> { null }

/** Both top bars reserve four full-size actions before measuring their flexible label. */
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
    content: @Composable ColumnScope.() -> Unit
) {
    val navigation = LocalNavigation.current
    val show = navigation?.visible(showBar, embedded, WindowInsets.isImeVisible ||
        WindowInsets.ime.getBottom(LocalDensity.current) > 0) == true
    val reduced = rememberReduceMotion()
    val expanded = show && navigation?.collapsed == false
    val inset = if (embedded) Modifier else Modifier.safeDrawingPadding()
    Box(modifier.fillMaxSize().then(inset)) {
        val dock = updateTransition(expanded, label = "navigation")
        val reserved = if (show && !expanded) ChatHeader.action else 0.dp
        val space = if (reduced || !show) reserved else {
            val width by dock.animateDp({ SunaroMotion.expressiveSpring() }, label = "composer clearance") {
                if (it) 0.dp else ChatHeader.action
            }
            width.coerceIn(0.dp, ChatHeader.action)
        }
        Column(Modifier.fillMaxSize()) {
            CompositionLocalProvider(LocalHandleSpace provides (space - gutter).coerceAtLeast(0.dp)) {
                Column(Modifier.weight(1f).fillMaxWidth().padding(horizontal = gutter), content = content)
            }
            if (navigation != null && show) {
                if (reduced) {
                    if (expanded) CompactNavigation(navigation)
                } else {
                    dock.AnimatedVisibility(
                        visible = { it },
                        enter = expandVertically(SunaroMotion.expressiveSpring()) + fadeIn(),
                        exit = shrinkVertically(SunaroMotion.expressiveSpring()) + fadeOut()
                    ) { CompactNavigation(navigation, enabled = expanded) }
                }
            }
        }
        // The handle never intercepts the send button while the two rows exchange space.
        if (show && (reduced || !dock.isRunning && dock.currentState == expanded)) {
            val tap = rememberActionHaptic()
            Box(Modifier.align(Alignment.BottomEnd).size(ChatHeader.action)
                .clickable(interactionSource = null, indication = null, role = Role.Button) {
                    tap()
                    navigation.toggle()
                }, contentAlignment = Alignment.Center) {
                Box(Modifier.rotate(if (navigation.collapsed) 180f else 0f)) {
                    SunaroIcon(SunaroIcons.ChevronRight, stringResource(navigation.toggleLabel),
                        size = 20.dp, tint = LocalSunaroVisuals.current.muted)
                }
            }
        }
    }
}

@Composable
private fun CompactNavigation(nav: MainNavigation, enabled: Boolean = true) {
    val materials = LocalSunaroVisuals.current.materials
    val tap = rememberActionHaptic()
    Box(Modifier.fillMaxWidth().padding(end = ChatHeader.action),
        contentAlignment = Alignment.Center) {
        Row(Modifier.widthIn(max = 560.dp).fillMaxWidth().selectableGroup()) {
            for (tab in MainTab.entries) {
                val active = nav.tab == tab
                val label = stringResource(tab.label)
                Box(Modifier.weight(1f).height(48.dp)
                    .semantics { contentDescription = label }
                    .selectable(active, enabled = enabled, role = Role.Tab) { if (!active) { tap(); nav.select(tab) } },
                    contentAlignment = Alignment.Center) {
                    Box(Modifier.size(56.dp, 36.dp)
                        .then(if (active) Modifier.background(materials.chrome, SunaroRadius.Pill) else Modifier),
                        contentAlignment = Alignment.Center) {
                        SunaroIcon(tab.icon(active), null, size = 24.dp,
                            tint = if (active) materials.ink else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
