// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
internal enum class ThoughtStage { OPEN, CONSIDERING, SHARED, WAITING, QUIET, RESOLVED, INTERRUPTED, DEFERRED, INCLUDED }

@Serializable
internal data class Thought(
    val source: String,
    val text: String,
    val created: Long,
    val due: Long,
    val id: String = UUID.randomUUID().toString(),
    val stage: ThoughtStage = ThoughtStage.OPEN,
    val updated: Long = created,
    val attempts: Int = 0,
    val answer: String = "",
    val linked: List<String> = emptyList(),
    val userAsked: Boolean = false
) {
    val topic get() = LetterPolicy.topic(text)
    val pending get() = due > 0 && stage in setOf(ThoughtStage.OPEN, ThoughtStage.DEFERRED)
    val expiresAt get() = if (userAsked) Long.MAX_VALUE else LocalInitiative.expiresAt(text, created)
}

internal enum class Feedback { CONTINUE, SOLVED, LESS, RESET, FORGET }
internal data class Insight(val stage: ThoughtStage, val lines: List<String> = emptyList(), val offer: ResearchOffer? = null)

/** Local evidence selection. No model-generated code, permission changes or outside actions. */
internal object Reflection {
    private const val HOUR = 60 * LetterPolicy.MINUTE
    private val filler = Regex("我想|我在|今天|明天|打算|计划|继续|希望|准备|有点|怎么|不知道|能不能|一个|一下|这个|还是|需要|想要|选择|什么|可以")
    private val irrelevant = Regex("^(好的?|谢谢|收到|再见|没事|嗯+|行|晚安|你好|ok|thanks)[。！! ]*$", RegexOption.IGNORE_CASE)

    private val constraint = Regex("每天只有|每天只能|最多只有|预算只有|预算不超过|只剩下|时间有限|只能抽出|只有.{1,5}(分钟|小时|元)")

    private fun tokens(text: String) = text.lowercase().replace(filler, " ")
        .split(Regex("[^a-z0-9一-龥]+")).flatMap { it.windowed(2) }.toSet()

    private fun distance(a: Long, b: Long): Long {
        if (a >= b) {
            val diff = a - b
            return if (diff < 0) Long.MAX_VALUE else diff
        }
        val diff = b - a
        return if (diff < 0) Long.MAX_VALUE else diff
    }

    private fun addClamped(time: Long, delta: Long): Long = when {
        delta > 0 && time > Long.MAX_VALUE - delta -> Long.MAX_VALUE
        delta < 0 && time < Long.MIN_VALUE - delta -> Long.MIN_VALUE
        else -> time + delta
    }

    fun similarity(left: String, right: String): Double {
        val a = tokens(left)
        val b = tokens(right)
        val common = a.intersect(b).size
        return if (common == 0) 0.0 else common.toDouble() / (a.size + b.size - common)
    }

    fun related(box: Mailbox, focus: Thought): List<Thought> =
        box.thoughts.asSequence().filter {
            it.id != focus.id && it.stage !in setOf(ThoughtStage.RESOLVED, ThoughtStage.QUIET) &&
                it.topic !in box.reduced && distance(it.created, focus.created) <= 72 * HOUR
        }.map {
            val recentConstraint = it.source == focus.source && distance(it.created, focus.created) <= HOUR &&
                ((constraint.containsMatchIn(it.text) && focus.topic > 0) ||
                    (constraint.containsMatchIn(focus.text) && it.topic > 0))
            it to maxOf(if (recentConstraint) .2 else 0.0, similarity(it.text, focus.text))
        }.filter { it.second >= .12 }
            .sortedByDescending { it.second }.take(2).map { it.first }.toList()

    fun add(box: Mailbox, input: String, source: String, at: Long, access: LetterAccess): Mailbox {
        if (!access.reflects || at < access.reflectSince || !access.allows(source, at)) return box
        val text = input.trim()
        if (text.isEmpty() || irrelevant.matches(text) || LetterPolicy.sensitive(text)) return box
        val kind = LetterPolicy.topic(text)
        if (kind < 0) {
            val candidates = box.thoughts.filter { it.source == source && it.created <= at &&
                it.stage !in setOf(ThoughtStage.RESOLVED, ThoughtStage.QUIET, ThoughtStage.INTERRUPTED) }
            val latest = candidates.maxWithOrNull(compareBy<Thought> { similarity(it.text, text) }
                .thenBy { it.created }) ?: return box
            return feedback(box, latest.id, Feedback.SOLVED, at)
        }
        if (box.paused || kind == 0 && ((text.length < 8 && !constraint.containsMatchIn(text)) ||
                access.destination.isEmpty())) return box
        val snippet = text.take(220).dropLastWhile(Char::isHighSurrogate)
        if (box.thoughts.any { it.text == snippet && at <= it.expiresAt && distance(at, it.created) < 36 * HOUR }) return box
        val time = LetterPolicy.queue(box.cleared(), snippet, source, at, access).due
        if (time == 0L) return box
        val item = Thought(source, snippet, at, if (kind in box.reduced) 0 else time,
            stage = if (kind in box.reduced) ThoughtStage.QUIET else ThoughtStage.OPEN)
        val list = (listOf(item) + box.thoughts).filter { distance(at, it.created) <= 7 * 24 * HOUR }
        return box.copy(thoughts = list.take(12))
    }

    fun feedback(box: Mailbox, id: String, action: Feedback, at: Long): Mailbox {
        if (action == Feedback.RESET) return box.copy(reduced = emptySet())
        val chosen = box.thoughts.find { it.id == id } ?: return box
        if (action == Feedback.FORGET) return box.copy(thoughts = box.thoughts.filterNot { it.id == id }
            .map { it.copy(linked = it.linked - id) })
        if (action == Feedback.CONTINUE && (chosen.stage == ThoughtStage.CONSIDERING ||
                chosen.stage == ThoughtStage.RESOLVED || chosen.userAsked || box.paused)) return box
        val reduced = if (action == Feedback.LESS) box.reduced + chosen.topic else box.reduced
        val thoughts = box.thoughts.map {
            when {
                it.id == id && action == Feedback.CONTINUE -> it.copy(stage = ThoughtStage.OPEN, userAsked = true,
                    due = LetterPolicy.daytime(addClamped(at, 5 * LetterPolicy.MINUTE)), updated = at)
                action == Feedback.LESS && it.topic == chosen.topic && it.stage != ThoughtStage.RESOLVED ->
                    it.copy(stage = ThoughtStage.QUIET, due = 0, updated = at, userAsked = false)
                action == Feedback.SOLVED && it.id in chosen.linked && it.stage == ThoughtStage.INCLUDED ->
                    it.copy(stage = ThoughtStage.QUIET, due = 0, updated = at)
                it.id == id -> it.copy(stage = ThoughtStage.RESOLVED, due = 0, updated = at)
                else -> it
            }
        }
        return box.copy(thoughts = thoughts, reduced = reduced)
    }

    fun next(box: Mailbox, now: Long): Thought? = box.thoughts.filter {
        it.pending && distance(now, it.updated) <= 72 * HOUR && now <= it.expiresAt
    }
        .sortedWith(compareBy<Thought> { maxOf(now, it.due) }
            .thenByDescending { it.userAsked }.thenByDescending { related(box, it).size }
            .thenByDescending { it.topic == 1 }.thenBy { it.created }).firstOrNull()

    fun wake(box: Mailbox, time: Long): Long {
        if (box.paused) return 0L
        val item = next(box, time) ?: return 0L
        val cooldown = if (item.userAsked) 5 else 90
        return LetterPolicy.daytime(maxOf(time, item.due, addClamped(box.lastAttempt, cooldown * LetterPolicy.MINUTE)))
    }

    fun decode(raw: String?, box: Mailbox): Insight {
        if (raw.isNullOrBlank()) return Insight(ThoughtStage.INTERRUPTED)
        val tag = raw.trim().substringBefore('\n').trim()
        if (tag.startsWith("RESEARCH_")) {
            val reply = PartnerReply.parse(raw)
            val offer = reply.offer ?: return Insight(ThoughtStage.INTERRUPTED)
            if (box.messages.takeLast(12).any { it.offer?.query == offer.query || it.text in reply.lines })
                return Insight(ThoughtStage.QUIET)
            return Insight(ThoughtStage.SHARED, reply.lines, offer)
        }
        val stage = when (tag) {
            "SILENT" -> return Insight(ThoughtStage.QUIET)
            "RESOLVED" -> return Insight(ThoughtStage.RESOLVED)
            "WAIT" -> return Insight(ThoughtStage.DEFERRED)
            "ASK" -> ThoughtStage.WAITING
            "IDEA" -> ThoughtStage.SHARED
            else -> return Insight(ThoughtStage.INTERRUPTED)
        }
        val lines = LetterPolicy.split(raw.trim().substringAfter('\n', "")).filter { line ->
            box.messages.takeLast(12).none { it.text == line || similarity(it.text, line) >= .75 }
        }
        return if (lines.isEmpty()) Insight(ThoughtStage.QUIET) else Insight(stage, lines)
    }
}
