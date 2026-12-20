// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.notebook

import io.sunaro.app.R
import io.sunaro.app.core.digest.MessageBrief
import java.util.UUID

/** In-memory extracts from the open document. No note history, chat turn or external action. */
internal object LocalNotebook {
    private val fence = Regex("""^ {0,3}(`{3,}|~{3,})(.*)$""")
    private val bullet = Regex("""^(?:[-*+]|\d{1,4}[.)、])\s+""")
    private val task = Regex("""^(?:\[\s*\]|☐|□|(?:待办(?:事项)?|未完成|TODO)(?:\s*[:：]|\s+))\s*""",
        RegexOption.IGNORE_CASE)
    private val finished = Regex("""^(?:\[[xX✓✔]\]|☑|✓|✔|已完成[:：]|完成[:：]|取消[:：])\s*""")
    private val withdrawn = Regex("""已完成|已取消|已办妥|已解决|不用再|不需要|无需|^取消|^~~|^\[[xX✓✔]\]""")
    private val detachedCode = Regex("""(?:[0-9０-９][ \t-]?){4,10}""")

    /** Treat fenced examples as literal text, even if they contain apparent tasks or blank lines. */
    private inline fun forEachLine(lines: List<String>, visit: (String, Boolean) -> Unit) {
        var marker = ""
        for (line in lines) {
            val match = fence.matchEntire(line)
            val run = match?.groupValues?.get(1).orEmpty()
            val inside = marker.isNotEmpty()
            if (run.isNotEmpty()) {
                if (!inside) marker = run
                else if (run.startsWith(marker) && match?.groupValues?.get(2).isNullOrBlank()) marker = ""
            }
            visit(line, inside || run.isNotEmpty())
        }
    }

    fun clean(lines: List<String>): String {
        val result = mutableListOf<String>()
        var blank = false
        forEachLine(lines) { line, literal ->
            if (!literal && line.isBlank()) {
                blank = result.isNotEmpty()
            } else {
                if (blank) result += ""
                blank = false
                result += when {
                    literal || line.startsWith("    ") || line.startsWith('\t') -> line
                    line.endsWith("  ") -> line.trimEnd() + "  " // Markdown hard break
                    else -> line.trimEnd()
                }
            }
        }
        return result.joinToString("\n")
    }

    fun extract(doc: NoteDocument, checklist: Boolean, label: (Int) -> String): NotebookSkillResult {
        if (doc.content.length > MessageBrief.INPUT_LIMIT) {
            return NotebookSkillResult(localNotice = label(R.string.notebook_local_too_long))
        }
        val text = buildString {
            forEachLine(doc.content.lines()) { line, literal ->
                if (!literal) appendLine(line)
            }
        }.trimEnd()
        val result = MessageBrief.summarize(text)
        val content = if (checklist) tasks(text, result.hidden) else {
            result.points.joinToString("\n") { "- " + it.text.replaceFirst(bullet, "") }
        }
        if (content.isBlank()) {
            val message = when {
                result.hidden -> R.string.notebook_local_private
                checklist -> R.string.notebook_local_no_tasks
                else -> R.string.notebook_local_empty
            }
            return NotebookSkillResult(localNotice = label(message))
        }
        return NotebookSkillResult(
            localProposal = NoteEditProposal(
                id = UUID.randomUUID().toString(),
                actionLabel = label(if (checklist) R.string.notebook_local_tasks else R.string.notebook_local_summary),
                suggestedText = content,
                targetNoteId = doc.id,
                targetUpdatedAt = doc.updatedAt,
                local = true
            ),
            localNotice = if (result.hidden) label(R.string.notebook_local_private) else null
        )
    }

    private fun tasks(text: String, hidden: Boolean): String {
        val open = linkedSetOf<String>()
        for (raw in text.lineSequence()) {
            val line = raw.trim().replaceFirst(bullet, "")
            val done = finished.find(line)
            if (done != null) {
                open.remove(line.drop(done.value.length).trim())
                continue
            }
            val prefix = task.find(line) ?: continue
            val body = line.drop(prefix.value.length).trim()
            if (body.isBlank() || withdrawn.containsMatchIn(body)) continue
            // Never turn a detached credential or a sensitive task into a reusable checklist item.
            if (hidden && (MessageBrief.summarize(raw).hidden || detachedCode.containsMatchIn(body))) continue
            open.add(body)
        }
        return open.joinToString("\n") { "- [ ] $it" }
    }
}
