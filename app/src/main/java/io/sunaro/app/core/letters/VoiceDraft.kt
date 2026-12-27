// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

/** A recognition result can only send after an arrow press in this same foreground turn. */
internal class VoiceDraft {
    enum class Action { EDIT, PAUSE, SEND }
    data class Result(val text: String, val send: Boolean)
    private var segments = ""
    private var action: Action? = null
    private var open = false
    private var closed = false
    var token = 0
        private set

    fun begin(): Int {
        check(!closed && !open)
        open = true
        action = null
        return ++token
    }

    fun request(next: Action): Boolean {
        if (!open || closed || action != null) return false
        action = next
        return true
    }

    fun finish(id: Int, words: String?): Result? {
        if (closed || !open || id != token) return null
        open = false
        val addition = words?.trim().orEmpty()
        if (addition.isBlank() || addition.length > 600 ||
            addition.any { it.isISOControl() && it !in "\t\n\r" } ||
            runCatching { addition.encodeToByteArray(throwOnInvalidSequence = true) }.isFailure)
            return review()
        val joined = if (segments.isEmpty()) addition else segments + "\n" + addition
        if (joined.length > 600) return review()
        segments = joined
        if (action == Action.PAUSE) return null
        return review(action == Action.SEND)
    }

    fun review(send: Boolean = false): Result? {
        if (closed || open) return null
        closed = true
        if (segments.isBlank()) return null
        val outcome = VoiceContinuity.assess(segments)
        // Unclear speech never auto-sends; mail confirmations never auto-send either.
        if (outcome.quality == TranscriptQuality.UNCLEAR) return Result(segments, send = false)
        val text = if (outcome.corrected) outcome.text else segments
        return Result(text, send && !isMailConfirmation(text))
    }

    private fun isMailConfirmation(value: String): Boolean {
        val confirms = setOf("确认发送", "确认发送这封邮件")
        fun normalized(text: String) = text.filter { it.isLetterOrDigit() }
        return normalized(value) in confirms ||
            value.lineSequence().any { normalized(it) in confirms }
    }

    fun cancel() {
        closed = true
        open = false
        segments = ""
    }
}
