// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.session

import io.sunaro.app.core.brain.ChatLine
import io.sunaro.app.core.brain.ChatRole
import io.sunaro.app.core.brain.HomePersona

internal val HomePersona.historyScope: SessionScope
    get() = when (this) {
        HomePersona.WHALE -> SessionScope.WHALE
        HomePersona.CARD -> SessionScope.CARD
        else -> SessionScope.MAIN
    }

/**
 * Older releases only marked the assistant line. Keep it visible in the original transcript but
 * do not replay it, or the corresponding user question, as another persona's context.
 */
internal fun List<ChatLine>.withoutWhaleTurns(): List<ChatLine> {
    if (none { it.tags["persona"] in privatePersonas }) return this
    // Exclude by position, not by id: duplicated ids must not drop unrelated lines.
    val excluded = mutableSetOf<Int>()
    var userIndex: Int? = null
    for (index in indices) {
        val line = this[index]
        if (line.role == ChatRole.USER) userIndex = index
        if (line.tags["persona"] in privatePersonas) {
            excluded.add(index)
            userIndex?.let(excluded::add)
        }
    }
    return filterIndexed { index, _ -> index !in excluded }
}

private val privatePersonas = setOf(HomePersona.WHALE.name, HomePersona.CARD.name)
