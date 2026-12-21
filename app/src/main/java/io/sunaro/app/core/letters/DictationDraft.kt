// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

/** One foreground utterance. A final recognition callback only opens review. */
internal class DictationDraft(private val original: String) {
    private enum class Stage { NEW, LISTENING, REVIEW, CLOSED }
    private var stage = Stage.NEW

    fun start(api: Int, available: Boolean, permission: Boolean, foreground: Boolean, bundled: Boolean = false): Boolean {
        if (stage != Stage.NEW || (api < 31 && !bundled) || !available || !permission || !foreground) return false
        stage = Stage.LISTENING
        return true
    }

    fun review(finalText: String?): String? {
        if (stage != Stage.LISTENING) return null
        val text = finalText?.takeIf { it.length <= 4000 && acceptable(it) }?.trim()?.takeIf(::valid)
        stage = if (text == null) Stage.CLOSED else Stage.REVIEW
        return text
    }

    fun matches(current: String) = current == original

    fun proposal(current: String, edited: String): String? {
        if (stage != Stage.REVIEW || !matches(current) || edited.length > 4000 || !acceptable(edited)) return null
        val addition = edited.trim().takeIf(::valid) ?: return null
        val separator = if (current.isEmpty() || current.endsWith('\n')) "" else "\n"
        return (current + separator + addition).takeIf { it.length <= 600 && valid(it) }
    }

    fun confirm(current: String, edited: String): String? =
        proposal(current, edited)?.also { cancel() }

    fun cancel() {
        stage = Stage.CLOSED
    }

    private fun forbidden(text: String) = text.any {
        (it.isISOControl() && it !in "\t\n\r") || isBidiControlChar(it)
    }

    private fun acceptable(text: String) = !forbidden(text) &&
        runCatching { text.encodeToByteArray(throwOnInvalidSequence = true) }.isSuccess

    private fun valid(text: String) = text.isNotBlank() && acceptable(text)
}
