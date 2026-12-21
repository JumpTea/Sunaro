// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

/** Only the local draft is affected. No file identifier or picker permission is stored. */
internal data class MaterialContext(
    val goal: String,
    val evidence: List<Evidence>,
    val recipient: ProjectRecipient?,
    val project: String? = null,
    val version: Long? = null,
    val lookupSites: Int = 0
) {
    fun availableIn(box: Mailbox): Boolean = !box.paused && if (project == null) version == null
        else box.tasks.singleOrNull { it.id == project }?.let {
            version == it.version && it.cloud && !it.offline && it.phase != TaskPhase.DONE
        } == true
}

internal data class MaterialRange(val page: Int, val start: Int, val end: Int)

internal data class MaterialChoice(val title: String, val range: MaterialRange?, val included: Boolean = true)

internal enum class BatchIssue { CHANGED, EMPTY, MISSING, TITLE, DUPLICATE, LIMIT, RESERVED }

/** Derive every excerpt again from the corresponding bounded preview at confirmation. */
internal class MaterialBatch(
    val original: MaterialContext,
    documents: List<ProjectDocument?>
) {
    val files = documents.toList()
    private var closed = false

    init {
        require(files.size in 1..MAX_FILES)
        require(original.lookupSites in 0..2)
    }

    fun initial(names: (Int) -> String): List<MaterialChoice> = files.mapIndexed { index, file ->
        val range = if (file?.sections?.size == 1) MaterialRange(0, 0, 0) else null
        MaterialChoice(names(original.evidence.size + index + 1), range, file != null)
    }

    fun excerpt(index: Int, choice: MaterialChoice): String? {
        val part = choice.range ?: return null
        return if (closed) null else files.getOrNull(index)?.excerpt(part.page, part.start, part.end)
            ?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun issue(choices: List<MaterialChoice>, current: MaterialContext?): BatchIssue? {
        if (closed || current != original || choices.size != files.size) return BatchIssue.CHANGED
        if (choices.none { it.included }) return BatchIssue.EMPTY
        val next = original.evidence.toMutableList()
        for ((index, choice) in choices.withIndex()) {
            if (!choice.included) continue
            val part = excerpt(index, choice) ?: return BatchIssue.MISSING
            if (!validTitle(choice.title)) return BatchIssue.TITLE
            if (next.any { it.excerpt.trim() == part }) return BatchIssue.DUPLICATE
            next.add(Evidence(choice.title.trim(), part))
        }
        if (!Research.valid(next)) return BatchIssue.LIMIT
        if (!MaterialLimit.forSites(original.lookupSites).fits(next)) return BatchIssue.RESERVED
        return null
    }

    fun confirm(choices: List<MaterialChoice>, current: MaterialContext?): List<Evidence>? {
        if (issue(choices, current) != null) return null
        val selected = choices.mapIndexedNotNull { index, choice ->
            if (!choice.included) null else Evidence(choice.title.trim(), checkNotNull(excerpt(index, choice)))
        }
        close()
        return original.evidence + selected
    }

    fun close() {
        closed = true
        files.forEach { it?.close() }
    }

    companion object {
        const val MAX_FILES = 6
        const val TITLE_LIMIT = 100
        fun validTitle(title: String) = title.isNotBlank() && title.length <= TITLE_LIMIT &&
            title.none { LetterPolicy.unsafeChar(it) } &&
            runCatching { title.encodeToByteArray(throwOnInvalidSequence = true) }.isSuccess
    }
}
