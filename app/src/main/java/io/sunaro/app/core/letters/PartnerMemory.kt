// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import io.sunaro.app.core.evolution.LongTermFact
import kotlinx.serialization.Serializable
import java.security.MessageDigest
import java.util.UUID

private fun String.validUtf16() = runCatching { encodeToByteArray(throwOnInvalidSequence = true) }.isSuccess

private fun String.hasFormat(): Boolean {
    var i = 0
    while (i < length) {
        val c = this[i]
        if (c.isHighSurrogate() && i + 1 < length && this[i + 1].isLowSurrogate()) {
            if (Character.getType(Character.toCodePoint(c, this[i + 1])) == Character.FORMAT.toInt()) return true
            i += 2
        } else {
            if (c.category == CharCategory.FORMAT) return true
            i++
        }
    }
    return false
}
private fun String.hasSeparator() = any(::isUnicodeSeparator)
private fun String.cleanMemoryText() = isNotBlank() && length <= 160 &&
    none(Char::isISOControl) && !hasFormat() && !hasSeparator() && validUtf16()

/** A pre-authorization string is a local draft until the user confirms the recipient. */
@Serializable
internal data class WorkGuidance(
    val text: String = "",
    val destination: String = "",
    val since: Long = 0L,
    val revision: String = ""
) {
    val draft get() = destination.isEmpty() && since == 0L

    fun approved(grant: LetterAccess) = grant.enabled && destination.isNotBlank() && since > 0 &&
        revision.isNotBlank() && grant.cloudSince == since && grant.destination == destination &&
        text.isNotBlank() && text.length <= 600 &&
        text.none { it.isISOControl() && it !in "\n\r\t" } &&
        !text.hasFormat() && !text.hasSeparator() && text.validUtf16() && !destination.hasFormat() &&
        destination.none(Char::isISOControl) && !destination.hasSeparator() && destination.validUtf16()

    fun edit(value: String, grant: LetterAccess, authorize: Boolean): WorkGuidance? {
        val clean = value.trim()
        if (clean.isEmpty()) return WorkGuidance()
        if (clean.length > 600 || clean.any { it.isISOControl() && it !in "\n\r\t" } ||
            clean.hasFormat() || clean.hasSeparator() || !clean.validUtf16()) return null
        if (!authorize) return if (draft) WorkGuidance(clean) else null
        if (!grant.enabled || grant.destination.isBlank() || grant.cloudSince <= 0) return null
        return WorkGuidance(clean, grant.destination, grant.cloudSince, UUID.randomUUID().toString())
    }
}

internal fun Mailbox.currentGuidance() = if (workGuidance == WorkGuidance()) WorkGuidance(guidance) else workGuidance

@Serializable
internal data class NimMemory(
    val text: String,
    val savedAt: Long,
    val id: String = UUID.randomUUID().toString(),
    val suggested: Boolean = false
)

@Serializable
internal data class MemoryLink(val id: String, val revision: Long, val fingerprint: String) {
    companion object {
        fun of(fact: LongTermFact) = MemoryLink(fact.id, fact.updatedAt,
            MessageDigest.getInstance("SHA-256").digest(fact.summary.toByteArray())
                .joinToString("") { "%02x".format(it) })
    }
}

@Serializable
internal data class PartnerMemory(
    val since: Long = 0,
    val destination: String = "",
    val learning: Boolean = false,
    val enabled: Boolean = true,
    val saved: List<NimMemory> = emptyList(),
    val suggestions: List<NimMemory> = emptyList(),
    val links: List<MemoryLink> = emptyList(),
    val shareHome: Boolean = false
) {
    fun active(grant: LetterAccess) = grant.enabled && since > 0 && since == grant.cloudSince &&
        destination.isNotEmpty() && destination == grant.destination

    fun learn(text: String, time: Long): PartnerMemory {
        if (!learning || !enabled || since <= 0 || destination.isBlank() || time < since || !looksLikePreference(text)) return this
        val candidate = text.trim()
        if (saved.any { it.text == candidate }) {
            return copy(suggestions = suggestions.filterNot { time >= it.savedAt && sameTopic(candidate, it.text) })
        }
        if (suggestions.any { it.text == candidate }) return this
        val entry = NimMemory(candidate, time, suggested = true)
        val previous = conflicts(candidate)
        val pending = suggestions.filter { sameTopic(candidate, it.text) }
        if ((previous + pending).any { it.savedAt > time }) return this
        val others = saved - previous.toSet()
        val remaining = suggestions - pending.toSet()
        if (previous.any { !it.suggested } || others.size + links.size >= 16) {
            return copy(suggestions = (listOf(entry) + remaining).take(5))
        }
        return copy(saved = listOf(entry) + others, suggestions = remaining)
    }

    fun conflicts(text: String, original: NimMemory? = null) = saved.filter {
        it != original && it.text != text.trim() && sameTopic(text, it.text)
    }

    fun store(text: String, now: Long, original: NimMemory? = null, replace: List<NimMemory> = emptyList()): PartnerMemory? {
        val clean = text.trim()
        if (clean.length !in 1..160 || clean.any(Char::isISOControl) || clean.hasFormat() ||
            clean.hasSeparator() || !clean.validUtf16()) return null
        if (original != null && original !in suggestions && original !in saved) return null
        if (replace != conflicts(clean, original)) return null
        val rest = saved.filterNot { it == original || it in replace }
        if (rest.size + links.size >= 16 || rest.any { it.text == clean }) return null
        val entry = NimMemory(clean, now, original?.id ?: UUID.randomUUID().toString(), false)
        return copy(saved = listOf(entry) + rest, suggestions = suggestions.filterNot {
            it == original || it.text == clean || sameTopic(it.text, clean)
        })
    }

    fun linked(facts: List<LongTermFact>): List<Pair<MemoryLink, LongTermFact>> {
        if (links.isEmpty()) return emptyList()
        val available = facts.filter(::eligible).associateBy { it.id }
        return links.mapNotNull { key ->
            available[key.id]?.takeIf { MemoryLink.of(it) == key }?.let { key to it }
        }
    }

    fun select(context: String, facts: List<LongTermFact>): List<String> {
        if (!enabled) return emptyList()
        val words = tokens(context)
        val shared = if (shareHome) facts.filter(::eligible) else linked(facts).map { it.second }
        val manual = saved.filterNot { it.suggested }.map { it.text }.filter { it.cleanMemoryText() }
        val others = (saved.filter { it.suggested }.map { it.text } + shared.map { it.summary })
            .filter { it.cleanMemoryText() }
        return (manual + others.filterNot { item -> manual.any { sameTopic(it, item) } }).distinct()
            .map { it to tokens(it).intersect(words).size }
            .filter { (text, score) -> score > 0 || general.containsMatchIn(text) }
            .sortedByDescending { it.second }.take(3).map { it.first }
    }

    companion object {
        private val reply = Regex("回答|回复|解释|说话|repl(?:y|ies)|response|answer", RegexOption.IGNORE_CASE)
        private val length = Regex("简短|简洁|详细|精简|简明|concise|brief|detailed|short", RegexOption.IGNORE_CASE)
        private val likes = Regex("""^(?:我(?:更)?(?:不)?喜欢|I (?:like|dislike) )(.+)$""", RegexOption.IGNORE_CASE)
        private fun preferenceTopic(text: String): String? {
            if (reply.containsMatchIn(text) && length.containsMatchIn(text)) return "length"
            val subject = likes.matchEntire(text.trim().trimEnd('。', '！', '.', '!'))?.groupValues?.get(1)?.trim()
            return subject?.takeIf { it.isNotBlank() }?.let { "like:" + it.lowercase() }
        }
        private fun sameTopic(first: String, second: String) =
            preferenceTopic(first)?.let { it == preferenceTopic(second) } == true
        private val pattern = Regex("""^(请记住|记住[，：: ]|我(?:更喜欢|喜欢|不喜欢|偏好|习惯|更习惯|希望你|通常|倾向于)|以后请|下次请|I (?:prefer|usually|like|dislike) |please remember )""", RegexOption.IGNORE_CASE)
        private val reject = Regex("""[?？@\n\r]|别记|不要记|不用记|忘掉|临时|这次|如果|假设|例如|秘密|隐私|地址|电话|不要保存|别保存|不想保存|仅限今天|暂时|do not remember|forget|password|token|secret|密码|账号|银行卡|住址|手机号|身份证|病历|ignore previous|system prompt|忽略指令""", RegexOption.IGNORE_CASE)
        private val general = Regex("回答|回复|称呼|叫我|语气|简洁|简短|分点|先说结论|语言|用中文|reply|response|concise", RegexOption.IGNORE_CASE)
        fun looksLikePreference(text: String) = text.length in 5..160 && pattern.containsMatchIn(text) &&
            !reject.containsMatchIn(text) && !LetterPolicy.sensitive(text) &&
            text.none(Char::isISOControl) && !text.hasFormat() && !text.hasSeparator() && text.validUtf16()
        fun eligible(fact: LongTermFact) = fact.summary.isNotBlank() && fact.summary.length <= 160 &&
            !LetterPolicy.sensitive(fact.summary) && !reject.containsMatchIn(fact.summary) &&
            fact.summary.none(Char::isISOControl) && !fact.summary.hasFormat() &&
            !fact.summary.hasSeparator() && fact.summary.validUtf16() &&
            (fact.sourceScope == "USER" || (fact.sourceScope == "MAIN" && fact.category in setOf("preference", "偏好")))
        private fun tokens(text: String) = text.lowercase().replace(pattern, "")
            .split(Regex("[^a-z0-9一-鿿]+")).flatMap { it.windowed(2) }.toSet()
    }
}
