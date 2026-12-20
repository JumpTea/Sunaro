// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.ui.panels.HairlineDivider
import io.sunaro.app.ui.panels.PillButton
import io.sunaro.app.ui.panels.PreferenceGroup
import io.sunaro.app.ui.panels.PreferenceIcons
import io.sunaro.app.ui.panels.PreferenceToggle
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.shell.clearAllMemory
import io.sunaro.app.ui.shell.removeMemoryFact
import io.sunaro.app.ui.shell.removeMemoryRoutine
import io.sunaro.app.ui.shell.removeMemoryTrait
import io.sunaro.app.ui.shell.setDreamingEnabled
import io.sunaro.app.ui.shell.setMemoryDeferral
import io.sunaro.app.core.DeferralPermission
import io.sunaro.app.ui.shell.triggerDreamNow
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import io.sunaro.app.ui.theme.SunaroIcon
import io.sunaro.app.ui.theme.SunaroIcons
import io.sunaro.app.ui.theme.SunaroSpace
import io.sunaro.app.ui.theme.rememberActionHaptic
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun MemoryDreamSection(vm: SunaroViewModel) {
    val visuals = LocalSunaroVisuals.current
    val settings by vm.settings.collectAsStateWithLifecycle()
    val profile by vm.memoryProfile.collectAsStateWithLifecycle()
    val dreaming by vm.dreaming.collectAsStateWithLifecycle()
    var showClearConfirm by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(SunaroSpace.md)) {
        Text(stringResource(R.string.preference_memory_title), Modifier.semantics { heading() },
            style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurface)
        io.sunaro.app.ui.onboarding.MemoryOptions(vm)
        var media by remember { mutableStateOf(false) }
        PillButton(stringResource(R.string.history_open), { media = true }, Modifier.fillMaxWidth())
        if (media) io.sunaro.app.ui.vision.LiveHistory(vm, close = { media = false })
        io.sunaro.app.ui.onboarding.CloudOptions(vm)

        PreferenceGroup(stringResource(R.string.preference_memory_schedule)) {
            PreferenceToggle(
                icon = PreferenceIcons.Moon,
                label = stringResource(R.string.toggle_dreaming_enabled),
                subtitle = stringResource(R.string.toggle_dreaming_subtitle),
                checked = settings.dreamingEnabled,
                onCheckedChange = vm::setDreamingEnabled
            )
            PreferenceToggle(
                icon = SunaroIcons.Device,
                label = stringResource(R.string.preference_memory_defer),
                subtitle = stringResource(R.string.preference_memory_defer_hint),
                checked = settings.memoryDeferral == DeferralPermission.ALLOWED,
                onCheckedChange = vm::setMemoryDeferral
            )
        }

        io.sunaro.app.ui.onboarding.MemoryEditor(vm, null)
        val lastDream = profile.dreamLog.lastOrNull()
        val statusText = if (lastDream != null) {
            val timeStr = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(lastDream.timestamp))
            val modeLabel = stringResource(if (lastDream.mode.equals("CLOUD", ignoreCase = true))
                R.string.preference_memory_remote else R.string.preference_memory_local)
            stringResource(R.string.label_last_dream_fmt, timeStr, modeLabel, lastDream.summary)
        } else {
            stringResource(R.string.label_dream_never)
        }
        Text(
            text = statusText,
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
            color = visuals.muted
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PillButton(
                text = if (dreaming) stringResource(R.string.action_dream_running) else stringResource(R.string.action_dream_now),
                emphasized = true,
                enabled = !dreaming,
                onClick = vm::triggerDreamNow,
                modifier = Modifier.weight(1f)
            )
            PillButton(
                text = stringResource(R.string.action_clear_memory),
                onClick = { showClearConfirm = true }
            )
        }

        if (profile.facts.isNotEmpty() || profile.traits.isNotEmpty() || profile.routines.isNotEmpty()) {
            HairlineDivider()
            if (profile.facts.isNotEmpty() || profile.traits.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.label_long_term_memories, profile.facts.size + profile.traits.size),
                    style = MaterialTheme.typography.labelSmall,
                    color = visuals.muted
                )

                profile.facts.forEach { fact ->
                    androidx.compose.runtime.key(fact.id) { io.sunaro.app.ui.onboarding.MemoryEditor(vm, fact) }
                    MemoryChipRow(
                        category = fact.category,
                        text = fact.summary,
                        onForget = { vm.removeMemoryFact(fact.id) }
                    )
                }

                profile.traits.entries.forEach { (key, trait) ->
                    MemoryChipRow(
                        category = "偏好",
                        text = "${trait.value} (${(trait.confidence * 100).toInt()}%)",
                        onForget = { vm.removeMemoryTrait(key) }
                    )
                }
            }

            if (profile.routines.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.label_memory_routines, profile.routines.size),
                    style = MaterialTheme.typography.labelSmall,
                    color = visuals.muted
                )
                profile.routines.forEach { routine ->
                    MemoryChipRow(
                        category = routine.windowHint.ifBlank { "节律" },
                        text = "${routine.label} (${(routine.confidence * 100).toInt()}%)",
                        onForget = { vm.removeMemoryRoutine(routine.label) }
                    )
                }
            }
        }
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            containerColor = MaterialTheme.colorScheme.surface,
            title = { Text(stringResource(R.string.dialog_clear_memory_title)) },
            text = { Text(stringResource(R.string.dialog_clear_memory_desc)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.clearAllMemory()
                        showClearConfirm = false
                    }
                ) {
                    Text(stringResource(R.string.action_confirm), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

@Composable
private fun MemoryChipRow(
    category: String,
    text: String,
    onForget: () -> Unit
) {
    val visuals = LocalSunaroVisuals.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(visuals.shapes.card)
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
            .padding(horizontal = 12.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = localizeMemoryCategory(category),
                style = MaterialTheme.typography.labelSmall,
                color = visuals.telemetry
            )
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
        val tap = rememberActionHaptic()
        IconButton(onClick = { tap(); onForget() }) {
            SunaroIcon(SunaroIcons.Close, stringResource(R.string.nim_memory_forget), tint = visuals.telemetry)
        }
    }
}

private fun localizeMemoryCategory(category: String): String = when (category.trim().lowercase(Locale.ROOT)) {
    "preference" -> "偏好"
    "habit" -> "习惯"
    "goal" -> "目标"
    "context" -> "背景"
    else -> category
}
