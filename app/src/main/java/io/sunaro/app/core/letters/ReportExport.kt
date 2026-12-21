// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean

/** Ephemeral, one-shot snapshot. Project metadata is checked locally and never serialized. */
internal class ReportExport private constructor(
    private val id: String,
    private val version: Long,
    val markdown: String,
    val body: String,
    private val original: String = markdown,
    val format: ReportFormat = ReportFormat.MARKDOWN,
    val webSources: Map<Int, String> = emptyMap()
) {
    private val used = AtomicBoolean()

    fun current(tasks: List<AgentTaskState>): Boolean {
        val task = tasks.singleOrNull { it.id == id } ?: return false
        return task.version == version && render(task) == original && webSources == selectableLinks(task)
    }

    fun edited(task: AgentTaskState, next: String, selected: ReportFormat, include: Set<Int> = emptySet()): ReportExport? {
        if (next.isBlank() || next.length > 12000 || !current(listOf(task)) || !safe(next, task)) return null
        val citations = Regex("""\[S\d+]""")
        if (citations.findAll(next).map { it.value }.toList() !=
            citations.findAll(task.output).map { it.value }.toList()) return null
        if (!webSources.keys.containsAll(include)) return null
        val sourceList = render(task, include)?.removePrefix(task.output.trimEnd()) ?: return null
        val document = next.trimEnd() + sourceList
        if (document.length > 24000) return null
        return ReportExport(id, version, document, next, original, selected, webSources)
    }

    enum class SaveResult { STALE, VERIFIED, UNVERIFIED }

    /** Compare bytes from the selected provider without retaining the document or reading unrelated files. */
    fun saveAndVerify(tasks: () -> List<AgentTaskState>, open: () -> OutputStream,
        reopen: () -> java.io.InputStream?): SaveResult {
        if (!used.compareAndSet(false, true) || !current(tasks())) return SaveResult.STALE
        val data = format.encode(markdown)
        if (!current(tasks())) return SaveResult.STALE
        open().use { stream ->
            if (!current(tasks())) return SaveResult.STALE
            stream.write(data)
        }
        val same = try {
            tasks() // Observe coroutine cancellation before re-opening.
            reopen()?.use { input ->
                val buffer = ByteArray(8192)
                var offset = 0
                while (offset < data.size) {
                    val count = input.read(buffer, 0, minOf(buffer.size, data.size - offset))
                    if (count <= 0) return@use false
                    for (i in 0 until count) if (buffer[i] != data[offset + i]) return@use false
                    offset += count
                }
                input.read() == -1
            } == true
        } catch (_: java.io.IOException) {
            false
        } catch (_: SecurityException) {
            false
        }
        return if (same) SaveResult.VERIFIED else SaveResult.UNVERIFIED
    }

    /** Check again after the document provider opens, in case it blocked while the task changed. */
    fun write(tasks: () -> List<AgentTaskState>, open: () -> OutputStream): Boolean {
        return saveAndVerify(tasks, open) { null } != SaveResult.STALE
    }

    companion object {
        private val wiki = Regex("""https://(?:zh|en)\.wikipedia\.org/w/index\.php\?oldid=[1-9][0-9]*""")
        private val paper = Regex("""https://arxiv\.org/abs/(?:\d{4}\.\d{4,5}|[a-zA-Z.-]+/\d{7})v[1-9]\d*""")
        // A last check for recognizable paths and credentials in model-authored text or source names.
        // It is intentionally supplemented by a full user preview before opening the picker.
        private val privateText = Regex(
            """[a-z]:[\\/]|\\\\[^\\\s]+\\|~[/\\]|/(?:Users|home|storage|sdcard|data|mnt|private)/|""" +
                """(?:\w+://|www\.|mailto:|<\s*(?:img|script|iframe|object)\b)|""" +
                """(?:password|authorization|api[ _-]?key|token|secret|密码|私钥|令牌|密钥)\s*[:=：]|""" +
                """\bbearer\s+\S+|\b(?:sk-|ghp_)[\w-]+|-----BEGIN [A-Z ]*PRIVATE KEY-----|""" +
                """\b[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}\b""",
            RegexOption.IGNORE_CASE
        )

        fun preview(task: AgentTaskState): ReportExport? =
            render(task)?.let { ReportExport(task.id, task.version, it, task.output, webSources = selectableLinks(task)) }

        // Only offer simple, already validated HTTPS addresses. Never accept a URL from edited text.
        private val publicPath = Regex("""[a-zA-Z0-9._/-]*""")
        private fun selectableLinks(task: AgentTaskState): Map<Int, String> {
            val items = task.reportMaterials()
            return buildMap {
                for (id in Research.references(task.output, items)) {
                    val source = items[id - 1]
                    if (!source.article || !source.valid) continue
                    val address = source.url.removePrefix("https://")
                    if (publicPath.matches(address) && safe(address.removePrefix("www."), task) && !LetterPolicy.sensitive(address)) {
                        put(id, source.url)
                    }
                }
            }
        }

        private fun render(task: AgentTaskState, include: Set<Int> = emptySet()): String? {
            if (!task.hasReviewedReport(null)) return null
            val items = task.reportMaterials()
            val refs = Research.references(task.output, items)
            val report = buildString {
                appendLine(task.output.trimEnd())
                for (id in refs) {
                    val item = items[id - 1]
                    if (!item.valid) return null
                    val rawTitle = item.title.trim().replace(Regex("\\s+"), " ")
                    // Auto-labelled pages use the verified host and visit number. Avoid treating
                    // their www prefix as a pasted link, while still rejecting free-form URLs.
                    val host = item.url.removePrefix("https://").substringBefore('/')
                    val title = if (item.article && host.startsWith("www.") &&
                        rawTitle in (1..6).map { "$host · $it" }) rawTitle.removePrefix("www.") else rawTitle
                    if (!safe(title, task)) return null
                    append("\n- [S").append(id).append("] ")
                    for (ch in title) {
                        if (ch in "\\[]*_<>") append('\\')
                        append(ch)
                    }
                    val url = item.permalink
                    if (id in include || !item.article && (wiki.matches(url) || paper.matches(url))) append(" <").append(url).append('>')
                    appendLine()
                }
            }
            return report.takeIf { it.length <= 24000 && safe(task.output, task) }
        }

        private fun safe(text: String, task: AgentTaskState): Boolean =
            !privateText.containsMatchIn(text) && text.none { it.isISOControl() && it !in "\n\r\t" } &&
                listOf(task.id, task.destination).none { it.isNotBlank() && it in text }
    }
}
