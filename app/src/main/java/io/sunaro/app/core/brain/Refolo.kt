// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.brain

import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.serializer
import kotlin.random.Random

/** An explicit call, never a substring match in an ordinary request. */
internal object Refolo {
    private val call = Regex(
        """(?:refolo|你好[，, ]*refolo|refolo[，, ]*(?:你好|在吗|出来吧)|你认识 *refolo *吗)[？?！!。]*""",
        RegexOption.IGNORE_CASE
    )
    val visitTags = mapOf("visit" to "refolo")
    fun calledBy(text: String, persona: HomePersona = HomePersona.SOLANO) =
        persona == HomePersona.SOLANO && call.matches(text.trim())
}

internal val ChatLine.isRefoloVisit get() = tags["visit"] == "refolo"
internal val ChatLine.isRefoloGuest get() = role == ChatRole.ASSISTANT && isRefoloVisit

/** One draw per empty greeting. Only a spontaneous visit consumes the cooldown. */
class RefoloVisits(private val store: JsonStore) {
    private val mutex = Mutex()

    internal fun idleDelay(random: Random = Random.Default): Long? =
        if (random.nextInt(5) == 0) random.nextLong(6_000L, 12_001L) else null

    internal suspend fun claim(now: Long = System.currentTimeMillis()): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val previous = store.read(KEY, Long.serializer())
            if (previous != null && previous in 1..now && now - previous < COOLDOWN) return@withLock false
            store.write(KEY, Long.serializer(), now)
        }
    }

    private companion object {
        const val KEY = "refolo_last_visit"
        const val COOLDOWN = 48 * 60 * 60 * 1000L
    }
}
