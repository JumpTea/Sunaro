// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.evolution

import io.sunaro.app.core.reflex.ReflexRule
import io.sunaro.app.core.reflex.RuleState
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable

@Serializable
data class RuleBookState(
    val version: Int = 0,
    val seeded: Boolean = false,
    val rules: List<ReflexRule> = emptyList(),
    val proposals: List<RuleProposal> = emptyList(),
    val snapshots: List<RuleSnapshot> = emptyList()
)

/**
 * Layer 2 of the self-evolution engine: declarative rule store with mandatory
 * proposal approval gate and automatic versioned snapshots for one-click rollback.
 *
 * No public method mutates active rules without going through [approve], [rollbackTo],
 * [setRuleState], or first-run [seedIfEmpty].
 */
class RuleBook(private val store: JsonStore) {

    private val lock = Any()
    private val _state = MutableStateFlow(
        store.readOrDefault(STORE_NAME, RuleBookState.serializer()) { RuleBookState() }
    )
    val state: StateFlow<RuleBookState> = _state.asStateFlow()

    fun activeRules(): List<ReflexRule> = _state.value.rules.filter { it.state == RuleState.ACTIVE }

    fun seedIfEmpty(factoryRules: List<ReflexRule>): Unit = synchronized(lock) {
        val current = _state.value
        if (current.seeded || factoryRules.isEmpty()) return
        val snapshot = RuleSnapshot(
            version = 1,
            rules = factoryRules,
            reason = "factory"
        )
        updateState(
            current.copy(
                version = 1,
                seeded = true,
                rules = factoryRules,
                snapshots = listOf(snapshot)
            )
        )
    }

    fun propose(proposal: RuleProposal): Result<RuleProposal> = synchronized(lock) {
        if (proposal.patches.isEmpty()) {
            return Result.failure(IllegalArgumentException("提案至少需要包含一条规则补丁"))
        }
        val current = _state.value
        if (proposal.id.isBlank() || current.proposals.any { it.id == proposal.id } ||
            !validChanges(current.rules, proposal.patches)) {
            return Result.failure(IllegalArgumentException("提案包含无效的规则补丁定义"))
        }
        val enforced = proposal.copy(status = ProposalStatus.PENDING)
        val deduped = current.proposals + enforced
        if (!updateState(current.copy(proposals = deduped.takeLast(MAX_PROPOSALS)))) {
            return Result.failure(IllegalStateException("提案未能保存，请检查可用空间"))
        }
        Result.success(enforced)
    }

    fun approve(proposalId: String): Boolean = synchronized(lock) {
        val current = _state.value
        val target = current.proposals.firstOrNull { it.id == proposalId && it.status == ProposalStatus.PENDING }
            ?: return false
        if (!validChanges(current.rules, target.patches)) return false
        val preSnapshot = RuleSnapshot(
            version = current.version,
            rules = current.rules,
            reason = "before:${target.title}"
        )
        val nextRules = applyPatches(current.rules, target.patches)
        val nextVersion = current.version + 1
        val nextProposals = current.proposals.map {
            if (it.id == proposalId) it.copy(status = ProposalStatus.APPROVED) else it
        }
        val nextSnapshots = current.appendSnapshot(preSnapshot)
        updateState(
            current.copy(
                version = nextVersion,
                rules = nextRules,
                proposals = nextProposals,
                snapshots = nextSnapshots
            )
        )
    }

    fun reject(proposalId: String): Boolean = synchronized(lock) {
        val current = _state.value
        if (current.proposals.none { it.id == proposalId && it.status == ProposalStatus.PENDING }) return false
        val nextProposals = current.proposals.map {
            if (it.id == proposalId) it.copy(status = ProposalStatus.REJECTED) else it
        }
        updateState(current.copy(proposals = nextProposals))
    }

    fun rollbackTo(targetVersion: Int): Boolean = synchronized(lock) {
        val current = _state.value
        val snap = current.snapshots.lastOrNull { it.version == targetVersion } ?: return false
        val backup = RuleSnapshot(
            version = current.version,
            rules = current.rules,
            reason = "pre-rollback->v$targetVersion"
        )
        val nextSnapshots = current.appendSnapshot(backup)
        updateState(
            current.copy(
                version = current.version + 1,
                rules = snap.rules,
                snapshots = nextSnapshots
            )
        )
    }

    fun setRuleState(ruleId: String, newState: RuleState): Boolean = synchronized(lock) {
        val current = _state.value
        val rule = current.rules.firstOrNull { it.id == ruleId } ?: return false
        if (rule.state == newState) return true
        val backup = RuleSnapshot(
            version = current.version,
            rules = current.rules,
            reason = "toggle:$ruleId->$newState"
        )
        val nextRules = current.rules.map {
            if (it.id == ruleId) it.copy(state = newState) else it
        }
        val nextSnapshots = current.appendSnapshot(backup)
        updateState(
            current.copy(
                version = current.version + 1,
                rules = nextRules,
                snapshots = nextSnapshots
            )
        )
    }

    private fun RuleBookState.appendSnapshot(backup: RuleSnapshot) =
        (snapshots.filterNot { it.version == backup.version } + backup).takeLast(MAX_SNAPSHOTS)

    private fun validChanges(current: List<ReflexRule>, patches: List<RulePatch>): Boolean {
        if (patches.isEmpty() || patches.map { it.ruleId }.distinct().size != patches.size) return false
        return patches.all { patch ->
            if (patch.ruleId.isBlank()) return@all false
            val prior = current.firstOrNull { it.id == patch.ruleId }
            when (patch.op) {
                PatchOp.ADD, PatchOp.MODIFY -> {
                    val rule = patch.rule ?: return@all false
                    val matchesOperation = if (patch.op == PatchOp.ADD) prior == null
                        else prior != null && prior.state == rule.state
                    matchesOperation && rule.id == patch.ruleId && rule.actions.isNotEmpty() &&
                        rule.cooldownMs >= 0 && rule.topic.isNotBlank() && rule.condition.threshold.isFinite() &&
                        rule.actions.all { it.target.startsWith("l1.") && it.verb.isNotBlank() }
                }
                PatchOp.DORMANT -> prior?.state == RuleState.ACTIVE
                PatchOp.WAKE -> prior?.state == RuleState.DORMANT
            }
        }
    }

    private fun applyPatches(current: List<ReflexRule>, patches: List<RulePatch>): List<ReflexRule> {
        val map = LinkedHashMap<String, ReflexRule>()
        current.forEach { map[it.id] = it }
        for (patch in patches) {
            when (patch.op) {
                PatchOp.ADD, PatchOp.MODIFY -> {
                    val rule = patch.rule ?: continue
                    map[rule.id] = rule
                }
                PatchOp.DORMANT -> {
                    map[patch.ruleId]?.let { map[patch.ruleId] = it.copy(state = RuleState.DORMANT) }
                }
                PatchOp.WAKE -> {
                    map[patch.ruleId]?.let { map[patch.ruleId] = it.copy(state = RuleState.ACTIVE) }
                }
            }
        }
        return map.values.toList()
    }

    private fun updateState(next: RuleBookState): Boolean {
        if (!store.write(STORE_NAME, RuleBookState.serializer(), next)) return false
        _state.value = next
        return true
    }

    companion object {
        private const val STORE_NAME = "rulebook"
        private const val MAX_SNAPSHOTS = 20
        private const val MAX_PROPOSALS = 30
    }
}
