// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import io.sunaro.app.uiString
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.letters.LetterAccess
import io.sunaro.app.core.letters.LetterBox
import io.sunaro.app.core.letters.Mailbox
import io.sunaro.app.core.letters.TaskPhase
import io.sunaro.app.core.letters.ThoughtStage
import io.sunaro.app.core.letters.activities
import io.sunaro.app.core.letters.effectiveRoutineTier
import io.sunaro.app.core.notebook.NoteContinuity
import io.sunaro.app.ui.panels.PreferenceDetail
import io.sunaro.app.ui.panels.PreferenceGroup
import io.sunaro.app.ui.panels.PreferenceIcons
import io.sunaro.app.ui.panels.PreferenceToggle
import io.sunaro.app.ui.panels.preferenceAccent
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import io.sunaro.app.ui.theme.SunaroIcon
import io.sunaro.app.ui.theme.SunaroIcons
import io.sunaro.app.ui.theme.SunaroRadius
import io.sunaro.app.ui.theme.SunaroSpace
import io.sunaro.app.ui.theme.rememberActionHaptic

@Composable
internal fun NimLooks(box: LetterBox, access: LetterAccess) {
    val tap = rememberActionHaptic()
    val names = stringArrayResource(R.array.mail_names)
    val materials = LocalSunaroVisuals.current.materials
    val accent = preferenceAccent()
    Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
        for (index in listOf(1, 0, 2)) {
            val name = names.getOrNull(index) ?: continue
            val chosen = access.shape == index
            var greeting by remember(index) { mutableStateOf<Long?>(null) }
            Surface(onClick = {
                tap()
                greeting = android.os.SystemClock.elapsedRealtime()
                if (!chosen) {
                    box.change { it.copy(shape = index) }
                }
            }, modifier = Modifier.weight(1f).semantics { selected = chosen; role = Role.RadioButton },
                shape = SunaroRadius.Lg,
                border = if (chosen) BorderStroke(1.5.dp, accent) else BorderStroke(.5.dp, materials.hairline),
                color = materials.card, contentColor = MaterialTheme.colorScheme.onSurface) {
                Column(Modifier.padding(vertical = SunaroSpace.md), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
                    Jelly(index, Modifier.size(60.dp), chosen, greeting)
                    Text(name, style = MaterialTheme.typography.labelLarge, color = if (chosen) accent else materials.ink)
                }
            }
        }
    }
}

@Composable
internal fun MailOptions(vm: SunaroViewModel) {
    val box = vm.core.letters
    val settings by vm.settings.collectAsStateWithLifecycle()
    val access = settings.letters
    val tap = rememberActionHaptic()
    val account = vm.core.deepSeekChat.signedIn.collectAsStateWithLifecycle().value
    val mode = vm.brainMode.collectAsStateWithLifecycle().value
    val target = remember(settings.brain, account, mode) { box.target() }
    var budget by remember { mutableStateOf(false) }
    PreferenceGroup(stringResource(R.string.preference_nim_title)) {
        PreferenceToggle(SunaroIcons.Chat, stringResource(R.string.mail_local), access.watchesHome, { enabled ->
            box.change { if (enabled) it.copy(since = System.currentTimeMillis()) else it.withoutHome() }
        }, stringResource(if (access.destination.isNotBlank() && !access.independentChat)
            R.string.nim_home_legacy else R.string.mail_scope))
        NimNotificationOption(access.notify) { enabled -> box.change { it.copy(notify = enabled) } }
        PreferenceDetail(PreferenceIcons.Clock, stringResource(R.string.preference_nim_schedule),
            stringResource(R.string.preference_nim_hours))
    }
    PreferenceGroup(stringResource(R.string.preference_nim_model)) {
        if (target == null) {
            PreferenceDetail(PreferenceIcons.Cloud, stringResource(R.string.preference_nim_offline),
                stringResource(R.string.mail_config))
        } else {
            PreferenceToggle(PreferenceIcons.Cloud, stringResource(R.string.mail_cloud),
                target.id == access.destination, { enabled ->
                    box.change {
                        if (enabled && box.target()?.id == target.id)
                            it.allowModel(target.id, System.currentTimeMillis())
                        else it.offline().copy(useConnectedModel = false)
                    }
                }, stringResource(R.string.mail_target, target.label))
            if (access.destination.isNotBlank() && target.id == access.destination) {
                PreferenceToggle(SunaroIcons.Chat, uiString(R.string.ui_letters_header_and_options_continue_regular_home_chat), access.homeHistorySince > 0, { enabled ->
                    box.change { old ->
                        if (old.destination != target.id || old.cloudSince != access.cloudSince || box.target()?.id != target.id) old
                        else old.copy(homeHistorySince = if (enabled) System.currentTimeMillis() else 0L)
                    }
                }, uiString(R.string.ui_letters_header_and_options_search_recent_older_regular_home, target.label))
                val noteSearchOn = NoteContinuity.isCloudRetrievalEnabled(
                    effectiveRoutineTier(access),
                    hasCloudModel = true,
                    explicitOverride = access.noteSearchEnabled
                )
                PreferenceToggle(SunaroIcons.Note, uiString(R.string.ui_letters_header_and_options_search_local_notes_as_needed), noteSearchOn, { enabled ->
                    box.change { old ->
                        if (old.destination != target.id || old.cloudSince != access.cloudSince || box.target()?.id != target.id) old
                        else old.copy(noteSearchEnabled = enabled)
                    }
                }, uiString(R.string.ui_letters_header_and_options_by_default_at_level_2))
                PreferenceToggle(SunaroIcons.Sparkle, stringResource(R.string.nim_thought), access.reflects, { enabled ->
                    box.change { old ->
                        if (old.destination != target.id || old.cloudSince != access.cloudSince) old
                        else old.copy(reflectSince = if (enabled) System.currentTimeMillis() else 0L)
                    }
                }, stringResource(R.string.nim_scope))
            }
        }
    }
    if (access.destination.isNotBlank() && target?.id == access.destination) {
        FilledTonalButton({ budget = true }) {
            Text(if (access.uncapped) stringResource(R.string.task_unlimited_label)
                else stringResource(R.string.mail_limit, access.limit))
        }
        if (budget) BudgetDialog(access, { budget = false }) { limit ->
            tap()
            box.change { old ->
                if (old.cloudSince != access.cloudSince || old.destination != access.destination) old
                else old.copy(limit = limit ?: old.limit, uncapped = limit == null)
            }
            budget = false
        }
    }
}

/** Meta Muse style compact single-row status: 28dp mark + one title/status block with a 48dp hit target. */
@Composable
internal fun RowScope.CompactPartnerHeader(config: LetterAccess, box: Mailbox, busy: Boolean, open: () -> Unit) {
    val pending = box.thoughts.count { it.pending }
    val decisions = remember(box.tasks, box.thoughts) { box.activities(true).size }
    val tap = rememberActionHaptic()
    val thinking = box.tasks.any { it.phase == TaskPhase.RUNNING } ||
        box.thoughts.any { it.stage == ThoughtStage.CONSIDERING }
    val status = when {
        box.paused -> stringResource(R.string.nim_status_paused)
        decisions > 0 -> stringResource(R.string.nim_awaiting_count, stringResource(R.string.nim_status_more), decisions)
        thinking || busy -> stringResource(R.string.nim_status_thinking)
        pending > 0 -> stringResource(R.string.nim_status_active, pending)
        else -> stringResource(R.string.nim_status_idle)
    }
    val density = LocalDensity.current
    val compact = LocalWindowInfo.current.containerSize.width < with(density) { 350.dp.roundToPx() } || density.fontScale >= 1.25f
    val colors = MaterialTheme.colorScheme
    val statusColor = when {
        box.paused || !(thinking || busy || decisions > 0 || pending > 0) -> colors.onSurfaceVariant
        LocalSunaroVisuals.current.isDark -> colors.primary
        else -> lerp(colors.primary, colors.onSurface, .42f)
    }
    Row(
        Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(16.dp))
            .clickable(role = Role.Button, onClickLabel = stringResource(R.string.nim_active)) {
                tap()
                open()
            }
            .padding(horizontal = if (compact) 4.dp else SunaroSpace.sm, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp)
    ) {
        Jelly(config.shape, Modifier.size(28.dp), busy || thinking, interactive = false)
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.nim_name), style = MaterialTheme.typography.titleSmall,
                color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(status, style = MaterialTheme.typography.labelSmall, color = statusColor,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (!compact) {
            SunaroIcon(SunaroIcons.ChevronDown, null, size = 14.dp,
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun BudgetDialog(access: LetterAccess, dismiss: () -> Unit, choose: (Int?) -> Unit) {
    var selected by remember { mutableStateOf(access.limit.takeUnless { access.uncapped }) }
    AlertDialog(onDismissRequest = dismiss, title = { Text(stringResource(R.string.task_budget)) },
        text = {
            Column {
                Text(stringResource(R.string.task_budget_info))
                listOf(3, 8, 16, null).forEach { limit ->
                    Row(Modifier.fillMaxWidth().clickable { selected = limit },
                        verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected == limit, { selected = limit })
                        Text(if (limit == null) stringResource(R.string.task_unlimited)
                            else stringResource(R.string.task_limit, limit))
                    }
                }
            }
        }, confirmButton = {
            TextButton({ choose(selected) }) { Text(stringResource(if (selected == null)
                R.string.task_confirm_unlimited else R.string.setup_confirm)) }
        }, dismissButton = { TextButton(dismiss) { Text(stringResource(R.string.setup_cancel)) } })
}
