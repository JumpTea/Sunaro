// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.onboarding

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.core.brain.Ring
import io.sunaro.app.ui.fx.pressScale
import io.sunaro.app.ui.home.SunaroHalo
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.theme.*

internal enum class WelcomeAction { START, DIGEST, REMINDER, HOME }

@Composable
internal fun FirstRun(vm: SunaroViewModel, level: Int, chooseLevel: (Int) -> Unit,
    onTheme: () -> Unit, finish: (WelcomeAction) -> Unit) {
    val v = LocalSunaroVisuals.current
    val ink = v.materials
    val type = MaterialTheme.typography
    val tap = rememberActionHaptic()
    val start = remember { MutableInteractionSource() }
    val large = LocalDensity.current.fontScale > 1.15f
    BoxWithConstraints(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).dawnLight()
            .safeDrawingPadding().imePadding(), contentAlignment = Alignment.TopCenter
    ) {
        val compact = maxHeight < 680.dp || large
        val edge = if (maxWidth < 350.dp) SunaroSpace.lg else SunaroSpace.xxl
        Column(
            Modifier.widthIn(max = 510.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .heightIn(min = maxHeight).padding(horizontal = edge, vertical = SunaroSpace.md),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.app_name), Modifier.weight(1f), style = type.titleLarge)
                Row(Modifier.lensSurface(SunaroRadius.Pill)
                    .clickable(role = Role.Button) { tap(); onTheme() }
                    .heightIn(min = 48.dp).padding(horizontal = SunaroSpace.lg),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
                    SunaroIcon(SunaroIcons.Palette, null, size = 18.dp)
                    Text(stringResource(R.string.welcome_appearance), style = type.labelLarge)
                }
            }
            Column(Modifier.padding(vertical = SunaroSpace.md),
                horizontalAlignment = Alignment.CenterHorizontally) {
                SunaroHalo(Modifier.size(if (compact) 64.dp else 104.dp), Ring.CORONA)
                Spacer(Modifier.height(SunaroSpace.sm))
                Text(stringResource(R.string.welcome_hi), Modifier.semantics { heading() },
                    style = if (compact) type.headlineMedium else type.displaySmall,
                    textAlign = TextAlign.Center, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(SunaroSpace.sm))
                Text(stringResource(R.string.welcome_hint), color = lensSecondary(),
                    textAlign = TextAlign.Center, style = type.bodyMedium)
            }
            InitiativeSlider(level, chooseLevel)
            Column(Modifier.fillMaxWidth().lensSurface(SunaroRadius.Xl).padding(SunaroSpace.sm)) {
                WelcomeChoice(SunaroIcons.Note, R.string.welcome_digest, compact) { finish(WelcomeAction.DIGEST) }
                WelcomeChoice(SunaroIcons.Bell, R.string.welcome_remind, compact) { finish(WelcomeAction.REMINDER) }
                WelcomeChoice(SunaroIcons.Home, R.string.welcome_lights, compact) { finish(WelcomeAction.HOME) }
            }
            Column(Modifier.padding(top = SunaroSpace.xxl), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(SunaroSpace.md)) {
                Row(
                    Modifier.fillMaxWidth().pressScale(start, .975f).clip(SunaroRadius.Pill)
                        .background(ink.ink).clickable(start, null, role = Role.Button) {
                            tap()
                            finish(WelcomeAction.START)
                        }.heightIn(min = 56.dp).padding(horizontal = SunaroSpace.lg, vertical = SunaroSpace.sm),
                    horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(stringResource(R.string.welcome_start), color = ink.onInk, style = type.titleMedium)
                    SunaroIcon(SunaroIcons.ChevronRight, null, tint = ink.onInk, size = 18.dp)
                }
                DeepSeekSignIn(vm, compact = true)
                Text(stringResource(R.string.welcome_local), color = lensSecondary(),
                    style = type.bodySmall, textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable
private fun WelcomeChoice(icon: ImageVector, title: Int, compact: Boolean, onClick: () -> Unit) {
    val tap = rememberActionHaptic()
    val interaction = remember { MutableInteractionSource() }
    Row(
        Modifier.fillMaxWidth().pressScale(interaction, .98f).clip(SunaroRadius.Lg)
            .clickable(interaction, null, role = Role.Button) { tap(); onClick() }
            .heightIn(min = if (compact) 50.dp else 60.dp)
            .padding(horizontal = SunaroSpace.md, vertical = SunaroSpace.xs),
        horizontalArrangement = Arrangement.spacedBy(SunaroSpace.md),
        verticalAlignment = Alignment.CenterVertically
    ) {
        LifeGlyph(icon)
        Text(stringResource(title), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        SunaroIcon(SunaroIcons.ChevronRight, null, tint = lensSecondary(), size = 16.dp)
    }
}
