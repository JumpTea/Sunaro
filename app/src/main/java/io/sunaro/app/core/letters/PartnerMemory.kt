// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import io.sunaro.app.R
import io.sunaro.app.uiString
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
internal enum class MemorySource(val key: String, private val labelRes: Int) {
    MANUAL("manual", R.string.ui_memory_added_manually),
    LEARNED("learned", R.string.ui_memory_learned_from_chat),
    REVIEWED("reviewed", R.string.ui_memory_learned_from_chat_confirmed),
    EDITED_LEARNED("edited_learned", R.string.ui_memory_learned_from_chat_edited);

    val label get() = uiString(labelRes)

    companion object {
        fun fromKey(key: String): MemorySource? = entries.firstOrNull { it.key == key }
    }
}

@Serializable
internal enum class MemoryTaskScope(val key: String, private val labelRes: Int) {
    GENERAL("general", R.string.ui_memory_chat_replies),
    MAIL("mail", R.string.ui_memory_mail_drafts),
    AGENDA("agenda", R.string.ui_memory_calendar_tasks),
    RESEARCH("research", R.string.ui_memory_research_projects);

    val label get() = uiString(labelRes)

    companion object {
        private val mailCue = Regex("邮件|发信|收件|回信|拟稿|抄送|主题|mail|email", RegexOption.IGNORE_CASE)
        private val agendaCue = Regex("日程|日历|会议|提醒|待办|清单|空档|时间|calendar|schedule|todo", RegexOption.IGNORE_CASE)
        private val researchCue = Regex("研究|项目|对比|调研|论文|监测|追踪|资料|research|project", RegexOption.IGNORE_CASE)

        fun fromKey(key: String): MemoryTaskScope? = entries.firstOrNull { it.key == key }

        fun infer(text: String): MemoryTaskScope = when {
            mailCue.containsMatchIn(text) -> MAIL
            agendaCue.containsMatchIn(text) -> AGENDA
            researchCue.containsMatchIn(text) -> RESEARCH
            else -> GENERAL
        }
    }
}

@Serializable
internal data class NimMemory(
    val text: String,
    val savedAt: Long,
    val id: String = UUID.randomUUID().toString(),
    val suggested: Boolean = false,
    val source: String = "",
    val taskScope: String = ""
) {
    fun resolvedSource(): MemorySource = MemorySource.fromKey(source)
        ?: if (suggested) MemorySource.LEARNED else MemorySource.MANUAL

    fun resolvedScope(): MemoryTaskScope = MemoryTaskScope.fromKey(taskScope)
        ?: MemoryTaskScope.infer(text)
}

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
    val shareHome: Boolean = true,
    val shareWithHome: Boolean = true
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
        val entry = NimMemory(
            candidate,
            time,
            suggested = true,
            source = MemorySource.LEARNED.key,
            taskScope = MemoryTaskScope.infer(candidate).key
        )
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

    fun store(
        text: String,
        now: Long,
        original: NimMemory? = null,
        replace: List<NimMemory> = emptyList(),
        taskScope: String? = null
    ): PartnerMemory? {
        val clean = text.trim()
        if (clean.length !in 1..160 || clean.any(Char::isISOControl) || clean.hasFormat() ||
            clean.hasSeparator() || !clean.validUtf16()) return null
        if (original != null && original !in suggestions && original !in saved) return null
        if (replace != conflicts(clean, original)) return null
        val rest = saved.filterNot { it == original || it in replace }
        if (rest.size + links.size >= 16 || rest.any { it.text == clean }) return null
        val sourceKey = when {
            original != null && original in suggestions -> MemorySource.REVIEWED.key
            original != null && original in saved ->
                if (original.resolvedSource() == MemorySource.MANUAL) MemorySource.MANUAL.key
                else MemorySource.EDITED_LEARNED.key
            else -> MemorySource.MANUAL.key
        }
        val scopeKey = taskScope?.let { MemoryTaskScope.fromKey(it)?.key }
            ?: original?.taskScope?.takeIf { MemoryTaskScope.fromKey(it) != null }
            ?: MemoryTaskScope.infer(clean).key
        val entry = NimMemory(clean, now, original?.id ?: UUID.randomUUID().toString(), false, sourceKey, scopeKey)
        return copy(saved = listOf(entry) + rest, suggestions = suggestions.filterNot {
            it == original || it.text == clean || sameTopic(it.text, clean)
        })
    }

    /** Drop both directions and every individual grant in one snapshot. Undo restores the prior snapshot. */
    fun revokeAllSharing(): PartnerMemory = copy(
        shareHome = false,
        shareWithHome = false,
        links = emptyList()
    )

    fun clearByScope(scope: MemoryTaskScope): PartnerMemory = copy(
        saved = saved.filterNot { it.resolvedScope() == scope },
        suggestions = suggestions.filterNot { it.resolvedScope() == scope }
    )

    fun clearByOrigin(learnedOnly: Boolean): PartnerMemory = if (learnedOnly) {
        copy(
            saved = saved.filter { it.resolvedSource() == MemorySource.MANUAL },
            suggestions = emptyList()
        )
    } else {
        copy(saved = emptyList(), suggestions = emptyList())
    }

    fun homePreferences(grant: LetterAccess): List<String> {
        if (!grant.crossLookup || !shareWithHome || !enabled || !active(grant)) return emptyList()
        return saved.asSequence().filter {
            !it.suggested && MemorySource.fromKey(it.source) in setOf(MemorySource.MANUAL, MemorySource.REVIEWED,
                MemorySource.EDITED_LEARNED) && it.resolvedScope() == MemoryTaskScope.GENERAL &&
                MemoryTaskScope.infer(it.text) == MemoryTaskScope.GENERAL && looksLikePreference(it.text) &&
                !HomeContinuity.privateContent(it.text)
        }.map { it.text }.distinct().take(4).toList()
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
        val shared = when {
            shareHome -> facts.filter(::eligible)
            links.isNotEmpty() -> linked(facts).map { it.second }
            else -> emptyList() // Revoked or never granted. Do not even inspect Home facts.
        }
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
