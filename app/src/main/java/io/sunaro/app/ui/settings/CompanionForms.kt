// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.appearance.SpiritLook
import io.sunaro.app.appearance.SpiritMotion
import io.sunaro.app.appearance.SpiritStyle
import io.sunaro.app.core.brain.HomePersona
import io.sunaro.app.core.brain.Ring
import io.sunaro.app.core.brain.WindSpirit
import io.sunaro.app.ui.home.ParticleSpirit
import io.sunaro.app.ui.home.SunaroHalo
import io.sunaro.app.ui.panels.HairlineDivider
import io.sunaro.app.ui.panels.SectionTitle
import io.sunaro.app.ui.panels.SettingsGroupCard
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import io.sunaro.app.ui.theme.SunaroRadius
import io.sunaro.app.ui.theme.SunaroSpace
import io.sunaro.app.ui.theme.rememberActionHaptic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun AvatarPicker(vm: SunaroViewModel) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val muted = LocalSunaroVisuals.current.muted
    AppearanceSaveNotice(vm)
    SectionTitle(stringResource(R.string.persona_title))
    PersonaCards(vm, settings.persona)
    when (settings.persona) {
        HomePersona.NATIVE -> {
            NativeProfileOptions(vm)
            return
        }
        HomePersona.WHALE -> {
            WhaleOptions(vm)
            return
        }
        HomePersona.SOLANO -> CompanionNameCard(vm)
    }
    val config by vm.appearance.collectAsStateWithLifecycle()
    val growth by vm.spiritGrowth.collectAsStateWithLifecycle()
    val mood by vm.mood.collectAsStateWithLifecycle()
    val tap = rememberActionHaptic()
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
        SectionTitle(stringResource(R.string.ring_forms))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
            Ring.entries.forEach { ring ->
                val selected = config.ring == ring
                Column(Modifier.weight(1f).clip(SunaroRadius.Lg)
                    .background(if (selected) colors.primaryContainer else colors.surfaceVariant)
                    .selectable(selected, role = Role.RadioButton) {
                        if (!selected) {
                            tap()
                            vm.updateAppearance { it.copy(ring = ring) }
                        }
                    }
                    .padding(vertical = SunaroSpace.md), horizontalAlignment = Alignment.CenterHorizontally) {
                    SunaroHalo(Modifier.size(76.dp), ring)
                    Text(stringResource(if (ring == Ring.CORONA) R.string.corona else R.string.tide),
                        style = MaterialTheme.typography.titleSmall,
                        color = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant)
                    RadioButton(selected, onClick = null)
                }
            }
        }
        SectionTitle(stringResource(R.string.wind_forms))
        SettingsGroupCard {
            val stages = stringArrayResource(R.array.spirit_phases)
            listOf(WindSpirit.SOLANO, WindSpirit.REFOLO).forEachIndexed { index, spirit ->
                if (index > 0) HairlineDivider()
                val selected = config.ring == null && config.spirit == spirit
                val trace = growth[spirit]
                Row(
                    Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton) {
                        if (!selected) {
                            tap()
                            vm.updateAppearance { it.copy(ring = null, spirit = spirit) }
                        }
                    }.padding(vertical = SunaroSpace.sm),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)
                ) {
                    ParticleSpirit(Modifier.size(60.dp), spirit, mood, miniature = true)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
                        Text(spirit.displayName, style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(if (spirit == WindSpirit.REFOLO) R.string.refolo_desc else R.string.solano_desc),
                            style = MaterialTheme.typography.bodySmall, color = muted)
                        Text(stringResource(R.string.spirit_progress, stages[trace.stage], trace.turns),
                            style = MaterialTheme.typography.labelMedium, color = colors.primary)
                    }
                    RadioButton(selected = selected, onClick = null)
                }
            }
            Text(stringResource(R.string.companion_visitor), style = MaterialTheme.typography.bodySmall, color = muted)
        }
    }
    if (config.ring != null) return
    val current = config.spirit
    val style = config.spiritStyles[current] ?: SpiritStyle()
    fun updateStyle(change: (SpiritStyle) -> SpiritStyle) {
        vm.updateAppearance { latest ->
            val next = change(latest.spiritStyles[current] ?: SpiritStyle())
            latest.copy(spiritStyles = latest.spiritStyles + (current to next))
        }
    }
    SettingsGroupCard {
        Text(current.displayName, style = MaterialTheme.typography.titleSmall)
        SpiritOptions(listOf(R.string.ink_wind, R.string.colored_wind), style.look.ordinal) { index ->
            updateStyle { it.copy(look = SpiritLook.entries[index]) }
        }
        if (style.look != SpiritLook.HALO) {
            SpiritOptions(listOf(R.string.wind_hover, R.string.wind_edge, R.string.wind_roam), style.motion.ordinal) { index ->
                updateStyle { it.copy(motion = SpiritMotion.entries[index]) }
            }
            val hint = if (!config.microFx.breathingGlow) R.string.wind_paused else when (style.motion) {
                SpiritMotion.HOVER -> R.string.hover_hint
                SpiritMotion.EDGE -> R.string.edge_hint
                SpiritMotion.ROAM -> R.string.roam_hint
            }
            Text(stringResource(hint), style = MaterialTheme.typography.bodySmall, color = muted)
        }
    }
}

@Composable
private fun SpiritOptions(labels: List<Int>, selected: Int, enabled: Boolean = true, onSelect: (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val tap = rememberActionHaptic()
    Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
        labels.forEachIndexed { index, label ->
            val active = index == selected
            Box(
                Modifier.weight(1f).clip(SunaroRadius.Lg)
                    .background(if (active) colors.primaryContainer else colors.surfaceVariant)
                    .selectable(active, enabled = enabled, role = Role.RadioButton) {
                        if (!active) {
                            tap()
                            onSelect(index)
                        }
                    }
                    .heightIn(min = 48.dp)
                    .padding(horizontal = SunaroSpace.xs, vertical = SunaroSpace.sm),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    stringResource(label),
                    color = if (active) colors.onPrimaryContainer else colors.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.labelLarge
                )
            }
        }
    }
}
