// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.hub

import io.sunaro.app.core.digest.InfoItem
import kotlinx.serialization.Serializable
import java.security.MessageDigest

@Serializable
internal enum class UpdateKind { FIRST, NUDGE, MOVED, FINISHED, CANCELLED, UPDATED }

@Serializable
internal data class Change(val at: Long, val kind: UpdateKind, val from: Long?, val to: Long?)

internal data class Follow(
    val reference: String,
    val changes: List<Change>
) {
    val latest get() = changes.lastOrNull()
    val closed get() = latest?.kind == UpdateKind.FINISHED || latest?.kind == UpdateKind.CANCELLED
}

internal enum class Clash { NONE, TWO_NOTICES, BUSY, BOTH }

internal object FollowLogic {
    private val anchor = Regex("""[《【]([^》】\n]{3,32})[》】]""")
    private val done = Regex("""已完成|已办结|已处理完|已经提交|已提交成功|已解决|已签收|\bcompleted\b""", RegexOption.IGNORE_CASE)
    private val nudge = Regex("""催办|还没|再次提醒|请尽快|别忘了|即将到期|reminder|following up""", RegexOption.IGNORE_CASE)
    private val cancelled = Regex("""已取消|取消了|作废|无需再|不用再|取消本次|cancelled|canceled""", RegexOption.IGNORE_CASE)

    /** Pair revisions by Android notification key or a unique explicit topic in the same app/thread. */
    fun reference(item: InfoItem): String {
        val title = fastDisplayTitle(item.title)
        val topic = anchor.findAll(item.body).singleOrNull()?.groupValues?.get(1)
        val fields = if (topic != null && title.isNotBlank()) {
            listOf(item.sourcePkg, title.take(160), topic)
        } else listOf(item.sourcePkg, item.id.substringBeforeLast(':', item.id), title.take(160))
        val digest = MessageDigest.getInstance("SHA-256")
        val lengthBytes = ByteArray(4)
        for (field in fields) {
            val len = field.length
            lengthBytes[0] = (len ushr 24).toByte()
            lengthBytes[1] = (len ushr 16).toByte()
            lengthBytes[2] = (len ushr 8).toByte()
            lengthBytes[3] = len.toByte()
            digest.update(lengthBytes)
            val buffer = ByteArray(len * 2)
            var offset = 0
            for (ch in field) {
                val code = ch.code
                buffer[offset++] = (code ushr 8).toByte()
                buffer[offset++] = code.toByte()
            }
            digest.update(buffer)
        }
        return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(digest.digest())
    }

    // Mirrors InfoModels.stripCountSuffixes in linear time so long repeated suffixes cannot
    // trigger quadratic rescanning through the shared displayTitle helper.
    private fun fastDisplayTitle(raw: String): String {
        val clean = stripCountSuffixes(raw)
        return if (clean.isBlank()) raw else clean
    }

    private fun stripCountSuffixes(raw: String): String {
        var end = raw.length
        while (true) {
            var i = end
            while (i > 0 && isRegexSpace(raw[i - 1])) i--
            if (i == 0) break
            val close = raw[i - 1]
            if (close != ')' && close != '）') break
            i--
            while (i > 0 && isRegexSpace(raw[i - 1])) i--
            if (i < 3 || raw[i - 1] != '息' || raw[i - 2] != '消' || raw[i - 3] != '新') break
            i -= 3
            if (i >= 2 && raw[i - 1] == '上' && raw[i - 2] == '以') i -= 2
            if (i < 1 || raw[i - 1] != '条') break
            i--
            while (i > 0 && isRegexSpace(raw[i - 1])) i--
            if (i > 0 && raw[i - 1] == '+') i--
            val digitEnd = i
            while (i > 0 && isCountDigit(raw[i - 1])) i--
            if (i == digitEnd) break
            while (i > 0 && isRegexSpace(raw[i - 1])) i--
            if (i < 1) break
            val open = raw[i - 1]
            if (open != '(' && open != '（') break
            i--
            while (i > 0 && isRegexSpace(raw[i - 1])) i--
            end = i
        }
        return raw.substring(0, end).trim()
    }

    private fun isRegexSpace(ch: Char): Boolean =
        ch == ' ' || ch == '\t' || ch == '\n' || ch == '\u000B' || ch == '\u000C' || ch == '\r'

    private fun isCountDigit(ch: Char): Boolean =
        ch in '0'..'9' || ch in '\uFF10'..'\uFF19'

    fun advance(item: InfoItem, previous: Follow?, cue: Cue, now: Long): Follow? {
        val id = reference(item)
        val prior = previous?.takeIf {
            val last = it.latest
            it.reference == id && last != null && item.timestamp > last.at &&
                (last.at > Long.MAX_VALUE - DAY || item.timestamp <= last.at + DAY)
        }
        val text = item.title + " " + item.body
        val before = prior?.latest?.to
        val time = DraftParser.parse(item, now)?.start
        val kind = when {
            cancelled.containsMatchIn(text) -> UpdateKind.CANCELLED
            done.containsMatchIn(text) -> UpdateKind.FINISHED
            cue.hint == Hint.CHANGE || time != null && before != null && time != before -> UpdateKind.MOVED
            nudge.containsMatchIn(text) -> UpdateKind.NUDGE
            prior != null -> UpdateKind.UPDATED
            cue.hint == Hint.TASK || cue.hint == Hint.APPOINTMENT -> UpdateKind.FIRST
            else -> return null
        }
        val nextTime = when (kind) {
            UpdateKind.FINISHED, UpdateKind.CANCELLED -> null
            UpdateKind.NUDGE -> time ?: before
            else -> time
        }
        val chain = prior?.changes.orEmpty() + Change(item.timestamp, kind, before, nextTime)
        return Follow(id, chain.takeLast(5))
    }

    fun conflict(start: Long?, starts: Map<Long, Int>, busy: List<BusySlot>): Clash {
        if (start == null) return Clash.NONE
        val match = (starts[start] ?: 0) > 1
        val occupied = busy.any { it.contains(start) }
        return when {
            match && occupied -> Clash.BOTH
            match -> Clash.TWO_NOTICES
            occupied -> Clash.BUSY
            else -> Clash.NONE
        }
    }

    private const val DAY = 86_400_000L
}
