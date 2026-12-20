// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

/** Local encrypted provenance only. An edited excerpt is still derived from its donor. */
@kotlinx.serialization.Serializable
internal data class ReportOrigin(val project: String, val version: Long, val receipt: Boolean) {
    fun current(tasks: List<AgentTaskState>, recipient: String?): Boolean =
        tasks.singleOrNull { it.id == project }?.let {
            it.version == version && if (receipt) it.hasReviewedReceipt(recipient) else it.hasReviewedReport(recipient)
        } == true
}

/** A project may be closed while interrupted or waiting. Only a reviewed delivery is reusable. */
internal fun AgentTaskState.hasReviewedReport(currentProject: String?): Boolean {
    if (id.isBlank() || id == currentProject || !cloud || offline || phase != TaskPhase.DONE || output.isBlank())
        return false
    if (reviewed) return true
    val events = timeline.asReversed().asSequence().map { it.event }
        .filterNot { it == TaskEvent.NOTE_CREATED || it == TaskEvent.NOTE_REPLACED }.take(2).toList()
    return events == listOf(TaskEvent.COMPLETED, TaskEvent.READY)
}

/** A human can pick text from a completed receipt. Never treat it as a model report or verified source. */
internal fun AgentTaskState.hasReviewedReceipt(currentProject: String?): Boolean {
    if (!offline || kind != TaskKind.CHECKLIST || phase != TaskPhase.DONE || id.isBlank() || id == currentProject ||
        !OfflineTicket.plain(output, 12000)) return false
    val events = timeline.filterNot { it.event == TaskEvent.NOTE_CREATED || it.event == TaskEvent.NOTE_REPLACED }
    return events.map { it.event } == listOf(TaskEvent.READY, TaskEvent.COMPLETED)
}

/** The local picker owns the project identity. Only the selected display text becomes evidence. */
internal class ReviewedReport private constructor(
    private val project: String,
    private val version: Long,
    val text: String,
    val receipt: Boolean
) {
    private val origin = ReportOrigin(project, version, receipt)
    fun current(tasks: List<AgentTaskState>, currentProject: String?) = origin.current(tasks, currentProject)

    fun excerpt(start: Int, end: Int, label: String): Evidence? {
        if (start < 0 || end > text.length || end <= start || end - start > 4000 ||
            text[start].isLowSurrogate() || text[end - 1].isHighSurrogate()) return null
        val item = Evidence(label, text.substring(start, end).trim(), origin = origin)
        return item.takeIf { it.valid }
    }

    companion object {
        private val citation = Regex("""\[S([ \t]*[+-]?\p{Nd}+[ \t]*)]""", RegexOption.IGNORE_CASE)
        private val link = Regex("""(?:[a-z][a-z0-9+.-]*://|www\.|mailto:)[^\s\]）)〉>，。；]+""", RegexOption.IGNORE_CASE)
        fun matchingProjects(tasks: List<AgentTaskState>, current: String, item: Evidence,
            oldReference: String): List<String> {
            if (item.url.isNotEmpty() || !item.valid) return emptyList()
            return tasks.mapNotNull { task ->
                val source = if (task.offline) receipt(task, current, oldReference)
                    else preview(task, current, oldReference)
                task.goal.takeIf { source?.text?.contains(item.excerpt) == true }
            }
        }

        fun preview(task: AgentTaskState, currentProject: String?, oldReference: String): ReviewedReport? {
            if (!task.hasReviewedReport(currentProject)) return null
            return prepare(task, oldReference)
        }

        fun receipt(task: AgentTaskState, currentProject: String?, oldReference: String): ReviewedReport? {
            if (!task.hasReviewedReceipt(currentProject)) return null
            return prepare(task, oldReference)
        }

        private fun prepare(task: AgentTaskState, oldReference: String): ReviewedReport? {
            val text = citation.replace(link.replace(task.output, "")) {
                "〔" + oldReference + " " + it.groupValues[1].trim() + "〕"
            }.trim()
            if (text.isBlank()) return null
            return ReviewedReport(task.id, task.version, text, task.offline)
        }
    }
}
