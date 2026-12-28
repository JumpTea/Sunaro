// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import kotlinx.serialization.Serializable
import java.util.UUID

/**
 * Only the encrypted mailbox holds the undelivered text. No future bubble, research offer
 * or thought answer is visible in the inbox until its own transaction succeeds.
 */
@Serializable
internal data class PendingLetters(
    val id: String,
    val due: Long,
    val started: Long,
    val remaining: List<String>,
    val proactive: Boolean,
    val grant: LetterAccess,
    val sources: List<String> = emptyList(),
    val thread: String = "",
    val related: List<String> = emptyList(),
    val offer: ResearchOffer? = null,
    val homeFacts: List<MemoryLink> = emptyList(),
    val suggestedList: String = "",
    val expiresAt: Long = Long.MAX_VALUE,
    val textReplyTo: Long? = null
) {
    private fun currentThread(box: Mailbox): Boolean {
        if (thread.isEmpty()) return true
        val focus = box.thoughts.find { it.id == thread } ?: return false
        return focus.stage in setOf(ThoughtStage.SHARED, ThoughtStage.WAITING) &&
            focus.linked == related && related.all { key ->
                box.thoughts.any { it.id == key && it.stage !in setOf(ThoughtStage.QUIET, ThoughtStage.RESOLVED) }
            }
    }

    fun valid(box: Mailbox, time: Long, access: LetterAccess, exists: (String) -> Boolean): Boolean =
        remaining.size in 1..2 && remaining.all(::cleanText) &&
            (suggestedList.isEmpty() || cleanText(suggestedList)) &&
            started > 0 && time >= started && time - started <= MAX_AGE &&
            due > started && due - started <= MAX_AGE &&
            maxOf(due, time) <= expiresAt &&
            access.enabled && grant.sameSources(access) && sources.all { access.watchesHome && exists(it) } &&
            (!proactive || (!box.paused &&
                runCatching { LetterPolicy.daytime(time) }.getOrNull() == time)) &&
            box.messages.lastOrNull { it.taskId.isEmpty() }?.dispatch == id && currentThread(box)

    private fun cleanText(text: String) = text.isNotBlank() && text.length <= 360 &&
        text.none(Char::isISOControl) && cleanLetterText(text) == text &&
        runCatching { text.encodeToByteArray(throwOnInvalidSequence = true) }.isSuccess

    /** No catch-up burst after sleep. Even a late worker only delivers one letter. */
    fun advance(box: Mailbox, now: Long): Mailbox {
        if (now < due || remaining.isEmpty()) return box
        val text = cleanLetterText(remaining.first())
        val last = remaining.size == 1
        val list = if (last) cleanLetterText(suggestedList).takeIf { it.isNotBlank() }.orEmpty() else ""
        val line = Letter(text, now, proactive = proactive, thread = thread, offer = offer.takeIf { last },
            fromHome = sources.isNotEmpty(), dispatch = id, suggestedList = list,
            textReplyTo = textReplyTo.takeIf { last })
        val next = if (last) null else copy(due = nextTime(now, text), remaining = remaining.drop(1))
        val notes = if (thread.isEmpty()) box.thoughts else box.thoughts.map {
            if (it.id != thread) it else it.copy(answer = it.answer + "\n" + text, updated = now)
        }
        return box.append(listOf(line)).copy(pending = next, unread = true, thoughts = notes)
    }

    companion object {
        private const val MAX_AGE = 30 * LetterPolicy.MINUTE

        // Give the recipient a chance to respond. A new turn invalidates the outstanding delivery.
        fun nextTime(now: Long, text: String): Long {
            val delay = 1_850L + text.length.coerceAtMost(70) * 55L
            return if (now > Long.MAX_VALUE - delay) Long.MAX_VALUE else now + delay
        }
    }
}

internal fun isUnicodeSeparator(c: Char) = c == '\u2028' || c == '\u2029'

/** Drops forbidden controls/FORMAT/separators and malformed surrogates, keeping ordinary line breaks. */
internal fun cleanLetterText(text: String): String = buildString(text.length) {
    var i = 0
    while (i < text.length) {
        val c = text[i]
        when {
            c.isHighSurrogate() -> {
                if (i + 1 < text.length && text[i + 1].isLowSurrogate()) {
                    val type = Character.getType(Character.toCodePoint(c, text[i + 1]))
                    if (type != Character.FORMAT.toInt() && type != Character.LINE_SEPARATOR.toInt() &&
                        type != Character.PARAGRAPH_SEPARATOR.toInt()) append(c).append(text[i + 1])
                    i += 2
                } else i++
            }
            c.isLowSurrogate() -> i++
            c.isISOControl() && c !in "\r\n\t" -> i++
            c.category == CharCategory.FORMAT || isUnicodeSeparator(c) -> i++
            else -> {
                append(c)
                i++
            }
        }
    }
}

internal fun LetterAccess.sameSources(other: LetterAccess) =
    independentChat == other.independentChat && since == other.since &&
        destination == other.destination && cloudSince == other.cloudSince &&
        reflectSince == other.reflectSince && homeHistorySince == other.homeHistorySince &&
        noteSearchEnabled == other.noteSearchEnabled

internal fun Mailbox.receiveFirst(
    reply: PartnerReply,
    time: Long,
    grant: LetterAccess,
    proactive: Boolean = false,
    sources: List<String> = emptyList(),
    thought: Thought? = null,
    expiresAt: Long = Long.MAX_VALUE,
    textReplyTo: Long? = null
): Mailbox {
    val lines = reply.lines.map(::cleanLetterText).filter { it.isNotBlank() }.take(3)
    val first = lines.firstOrNull() ?: return this
    val checklist = cleanLetterText(reply.checklist).takeIf { it.isNotBlank() }.orEmpty()
    val thread = thought?.id.orEmpty()
    val homes = sources.filter { it.isNotBlank() }.distinct()
    val dispatch = UUID.randomUUID().toString()
    val pending = if (lines.size == 1) null else PendingLetters(
        dispatch, PendingLetters.nextTime(time, first), time, lines.drop(1).take(2),
        proactive, grant, homes, thread, thought?.linked.orEmpty(), reply.offer,
        suggestedList = checklist, expiresAt = expiresAt, textReplyTo = textReplyTo
    )
    val line = Letter(first, time, proactive = proactive, thread = thread,
        offer = reply.offer.takeIf { pending == null }, dispatch = dispatch, fromHome = homes.isNotEmpty(),
        suggestedList = checklist.takeIf { pending == null }.orEmpty(),
        textReplyTo = textReplyTo.takeIf { pending == null })
    return append(listOf(line)).copy(unread = true, pending = pending)
}
