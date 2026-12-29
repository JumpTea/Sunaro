// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.brain

import kotlinx.serialization.Serializable

/** A closed set, not a second free-text transcript. No message content or model output is copied. */
@Serializable
internal enum class ReplyPreference(val category: Category, val label: String) {
    CHINESE(Category.LANGUAGE, "用中文回答"),
    TRADITIONAL(Category.LANGUAGE, "用繁体中文回答"),
    ENGLISH(Category.LANGUAGE, "用英文回答"),
    JAPANESE(Category.LANGUAGE, "用日语回答"),
    SHORT(Category.LENGTH, "回答简短一些"),
    DETAILED(Category.LENGTH, "回答详细一些"),
    CONCLUSION(Category.STRUCTURE, "先说结论"),
    STEPS(Category.STRUCTURE, "分步骤说明"),
    LIST(Category.STRUCTURE, "分点回答"),
    CASUAL(Category.TONE, "语气自然轻松"),
    FORMAL(Category.TONE, "语气正式一些"),
    NO_EMOJI(Category.EMOJI, "不用表情符号"),
    EMOJI(Category.EMOJI, "适当使用表情符号");

    enum class Category { LANGUAGE, LENGTH, STRUCTURE, TONE, EMOJI }
}

@Serializable
internal data class ReplyPreferences(
    val enabled: Boolean = false,
    val learned: List<ReplyPreference> = emptyList()
) {
    fun valid() = learned.size <= ReplyPreference.Category.entries.size &&
        learned.distinctBy { it.category }.size == learned.size && (enabled || learned.isEmpty())

    fun observe(user: String): ReplyPreferences {
        if (!enabled || user.length !in 4..96 || user.any { it.isISOControl() }) return this
        val input = user.trim().trimEnd('。', '！', '!', '.').replace(" ", "").lowercase()
        val prefix = intent.find(input) ?: return this
        val parts = input.drop(prefix.value.length).split('，', ',', '、')
        if (parts.size !in 1..3) return this
        val choices = parts.map { recognize(it) ?: return this }
        if (choices.distinctBy { it.category }.size != choices.size) return this
        val next = learned.filter { previous -> choices.none { it.category == previous.category } } + choices
        return copy(learned = next)
    }

    fun instruction(): String {
        if (!enabled || learned.isEmpty()) return ""
        return "\n这个档案的表达偏好（以本次要求和手填偏好为先）\n" + learned.joinToString("、") { it.label }
    }

    companion object {
        // Require an explicit durable preference and a whole, unquoted, recognized utterance.
        private val intent = Regex("^(?:(?:please)?(?:always|iprefer|fromnowon,?)|(?:请你?|麻烦你?)?(?:记住[，,:：]?|以后|今后|默认|往后|我更?(?:喜欢|偏好|习惯)|我希望你以后)(?:我更?(?:喜欢|偏好|习惯)|以后)?(?:你)?(?:都)?)")
        private val language = Regex("^(?:请)?(?:使?用|说)?(中文|简体中文|繁体中文|英文|英语|日文|日语)(?:来)?(?:回答我?|回复我?|交流|沟通|跟我说话)?$")
        private val length = Regex("^(?:请)?(?:回答|回复|说话|说得|说|写得)?(?:得|要|尽量)?(简洁|简短|简练|精简|详细|详尽)(?:一些|一点儿?|些|点|的回答|的回复)?$")
        private fun recognize(text: String): ReplyPreference? {
            language.matchEntire(text)?.let {
                return when (it.groupValues[1]) {
                    "中文", "简体中文" -> ReplyPreference.CHINESE
                    "繁体中文" -> ReplyPreference.TRADITIONAL
                    "英文", "英语" -> ReplyPreference.ENGLISH
                    else -> ReplyPreference.JAPANESE
                }
            }
            length.matchEntire(text)?.let {
                return if (it.groupValues[1] in setOf("详细", "详尽")) ReplyPreference.DETAILED else ReplyPreference.SHORT
            }
            return when (text) {
                "replyinenglish", "answerinenglish" -> ReplyPreference.ENGLISH
                "replyinchinese", "answerinchinese" -> ReplyPreference.CHINESE
                "shortanswers", "briefanswers", "bebrief", "keepitshort" -> ReplyPreference.SHORT
                "detailedanswers", "bedetailed" -> ReplyPreference.DETAILED
                "usebulletpoints", "bulletpoints" -> ReplyPreference.LIST
                "stepbystep", "explainstepbystep" -> ReplyPreference.STEPS
                "noemojis", "avoidemojis" -> ReplyPreference.NO_EMOJI
                "先说结论", "先给结论", "先讲结论", "先给我结论" -> ReplyPreference.CONCLUSION
                "分步骤说明", "分步骤回答", "一步步解释", "一步一步讲" -> ReplyPreference.STEPS
                "分点回答", "分点说明", "用列表回答" -> ReplyPreference.LIST
                "语气轻松些", "语气自然一点", "说话自然点", "轻松的语气" -> ReplyPreference.CASUAL
                "语气正式些", "说话正式点", "正式一些", "正式的语气" -> ReplyPreference.FORMAL
                "不要用表情", "不用表情", "不用表情符号", "不要用表情符号", "不用emoji", "不要用emoji" -> ReplyPreference.NO_EMOJI
                "多用表情", "可以用表情", "多用emoji", "多用表情符号" -> ReplyPreference.EMOJI
                else -> null
            }
        }
    }
}
