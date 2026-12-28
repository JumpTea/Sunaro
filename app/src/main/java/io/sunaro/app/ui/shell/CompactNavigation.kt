// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.shell

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.ui.theme.*
import io.sunaro.app.uiString

internal enum class MainTab(@param:androidx.annotation.StringRes val label: Int) {
    HOME(R.string.ui_compact_navigation_home), NIM(R.string.shortcut_nim_title), TOOLS(R.string.ui_compact_navigation_all_tools);
    val title get() = uiString(label)
}

internal class MainNavigation(val tab: MainTab, val select: (MainTab) -> Unit)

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
    animateBar: Boolean = false,
    content: @Composable ColumnScope.() -> Unit
) {
    val navigation = LocalNavigation.current
    val hasBar = !embedded && showBar && navigation != null && !WindowInsets.isImeVisible &&
        WindowInsets.ime.getBottom(LocalDensity.current) == 0
    val insets = when {
        embedded -> Modifier
        hasBar -> Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
        else -> Modifier.safeDrawingPadding()
    }
    val animated = animateBar && navigation != null && !embedded && !rememberReduceMotion()
    // Keep bottom insets outside the moving bar. Both children inherit the consumed inset.
    val bottom = if (animated) Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
        else Modifier
    Column(modifier.fillMaxSize().then(bottom)) {
        Column(Modifier.weight(1f).fillMaxWidth().then(insets).padding(horizontal = gutter), content = content)
        if (animated) {
            AnimatedVisibility(hasBar,
                enter = expandVertically(SunaroMotion.enter()) + fadeIn(SunaroMotion.enter()),
                exit = shrinkVertically(SunaroMotion.exit()) + fadeOut(SunaroMotion.exit())
            ) { CompactNavigation(navigation, enabled = hasBar) }
        } else if (hasBar) CompactNavigation(navigation)
    }
}

@Composable
private fun CompactNavigation(nav: MainNavigation, enabled: Boolean = true) {
    val materials = LocalSunaroVisuals.current.materials
    val tap = rememberActionHaptic()
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)
        .navigationBarsPadding().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)),
        horizontalAlignment = Alignment.CenterHorizontally) {
        HorizontalDivider(thickness = .5.dp, color = materials.hairline)
        Row(Modifier.widthIn(max = 560.dp).fillMaxWidth().selectableGroup()
            .padding(vertical = SunaroSpace.xs), verticalAlignment = Alignment.CenterVertically) {
            for (tab in MainTab.entries) {
                val active = nav.tab == tab
                val icon = when (tab) {
                    MainTab.HOME -> SunaroIcons.Home
                    MainTab.NIM -> SunaroIcons.Chat
                    MainTab.TOOLS -> SunaroIcons.Tiles
                }
                Column(Modifier.weight(1f).heightIn(min = 52.dp)
                    .selectable(active, enabled = enabled, role = Role.Tab) { if (!active) { tap(); nav.select(tab) } },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(SunaroSpace.xxs, Alignment.CenterVertically)) {
                    Box(Modifier.size(52.dp, 28.dp)
                        .background(if (active) materials.ink else Color.Transparent, SunaroRadius.Pill),
                        contentAlignment = Alignment.Center) {
                        SunaroIcon(icon, null, size = 20.dp,
                            tint = if (active) materials.onInk else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(stringResource(tab.label), style = MaterialTheme.typography.labelMedium,
                        color = if (active) materials.ink else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
