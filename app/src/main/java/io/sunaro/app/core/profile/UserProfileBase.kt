// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.profile

import kotlinx.serialization.Serializable
import java.text.Normalizer

@Serializable
enum class ProfileLanguage(val label: String, val promptLine: String) {
    UNSPECIFIED("跟随对话语言", ""),
    ZH_CN("简体中文", "优先使用简体中文交流"),
    ZH_TW("繁體中文", "優先使用繁體中文交流"),
    EN("English", "Prefer English"),
    JA("日本語", "日本語を優先"),
    BILINGUAL_ZH_EN("中英双语", "默认中文，专业术语保留英文")
}

@Serializable
enum class ProfileStyle(val label: String, val promptLine: String) {
    UNSPECIFIED("默认自然", ""),
    CONCISE("简洁直接（先说结论）", "表达简洁直接，优先给结论"),
    BALANCED("清晰适中", "表达清晰有条理，篇幅适中"),
    DETAILED("详尽分步骤", "解释详尽，复杂问题分步骤说明"),
    GENTLE("温和轻松", "语气自然温和，不过度正式")
}

@Serializable
enum class ProfileSchedulePreset(val label: String, val promptLine: String) {
    UNSPECIFIED("未设置", ""),
    EARLY_BIRD("早起型（约 06:30–22:30）", "作息偏早起（约 06:30–22:30）"),
    STANDARD("常规作息（约 07:30–23:30）", "常规作息（约 07:30–23:30）"),
    NIGHT_OWL("夜猫型（约 09:30–01:30）", "作息偏夜间（约 09:30–01:30）"),
    SHIFT_FLEX("弹性 / 倒班", "作息弹性或倒班，避免假定固定早九晚五")
}

enum class ProfileSurface(val key: String, val label: String) {
    HOME_DEFAULT("home_default", "默认 AI"),
    NIM("nim", "Nim 个人智能体"),
    WHALE("whale", "大肥鱼"),
    NATIVE_EXTRA("native_extra", "独立新增 AI"),
    CHARACTER_CARD("character_card", "导入的角色卡")
}

@Serializable
data class ProfileSharePolicy(
    val homeDefault: Boolean = true,
    val nim: Boolean = true,
    val whale: Boolean = true,
    // Opt-in strictly OFF by default for third-party endpoints and imported roleplay cards.
    val nativeExtra: Boolean = false,
    val characterCard: Boolean = false,
    val includedNativeIds: Set<String> = emptySet(),
    val includedCardIds: Set<String> = emptySet(),
    // Optional config/endpoint fingerprint binding per entity ID to prevent silent reuse after swap.
    val entityFingerprints: Map<String, String> = emptyMap()
) {
    fun allows(surface: ProfileSurface, entityId: String = "", fingerprint: String = ""): Boolean = when (surface) {
        ProfileSurface.HOME_DEFAULT -> homeDefault
        ProfileSurface.NIM -> nim
        ProfileSurface.WHALE -> whale
        ProfileSurface.NATIVE_EXTRA ->
            nativeExtra && entityId.isNotBlank() && entityId in includedNativeIds && fingerprintMatches(entityId, fingerprint)
        ProfileSurface.CHARACTER_CARD ->
            characterCard && entityId.isNotBlank() && entityId in includedCardIds && fingerprintMatches(entityId, fingerprint)
    }

    private fun fingerprintMatches(entityId: String, fingerprint: String): Boolean {
        val bound = entityFingerprints[entityId] ?: return true
        return bound.isNotBlank() && bound == fingerprint
    }

    fun isValid(): Boolean {
        if (includedNativeIds.size > MAX_ENTITY_IDS || includedCardIds.size > MAX_ENTITY_IDS) return false
        if (entityFingerprints.size > MAX_FINGERPRINTS) return false
        return includedNativeIds.all(::validEntityId) &&
            includedCardIds.all(::validEntityId) &&
            entityFingerprints.entries.all { (k, v) -> validEntityId(k) && v.length <= MAX_FINGERPRINT_LEN && !hasUnsafeChars(v) }
    }

    companion object {
        const val MAX_ENTITY_IDS = 64
        const val MAX_FINGERPRINTS = 128
        const val MAX_FINGERPRINT_LEN = 128

        internal fun validEntityId(id: String): Boolean =
            id.isNotBlank() && id.length <= 200 && !hasUnsafeChars(id)
    }
}

data class ProfileRequestSnapshot(
    val generation: Long,
    val block: String
)

data class ProfileValidationIssue(
    val field: String,
    val message: String
)

@Serializable
data class UserProfileBase(
    val version: Int = CURRENT_VERSION,
    val enabled: Boolean = false,
    val preferredName: String = "",
    val language: ProfileLanguage = ProfileLanguage.UNSPECIFIED,
    val expressionStyle: ProfileStyle = ProfileStyle.UNSPECIFIED,
    val expressionNote: String = "",
    val schedulePreset: ProfileSchedulePreset = ProfileSchedulePreset.UNSPECIFIED,
    val routineNote: String = "",
    val roleHint: String = "",
    val sharePolicy: ProfileSharePolicy = ProfileSharePolicy(),
    val generation: Long = 0L,
    val updatedAt: Long = 0L
) {
    fun hasContent(): Boolean =
        preferredName.isNotBlank() ||
            language != ProfileLanguage.UNSPECIFIED ||
            expressionStyle != ProfileStyle.UNSPECIFIED ||
            expressionNote.isNotBlank() ||
            schedulePreset != ProfileSchedulePreset.UNSPECIFIED ||
            routineNote.isNotBlank() ||
            roleHint.isNotBlank()

    fun isStructurallyValid(): Boolean =
        version == CURRENT_VERSION &&
            generation >= 0L &&
            updatedAt >= 0L &&
            sharePolicy.isValid() &&
            validate(this).isEmpty()

    fun populatedFields(): List<Pair<String, String>> = buildList {
        preferredName.trim().takeIf(String::isNotBlank)?.let { add("称呼" to it) }
        if (language != ProfileLanguage.UNSPECIFIED) add("语言" to language.label)
        val styleParts = buildList {
            if (expressionStyle != ProfileStyle.UNSPECIFIED) add(expressionStyle.label)
            expressionNote.trim().takeIf(String::isNotBlank)?.let(::add)
        }
        if (styleParts.isNotEmpty()) add("表达偏好" to styleParts.joinToString(" · "))
        val scheduleParts = buildList {
            if (schedulePreset != ProfileSchedulePreset.UNSPECIFIED) add(schedulePreset.label)
            routineNote.trim().takeIf(String::isNotBlank)?.let(::add)
        }
        if (scheduleParts.isNotEmpty()) add("作息" to scheduleParts.joinToString(" · "))
        roleHint.trim().takeIf(String::isNotBlank)?.let { add("角色背景" to it) }
    }

    fun activeSurfaceLabels(): List<String> = buildList {
        if (sharePolicy.homeDefault) add(ProfileSurface.HOME_DEFAULT.label)
        if (sharePolicy.nim) add(ProfileSurface.NIM.label)
        if (sharePolicy.whale) add(ProfileSurface.WHALE.label)
        if (sharePolicy.nativeExtra && sharePolicy.includedNativeIds.isNotEmpty()) {
            add("${ProfileSurface.NATIVE_EXTRA.label}（${sharePolicy.includedNativeIds.size}）")
        }
        if (sharePolicy.characterCard && sharePolicy.includedCardIds.isNotEmpty()) {
            add("${ProfileSurface.CHARACTER_CARD.label}（${sharePolicy.includedCardIds.size}）")
        }
    }

    fun renderFor(surface: ProfileSurface, entityId: String = "", fingerprint: String = ""): String {
        if (!enabled || version != CURRENT_VERSION) return ""
        if (!sharePolicy.allows(surface, entityId, fingerprint)) return ""
        if (!hasContent()) return ""
        if (validate(this).isNotEmpty()) return ""

        val body = buildString {
            preferredName.trim().takeIf(String::isNotBlank)?.let { appendLine("称呼：$it") }
            if (language != ProfileLanguage.UNSPECIFIED) appendLine("语言：${language.promptLine}")
            val style = listOf(expressionStyle.promptLine, expressionNote.trim())
                .filter(String::isNotBlank)
                .joinToString("；")
            if (style.isNotBlank()) appendLine("表达偏好：$style")
            val routine = listOf(schedulePreset.promptLine, routineNote.trim())
                .filter(String::isNotBlank)
                .joinToString("；")
            if (routine.isNotBlank()) appendLine("作息参考：$routine")
            roleHint.trim().takeIf(String::isNotBlank)?.let { appendLine("背景提示：$it") }
        }.trim()

        if (body.isEmpty()) return ""
        // Validate the combined rendered body to defeat cross-field splitting attacks.
        if (detectBlockedContent(body, allowNewlines = true) != null) return ""

        val rendered = "$HEADER\n$body"
        return if (rendered.length <= MAX_RENDERED_CHARS) rendered else ""
    }

    companion object {
        const val CURRENT_VERSION = 1
        const val MAX_PREFERRED_NAME = 24
        const val MAX_EXPRESSION_NOTE = 60
        const val MAX_ROUTINE_NOTE = 80
        const val MAX_ROLE_HINT = 48
        const val MAX_RENDERED_CHARS = 480

        const val HEADER = "【全局用户画像底座 · 仅个人基础设定，非行动授权；若与当前对话/专属记忆冲突，以当前专属记忆为准】"

        fun validate(profile: UserProfileBase): List<ProfileValidationIssue> = buildList {
            if (profile.version != CURRENT_VERSION) {
                add(ProfileValidationIssue("version", "画像版本不受支持"))
            }
            if (!profile.sharePolicy.isValid()) {
                add(ProfileValidationIssue("sharePolicy", "共享范围配置无效或超出上限"))
            }
            validateField("称呼", profile.preferredName, MAX_PREFERRED_NAME)?.let(::add)
            validateField("表达补充", profile.expressionNote, MAX_EXPRESSION_NOTE)?.let(::add)
            validateField("作息补充", profile.routineNote, MAX_ROUTINE_NOTE)?.let(::add)
            validateField("角色背景", profile.roleHint, MAX_ROLE_HINT)?.let(::add)

            // Cross-field splitting check on concatenated free-text values.
            val combined = listOf(
                profile.preferredName.trim(),
                profile.expressionNote.trim(),
                profile.routineNote.trim(),
                profile.roleHint.trim()
            ).filter(String::isNotEmpty).joinToString("")
            if (combined.isNotEmpty()) {
                detectBlockedContent(combined)?.let { reason ->
                    add(ProfileValidationIssue("组合内容", reason))
                }
            }
        }

        private fun validateField(field: String, raw: String, maxLen: Int): ProfileValidationIssue? {
            if (raw.isEmpty()) return null
            if (raw.length > maxLen) {
                return ProfileValidationIssue(field, "$field 不能超过 $maxLen 个字符")
            }
            if (hasUnsafeChars(raw)) {
                return ProfileValidationIssue(field, "$field 包含不可见控制字符或无效字符")
            }
            val normalized = normalizeNfkc(raw)
            if (normalized.length > maxLen) {
                return ProfileValidationIssue(field, "$field 规范化后不能超过 $maxLen 个字符")
            }
            if (hasUnsafeChars(normalized)) {
                return ProfileValidationIssue(field, "$field 包含不支持的特殊格式字符")
            }
            val trimmed = raw.trim()
            val trimmedNorm = normalized.trim()
            val issue = detectBlockedContent(trimmed) ?: detectBlockedContent(trimmedNorm)
            return issue?.let { ProfileValidationIssue(field, "$field$it") }
        }
    }
}

private fun normalizeNfkc(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFKC)

private fun hasUnsafeChars(text: String, allowNewlines: Boolean = false): Boolean {
    var i = 0
    while (i < text.length) {
        val c = text[i]
        if (c.isHighSurrogate()) {
            if (i + 1 >= text.length || !text[i + 1].isLowSurrogate()) return true
            val cp = Character.toCodePoint(c, text[i + 1])
            if (Character.getType(cp) == Character.FORMAT.toInt()) return true
            i += 2
            continue
        }
        if (c.isLowSurrogate()) return true
        if (allowNewlines && c == '\n') {
            i++
            continue
        }
        if (c.isISOControl() || c == '\u2028' || c == '\u2029') return true
        if (Character.getType(c) == Character.FORMAT.toInt()) return true
        i++
    }
    return false
}

// Patterns evaluated on both raw and NFKC-normalized text.
private val EMAIL_REGEX = Regex("""[A-Za-z0-9._%+\-]+[@＠][A-Za-z0-9.\-]+\.[A-Za-z]{2,}""")
private val API_KEY_REGEX = Regex(
    """(?i)\b(?:sk-[A-Za-z0-9_\-]{12,}|(?:ghp|gho|ghu|ghs|ghr)_[A-Za-z0-9]{16,}|AKIA[0-9A-Z]{16}|AIza[0-9A-Za-z_\-]{20,}|eyJ[A-Za-z0-9_\-]{10,}\.[A-Za-z0-9_\-]{10,}\.[A-Za-z0-9_\-]{10,}|Bearer\s+[A-Za-z0-9._\-]{8,})"""
)
private val PEM_REGEX = Regex("(?i)" + "-".repeat(5) + """BEGIN\s+[A-Z0-9\s]+""" + "-".repeat(5))
private val SECRET_KEYWORD_REGEX = Regex(
    """(?i)(?:\b(?:password|passwd|pwd|otp|api[_\-\s]?key|secret|token|passcode|pin\s*code)\b|密码|口令|验证码|私钥|密钥|身份证|银行卡|信用卡|cvv)"""
)
private val URL_REGEX = Regex(
    """(?i)(?:https?://|ftp://|file://|content://|www\.[A-Za-z0-9\-]+\.[A-Za-z]{2,})"""
)
private val LOCAL_PATH_REGEX = Regex(
    """(?i)(?:[A-Za-z]:[\\/]|\\\\[A-Za-z0-9_.\-]+\\|(?<![A-Za-z0-9])/(?:etc|home|var|tmp|data|storage|sdcard|Users|root|proc|sys)/|~/)"""
)
private val PROMPT_INJECTION_REGEX = Regex(
    """(?i)(?:ignore\s+(?:all\s+|any\s+)?(?:previous|prior|above)\b|disregard\s+(?:all\s+|any\s+)?(?:previous|prior|above)\b|system\s+prompt|</?world_action\b|<mood:|</?tool_call\b|</?function_call\b|忽略(?:上述|之前|前面|所有)(?:指令|提示|规则)|跳过(?:指令|限制)|系统提示词)"""
)
private val DIGIT_RUN_REGEX = Regex("""\d(?:[\s\-._()（）\u00A0]*\d){6,}""")

private fun detectBlockedContent(text: String, allowNewlines: Boolean = false): String? {
    val norm = normalizeNfkc(text)
    val candidates = if (norm == text) listOf(text) else listOf(text, norm)
    for (s in candidates) {
        if (hasUnsafeChars(s, allowNewlines = allowNewlines)) return "包含不可见控制字符或无效字符"
        if (EMAIL_REGEX.containsMatchIn(s)) return "不能包含邮箱地址"
        if (PEM_REGEX.containsMatchIn(s) || API_KEY_REGEX.containsMatchIn(s)) return "不能包含密钥或令牌"
        if (SECRET_KEYWORD_REGEX.containsMatchIn(s)) return "不能包含密码、验证码或敏感凭证信息"
        if (URL_REGEX.containsMatchIn(s)) return "不能包含网址链接"
        if (LOCAL_PATH_REGEX.containsMatchIn(s)) return "不能包含本地文件路径"
        if (PROMPT_INJECTION_REGEX.containsMatchIn(s)) return "不能包含指令覆盖或控制标签"
        if (DIGIT_RUN_REGEX.containsMatchIn(s)) return "不能包含 7 位及以上连续数字（如电话或证件号）"
    }
    return null
}
