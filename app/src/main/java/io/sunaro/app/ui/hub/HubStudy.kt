// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.hub

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.sunaro.app.R
import io.sunaro.app.core.hub.*
import io.sunaro.app.ui.theme.SunaroSpace
import kotlinx.coroutines.launch

@Composable
internal fun HubStudy(state: HubView, hub: MobileHub) {
    val scope = rememberCoroutineScope()
    val enabled = state.config.allows(Scene.LEARNING)
    Group {
        Section(stringResource(if (enabled) R.string.hub_learn_active else R.string.hub_learn_inactive))
        Small(stringResource(R.string.hub_method))
        Small(stringResource(R.string.hub_standard))
    }
    state.light?.let { sample ->
        Group {
            Section(stringResource(R.string.hub_light_sample, sample.value))
            FeedbackRow(R.string.hub_light_ask) { scope.launch { hub.feedback(sample, it) } }
        }
    }
    listOf(state.config.reading, state.config.priority).forEach { study ->
        key(study.decision, study.round) { StudyCard(study, hub, state.config.eligible(study.decision)) }
    }
}

@Composable
private fun StudyCard(study: Study, hub: MobileHub, enabled: Boolean) {
    val scope = rememberCoroutineScope()
    val review = remember(study) { study.review() }
    var ask by remember { mutableStateOf<Review?>(null) }
    var failed by remember { mutableStateOf(false) }
    val current = policyText(study.decision, study.current)
    val proposed = review?.let { policyText(study.decision, it.proposed) }
    val title = stringResource(if (study.decision == Decision.READING) R.string.hub_reading else R.string.hub_priority)
    val evidence = review?.let {
        stringResource(R.string.hub_metrics, it.before.extra, it.after.extra, it.before.missed, it.after.missed,
            it.incumbentProposal.total, it.after.total)
    }
    Group {
        Section(title)
        Text(current)
        if (!enabled) {
            Small(stringResource(if (study.decision == Decision.READING) R.string.hub_reading_depends else
                R.string.hub_priority_depends))
        }
        if (failed) Small(stringResource(R.string.hub_retry))
        if (review?.passed == true && proposed != null && evidence != null) {
            Text(stringResource(R.string.hub_proposed, proposed))
            Small(evidence)
            if (enabled) Primary(R.string.hub_review) { ask = Review.APPROVE }
            TextButton(onClick = { scope.launch { failed = !hub.review(study.decision, study.round, Review.REJECT) } }) {
                Text(stringResource(R.string.hub_reject))
            }
        } else {
            if (study.lastFailed) Small(stringResource(R.string.hub_not_better))
            LinearProgressIndicator(progress = { study.labels.size.toFloat() / Study.TOTAL }, modifier = Modifier.fillMaxWidth())
            Small(stringResource(R.string.hub_progress, study.labels.size, Study.TOTAL))
        }
        study.previous?.let {
            Small(stringResource(R.string.hub_previous, policyText(study.decision, it)))
            OutlinedButton(onClick = { ask = Review.ROLLBACK }) { Text(stringResource(R.string.hub_rollback)) }
        }
        if (study.labels.isNotEmpty() || study.previous != null || study.current != Policy(study.decision.initial)) {
            TextButton(onClick = { ask = Review.RESET }) { Text(stringResource(R.string.hub_reset)) }
        }
    }
    ask?.let { action ->
        val label = when (action) {
            Review.APPROVE -> R.string.hub_approve
            Review.ROLLBACK -> R.string.hub_rollback
            else -> R.string.hub_reset
        }
        val detail = when (action) {
            Review.APPROVE -> stringResource(R.string.hub_review_text, current, proposed.orEmpty(), evidence.orEmpty())
            Review.ROLLBACK -> stringResource(R.string.hub_revert_text,
                policyText(study.decision, study.previous ?: study.current))
            else -> stringResource(R.string.hub_reset_text)
        }
        Confirm(title, detail, label, { ask = null }) {
            ask = null
            scope.launch { failed = !hub.review(study.decision, study.round, action) }
        }
    }
}

@Composable
private fun policyText(decision: Decision, policy: Policy): String {
    val name = when (policy.search) {
        Search.NEIGHBORS -> R.string.hub_step
        Search.FULL_RANGE -> R.string.hub_range
        Search.RECENT -> R.string.hub_recent
    }
    return stringResource(if (decision == Decision.READING) R.string.hub_light_rule else R.string.hub_score_rule,
        policy.threshold, stringResource(name))
}

@Composable
internal fun FeedbackRow(label: Int, select: (Boolean) -> Unit) {
    Small(stringResource(label))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
        OutlinedButton(onClick = { select(true) }, Modifier.weight(1f)) { Text(stringResource(R.string.hub_yes)) }
        OutlinedButton(onClick = { select(false) }, Modifier.weight(1f)) { Text(stringResource(R.string.hub_no)) }
    }
}
