// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.evolution

import io.sunaro.app.core.actuator.isRetiredControl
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

    private fun ReflexRule.migrated(): ReflexRule? {
        if (topic.startsWith("hw.")) return null
        if (actions.none { it.target.isRetiredControl() }) return this
        val kept = actions.filterNot { it.target.isRetiredControl() }
        return if (kept.isEmpty()) null else copy(actions = kept)
    }

    private fun RuleBookState.migrated(): RuleBookState {
        val removedIds = mutableSetOf<String>()
        fun retain(rule: ReflexRule): ReflexRule? = rule.migrated().also {
            if (it == null) removedIds.add(rule.id)
        }
        val kept = rules.mapNotNull(::retain)
        val history = snapshots.mapNotNull { snapshot ->
            val safe = snapshot.rules.mapNotNull(::retain)
            if (safe.isEmpty() && snapshot.rules.isNotEmpty()) null else snapshot.copy(rules = safe)
        }
        removedIds.removeAll(kept.map { it.id })
        // Keep unrelated actions within a rule, but never approve just part of a proposed bundle.
        fun retainProposal(proposal: RuleProposal): RuleProposal? {
            val patches = proposal.patches.map { patch ->
                if (patch.ruleId in removedIds) return null
                val rule = patch.rule ?: return@map patch
                patch.copy(rule = rule.migrated() ?: return null)
            }
            return proposal.copy(patches = patches)
        }
        return copy(rules = kept, proposals = proposals.mapNotNull(::retainProposal), snapshots = history)
    }

    private val lock = Any()
    private val _state = MutableStateFlow(
        store.readOrDefault(STORE_NAME, RuleBookState.serializer()) { RuleBookState() }.let { saved ->
            saved.migrated().also { clean ->
                if (clean != saved) store.write(STORE_NAME, RuleBookState.serializer(), clean)
            }
        }
    )
    val state: StateFlow<RuleBookState> = _state.asStateFlow()

    fun activeRules(): List<ReflexRule> = _state.value.rules.filter { it.state == RuleState.ACTIVE }

    fun seedIfEmpty(factoryRules: List<ReflexRule>): Unit = synchronized(lock) {
        val current = _state.value
        if (current.seeded || factoryRules.isEmpty()) return
        val uniqueRules = factoryRules.mapNotNull { it.migrated() }.distinctBy { it.id }
        if (uniqueRules.isEmpty()) return
        val snapshot = RuleSnapshot(
            version = 1,
            rules = uniqueRules,
            reason = "factory"
        )
        updateState(
            current.copy(
                version = 1,
                seeded = true,
                rules = uniqueRules,
                snapshots = listOf(snapshot)
            )
        )
    }

    fun propose(proposal: RuleProposal): Result<RuleProposal> = synchronized(lock) {
        if (proposal.patches.isEmpty()) {
            return Result.failure(IllegalArgumentException("提案至少需要包含一条规则补丁"))
        }
        if (proposal.patches.size > MAX_PATCHES) {
            return Result.failure(IllegalArgumentException("提案包含过多规则补丁"))
        }
        val current = _state.value
        if (!validRuleId(proposal.id) || current.proposals.any { it.id == proposal.id } ||
            !validChanges(current.rules, proposal.patches)) {
            return Result.failure(IllegalArgumentException("提案包含无效的规则补丁定义"))
        }
        val enforced = proposal.copy(
            title = proposal.title.safeSingleLine(MAX_TITLE_LENGTH),
            rationale = proposal.rationale.safeSingleLine(MAX_RATIONALE_LENGTH),
            status = ProposalStatus.PENDING
        )
        val combined = current.proposals + enforced
        val nextProposals = when {
            combined.size <= MAX_PROPOSALS -> combined
            else -> {
                val overflow = combined.size - MAX_PROPOSALS
                val remaining = combined.toMutableList()
                // Prefer evicting oldest already-decided proposals; never silently drop PENDING ones.
                var removed = 0
                val iterator = remaining.iterator()
                while (iterator.hasNext() && removed < overflow) {
                    if (iterator.next().status != ProposalStatus.PENDING) {
                        iterator.remove()
                        removed++
                    }
                }
                if (removed < overflow) {
                    return Result.failure(IllegalStateException("待审批提案已达上限，请先处理已有提案"))
                }
                remaining
            }
        }
        if (!updateState(current.copy(proposals = nextProposals))) {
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
        val nextVersion = nextVersionOrNull(current.version) ?: return false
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
        val nextVersion = nextVersionOrNull(current.version) ?: return false
        updateState(
            current.copy(
                version = nextVersion,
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
        val nextVersion = nextVersionOrNull(current.version) ?: return false
        updateState(
            current.copy(
                version = nextVersion,
                rules = nextRules,
                snapshots = nextSnapshots
            )
        )
    }

    private fun nextVersionOrNull(current: Int): Int? =
        if (current == Int.MAX_VALUE) null else current + 1

    private fun RuleBookState.appendSnapshot(backup: RuleSnapshot) =
        (snapshots.filterNot { it.version == backup.version } + backup).takeLast(MAX_SNAPSHOTS)

    private fun validChanges(current: List<ReflexRule>, patches: List<RulePatch>): Boolean {
        if (patches.isEmpty() || patches.map { it.ruleId }.distinct().size != patches.size) return false
        return patches.all { patch ->
            if (!validRuleId(patch.ruleId)) return@all false
            val prior = current.firstOrNull { it.id == patch.ruleId }
            when (patch.op) {
                PatchOp.ADD, PatchOp.MODIFY -> {
                    val rule = patch.rule ?: return@all false
                    val matchesOperation = if (patch.op == PatchOp.ADD) prior == null
                        else prior != null && prior.state == rule.state
                    matchesOperation && rule.id == patch.ruleId && rule.actions.isNotEmpty() &&
                        rule.cooldownMs >= 0 && rule.topic.isNotBlank() && !rule.topic.startsWith("hw.") &&
                        rule.condition.threshold.isFinite() &&
                        rule.condition.key.isNotBlank() && rule.condition.key.none { it.isISOControl() } &&
                        rule.actions.all { validL1Target(it.target) && validVerb(it.verb) }
                }
                PatchOp.DORMANT -> patch.rule == null && prior?.state == RuleState.ACTIVE
                PatchOp.WAKE -> patch.rule == null && prior?.state == RuleState.DORMANT
            }
        }
    }

    private fun validRuleId(id: String): Boolean {
        if (id.isBlank() || id.length > MAX_ID_LENGTH) return false
        if ('/' in id || '\\' in id || ".." in id) return false
        return id.none { it.isISOControl() }
    }

    private fun validL1Target(target: String): Boolean {
        if (!target.startsWith("l1.") || target.isRetiredControl()) return false
        val actuator = target.substring(3)
        if (actuator.isBlank() || target.contains("..")) return false
        return actuator.all { it.isLetterOrDigit() || it == '.' || it == '_' || it == '-' }
    }

    private fun validVerb(verb: String): Boolean =
        verb.isNotBlank() && verb.none { it.isISOControl() }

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
        private const val MAX_PATCHES = 64
        private const val MAX_ID_LENGTH = 200
        private const val MAX_TITLE_LENGTH = 160
        private const val MAX_RATIONALE_LENGTH = 1000
    }
}
