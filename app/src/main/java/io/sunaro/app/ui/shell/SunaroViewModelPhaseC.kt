// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.shell

import io.sunaro.app.uiString
import android.app.Application
import androidx.lifecycle.viewModelScope
import io.sunaro.app.R
import io.sunaro.app.core.evolution.Feedback
import io.sunaro.app.core.actuator.ActionCommand
import kotlinx.coroutines.launch

fun SunaroViewModel.setAutomaticAdjustment(enabled: Boolean) {
    saveRuleChange { core.tuner.setAutomaticAdjustment(enabled) }
}

fun SunaroViewModel.resetTunedParam(key: String) {
    saveRuleChange(onSaved = { postBanner(getApplication<Application>().getString(R.string.rule_reset_saved)) }) {
        core.tuner.resetParam(key)
    }
}

fun SunaroViewModel.approveProposalWithFeedback(proposalId: String) {
    saveRuleChange(onSaved = {
        viewModelScope.launch {
            core.actuators.dispatch(ActionCommand("l1.haptics", "tick"))
        }
        postBanner(uiString(R.string.ui_sunaro_view_model_phase_c_rule_approved_snapshot_saved_restore))
    }) { core.ruleBook.approve(proposalId) }
}

fun SunaroViewModel.rejectProposalWithFeedback(proposalId: String) {
    saveRuleChange(onSaved = { postBanner(uiString(R.string.ui_sunaro_view_model_phase_c_rule_proposal_dismissed)) }) { core.ruleBook.reject(proposalId) }
}
