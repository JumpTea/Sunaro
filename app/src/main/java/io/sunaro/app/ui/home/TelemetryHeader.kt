// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.letters.activities
import io.sunaro.app.core.letters.TaskPhase
import io.sunaro.app.core.letters.ThoughtStage
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.shell.*
import io.sunaro.app.ui.theme.*
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Composable
internal fun TelemetryHeader(
    vm: SunaroViewModel,
    onOpenDrawer: () -> Unit,
    onOpenModels: () -> Unit,
    voiceControls: (@Composable () -> Unit)? = null
) {
    val pad = Modifier.fillMaxWidth().padding(horizontal = ChatHeader.current().homeGutter, vertical = 6.dp)
    if (voiceControls != null) {
        Row(pad.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.fusion_chat), Modifier.weight(1f).padding(start = 8.dp),
                style = MaterialTheme.typography.titleMedium, maxLines = 1)
            voiceControls()
        }
    } else {
        HomeModelPill(vm, onOpenModels) { label, open ->
            ConversationHeader(vm, MainTab.HOME, onOpenDrawer, open, pad, label)
        }
    }
}

@Composable
internal fun ConversationHeader(
    vm: SunaroViewModel,
    current: MainTab,
    onOpenDrawer: () -> Unit,
    selectedAction: () -> Unit,
    modifier: Modifier = Modifier,
    model: String? = null
) {
    val navigation = LocalNavigation.current
    val tap = rememberActionHaptic()
    val materials = LocalSunaroVisuals.current.materials
    val colors = MaterialTheme.colorScheme
    val activity by remember(vm) {
        vm.core.letters.state.map { box ->
            val working = !box.paused && (box.tasks.any { it.phase == TaskPhase.RUNNING } ||
                box.thoughts.any { it.stage == ThoughtStage.CONSIDERING })
            box.activities(true).size to working
        }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = 0 to false)
    val (approvals, working) = activity
    val options = stringResource(if (current == MainTab.HOME) R.string.fusion_chat_action else R.string.fusion_nim_menu)
    val chatOptions = if (model == null) options else stringResource(R.string.fusion_attention_pair, model, options)
    var orb by remember { mutableStateOf(false) }
    if (orb) SunaroSheet(stringResource(R.string.fusion_orb), { orb = false }) {
        io.sunaro.app.ui.settings.DynamicIslandAndOrbSettings(vm)
    }
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton({ tap(); onOpenDrawer() }, Modifier.size(ChatHeader.action)) {
            SunaroIcon(SunaroIcons.Menu, stringResource(R.string.cd_open_drawer), size = 25.dp, tint = colors.onSurface)
        }
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            Row(Modifier.widthIn(max = 180.dp).fillMaxWidth().lensSurface(SunaroRadius.Pill)
                .selectableGroup().padding(4.dp)) {
                for (role in listOf(MainTab.HOME, MainTab.NIM)) {
                    val active = role == current
                    val chat = role == MainTab.HOME
                    val label = stringResource(if (chat) R.string.fusion_chat else R.string.fusion_nim)
                    val dot = navigation?.dotFor(role) == true
                    val notice = when {
                        chat && dot -> stringResource(R.string.fusion_chat_reply)
                        !chat && approvals > 0 && dot -> stringResource(R.string.fusion_attention_pair,
                            stringResource(R.string.fusion_nim_notice), stringResource(R.string.fusion_approvals_count, approvals))
                        !chat && approvals > 0 -> stringResource(R.string.fusion_approvals_count, approvals)
                        dot -> stringResource(R.string.fusion_nim_notice)
                        !chat && working -> stringResource(R.string.fusion_nim_active)
                        else -> null
                    }
                    val fill by animateColorAsState(if (active) materials.card else materials.card.copy(alpha = 0f),
                        SunaroMotion.fast(), label = "role")
                    Box(Modifier.weight(1f).heightIn(min = 48.dp)
                        .then(if (active) Modifier.shadow(3.dp, CircleShape, clip = false,
                            ambientColor = materials.shadow, spotColor = materials.shadow) else Modifier)
                        .clip(CircleShape).background(fill)
                        .semantics {
                            selected = active
                            if (notice != null) stateDescription = notice
                        }
                        .clickable(role = Role.Tab, onClickLabel = if (active) {
                            if (chat) chatOptions else options
                        } else label) {
                            tap()
                            if (navigation != null) navigation.tapRole(role, selectedAction)
                            else if (active) selectedAction()
                        }, contentAlignment = Alignment.Center) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(label, Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (active) materials.ink else lensSecondary())
                            if (active) SunaroIcon(SunaroIcons.ChevronDown, null, size = 14.dp, tint = materials.ink)
                        }
                        if (notice != null) {
                            val tint = if (!chat && !dot && approvals == 0) lensAccent() else colors.error
                            Box(Modifier.align(Alignment.TopEnd).padding(top = 7.dp, end = 8.dp)
                                .size(7.dp).background(tint, CircleShape))
                        }
                    }
                }
            }
        }
        IconButton({ tap(); orb = true }, Modifier.size(ChatHeader.action)) {
            val label = stringResource(R.string.fusion_orb)
            val color = lensSecondary()
            Canvas(Modifier.size(24.dp).semantics { contentDescription = label }) {
                drawArc(color, 25f, 281f, false, Offset(3.dp.toPx(), 3.dp.toPx()), size * .75f,
                    style = Stroke(1.9.dp.toPx(), cap = StrokeCap.Round))
                drawCircle(color, 3.dp.toPx(), Offset(size.width * .79f, size.height * .39f))
            }
        }
    }
}
