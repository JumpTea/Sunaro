// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

/** The clock starts only after the speech recognizer signals readiness. No audio is retained. */
internal class NimCallLog(video: Boolean = false) {
    private var usedVideo = video
    private var connected: Long? = null
    private val highlights = ArrayDeque<String>()
    private var finished = false
    val ready get() = connected != null
    fun videoStarted() { if (!finished) usedVideo = true }
    fun connect(now: Long) {
        if (!finished && !ready) connected = now
    }
    fun note(question: String, answer: String) {
        if (!ready || finished || question.isBlank() || answer.isBlank()) return
        fun excerpt(text: String, size: Int): String {
            val plain = text.trim().replace(Regex("""\s+"""), " ")
            return if (plain.length <= size) plain else plain.take(size).dropLastWhile(Char::isHighSurrogate) + "…"
        }
        if (highlights.size == 3) highlights.removeFirst()
        val sentences = answer.split(Regex("(?<=[。！？])|\\n")).map(String::trim).filter(String::isNotBlank)
        val point = sentences.maxByOrNull { line ->
            minOf(line.length, 36) + if (Regex("建议|决定|需要|计划|[0-9]|明天|今天|下周").containsMatchIn(line)) 24 else 0
        } ?: answer
        highlights.addLast(excerpt(question, 38) + " · " + excerpt(point, 72))
    }
    fun duration(now: Long): String {
        val start = connected ?: now
        val elapsed = if (now <= start) 0L else {
            val diff = now - start
            if (diff < 0) Long.MAX_VALUE else diff
        }
        val seconds = elapsed / 1000
        return "%02d:%02d".format(java.util.Locale.ROOT, seconds / 60, seconds % 60)
    }
    fun finish(now: Long, issue: String? = null): String? {
        if (finished) return null
        finished = true
        val medium = if (usedVideo) "视频通话" else "语音通话"
        val title = medium + " · " + if (ready) duration(now) else "未接通"
        val detail = when {
            highlights.isNotEmpty() -> "通话重点 · 本机摘录\n" + highlights.joinToString("\n")
            ready -> "没有完整的对话可供总结"
            else -> null
        }
        highlights.clear()
        return listOfNotNull(title, detail, issue?.takeIf { it.isNotBlank() }).joinToString("\n")
    }
}
