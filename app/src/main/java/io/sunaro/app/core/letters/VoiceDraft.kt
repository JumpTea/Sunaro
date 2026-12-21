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
        // Voice transcription must never serve as authorization to send an email.
        return segments.takeIf { it.isNotBlank() }?.let { Result(it, send && !isMailConfirmation()) }
    }

    private fun isMailConfirmation(): Boolean {
        val confirms = setOf("确认发送", "确认发送这封邮件")
        fun normalized(value: String) = value.filter { it.isLetterOrDigit() }
        return normalized(segments) in confirms ||
            segments.lineSequence().any { normalized(it) in confirms }
    }

    fun cancel() {
        closed = true
        open = false
        segments = ""
    }
}
