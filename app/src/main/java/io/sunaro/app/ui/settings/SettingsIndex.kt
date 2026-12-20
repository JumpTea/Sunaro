// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.settings

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.BuildConfig
import io.sunaro.app.R
import io.sunaro.app.appearance.OfficialPresets
import io.sunaro.app.appearance.SplashStyle
import io.sunaro.app.ui.fx.pressScale
import io.sunaro.app.ui.home.CompanionAvatar
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.theme.*

@Composable
internal fun SettingsIndex(
    vm: SunaroViewModel,
    gutter: Dp,
    compact: Boolean,
    query: String,
    onQuery: (String) -> Unit,
    scroll: ScrollState,
    onSelect: (SettingsDestination) -> Unit
) {
    val visuals = LocalSunaroVisuals.current
    val colors = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    val preset by vm.activePreset.collectAsStateWithLifecycle()
    val config by vm.appearance.collectAsStateWithLifecycle()
    val splash = config.splash
    val style = stringResource(when {
        !splash.enabled -> R.string.splash_off
        !splash.customAssetUri.isNullOrBlank() -> R.string.splash_custom
        splash.showCorona -> R.string.splash_corona
        splash.showMeet -> R.string.splash_meet
        splash.showOrbs -> R.string.splash_orbs
        splash.style == SplashStyle.MINIMAL_FADE -> R.string.splash_minimal
        else -> R.string.splash_classic
    })
    val mode = if (preset.id == OfficialPresets.ID_DUSK_DAYLIGHT) {
        stringResource(if (visuals.isDark) R.string.apply_system_dusk else R.string.apply_system_day)
    } else presetModeLabel(preset)

    val terms = remember(query) { searchTerms(query) }
    val rows = SettingsDestination.entries.filter { item ->
        val context = when (item) {
            SettingsDestination.THEME -> preset.name + " " + mode
            SettingsDestination.SPLASH -> style
            SettingsDestination.AVATAR -> listOf(visuals.companionName, visuals.formName, stringResource(R.string.persona_title),
                stringResource(R.string.persona_native), stringResource(R.string.persona_whale)).joinToString(" ")
            SettingsDestination.MEMORY -> stringResource(R.string.history_open)
            SettingsDestination.MODEL -> stringResource(R.string.section_vision_brain)
            else -> ""
        }
        item.matches(terms, listOf(stringResource(item.group.label), stringResource(item.title),
            stringResource(item.summary), context).joinToString(" "))
    }
    val searching = terms.isNotEmpty()
    val narrow = gutter < SunaroSpace.gutter
    val form = if (visuals.nativeMode) stringResource(R.string.persona_native) else visuals.formName
    val cancel = {
        focus.clearFocus()
        onQuery("")
    }
    Column(Modifier.fillMaxSize().padding(horizontal = gutter)) {
        if (!compact) Text(
            stringResource(R.string.settings_title),
            Modifier.padding(top = SunaroSpace.sm, bottom = SunaroSpace.lg).semantics { heading() },
            style = if (narrow) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.displaySmall,
            fontWeight = FontWeight.Bold,
            color = colors.onBackground
        )
        SettingsSearch(query, onQuery, cancel) {
            focus.clearFocus()
            if (searching) rows.singleOrNull()?.let(onSelect)
        }
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(scroll)) {
            AppearanceSaveNotice(vm)
            if (!searching) {
                Spacer(Modifier.height(SunaroSpace.lg))
                val settings by vm.settings.collectAsStateWithLifecycle()
                val access = settings.letters
                io.sunaro.app.ui.onboarding.InitiativeSlider(
                    access.initiativeLevel ?: if (access.notify) 1 else 0,
                    io.sunaro.app.ui.letters.rememberInitiativeChoice(vm.core.letters)
                )
                if (access.notify && !io.sunaro.app.ui.letters.nimNotificationsActive(true)) {
                    io.sunaro.app.ui.letters.NimNotificationOption(true) { enabled ->
                        vm.core.letters.change { it.copy(notify = enabled) }
                    }
                }
                io.sunaro.app.ui.onboarding.ModelOption(vm, access)
                if (access.initiativeLevel == null || access.notify != (access.initiativeLevel > 0))
                    Text(stringResource(R.string.nim_custom_level), style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(SunaroSpace.md))
                SettingsCompanionHeader(form) { onSelect(SettingsDestination.AVATAR) }
            } else if (rows.isNotEmpty()) {
                SettingsMatchCount(rows.size)
            }
            for (group in SettingsGroup.entries) {
                val entries = rows.filter { it.group == group }
                if (entries.isEmpty()) continue
                if (!searching || entries.size < rows.size) {
                    Text(
                        stringResource(group.label),
                        Modifier.padding(start = SunaroSpace.xs, top = SunaroSpace.xl, bottom = SunaroSpace.sm)
                            .semantics { heading() },
                        style = MaterialTheme.typography.labelLarge,
                        color = lensSecondary()
                    )
                } else Spacer(Modifier.height(SunaroSpace.sm))
                Column(
                    Modifier.fillMaxWidth().clip(SunaroRadius.Lg).background(visuals.materials.card)
                        .padding(vertical = SunaroSpace.xs)
                ) {
                    for (item in entries) {
                        val value = when (item) {
                            SettingsDestination.AVATAR -> form
                            SettingsDestination.THEME -> preset.name
                            else -> null
                        }
                        val detail = when (item) {
                            SettingsDestination.AVATAR -> stringResource(R.string.settings_pair,
                                stringResource(R.string.persona_title), visuals.companionName)
                            SettingsDestination.THEME -> stringResource(R.string.settings_pair, preset.name, mode)
                            SettingsDestination.SPLASH -> stringResource(R.string.splash_current, style)
                            else -> stringResource(item.summary)
                        }
                        val target = item.targetLabel(terms)
                        val description = if (target != null) {
                            stringResource(R.string.settings_find_control, stringResource(target))
                        } else detail
                        SettingsLink(item, value, description, searching, narrow) { onSelect(item) }
                    }
                }
            }
            if (rows.isEmpty()) SettingsSearchEmpty(onSelect, cancel)
            if (!searching) {
                AuthorLinks(modifier = Modifier.fillMaxWidth(), narrow = narrow) {
                    LicenseNotices(narrow = narrow)
                }
                Text(
                    stringResource(R.string.settings_pair, stringResource(R.string.app_name), BuildConfig.VERSION_NAME),
                    Modifier.align(Alignment.CenterHorizontally).padding(SunaroSpace.xl),
                    style = MaterialTheme.typography.bodySmall, color = lensSecondary()
                )
            }
            Spacer(Modifier.height(SunaroSpace.lg))
        }
    }
}

@Composable
private fun SettingsCompanionHeader(form: String, open: () -> Unit) {
    val visuals = LocalSunaroVisuals.current
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val wash = colors.primary.copy(alpha = if (visuals.isDark) .18f else .21f)
    Row(
        Modifier.fillMaxWidth().pressScale(interaction, .98f).clip(SunaroRadius.Lg)
            .background(visuals.materials.card)
            .background(Brush.linearGradient(0f to wash, .74f to wash.copy(alpha = 0f)))
            .clickable(interaction, indication = null, role = Role.Button, onClick = open)
            .padding(start = SunaroSpace.md, end = SunaroSpace.lg, top = SunaroSpace.lg, bottom = SunaroSpace.lg),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(SunaroSpace.md)
    ) {
        val avatar = Modifier.size(60.dp)
        CompanionAvatar(avatar, miniature = true)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
            Text(visuals.companionName, style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
            Text(
                stringResource(R.string.settings_pair, form, stringResource(R.string.spirit_title)),
                style = MaterialTheme.typography.bodyMedium, color = lensSecondary()
            )
        }
        SunaroIcon(SunaroIcons.ChevronRight, null, tint = colors.onSurface, size = SunaroSpace.lg)
    }
}

@Composable
private fun SettingsLink(
    item: SettingsDestination,
    value: String?,
    detail: String,
    searching: Boolean,
    narrow: Boolean,
    open: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val muted = lensSecondary()
    val stack = value != null && LocalDensity.current.fontScale > 1.4f
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).pressScale(interaction, .98f)
            .clickable(interaction, indication = null, role = Role.Button, onClick = open)
            .semantics { if (!searching) stateDescription = detail }
            .padding(horizontal = if (narrow) SunaroSpace.md else SunaroSpace.lg, vertical = SunaroSpace.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (narrow) SunaroSpace.sm else SunaroSpace.md)
    ) {
        SunaroIcon(item.icon(), null, tint = lensAccent(), size = SunaroSpace.xl)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
            Text(
                stringResource(item.title), style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface
            )
            if (searching || stack) {
                Text(if (searching) detail else value.orEmpty(), style = MaterialTheme.typography.bodyMedium,
                    color = muted)
            }
        }
        if (value != null && !searching && !stack) {
            Text(
                value, Modifier.widthIn(max = 120.dp),
                style = MaterialTheme.typography.bodyMedium, color = muted,
                maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.End
            )
        } else {
            SunaroIcon(SunaroIcons.ChevronRight, null, tint = muted, size = SunaroSpace.lg)
        }
    }
}

private fun SettingsDestination.icon(): ImageVector = when (this) {
    SettingsDestination.AVATAR -> SunaroIcons.Sparkle
    SettingsDestination.THEME -> SunaroIcons.Palette
    SettingsDestination.EFFECTS -> SunaroIcons.Sun
    SettingsDestination.SPLASH -> SunaroIcons.Meet
    SettingsDestination.WALLPAPER -> SunaroIcons.Photo
    SettingsDestination.MODEL -> SunaroIcons.Chat
    SettingsDestination.VOICE -> SunaroIcons.Waveform
    SettingsDestination.MEMORY -> SunaroIcons.Memory
    SettingsDestination.MAIL -> SunaroIcons.Link
    SettingsDestination.DIGEST -> SunaroIcons.Bell
    SettingsDestination.COMFORT -> SunaroIcons.Sun
    SettingsDestination.SYSTEM -> SunaroIcons.Settings
    SettingsDestination.WORLD -> SunaroIcons.Home
    SettingsDestination.STATUS -> SunaroIcons.Device
    SettingsDestination.ADVANCED -> SunaroIcons.Link
}
