// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

internal class ThreadIds(val id: String, val ancestors: List<String>)

/** References are hints from the sender. Never use them for addressing or fetching a body. */
internal class InboxThreads(rows: List<InboxHeader>) {
    private val groups = mutableMapOf<InboxHeader, List<InboxHeader>>()

    init {
        for (window in rows.filter { it.thread != null }.groupBy { it.key }.values) {
            val counts = window.groupingBy { it.thread!!.id }.eachCount()
            val grouped = mutableMapOf<String, MutableList<InboxHeader>>()
            val eligible = window.filter { row ->
                val ids = row.thread!!
                counts[ids.id] == 1 && ids.ancestors.none { (counts[it] ?: 0) > 1 }
            }
            val parents = eligible.associate { it.thread!!.id to it.thread.ancestors.firstOrNull() }
            for (row in eligible) {
                var root = row.thread!!.id
                val visited = mutableSetOf<String>()
                while (visited.add(root)) {
                    val parent = parents[root] ?: break
                    root = parent
                }
                if (parents[root] != null) continue
                grouped.getOrPut(root) { mutableListOf() }.add(row)
            }
            for (group in grouped.values) {
                if (group.size > 1) group.forEach { groups[it] = group }
            }
        }
    }

    fun related(row: InboxHeader) = groups[row].orEmpty().filterNot { it === row }
}
