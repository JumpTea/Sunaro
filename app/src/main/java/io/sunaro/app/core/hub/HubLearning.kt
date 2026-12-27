// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.hub

internal enum class Review { APPROVE, REJECT, ROLLBACK, RESET }

internal suspend fun MobileHub.review(which: Decision, round: Long, action: Review) = locked {
    val current = config.priority
    if (which != current.decision) return@locked false
    if (current.round != round) return@locked false
    val next = when (action) {
        Review.APPROVE -> if (config.eligible(which)) current.decide(round, true) else null
        Review.REJECT -> current.decide(round, false)
        Review.ROLLBACK -> current.undo(round)
        Review.RESET -> Study(which, round = round + 1)
    } ?: return@locked false
    save(config.copy(priority = next))
}

internal suspend fun MobileHub.feedback(card: Card, wanted: Boolean) = locked {
    if (!config.eligible(Decision.PRIORITY) || !access() || !card.canLabel) return@locked false
    if (queue.pending(card.token)) return@locked false
    val row = inbox.entry(card.token) ?: return@locked false
    if (row.card(config, weights()) != card.copy(clash = Clash.NONE) ||
        visible().none { it == row.item }) return@locked false
    val next = config.priority.observe(Label(card.cue.score, wanted)) ?: return@locked false
    if (!save(config.copy(priority = next))) return@locked false
    inbox.markLabelled(card.token)
    true
}
