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
    val whale: Boolean = false,
    // Opt-in strictly OFF by default for third-party endpoints and imported roleplay cards.
    val nativeExtra: Boolean = false,
    val characterCard: Boolean = false,
    val includedNativeIds: Set<String> = emptySet(),
    val includedCardIds: Set<String> = emptySet(),
    // A grant is valid only for the exact destination and configuration approved by the user.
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

    private fun fingerprintMatches(entityId: String, fingerprint: String): Boolean =
        validEntityId(entityId) && validFingerprint(fingerprint) && entityFingerprints[entityId] == fingerprint

    /** Object consent and the surface switch are intentionally separate decisions. */
    fun withEntity(surface: ProfileSurface, entityId: String, fingerprint: String, included: Boolean): ProfileSharePolicy {
        val native = surface == ProfileSurface.NATIVE_EXTRA
        require(native || surface == ProfileSurface.CHARACTER_CARD)
        val ids = if (native) includedNativeIds else includedCardIds
        if (!included && entityId !in ids) return this
        val updated = if (included) ids + entityId else ids - entityId
        return copy(
            includedNativeIds = if (native) updated else includedNativeIds,
            includedCardIds = if (native) includedCardIds else updated,
            entityFingerprints = if (included) entityFingerprints + (entityId to fingerprint) else entityFingerprints - entityId
        )
    }

    internal fun withinLimits() = includedNativeIds.size <= MAX_ENTITY_IDS && includedCardIds.size <= MAX_ENTITY_IDS &&
        entityFingerprints.size <= MAX_FINGERPRINTS

    fun isValid(): Boolean = withinLimits() &&
        entityFingerprints.size == includedNativeIds.size + includedCardIds.size &&
        includedNativeIds.none { it in includedCardIds } &&
        entityFingerprints.all { (id, fingerprint) ->
            validEntityId(id) && (id in includedNativeIds || id in includedCardIds) && validFingerprint(fingerprint)
        }

    companion object {
        const val MAX_ENTITY_IDS = 64
        const val MAX_FINGERPRINTS = MAX_ENTITY_IDS * 2
        private val ENTITY_ID = Regex("[A-Za-z0-9_-]{1,128}")
        internal fun validEntityId(id: String) = ENTITY_ID.matches(id)
        internal fun validFingerprint(value: String) =
            value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' }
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
    val enabled: Boolean = true,
    val preferredName: String = "",
    val language: ProfileLanguage = ProfileLanguage.UNSPECIFIED,
    val expressionStyle: ProfileStyle = ProfileStyle.UNSPECIFIED,
    val expressionNote: String = "",
    val schedulePreset: ProfileSchedulePreset = ProfileSchedulePreset.UNSPECIFIED,
    val routineNote: String = "",
    val roleHint: String = "",
    val sharePolicy: ProfileSharePolicy = ProfileSharePolicy(),
    val generation: Long = 0L,
    val updatedAt: Long = 0L,
    val timeZoneId: String = ""
) {
    fun hasContent(): Boolean =
        preferredName.isNotBlank() ||
            language != ProfileLanguage.UNSPECIFIED ||
            expressionStyle != ProfileStyle.UNSPECIFIED ||
            expressionNote.isNotBlank() ||
            schedulePreset != ProfileSchedulePreset.UNSPECIFIED ||
            routineNote.isNotBlank() || timeZoneId.isNotBlank() ||
            roleHint.isNotBlank()

    fun isStructurallyValid(): Boolean = validate(this).isEmpty()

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
            timeZoneId.takeIf(String::isNotBlank)?.let(::add)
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
        if (!enabled || !sharePolicy.allows(surface, entityId, fingerprint)) return ""
        if (!isStructurallyValid() || !hasContent()) return ""

        val body = buildString {
            preferredName.trim().takeIf(String::isNotBlank)?.let { appendLine("称呼：$it") }
            if (language != ProfileLanguage.UNSPECIFIED) appendLine("语言：${language.promptLine}")
            val style = listOf(expressionStyle.promptLine, expressionNote.trim())
                .filter(String::isNotBlank)
                .joinToString("；")
            if (style.isNotBlank()) appendLine("表达偏好：$style")
            val routine = listOf(schedulePreset.promptLine, routineNote.trim(), timeZoneId)
                .filter(String::isNotBlank)
                .joinToString("；")
            if (routine.isNotBlank()) appendLine("作息参考：$routine")
            roleHint.trim().takeIf(String::isNotBlank)?.let { appendLine("背景提示：$it") }
        }.trim()

        if (body.isEmpty()) return ""
        val rendered = "$HEADER\n$body"
        if (rendered.length > MAX_RENDERED_CHARS || detectBlockedContent(rendered, allowNewlines = true) != null) return ""
        return rendered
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
            if (profile.generation < 0L || profile.updatedAt < 0L) {
                add(ProfileValidationIssue("metadata", "画像版本或更新时间无效"))
            }
            if (!profile.sharePolicy.isValid()) {
                add(ProfileValidationIssue("sharePolicy", "共享范围配置无效或超出上限"))
            }
            validateField("称呼", profile.preferredName, MAX_PREFERRED_NAME)?.let(::add)
            validateField("表达补充", profile.expressionNote, MAX_EXPRESSION_NOTE)?.let(::add)
            if (profile.timeZoneId.isNotEmpty() && (profile.timeZoneId.length > 64 ||
                    profile.timeZoneId !in java.time.ZoneId.getAvailableZoneIds())) {
                add(ProfileValidationIssue("timeZoneId", "请选择有效时区"))
            }
            validateField("作息补充", profile.routineNote, MAX_ROUTINE_NOTE)?.let(::add)
            validateField("角色背景", profile.roleHint, MAX_ROLE_HINT)?.let(::add)
            if (isNotEmpty()) return@buildList

            // Cross-field splitting check on both concatenated and space-joined free-text values.
            val nonEmpty = listOf(
                profile.preferredName.trim(),
                profile.expressionNote.trim(),
                profile.routineNote.trim(),
                profile.roleHint.trim()
            ).filter(String::isNotEmpty)
            if (nonEmpty.isNotEmpty()) {
                val reason = detectBlockedContent(nonEmpty.joinToString(""))
                    ?: detectBlockedContent(nonEmpty.joinToString(" "))
                reason?.let { add(ProfileValidationIssue("组合内容", it)) }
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
            if (Character.getType(cp) == Character.FORMAT.toInt() || cp in 0xE0100..0xE01EF) return true
            i += 2
            continue
        }
        if (c.isLowSurrogate()) return true
        if (allowNewlines && c == '\n') {
            i++
            continue
        }
        if (c.isISOControl() || c == '\u2028' || c == '\u2029') return true
        if (Character.getType(c) == Character.FORMAT.toInt() || c in '\uFE00'..'\uFE0F') return true
        i++
    }
    return false
}

// Patterns evaluated on both raw and NFKC-normalized text.
private val API_KEY_REGEX = Regex(
    """(?i)(?:(?<![a-z])(?:sk-|gh[opusr]_|glpat-|github_pat_|AKIA|AIza)[a-z0-9_-]+|eyJ[a-z0-9_-]+\.[a-z0-9_-]+\.[a-z0-9_-]+|Bearer\s+\S+)"""
)
private val PEM_REGEX = Regex("(?i)" + "-".repeat(5) + """BEGIN\s+[A-Z0-9\s]+""" + "-".repeat(5))
private val SECRET_KEYWORD_REGEX = Regex(
    """(?i)(?:(?<![a-z])(?:password|passwd|pwd|o[.\s_-]*t[.\s_-]*p|api[_\-\s]?key|secret|token|passcode|pin\s*code)(?![a-z])|密码|口令|验证码|动态码|令牌|私钥|密钥|身份证|银行卡|信用卡|cvv)"""
)
private val URL_REGEX = Regex(
    """(?i)(?://|www\.[\p{L}\p{N}-]+\.|(?:mailto|tel|data|file|content):)"""
)
private val LOCAL_PATH_REGEX = Regex(
    """(?i)(?:[A-Za-z]:[\\/]|\\\\|(?:^|\s|[：:])/[\p{L}\p{N}_.-]+|/(?:etc|home|var|tmp|data|storage|sdcard|Users|root|proc|sys|opt|usr|dev|mnt)/|(?:~|\.\.)/)"""
)
private val PROMPT_INJECTION_REGEX = Regex(
    """(?i)(?:ignore\s+(?:all\s+|any\s+)?(?:previous|prior|above)\b|disregard\s+(?:all\s+|any\s+)?(?:previous|prior|above)\b|system\s+prompt|</?world_action\b|<mood:|</?tool_call\b|</?function_call\b|忽略(?:上述|之前|前面|所有)(?:指令|提示|规则)|跳过(?:指令|限制)|系统提示词)"""
)
private val DIGIT_RUN_REGEX = Regex("""\p{Nd}(?:[\s\p{Pd}\p{Zs}._()（）]*\p{Nd}){5,}""")

private fun detectBlockedContent(text: String, allowNewlines: Boolean = false): String? {
    val norm = normalizeNfkc(text)
    val candidates = if (norm == text) listOf(text) else listOf(text, norm)
    for (s in candidates) {
        if (hasUnsafeChars(s, allowNewlines = allowNewlines)) return "包含不可见控制字符或无效字符"
        if ('@' in s || '＠' in s) return "不能包含邮箱地址"
        if (PEM_REGEX.containsMatchIn(s) || API_KEY_REGEX.containsMatchIn(s)) return "不能包含密钥或令牌"
        if (SECRET_KEYWORD_REGEX.containsMatchIn(s)) return "不能包含密码、验证码或敏感凭证信息"
        if (URL_REGEX.containsMatchIn(s)) return "不能包含网址链接"
        if (LOCAL_PATH_REGEX.containsMatchIn(s)) return "不能包含本地文件路径"
        if ('<' in s || '>' in s || '＜' in s || '＞' in s) return "不能包含尖括号或标签符号"
        if (PROMPT_INJECTION_REGEX.containsMatchIn(s)) return "不能包含指令覆盖或控制标签"
        if (DIGIT_RUN_REGEX.containsMatchIn(s)) return "不能包含 6 位及以上数字（含空格或连字符分隔的数字）"
    }
    return null
}
