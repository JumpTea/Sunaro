// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.shell

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.ui.theme.SunaroIcons
import io.sunaro.app.ui.theme.SunaroSpace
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
    val toolsOrigin: MainTab = MainTab.HOME,
    val select: (MainTab) -> Unit
) {
    fun tapRole(role: MainTab, onSelected: () -> Unit) {
        if (role == tab) onSelected() else select(role)
    }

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

/** Each conversation owns the bottom inset. Embedded mail inherits the outer page insets. */
@Composable
internal fun MainPage(
    modifier: Modifier = Modifier,
    gutter: Dp = 0.dp,
    embedded: Boolean = false,
    content: @Composable ColumnScope.() -> Unit
) {
    val inset = if (embedded) Modifier else Modifier.safeDrawingPadding()
    Column(modifier.fillMaxSize().then(inset).padding(horizontal = gutter), content = content)
}
