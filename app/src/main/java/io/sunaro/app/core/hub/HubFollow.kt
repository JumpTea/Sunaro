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
    val latest get() = changes.last()
    val closed get() = latest.kind == UpdateKind.FINISHED || latest.kind == UpdateKind.CANCELLED
}

internal enum class Clash { NONE, TWO_NOTICES, BUSY, BOTH }

internal object FollowLogic {
    private val anchor = Regex("""[《【]([^》】\n]{3,32})[》】]""")
    private val done = Regex("""已完成|已办结|已处理完|已经提交|已提交成功|已解决|已签收|\bcompleted\b""", RegexOption.IGNORE_CASE)
    private val nudge = Regex("""催办|还没|再次提醒|请尽快|别忘了|即将到期|reminder|following up""", RegexOption.IGNORE_CASE)
    private val cancelled = Regex("""已取消|取消了|作废|无需再|不用再|取消本次|cancelled|canceled""", RegexOption.IGNORE_CASE)

    /** Pair revisions by Android notification key or a unique explicit topic in the same app/thread. */
    fun reference(item: InfoItem): String {
        val topic = anchor.findAll(item.body).singleOrNull()?.groupValues?.get(1)
        val raw = if (topic != null && item.displayTitle().isNotBlank()) {
            listOf(item.sourcePkg, item.displayTitle().take(160), topic)
        } else listOf(item.sourcePkg, item.id.substringBeforeLast(':', item.id), item.displayTitle().take(160))
        return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
            MessageDigest.getInstance("SHA-256").digest(raw.joinToString("\u0000").toByteArray())
        )
    }

    fun advance(item: InfoItem, previous: Follow?, cue: Cue, now: Long): Follow? {
        val id = reference(item)
        val prior = previous?.takeIf { it.reference == id && item.timestamp - it.latest.at in 1..DAY }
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
