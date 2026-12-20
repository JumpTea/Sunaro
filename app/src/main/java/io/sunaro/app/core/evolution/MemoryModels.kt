// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.evolution

import kotlinx.serialization.Serializable

@Serializable
data class Trait(
    val value: String,
    val confidence: Double,
    val evidence: Int,
    val updatedAt: Long = System.currentTimeMillis()
)

@Serializable
data class Routine(
    val label: String,
    val windowHint: String,
    val confidence: Double,
    val updatedAt: Long = System.currentTimeMillis()
)

@Serializable
data class Episode(
    val summary: String,
    val moodKey: String,
    val createdAt: Long = System.currentTimeMillis()
)

@Serializable
data class LongTermFact(
    val id: String,
    val category: String,
    val summary: String,
    val confidence: Double = 0.75,
    val sourceScope: String = "MAIN",
    val updatedAt: Long = System.currentTimeMillis()
)

@Serializable
data class DreamRecord(
    val timestamp: Long = System.currentTimeMillis(),
    val mode: String,
    val summary: String,
    val addedCount: Int = 0,
    val mergedCount: Int = 0,
    val prunedCount: Int = 0
)

@Serializable
data class MemoryProfile(
    val traits: Map<String, Trait> = emptyMap(),
    val routines: List<Routine> = emptyList(),
    val episodes: List<Episode> = emptyList(),
    val facts: List<LongTermFact> = emptyList(),
    val forgetBefore: Long = 0L,
    val lastDreamAt: Long = 0L,
    val dreamLog: List<DreamRecord> = emptyList(),
    val pendingTurnsCount: Int = 0,
    val version: Int = 1
)

internal fun io.sunaro.app.core.AccessOptions.sharesAllPages() =
    io.sunaro.app.core.session.SessionScope.entries.all { it == io.sunaro.app.core.session.SessionScope.WHALE || shares(it.name) }

/** A revoked source cannot be reintroduced through a different recipient or consolidation.
 * Legacy mixed summaries have no per-page provenance, so require every original page. */
internal fun MemoryProfile.visibleTo(policy: io.sunaro.app.core.AccessOptions): MemoryProfile {
    val all = policy.sharesAllPages()
    return copy(
        facts = facts.filter {
            when (it.sourceScope) {
                "USER" -> policy.useMemory
                "CROSS_SCOPE" -> all
                else -> policy.shares(it.sourceScope)
            }
        },
        routines = if (all) routines else emptyList(),
        traits = if (all) traits else emptyMap(),
        episodes = if (all) episodes else emptyList(),
        dreamLog = if (all) dreamLog else emptyList()
    )
}
