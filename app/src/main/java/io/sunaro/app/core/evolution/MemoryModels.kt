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

/** Drop unpaired UTF-16 surrogates without touching valid surrogate pairs. */
internal fun String.stripUnpairedSurrogates(): String {
    var clean = true
    var i = 0
    while (i < length) {
        val c = this[i]
        if (c.isHighSurrogate()) {
            if (i + 1 >= length || !this[i + 1].isLowSurrogate()) {
                clean = false
                break
            }
            i += 2
        } else if (c.isLowSurrogate()) {
            clean = false
            break
        } else {
            i++
        }
    }
    if (clean) return this
    val sb = StringBuilder(length)
    i = 0
    while (i < length) {
        val c = this[i]
        if (c.isHighSurrogate()) {
            if (i + 1 < length && this[i + 1].isLowSurrogate()) {
                sb.append(c).append(this[i + 1])
                i += 2
            } else {
                i++
            }
        } else if (c.isLowSurrogate()) {
            i++
        } else {
            sb.append(c)
            i++
        }
    }
    return sb.toString()
}

/**
 * Clean a user/model-supplied string into a single trimmed line no longer than
 * [maxCodeUnits] UTF-16 units, never splitting a surrogate pair or leaving
 * unpaired surrogates / line-breaking control characters behind.
 */
internal fun String.safeSingleLine(maxCodeUnits: Int): String {
    if (maxCodeUnits <= 0) return ""
    val input = stripUnpairedSurrogates()
    val sb = StringBuilder(minOf(input.length, maxCodeUnits))
    var pendingSpace = false
    var i = 0
    while (i < input.length && sb.length < maxCodeUnits) {
        val cp = input.codePointAt(i)
        val count = Character.charCount(cp)
        val isBreak = cp < 0x20 || cp == 0x7F || cp in 0x80..0x9F ||
            cp == 0x061C || cp in 0x200E..0x200F ||
            cp == 0x2028 || cp == 0x2029 ||
            cp in 0x202A..0x202E || cp in 0x2066..0x2069
        if (isBreak) {
            pendingSpace = sb.isNotEmpty()
            i += count
            continue
        }
        if (pendingSpace) {
            if (sb.length + 1 > maxCodeUnits) break
            sb.append(' ')
            pendingSpace = false
        }
        if (sb.length + count > maxCodeUnits) break
        sb.appendCodePoint(cp)
        i += count
    }
    return sb.toString().trim()
}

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
