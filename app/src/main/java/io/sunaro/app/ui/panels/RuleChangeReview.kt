// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.panels

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.sunaro.app.R
import io.sunaro.app.core.evolution.PatchOp
import io.sunaro.app.core.evolution.RuleProposal
import io.sunaro.app.core.evolution.TunerState
import io.sunaro.app.core.reflex.CompareOp
import io.sunaro.app.core.reflex.ReflexRule
import io.sunaro.app.core.reflex.RuleState
import io.sunaro.app.ui.theme.SunaroSpace
import io.sunaro.app.ui.theme.rememberActionHaptic

@Composable
internal fun RuleChangeReview(
    proposal: RuleProposal, rules: List<ReflexRule>, tuner: TunerState, dismiss: () -> Unit, confirm: () -> Unit
) {
    val tap = rememberActionHaptic()
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.rule_review)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
                Text(proposal.title, style = MaterialTheme.typography.titleMedium)
                Text(proposal.rationale)
                for (patch in proposal.patches) {
                    val rule = when (patch.op) {
                        PatchOp.ADD, PatchOp.MODIFY -> patch.rule
                        else -> rules.firstOrNull { it.id == patch.ruleId }
                    }
                    HorizontalDivider()
                    val operation = when (patch.op) {
                        PatchOp.ADD -> R.string.rule_new
                        PatchOp.MODIFY -> R.string.rule_modify
                        PatchOp.DORMANT -> R.string.rule_pause
                        PatchOp.WAKE -> R.string.rule_wake
                    }
                    Text(stringResource(operation, sanitizeReviewText(rule?.title ?: patch.ruleId)),
                        style = MaterialTheme.typography.titleSmall)
                    if (rule == null) continue
                    val paused = patch.op == PatchOp.DORMANT ||
                        (patch.op != PatchOp.WAKE && rule.state == RuleState.DORMANT)
                    Text(stringResource(if (paused) R.string.rule_dormant else R.string.rule_active))
                    val condition = rule.condition
                    val threshold = tuner.params[condition.tunedParam]?.value ?: condition.threshold
                    val op = when (condition.op) {
                        CompareOp.LT -> "<"
                        CompareOp.LE -> "≤"
                        CompareOp.GT -> ">"
                        CompareOp.GE -> "≥"
                        CompareOp.EQ -> "="
                    }
                    val label = when (condition.key) {
                        "lux" -> R.string.rule_lux
                        "level" -> R.string.rule_level
                        "tempC" -> R.string.rule_temp
                        "faceDown" -> R.string.rule_flip
                        else -> null
                    }
                    val key = if (label == null) condition.key else stringResource(label)
                    val expression = if (key.isBlank()) rule.topic else "$key $op $threshold"
                    Text(listOf(sanitizeReviewText(expression), condition.requireTag.reviewEntries())
                        .filter(String::isNotEmpty).joinToString(" · "))
                    rule.actions.forEach { action ->
                        val name = when (action.target) {
                            "l1.comfort" -> R.string.rule_comfort
                            "l1.dnd" -> R.string.rule_dnd
                            "l1.volume" -> R.string.rule_volume
                            "l1.notice" -> R.string.rule_notice
                            "l1.media" -> R.string.rule_media
                            "l1.haptics" -> R.string.rule_haptics
                            else -> null
                        }
                        Text(listOf(sanitizeReviewText(if (name == null) action.target else stringResource(name)),
                            sanitizeReviewText(action.verb), action.args.reviewEntries())
                            .filter(String::isNotEmpty).joinToString(" · "))
                    }
                    Text(stringResource(R.string.rule_cooldown,
                        rule.cooldownMs.coerceAtLeast(0L) / 1000.0))
                }
                Text(stringResource(R.string.rule_review_help))
            }
        },
        confirmButton = { TextButton(onClick = confirm) { Text(stringResource(R.string.home_proposal_approve)) } },
        dismissButton = { TextButton({ tap(); dismiss() }) { Text(stringResource(R.string.action_cancel)) } }
    )
}

private fun Map<String, String>.reviewEntries(): String =
    entries.joinToString(" ") { (key, value) ->
        "${sanitizeReviewText(key, 48)}=${sanitizeReviewText(value, 120)}"
    }

private fun sanitizeReviewText(raw: String, max: Int = 160): String {
    val out = StringBuilder(minOf(raw.length, max))
    var index = 0
    while (index < raw.length && out.length < max) {
        val c = raw[index]
        when {
            c == '\n' || c == '\r' || c == '\t' -> {
                out.append(' ')
                index++
            }
            Character.isHighSurrogate(c) && index + 1 < raw.length &&
                Character.isLowSurrogate(raw[index + 1]) -> {
                if (out.length + 2 > max) break
                out.append(c).append(raw[index + 1])
                index += 2
            }
            Character.isSurrogate(c) -> index++
            c.code < 0x20 || c.code == 0x7F || c.code in 0x80..0x9F ||
                c == '\u202A' || c == '\u202B' || c == '\u202C' || c == '\u202D' ||
                c == '\u202E' || c == '\u2066' || c == '\u2067' || c == '\u2068' ||
                c == '\u2069' -> index++
            else -> {
                out.append(c)
                index++
            }
        }
    }
    return out.toString().trim()
}
