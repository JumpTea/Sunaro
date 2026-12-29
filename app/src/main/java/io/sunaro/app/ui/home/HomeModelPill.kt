// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.brain.*
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.shell.setReasoningEffort
import io.sunaro.app.ui.theme.*

internal val ReasoningEffort.titleId get() = when (this) {
    ReasoningEffort.DEFAULT -> R.string.ui_effort_default
    ReasoningEffort.OFF -> R.string.ui_effort_off
    ReasoningEffort.LOW -> R.string.ui_effort_low
    ReasoningEffort.MEDIUM -> R.string.ui_effort_medium
    ReasoningEffort.HIGH -> R.string.ui_effort_high
}

private val ReasoningEffort.hintId get() = when (this) {
    ReasoningEffort.DEFAULT -> R.string.ui_effort_default_hint
    ReasoningEffort.OFF -> R.string.ui_effort_off_hint
    ReasoningEffort.LOW -> R.string.ui_effort_low_hint
    ReasoningEffort.MEDIUM -> R.string.ui_effort_medium_hint
    ReasoningEffort.HIGH -> R.string.ui_effort_high_hint
}

@Composable
internal fun HomeModelPill(vm: SunaroViewModel, compact: Boolean) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val book by vm.core.nativeProfiles.book.collectAsStateWithLifecycle()
    val signedIn by vm.core.deepSeekChat.signedIn.collectAsStateWithLifecycle()
    val mode by vm.brainMode.collectAsStateWithLifecycle()
    val custom by vm.core.aiName.name.collectAsStateWithLifecycle()
    val visuals = LocalSunaroVisuals.current
    val brain = settings.brain
    val native = book?.selected.takeIf { settings.persona == HomePersona.NATIVE }
    val account = signedIn && !settings.preferHomeApi && native == null
    val configured = mode == BrainMode.CLOUD && brain.model.isNotBlank()
    val apiModel = brain.model.substringAfterLast('/').ifBlank { brain.model }
    val apiTitle = custom.ifBlank { apiModel }
    val name = when {
        native != null -> native.name
        account -> "DeepSeek"
        configured -> apiModel
        else -> visuals.defaultAi.label
    }
    val effort = native?.config?.reasoningEffort ?: brain.reasoningEffort
    val badge = if (effort == ReasoningEffort.DEFAULT) "" else stringResource(effort.titleId)
    val label = stringResource(R.string.ui_model_switch, "$name $badge".trim())
    var open by remember(settings.persona, brain.endpoint) { mutableStateOf(false) }
    val tap = rememberActionHaptic()
    Box {
        Row(Modifier.lensSurface(SunaroRadius.Pill)
            .clickable(role = Role.Button) { tap(); open = true }
            .semantics { contentDescription = label }
            .padding(horizontal = if (compact) 6.dp else 12.dp).height(48.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (!compact && visuals.persona.isolated) PersonalPortrait(visuals.persona, Modifier.size(26.dp))
            if (compact && badge.isNotEmpty()) {
                Column(Modifier.weight(1f, fill = false), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(name, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(badge, color = lensSecondary(), style = MaterialTheme.typography.labelSmall, maxLines = 1)
                }
            } else {
                Text(name, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleSmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (badge.isNotEmpty()) Text(badge, style = MaterialTheme.typography.labelSmall,
                    color = lensSecondary(), maxLines = 1)
            }
            SunaroIcon(SunaroIcons.ChevronDown, null, Modifier.rotate(if (open) 180f else 0f),
                tint = lensSecondary(), size = 16.dp)
        }
        if (!open) return@Box
        val models by produceState(emptyList<String>(), brain.endpoint, mode) {
            value = vm.core.brain.availableModels()
        }
        var levels by remember { mutableStateOf(false) }
        val scroll = rememberScrollState()
        LaunchedEffect(levels, scroll.maxValue) {
            if (levels && scroll.maxValue != Int.MAX_VALUE) scroll.scrollTo(scroll.maxValue)
        }
        fun select(model: String?, profile: String? = null) {
            tap()
            open = false
            vm.switchHomeModel(brain, model, profile)
        }
        DropdownMenu(true, { open = false }, Modifier.width(288.dp), scrollState = scroll,
            shape = SunaroRadius.Lg, containerColor = visuals.materials.card, tonalElevation = 0.dp) {
            Column(Modifier.heightIn(max = 336.dp).verticalScroll(rememberScrollState())) {
                if (signedIn) Choice("DeepSeek", stringResource(R.string.ui_model_account) + " · " + VisionTarget.FLASH,
                    account) { select(null) }
                if (configured) Choice(apiTitle, if (apiTitle == brain.model) stringResource(R.string.ui_model_api)
                    else brain.model, !account && native == null) { select(brain.model) }
                if (!signedIn && !configured) Choice(visuals.defaultAi.label, stringResource(R.string.ui_model_local),
                    native == null) { select("") }
                for (profile in book?.items.orEmpty()) {
                    Choice(profile.name, profile.config.model, profile.id == native?.id) { select(null, profile.id) }
                }
                for (model in models) {
                    if (model != brain.model) Choice(model.substringAfterLast('/').ifBlank { model }, model.takeIf { '/' in it },
                        false) { select(model) }
                }
            }
            HorizontalDivider(thickness = .5.dp, color = visuals.materials.hairline)
            Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { levels = !levels }
                .heightIn(min = 48.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.ui_model_level), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                SunaroIcon(SunaroIcons.ChevronDown, null, Modifier.rotate(if (levels) 180f else 0f), size = 16.dp)
            }
            if (levels) for (option in ReasoningEffort.entries) {
                Choice(stringResource(option.titleId), stringResource(option.hintId), option == effort) {
                    tap()
                    vm.setReasoningEffort(option)
                    open = false
                }
            }
        }
    }
}

@Composable
private fun Choice(title: String, subtitle: String?, selected: Boolean, onClick: () -> Unit) {
    val m = LocalSunaroVisuals.current.materials
    Row(Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton, onClick = onClick)
        .heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = m.ink,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (selected) SunaroIcon(SunaroIcons.Check, null, tint = m.ink, size = 18.dp)
    }
}
