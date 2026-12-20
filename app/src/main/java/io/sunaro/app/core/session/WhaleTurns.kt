// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.session

import io.sunaro.app.core.brain.ChatLine
import io.sunaro.app.core.brain.ChatRole
import io.sunaro.app.core.brain.HomePersona

internal val HomePersona.historyScope: SessionScope
    get() = if (this == HomePersona.WHALE) SessionScope.WHALE else SessionScope.MAIN

/**
 * Older releases only marked the assistant line. Keep it visible in the original transcript but
 * do not replay it, or the corresponding user question, as another persona's context.
 */
internal fun List<ChatLine>.withoutWhaleTurns(): List<ChatLine> {
    if (none { it.tags["persona"] == HomePersona.WHALE.name }) return this
    val excluded = mutableSetOf<String>()
    var userId: String? = null
    for (line in this) {
        if (line.role == ChatRole.USER) userId = line.id
        if (line.tags["persona"] == HomePersona.WHALE.name) {
            excluded.add(line.id)
            userId?.let(excluded::add)
        }
    }
    return filterNot { it.id in excluded }
}
