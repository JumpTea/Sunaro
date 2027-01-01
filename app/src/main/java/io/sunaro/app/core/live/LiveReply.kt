// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.live

internal data class ReplyFrame(
    val caption: String,
    val expanded: String,
    val complete: Boolean,
    val interrupted: Boolean = false,
    val speechDone: Boolean = complete
) {
    override fun toString() = "ReplyFrame(done=$complete, interrupted=$interrupted)"
}

/** One assistant message, advanced independently by playback and the written answer. */
internal class LiveReply(expand: Boolean, private val render: (ReplyFrame) -> Unit) {
    private var caption = ""
    private var expanded = ""
    private var speechDone = false
    private var detailDone = !expand
    private var interrupted = false
    val complete get() = interrupted || (speechDone && detailDone)
    val writing get() = !detailDone && !interrupted

    fun heard(played: String, finished: Boolean = false) {
        if (complete || speechDone || !played.startsWith(caption) || !finished && caption == played) return
        caption = played
        speechDone = finished
        publish()
    }

    fun detail(written: String, finished: Boolean = false) {
        if (complete || detailDone || !written.startsWith(expanded) || !finished && expanded == written) return
        expanded = written
        detailDone = finished
        publish()
    }

    /** A fallback sentence cannot replace an already spoken prefix. Close just
     * the audible stream, so the independent written answer can still finish. */
    fun speechFailed(fallback: String) {
        if (complete || speechDone) return
        if (caption.isBlank()) caption = fallback
        speechDone = true
        publish()
    }

    fun interrupt() {
        if (complete) return
        interrupted = true
        publish()
    }

    private fun publish() = render(ReplyFrame(caption, expanded, complete, interrupted, speechDone))
}

/** An interrupted stream may consist of just the opening Markdown heading.
 * Keep the raw stream intact for continuation and completed literal answers. */
internal fun String.visibleLiveDetail(unfinished: Boolean): String {
    if (!unfinished) return this
    val token = trim()
    return if (token.length in 1..6 && token.all { it == '#' }) "" else this
}

/** A tool may return its spoken title as the first line of a longer result. */
internal fun detailAfterSummary(spoken: String, result: String): String {
    val text = result.trim()
    return if (text.substringBefore('\n').trim() == spoken.trim()) text.substringAfter('\n', "").trimStart()
        else text
}
