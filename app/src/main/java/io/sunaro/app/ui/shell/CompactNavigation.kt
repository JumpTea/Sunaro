// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.shell

import io.sunaro.app.uiString
import io.sunaro.app.R
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import io.sunaro.app.ui.theme.*

internal enum class MainTab(@param:androidx.annotation.StringRes val label: Int) {
    HOME(R.string.ui_compact_navigation_home), NIM(R.string.shortcut_nim_title), TOOLS(R.string.ui_compact_navigation_all_tools);
    val title get() = uiString(label)
}

internal class MainNavigation(
    val tab: MainTab, val folded: Boolean,
    val select: (MainTab) -> Unit, val fold: (Boolean) -> Unit
)

internal val LocalNavigation = compositionLocalOf<MainNavigation?> { null }

@Composable
internal fun CompactNavigation() {
    val nav = LocalNavigation.current ?: return
    if (LocalPageActive.current) {
        BackHandler(enabled = !nav.folded) { nav.fold(true) }
    }
    if (WindowInsets.ime.getBottom(LocalDensity.current) > 0) return
    val c = MaterialTheme.colorScheme
    val tap = rememberActionHaptic()
    val expansion by animateFloatAsState(if (nav.folded) 0f else 1f,
        animationSpec = spring(dampingRatio = if (nav.folded) .9f else .49f, stiffness = 440f),
        label = "navigation_expansion")
    // The page already consumes safeDrawing. Leave a gap above the gesture zone
    // and keep the entire 48 dp target inside the page.
    Box(Modifier.fillMaxWidth().height((56f + 4f * expansion.coerceIn(0f, 1f)).dp),
        contentAlignment = Alignment.BottomCenter) {
        if (nav.folded) {
            Box(Modifier.padding(bottom = 8.dp).size(64.dp, 48.dp).clip(CircleShape)
                .clickable(role = Role.Button, onClickLabel = uiString(R.string.ui_compact_navigation_expand_navigation)) { tap(); nav.fold(false) }
                .semantics { contentDescription = uiString(R.string.ui_compact_navigation_expand_navigation) }, contentAlignment = Alignment.Center) {
                SunaroIcon(SunaroIcons.ExpandNav, null, size = 18.dp,
                    tint = lerp(c.onSurfaceVariant, c.onSurface, .25f))
            }
        } else {
            Surface(shape = CircleShape, color = c.surfaceContainerHigh.copy(alpha = .96f),
                tonalElevation = 2.dp, shadowElevation = 3.dp,
                modifier = Modifier.requiredHeight(60.dp).graphicsLayer {
                    transformOrigin = TransformOrigin(.5f, 1f)
                    translationY = (1f - expansion) * 18.dp.toPx()
                    scaleX = .55f + .45f * expansion
                    scaleY = .5f + .5f * expansion
                    alpha = (expansion * 1.8f).coerceIn(0f, 1f)
                }.padding(top = 2.dp, bottom = 6.dp).widthIn(max = 314.dp)) {
                Row(Modifier.padding(horizontal = 5.dp, vertical = 3.dp).selectableGroup(),
                    verticalAlignment = Alignment.CenterVertically) {
                    MainTab.entries.forEach { tab ->
                        val active = tab == nav.tab
                        val icon = when (tab) {
                            MainTab.HOME -> SunaroIcons.Home
                            MainTab.NIM -> SunaroIcons.Chat
                            MainTab.TOOLS -> SunaroIcons.Tiles
                        }
                        Row(Modifier.weight(if (active) 1.65f else 1f).heightIn(min = 46.dp)
                            .clip(CircleShape).background(if (active) c.primaryContainer else androidx.compose.ui.graphics.Color.Transparent)
                            .selectable(active, role = Role.Tab) { if (!active) { tap(); nav.select(tab) } }
                            .clearAndSetSemantics {
                                contentDescription = tab.title
                                selected = active
                                role = Role.Tab
                                onClick { if (!active) nav.select(tab); true }
                            }, horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                            val tint = if (active) c.onPrimaryContainer else lerp(c.onSurfaceVariant, c.onSurface, .48f)
                            SunaroIcon(icon, null, size = 21.dp, tint = tint)
                            if (active && LocalDensity.current.fontScale <= 1.3f) {
                                Spacer(Modifier.width(6.dp))
                                Text(tab.title, color = tint, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                            }
                        }
                    }
                    IconButton({ tap(); nav.fold(true) }) {
                        SunaroIcon(SunaroIcons.ChevronDown, uiString(R.string.ui_compact_navigation_collapse_navigation), size = 18.dp, tint = c.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
