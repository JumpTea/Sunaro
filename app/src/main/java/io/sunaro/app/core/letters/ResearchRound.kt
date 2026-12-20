// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import kotlinx.serialization.Serializable

/** A request consumes its grant before leaving the device. An absent result is unknown. */
@Serializable
internal data class SourceCheck(val query: Lookup, val ids: List<Int> = emptyList(), val failed: Boolean = false)

internal fun Lookup.allowed() = valid && !LetterPolicy.sensitive(words) && words.none { it.category == CharCategory.FORMAT }

internal fun AgentTaskState.permitsValid(): Boolean {
    val first = lookup ?: return secondLookup == null
    if (!cloud || !first.allowed() || maxSteps < 2) return false
    if (secondLookup != null && (!secondLookup.allowed() || first.papers == secondLookup.papers)) return false
    return Research.room(evidence, secondLookup != null)
}

private fun List<Evidence>.accepts(item: Evidence): Boolean =
    (item.url.isEmpty() || none { it.url == item.url }) && Research.valid(this + item)

/** Give each site one usable result per turn. Never renumber old citations. */
internal fun AgentTaskState.mergeChecks(results: List<Pair<Lookup, List<Evidence>?>>): AgentTaskState {
    val all = evidence.toMutableList()
    val ids = results.map { mutableListOf<Int>() }
    val candidates = results.map { it.second.orEmpty().take(3) }
    // A higher-ranked item can crowd out the other site's only excerpt by length or duplication.
    val first = if (candidates.size == 2) candidates[0].firstOrNull { item ->
        all.accepts(item) && candidates[1].any { (all + item).accepts(it) }
    } else null
    repeat(3) { turn ->
        for ((i, rows) in candidates.withIndex()) {
            val item = if (turn == 0 && i == 0 && first != null) first
                else rows.firstOrNull { all.accepts(it) } ?: continue
            all += item
            ids[i] += all.size
        }
    }
    return copy(evidence = all, checks = results.mapIndexed { i, (query, rows) ->
        SourceCheck(query, ids[i], rows == null)
    })
}

internal fun AgentTaskState.checkContext(): String {
    if (checks.isEmpty()) return ""
    return checks.joinToString("\n", "\n公开补查结果。逐站对照，每个有新资料的站点至少引用一条。没有取得资料的站点明确说明局限，不推测其结论。\n") {
        val site = if (it.query.papers) "arXiv" else "Wikipedia"
        site + when {
            it.failed -> " 请求失败"
            it.ids.isEmpty() -> " 无新增材料"
            else -> it.ids.joinToString(" ") { n -> " [S$n]" }
        }
    }
}

internal fun AgentTaskState.citationsComplete(text: String): Boolean =
    Research.cited(text, evidence, checks)
