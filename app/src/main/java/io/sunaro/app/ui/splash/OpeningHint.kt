// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.splash

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.AbsoluteRoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import io.sunaro.app.R
import io.sunaro.app.ui.theme.*
import kotlinx.coroutines.delay

/** A one-time launcher preference, shown only in a settled and unobstructed Home. */
@Composable
internal fun OpeningHint(pending: Boolean, onShown: () -> Unit, disable: () -> Unit) {
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    if (lifecycle != Lifecycle.State.RESUMED) return
    val tab = remember { MutableTransitionState(false) }
    if (!tab.targetState && tab.isIdle) {
        if (!pending || !LocalWindowInfo.current.isWindowFocused) return
        val shown by rememberUpdatedState(onShown)
        LaunchedEffect(Unit) {
            withFrameNanos { }
            delay(350)
            tab.targetState = true
            shown()
        }
        return
    }

    val accessibility = LocalAccessibilityManager.current
    LaunchedEffect(tab.targetState) {
        if (!tab.targetState) return@LaunchedEffect
        delay(accessibility?.calculateRecommendedTimeoutMillis(
            7_000L, containsText = true, containsIcons = true, containsControls = true
        ) ?: 7_000L)
        tab.targetState = false
    }
    // Give the tab room before its rounded end enters. Travel only the width of the tab.
    Box(Modifier.fillMaxWidth(), contentAlignment = AbsoluteAlignment.TopLeft) {
        AnimatedVisibility(
            visibleState = tab,
            enter = slideInHorizontally(tween(360, delayMillis = 100, easing = FastOutSlowInEasing)) { -it } +
                expandVertically(tween(155, easing = SunaroMotion.Standard), expandFrom = Alignment.Top),
            exit = slideOutHorizontally(tween(250, easing = FastOutSlowInEasing)) { -it } +
                shrinkVertically(tween(165, delayMillis = 220, easing = SunaroMotion.Standard), shrinkTowards = Alignment.Top)
        ) {
            val tap = rememberActionHaptic()
            OpeningTab { optOut ->
                if (tab.targetState) {
                    tap()
                    tab.targetState = false
                    if (optOut) disable()
                }
            }
        }
    }
}

@Composable
private fun OpeningTab(close: (Boolean) -> Unit) {
    val fx = LocalSunaroVisuals.current
    val ink = fx.materials
    val dark = if (fx.isDark) ink.onInk else ink.ink
    val paper = if (fx.isDark) ink.ink else ink.onInk
    val surface = lerp(dark, paper, if (fx.isDark) .16f else .055f)
    val shape = AbsoluteRoundedCornerShape(topRight = 24.dp, bottomRight = 24.dp)
    val label = stringResource(R.string.opening_disable)
    BoxWithConstraints(
        Modifier.absolutePadding(right = 12.dp, top = 6.dp, bottom = 8.dp),
        contentAlignment = AbsoluteAlignment.CenterLeft
    ) {
        val compact = maxWidth < (118 + 139 * LocalDensity.current.fontScale).dp
        Row(
            Modifier.shadow(5.dp, shape).clip(shape)
                .background(Brush.horizontalGradient(listOf(lerp(surface, fx.edgeA, .17f), surface, surface)))
                .border(.5.dp, paper.copy(alpha = .17f), shape)
                .semantics { liveRegion = LiveRegionMode.Polite },
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(Modifier.weight(1f, fill = false).clickable(role = Role.Button) { close(true) }
                .heightIn(min = 48.dp).padding(horizontal = if (compact) 10.dp else 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (!compact) {
                    SunaroIcon(SunaroIcons.Sparkle, null, tint = lerp(paper, fx.edgeB, .25f), size = 20.dp)
                    Spacer(Modifier.width(8.dp))
                }
                Text(label, color = paper, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium)
            }
            Spacer(Modifier.width(1.dp).height(14.dp).background(paper.copy(alpha = .19f)))
            IconButton(onClick = { close(false) }) {
                SunaroIcon(SunaroIcons.Close, stringResource(R.string.opening_dismiss),
                    tint = paper.copy(alpha = .78f), size = 19.dp)
            }
        }
    }
}
