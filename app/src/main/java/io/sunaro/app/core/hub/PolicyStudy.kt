// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.hub

import kotlinx.serialization.Serializable
import kotlin.math.abs

/** Only these two bounded decisions can change. Grants, safety gates and the evaluator are fixed. */
@Serializable
internal enum class Decision(val initial: Int, val range: IntRange, val step: Int, val featureMax: Int) {
    READING(12, 2..30, 2, 30),
    PRIORITY(6, 3..9, 1, 10);

    fun predict(value: Int, threshold: Int) = when (this) {
        READING -> value < threshold
        PRIORITY -> value >= threshold
    }

    fun accepts(policy: Policy) = policy.threshold in range && (policy.threshold - range.first) % step == 0
}

@Serializable
internal enum class Search { NEIGHBORS, FULL_RANGE, RECENT }

@Serializable
internal data class Policy(val threshold: Int, val search: Search = Search.NEIGHBORS)

@Serializable
internal data class Label(val value: Int, val wanted: Boolean)

internal data class Errors(val extra: Int, val missed: Int) {
    val total: Int get() = (extra.toLong() + missed.toLong())
        .coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
    fun beats(other: Errors) = extra <= other.extra && missed <= other.missed &&
        extra.toLong() + missed.toLong() < other.extra.toLong() + other.missed.toLong()
}

internal data class Trial(
    val proposed: Policy,
    val before: Errors,
    val after: Errors,
    val incumbentProposal: Errors,
    val passed: Boolean
)

/**
 * Every review uses three disjoint, time-ordered sets. Proposers fit the first set.
 * The second chooses the search method. No part of either step sees the last set.
 * A failed independent test consumes the round, without retrying candidates on it.
 */
@Serializable
internal data class Study(
    val decision: Decision,
    val current: Policy = Policy(decision.initial),
    val previous: Policy? = null,
    val round: Long = 1,
    val labels: List<Label> = emptyList(),
    val lastFailed: Boolean = false
) {
    fun valid() = round in 1 until Long.MAX_VALUE && decision.accepts(current) &&
        (previous == null || decision.accepts(previous)) && labels.size <= TOTAL &&
        labels.all { it.value in 0..decision.featureMax }

    private fun score(data: List<Label>, threshold: Int): Errors {
        var extra = 0
        var missed = 0
        for ((value, wanted) in data) {
            val predicted = decision.predict(value, threshold)
            if (predicted && !wanted) extra++
            if (!predicted && wanted) missed++
        }
        return Errors(extra, missed)
    }

    private fun fit(search: Search, training: List<Label>): Policy {
        val domain = decision.range step decision.step
        val distance = { threshold: Int -> abs(threshold.toLong() - current.threshold.toLong()) }
        val candidates = if (search == Search.NEIGHBORS) {
            domain.filter { distance(it) <= decision.step.toLong() }.ifEmpty { domain.toList() }
        } else domain.toList()
        val best = candidates.minWith(
            compareBy<Int> { threshold ->
                training.withIndex().sumOf { (index, label) ->
                    if (decision.predict(label.value, threshold) == label.wanted) 0
                    else if (search == Search.RECENT) index + 1 else 1
                }
            }.thenBy { distance(it) }.thenBy { it }
        )
        return Policy(best, search)
    }

    internal fun candidates(): Pair<Policy, Policy>? {
        if (labels.size < FIT + SELECT) return null
        val training = labels.take(FIT)
        val selection = labels.subList(FIT, FIT + SELECT)
        val incumbent = fit(current.search, training)
        val alternatives = Search.entries.map { fit(it, training) }
        val incumbentScore = score(selection, incumbent.threshold)
        val best = alternatives.filter { score(selection, it.threshold).beats(incumbentScore) }
            .minWithOrNull(compareBy<Policy> { score(selection, it.threshold).total }
                .thenBy { abs(it.threshold.toLong() - current.threshold.toLong()) }) ?: incumbent
        return incumbent to best
    }

    fun review(): Trial? {
        if (labels.size != TOTAL || !valid()) return null
        val (oldMethod, proposal) = candidates() ?: return null
        val audit = labels.takeLast(AUDIT)
        val before = score(audit, current.threshold)
        val after = score(audit, proposal.threshold)
        val incumbent = score(audit, oldMethod.threshold)
        val balanced = listOf(labels.take(FIT), labels.subList(FIT, FIT + SELECT), audit).all { data ->
            data.any { it.wanted } && data.any { !it.wanted }
        }
        val methodPass = proposal.search == current.search || after.beats(incumbent)
        return Trial(proposal, before, after, incumbent, balanced && methodPass && after.beats(before))
    }

    fun observe(label: Label): Study? {
        if (!valid() || label.value !in 0..decision.featureMax || labels.size >= TOTAL) return null
        val next = copy(labels = labels + label, lastFailed = false)
        return if (next.review()?.passed == false) next.fresh().copy(lastFailed = true) else next
    }

    fun decide(expectedRound: Long, approve: Boolean): Study? {
        val result = review()?.takeIf { it.passed && expectedRound == round } ?: return null
        return if (approve) fresh().copy(current = result.proposed, previous = current) else fresh()
    }

    fun undo(expectedRound: Long): Study? {
        if (!valid() || expectedRound != round || previous == null) return null
        return fresh().copy(current = previous, previous = null)
    }

    fun fresh(): Study {
        val nextRound = if (round >= MAX_ROUND) MAX_ROUND else round + 1
        return copy(round = nextRound, labels = emptyList(), lastFailed = false)
    }

    companion object {
        const val FIT = 6
        const val SELECT = 4
        const val AUDIT = 4
        const val TOTAL = FIT + SELECT + AUDIT
        const val MAX_ROUND = Long.MAX_VALUE - 1
    }
}
