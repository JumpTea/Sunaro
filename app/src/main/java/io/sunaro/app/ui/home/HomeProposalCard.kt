// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.core.evolution.PatchOp
import io.sunaro.app.core.evolution.RuleProposal
import io.sunaro.app.core.evolution.TunerState
import io.sunaro.app.core.reflex.ReflexRule
import io.sunaro.app.ui.components.cardSurface
import io.sunaro.app.ui.panels.PillButton
import io.sunaro.app.ui.panels.RuleChangeReview
import io.sunaro.app.ui.theme.SunaroIcon
import io.sunaro.app.ui.theme.SunaroIcons
import io.sunaro.app.ui.theme.SunaroRadius
import io.sunaro.app.ui.theme.SunaroSpace
import io.sunaro.app.ui.theme.LocalSunaroVisuals

@Composable
fun HomeProposalCard(
    proposal: RuleProposal,
    rules: List<ReflexRule>,
    tuner: TunerState,
    onApprove: () -> Unit,
    onReject: () -> Unit,
    modifier: Modifier = Modifier
) {
    val visuals = LocalSunaroVisuals.current
    val windowHeight = LocalWindowInfo.current.containerSize.height
    val compact = with(LocalDensity.current) { windowHeight.toDp() < 420.dp * fontScale }
    var review by remember(proposal) { mutableStateOf(false) }
    if (review) RuleChangeReview(proposal, rules, tuner, { review = false }) {
        review = false
        onApprove()
    }
    val patchSummary = proposal.patches.firstOrNull()?.let { p ->
        val operation = when (p.op) {
            PatchOp.ADD -> R.string.rule_new
            PatchOp.MODIFY -> R.string.rule_modify
            PatchOp.DORMANT -> R.string.rule_pause
            PatchOp.WAKE -> R.string.rule_wake
        }
        val target = when (p.op) {
            PatchOp.ADD, PatchOp.MODIFY -> p.rule
            else -> rules.firstOrNull { it.id == p.ruleId }
        }
        val first = stringResource(operation, target?.title ?: p.ruleId)
        if (proposal.patches.size > 1) stringResource(
            R.string.home_proposal_changes, proposal.patches.size, first
        ) else first
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = SunaroSpace.gutter, vertical = 6.dp)
            .cardSurface(SunaroRadius.Lg)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            SunaroIcon(
                icon = SunaroIcons.Sparkle,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                size = 14.dp
            )
            Text(
                text = stringResource(R.string.home_proposal_badge),
                style = MaterialTheme.typography.labelMedium,
                color = visuals.muted
            )
        }
        // The scrollable review retains the full title, rationale and every proposed change.
        Text(
            text = proposal.title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = if (compact) 1 else 2,
            overflow = TextOverflow.Ellipsis
        )
        if (!compact) Text(
            text = proposal.rationale,
            style = MaterialTheme.typography.bodySmall,
            color = visuals.muted,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        if (!patchSummary.isNullOrBlank()) {
            Text(
                text = patchSummary,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)
        ) {
            PillButton(
                text = stringResource(R.string.rule_review),
                emphasized = true,
                onClick = { review = true },
                modifier = Modifier.weight(1f)
            )
            PillButton(
                text = stringResource(R.string.home_proposal_ignore),
                onClick = onReject,
                modifier = Modifier.weight(1f)
            )
        }
    }
}
