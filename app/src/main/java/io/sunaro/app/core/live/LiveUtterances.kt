// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.live

/** Only a committed segment of the user's microphone stream can produce this event. */
internal data class SpokenTurn(val id: String, val text: String) {
    override fun toString() = "SpokenTurn(redacted)"
}

/**
 * The realtime service's ASR endpoint is the first gate. A pause after a
 * conjunction can still be sent as a completed transcription, so retain the
 * prefix. Never interpret a VAD onset, local preview or model text as consent.
 * Access from the single session event loop.
 */
internal class LiveUtterances(private val elapsedMs: () -> Long = { System.nanoTime() / 1_000_000L }) {
    private class Segment(val audibleFrom: Int) {
        val preview = StringBuilder()
        var committed = false
        var final: String? = null
        var since: Long? = null
        var echo = ""
    }

    private val active = linkedMapOf<String, Segment>()
    private val seen = mutableSetOf<String>()
    private var tail = ""
    private var tailAt = 0L
    private var prefix = ""
    private var prefixSince: Long? = null
    val partial: String get() = active.values.fold(prefix) { body, item ->
        join(body, item.final ?: item.preview.toString())
    }
    val pending get() = active.isNotEmpty() || prefix.isNotEmpty()

    fun started(id: String, playing: String = "") {
        if (id.isBlank() || id in seen) return
        check(active.size < 12 && seen.size < 16_384)
        seen.add(id)
        prefixSince = null
        active[id] = Segment((playing.length - ECHO_LEAD).coerceAtLeast(0)).apply { echo = recentTail() }
    }

    // VAD onset and the final transcript travel independently of playback.
    // Bind the audible tail to an overlapping segment, not to the time its
    // final arrives. Never compare against queued or unspoken model text.
    fun playbackEnded(audible: String) {
        tail = audible.takeLast(ECHO_CHARS).speechKey()
        tailAt = elapsedMs()
        active.values.forEach { it.echo = it.overlap(audible) }
    }

    private fun Segment.overlap(audible: String) =
        audible.substring(maxOf(audibleFrom.coerceAtMost(audible.length), audible.length - ECHO_CHARS)).speechKey()

    private fun recentTail(): String {
        if (tail.isNotEmpty() && elapsedMs() - tailAt !in 0L..ECHO_WINDOW_MS) tail = ""
        return tail
    }

    fun committed(id: String, playing: String = ""): SpokenTurn? {
        val segment = active[id]?.takeUnless { it.committed } ?: return null
        segment.committed = true
        segment.since = null
        return resolve(playing)
    }

    fun expectsCommit(id: String) = active[id]?.committed == false
    fun expectsFinal(id: String) = active[id]?.let { it.final == null } == true

    fun delta(id: String, delta: String) {
        val segment = active[id] ?: return
        if (segment.final == null && segment.preview.length < MAX_TEXT) {
            segment.preview.append(delta.take(MAX_TEXT - segment.preview.length))
        }
    }

    fun preview(id: String, text: String) {
        active[id]?.takeIf { it.final == null }?.preview?.apply {
            clear()
            append(text.take(MAX_TEXT))
        }
    }

    fun completed(id: String, text: String, playing: String = ""): SpokenTurn? {
        val segment = active[id] ?: return null
        if (segment.final != null) return null
        check(text.length <= MAX_TEXT)
        segment.final = text.trim()
        segment.since = null
        return resolve(playing)
    }

    private fun resolve(playing: String): SpokenTurn? {
        // ASR finals may arrive out of order. Do not dispatch the first clause of
        // an already audible correction, even when it was a complete command.
        if (active.values.any { !it.committed || it.final == null }) return null
        val turnId = active.keys.last()
        val segments = active.values.toList()
        active.clear()
        // Check both the combined echo (one sentence split by VAD) and each
        // segment (speaker leakage immediately followed by the user's words).
        // Do not let a spoken example supply the verb of a new instruction.
        val raw = segments.fold("") { body, segment -> join(body, checkNotNull(segment.final)) }
        val all = raw.speechKey()
        if (all.length >= 4 && liveControl(raw) != LiveControl.STOP &&
            segments.any { all in it.echo || all in it.overlap(playing) }) return null
        val heard = if (segments.size == 1) raw else segments.fold("") { body, segment ->
            val part = checkNotNull(segment.final)
            val key = part.speechKey()
            val echo = key.length >= 4 && liveControl(part) != LiveControl.STOP &&
                !correction.containsMatchIn(part) && (key in segment.echo || key in segment.overlap(playing))
            if (key.isEmpty() || fillers.matches(key) || echo) body else join(body, part)
        }
        val normalized = heard.speechKey()
        if (normalized.isEmpty() || fillers.matches(normalized)) return null
        if (liveControl(heard) != null || liveMode(heard) != null || abandon.matches(normalized)) {
            prefix = ""
            return SpokenTurn(turnId, heard)
        }
        val combined = join(prefix, heard)
        prefix = ""
        if (combined.length > MAX_TEXT) return null
        val phrase = combined.trimEnd('。', '.', '!', '！', '…', ' ')
        if (incomplete.containsMatchIn(phrase) || combined.endsWith("…") || combined.endsWith("...")) {
            prefix = combined.trimEnd('。', '.', '…', ' ')
            return null
        }
        return SpokenTurn(turnId, combined)
    }

    fun reset() {
        active.clear()
        tail = ""
        prefix = ""
        prefixSince = null
    }

    enum class Timeout { NONE, ABANDONED, STALLED }

    /** A partial phrase can expire, but it can never turn into an actionable command on a timer. */
    fun checkTimeout(now: Long): Timeout {
        recentTail()
        if (active.isEmpty() && prefix.isNotEmpty()) {
            val start = prefixSince ?: now.also { prefixSince = it }
            if (now - start >= 8_000L) {
                reset()
                return Timeout.ABANDONED
            }
        }
        for (segment in active.values) {
            if (segment.committed && segment.final != null) continue
            val start = segment.since ?: now.also { segment.since = it }
            val limit = if (segment.committed || segment.final != null) 12_000L else 90_000L
            if (now - start >= limit) return Timeout.STALLED
        }
        return Timeout.NONE
    }

    private fun String.speechKey() = lowercase().filter(Char::isLetterOrDigit)

    private fun join(a: String, b: String): String {
        if (a.isEmpty() || b.isEmpty()) return a + b
        return if (a.last().lowercaseChar() in 'a'..'z' && b.first().lowercaseChar() in 'a'..'z') "$a $b" else a + b
    }

    private companion object {
        const val ECHO_WINDOW_MS = 800L
        const val ECHO_CHARS = 320
        const val ECHO_LEAD = 56
        const val MAX_TEXT = 4096
        val abandon = Regex("""算了|不用了|取消|先别发了?|不发了|重来|取消发送|cancel|nevermind|forgetit""")
        val correction = Regex("""别|不要|不对|取消|算了|先等|改成|重来|\b(?:don't|no|wait|actually|cancel|instead|never)\b""",
            RegexOption.IGNORE_CASE)
        val fillers = Regex("""(?:嗯|啊|呃|唔|额|噢|哦|咳|那个|就是|uh|um|hmm|mhm)++""")
        val incomplete = Regex(
            """(?:[，,、：:]|还需要|还得|还要|我想|我想要|我需要|我要|请帮我|帮我|比如说|接下来我|如果|要是|""" +
                """然后|因为|但是|还有|以及|能不能帮我|我想问|发给|就说|回复第|改成|我打算|我准备|""" +
                """(?:回复?|回一下)(?:第[一二三四五六七八九十0-9]+封|这封|刚才那封)(?:邮件)?(?:[，, ]?(?:说|告诉他|告诉她))?|""" +
                """^(?:帮我|请帮我|请)?(?:回复|发邮件给|提醒我|记一下|我想知道|我想问一下|如果说)|""" +
                """\b(?:and|or|but|then|because|if|to|i need|i want|could you|can you|please send|saying))$""",
            RegexOption.IGNORE_CASE
        )
    }
}
