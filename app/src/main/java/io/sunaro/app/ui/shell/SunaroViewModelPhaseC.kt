// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.shell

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

fun SunaroViewModel.adjustComfortThreshold(key: String, earlier: Boolean) {
    saveRuleChange {
        core.tuner.feedback(key, if (earlier) Feedback.REJECT_TOO_LATE else Feedback.REJECT_TOO_EAGER)
    }
}

fun SunaroViewModel.approveProposalWithFeedback(proposalId: String) {
    saveRuleChange(onSaved = {
        viewModelScope.launch {
            core.actuators.dispatch(ActionCommand("l1.haptics", "tick"))
        }
        postBanner("已批准规则提案并创建快照，可随时在设置中回滚")
    }) { core.ruleBook.approve(proposalId) }
}

fun SunaroViewModel.rejectProposalWithFeedback(proposalId: String) {
    saveRuleChange(onSaved = { postBanner("已忽略该规则提案") }) { core.ruleBook.reject(proposalId) }
}
