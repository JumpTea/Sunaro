// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.panels

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import io.sunaro.app.ui.shell.adjustComfortThreshold
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.bus.Topics
import io.sunaro.app.core.evolution.ProposalStatus
import io.sunaro.app.core.reflex.CompareOp
import io.sunaro.app.core.reflex.ReflexRule
import io.sunaro.app.core.reflex.RuleState
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.shell.resetTunedParam
import io.sunaro.app.ui.shell.setAutomaticAdjustment
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EvolutionSection(vm: SunaroViewModel) {
    val book by vm.ruleBook.collectAsStateWithLifecycle()
    val tunerState by vm.tunerState.collectAsStateWithLifecycle()
    val synthesizing by vm.synthesizing.collectAsStateWithLifecycle()
    val visuals = LocalSunaroVisuals.current
    val cardShape = visuals.shapes.card

    val pending = book.proposals.filter { it.status == ProposalStatus.PENDING }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionTitle(stringResource(R.string.section_evolution))

        ToggleRow(
            stringResource(R.string.rule_tune_title), tunerState.automaticAdjustment, vm::setAutomaticAdjustment,
            subtitle = stringResource(R.string.rule_tune_help)
        )

        PillButton(
            text = if (synthesizing) "正在生成提案…" else stringResource(R.string.action_synthesize_rule),
            emphasized = true,
            enabled = !synthesizing,
            onClick = vm::synthesizeRule,
            modifier = Modifier.fillMaxWidth()
        )

        Text(
            text = stringResource(R.string.label_pending_proposals),
            style = MaterialTheme.typography.labelSmall,
            color = visuals.muted
        )

        if (pending.isEmpty()) {
            Text(
                text = stringResource(R.string.label_no_proposals),
                style = MaterialTheme.typography.bodyMedium,
                color = visuals.muted
            )
        } else {
            pending.forEach { prop ->
                var review by remember(prop) { mutableStateOf(false) }
                if (review) RuleChangeReview(prop, book.rules, tunerState, { review = false }) {
                    review = false
                    vm.approveProposal(prop.id)
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(cardShape)
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                        .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f), cardShape)
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = prop.title,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = prop.rationale,
                        style = MaterialTheme.typography.bodyMedium,
                        color = visuals.muted
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PillButton(
                            text = stringResource(R.string.rule_review),
                            emphasized = true,
                            onClick = { review = true },
                            modifier = Modifier.weight(1f)
                        )
                        PillButton(
                            text = stringResource(R.string.action_reject),
                            onClick = { vm.rejectProposal(prop.id) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        if (tunerState.overrides.isNotEmpty()) {
            Text(
                text = stringResource(R.string.label_override_count_fmt, tunerState.overrides.size),
                style = MaterialTheme.typography.labelSmall,
                color = visuals.telemetry
            )
        }

        Text(
            text = stringResource(R.string.label_active_rules,
                book.rules.count { it.state == RuleState.ACTIVE }, book.rules.size),
            style = MaterialTheme.typography.labelSmall,
            color = visuals.muted
        )
        book.rules.forEach { rule ->
            val tuned = rule.condition.tunedParam?.let { tunerState.params[it] }
            val comfort = rule.id == "sensor.dark.comfort" && rule.condition.key == "lux" &&
                rule.condition.op == CompareOp.LT && tuned?.key == "sensor.dark_lux"
            val liveThreshold = tuned?.value ?: rule.condition.threshold
            val formattedThreshold = formatThreshold(liveThreshold)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(cardShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = rule.title,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = formatRuleConditionHuman(rule, formattedThreshold),
                        style = MaterialTheme.typography.labelSmall,
                        color = visuals.muted
                    )
                    if (!comfort && tuned != null && tuned.samples > 0) {
                        Text(
                            text = stringResource(R.string.label_tuned_live_fmt, formattedThreshold, tuned.samples),
                            style = MaterialTheme.typography.labelSmall,
                            color = visuals.telemetry
                        )
                    }
                }
                if (!comfort && tuned != null && tuned.samples > 0) {
                    PillButton(
                        text = stringResource(R.string.action_reset_param),
                        onClick = { vm.resetTunedParam(tuned.key) }
                    )
                }
                PillButton(
                    text = if (rule.state == RuleState.ACTIVE) {
                        stringResource(R.string.rule_active)
                    } else {
                        stringResource(R.string.rule_dormant)
                    },
                    emphasized = rule.state == RuleState.ACTIVE,
                    haptic = true,
                    onClick = { vm.toggleRule(rule.id, rule.state) }
                )
            }
            if (comfort) {
                Text(stringResource(R.string.comfort_threshold_help, safeInt(tuned.step), safeInt(tuned.defaultValue)),
                    style = MaterialTheme.typography.bodySmall, color = visuals.muted)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    PillButton(stringResource(R.string.comfort_earlier), haptic = true,
                        onClick = { vm.adjustComfortThreshold(tuned.key, true) }, enabled = tuned.value < tuned.max)
                    PillButton(stringResource(R.string.comfort_later), haptic = true,
                        onClick = { vm.adjustComfortThreshold(tuned.key, false) }, enabled = tuned.value > tuned.min)
                    PillButton(stringResource(R.string.comfort_restore),
                        onClick = { vm.resetTunedParam(tuned.key) },
                        enabled = tuned.samples > 0 || tuned.value != tuned.defaultValue)
                }
            }
        }

        Text(
            text = stringResource(R.string.label_snapshots, book.version),
            style = MaterialTheme.typography.labelSmall,
            color = visuals.muted
        )
        Text(stringResource(R.string.rule_history_help),
            style = MaterialTheme.typography.bodySmall, color = visuals.muted)
        book.snapshots.asReversed().distinctBy { it.version }.filter { it.version != book.version }.take(4).forEach { snap ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(cardShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.rule_history_version, snap.version,
                            snap.rules.count { it.state == RuleState.ACTIVE }, snap.rules.size),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = snap.rules.filter { it.state == RuleState.ACTIVE }.joinToString("、") { it.title }
                            .ifBlank { stringResource(R.string.rule_history_paused) },
                        style = MaterialTheme.typography.labelSmall,
                        color = visuals.muted
                    )
                }
                PillButton(
                    text = stringResource(R.string.action_rollback),
                    onClick = { vm.rollbackRules(snap.version) }
                )
            }
        }
    }
}

private fun formatRuleConditionHuman(rule: ReflexRule, formattedThreshold: String): String {
    val cond = rule.condition
    return when (rule.topic) {
        Topics.HW_BATTERY -> when (cond.key) {
            "level" -> when (cond.op) {
                CompareOp.LT, CompareOp.LE -> "电量低于 ${formattedThreshold}%"
                CompareOp.GT, CompareOp.GE -> "电量高于 ${formattedThreshold}%"
                CompareOp.EQ -> "电量等于 ${formattedThreshold}%"
            }
            "tempC" -> when (cond.op) {
                CompareOp.GT, CompareOp.GE -> "机身温度高于 ${formattedThreshold}°C"
                CompareOp.LT, CompareOp.LE -> "机身温度低于 ${formattedThreshold}°C"
                CompareOp.EQ -> "机身温度等于 ${formattedThreshold}°C"
            }
            else -> "电池 ${cond.key} ${opSymbol(cond.op)} $formattedThreshold"
        }
        Topics.HW_SENSOR -> when (cond.key) {
            "lux" -> when (cond.op) {
                CompareOp.LT, CompareOp.LE -> "环境光暗于 ${formattedThreshold} lx"
                CompareOp.GT, CompareOp.GE -> "环境光亮于 ${formattedThreshold} lx"
                CompareOp.EQ -> "环境光等于 ${formattedThreshold} lx"
            }
            "faceDown" -> "检测到扣屏静音姿态"
            else -> "环境传感 ${cond.key} ${opSymbol(cond.op)} $formattedThreshold"
        }
        Topics.HW_AUDIO_ROUTE -> when {
            !cond.threshold.isFinite() -> "蓝牙音频状态未知"
            cond.threshold < 0.5 -> "蓝牙音频断开"
            else -> "蓝牙音频已连接"
        }
        Topics.WORLD_NFC_TAG -> "轻触 NFC 场景贴纸"
        else -> "${cond.key} ${opSymbol(cond.op)} $formattedThreshold"
    }
}

private fun formatThreshold(value: Double): String = when {
    !value.isFinite() -> "—"
    value % 1.0 == 0.0 && value >= Int.MIN_VALUE.toDouble() && value <= Int.MAX_VALUE.toDouble() ->
        value.toInt().toString()
    else -> String.format(Locale.US, "%.1f", value)
}

private fun safeInt(value: Double): Int =
    if (value.isFinite()) value.coerceIn(Int.MIN_VALUE.toDouble(), Int.MAX_VALUE.toDouble()).roundToInt() else 0

private fun opSymbol(op: CompareOp): String = when (op) {
    CompareOp.LT -> "<"
    CompareOp.LE -> "≤"
    CompareOp.GT -> ">"
    CompareOp.GE -> "≥"
    CompareOp.EQ -> "="
}
