// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.onboarding

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.appearance.AppearanceConfig
import io.sunaro.app.ui.home.CompanionAvatar
import io.sunaro.app.ui.theme.*

@Composable
internal fun ThemePreviewCard(
    choice: ThemeChoice,
    compact: Boolean,
    modifier: Modifier,
    preview: (Boolean) -> Unit
) {
    val host = LocalSunaroVisuals.current
    val config = remember(choice.original.id, host.microFx) {
        AppearanceConfig(
            activePresetId = choice.original.id, microFx = host.microFx
        )
    }
    SunaroTheme(
        choice.sample, config, onSystemBars = {},
        chatLabel = host.chatLabel, persona = host.persona,
        portraits = host.portraits, hapticsEnabled = LocalActionHaptics.current != null
    ) {
        val colors = MaterialTheme.colorScheme
        val materials = LocalSunaroVisuals.current.materials
        val type = MaterialTheme.typography
        val inset = if (compact) SunaroSpace.md else SunaroSpace.xl
        val space = if (compact) SunaroSpace.sm else SunaroSpace.lg
        Column(
            modifier.clip(SunaroRadius.Xl).background(colors.surface)
                .border(.5.dp, materials.hairline, SunaroRadius.Xl).padding(inset),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceEvenly
        ) {
            if (choice.paired) {
                Row(
                    Modifier.fillMaxWidth().selectableGroup().lensSurface(SunaroRadius.Pill).padding(SunaroSpace.xs)
                ) {
                    ModeSegment(if (choice.original.id == io.sunaro.app.appearance.OfficialPresets.ID_INK) R.string.ink_dark else R.string.preview_dusk, choice.dark, Modifier.weight(1f)) { preview(true) }
                    ModeSegment(if (choice.original.id == io.sunaro.app.appearance.OfficialPresets.ID_INK) R.string.ink_light else R.string.preview_daylight, !choice.dark, Modifier.weight(1f)) { preview(false) }
                }
            } else {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(SunaroSpace.md)
                ) {
                    LifeGlyph(SunaroIcons.Palette)
                    Text(choice.original.name, Modifier.weight(1f), style = type.titleMedium)
                }
            }
            Column(
                Modifier.padding(vertical = space),
                verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                CompanionAvatar(Modifier.size(if (compact) 96.dp else 132.dp))
                Text(host.chatLabel, style = type.titleMedium, textAlign = TextAlign.Center, color = colors.onSurface)
            }
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(space)) {
                val bubble = RoundedCornerShape(SunaroRadius.lg, SunaroRadius.lg, SunaroRadius.xs, SunaroRadius.lg)
                Text(
                    stringResource(R.string.onboarding_preview_user_msg),
                    modifier = Modifier.align(Alignment.End).background(materials.userBubble, bubble)
                        .padding(horizontal = SunaroSpace.lg, vertical = SunaroSpace.md),
                    style = type.bodyLarge, color = colors.onSurface
                )
                Text(stringResource(R.string.onboarding_preview_reply), style = type.bodyLarge, color = colors.onSurface)
            }
        }
    }
}

@Composable
private fun ModeSegment(label: Int, selected: Boolean, modifier: Modifier, select: () -> Unit) {
    val tap = rememberActionHaptic()
    val visuals = LocalSunaroVisuals.current
    val materials = visuals.materials
    val selection = when {
        !selected -> Modifier
        visuals.isDark -> Modifier.background(materials.ink.copy(alpha = .13f), SunaroRadius.Pill)
        else -> Modifier.lensSurface(SunaroRadius.Pill)
    }
    Box(
        modifier.then(selection).clip(SunaroRadius.Pill)
            .selectable(selected = selected, role = Role.Tab) {
                if (!selected) {
                    tap()
                    select()
                }
            }.heightIn(min = 48.dp).padding(horizontal = SunaroSpace.xs, vertical = SunaroSpace.sm),
        contentAlignment = Alignment.Center
    ) {
        Text(
            stringResource(label), textAlign = TextAlign.Center, style = MaterialTheme.typography.titleSmall,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            color = if (selected) materials.ink else lensSecondary()
        )
    }
}
