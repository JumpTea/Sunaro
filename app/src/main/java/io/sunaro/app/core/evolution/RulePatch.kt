// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.evolution

import io.sunaro.app.core.reflex.ReflexRule
import io.sunaro.app.core.reflex.RuleOrigin
import kotlinx.serialization.Serializable

@Serializable
enum class PatchOp {
    ADD,
    MODIFY,
    DORMANT,
    WAKE
}

@Serializable
data class RulePatch(
    val op: PatchOp,
    val ruleId: String,
    val rule: ReflexRule? = null
)

@Serializable
enum class ProposalStatus {
    PENDING,
    APPROVED,
    REJECTED
}

@Serializable
data class RuleProposal(
    val id: String,
    val title: String,
    val rationale: String,
    val patches: List<RulePatch>,
    val origin: RuleOrigin = RuleOrigin.EMERGED,
    val status: ProposalStatus = ProposalStatus.PENDING,
    val createdAt: Long = System.currentTimeMillis()
)

@Serializable
data class RuleSnapshot(
    val version: Int,
    val rules: List<ReflexRule>,
    val reason: String,
    val createdAt: Long = System.currentTimeMillis()
)
