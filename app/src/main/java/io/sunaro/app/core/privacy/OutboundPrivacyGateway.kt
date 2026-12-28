// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.privacy

import io.sunaro.app.core.brain.BrainRequest
import io.sunaro.app.core.brain.ChatRole
import java.text.Normalizer

/** Categories enforced by [OutboundPrivacyGateway] before content leaves the device. */
enum class SensitiveKind(val label: String) {
    CONTROL_CHARS("控制字符"),
    SECRET_KEY("密钥或令牌"),
    OTP_CODE("验证码"),
    PAYMENT_OR_ID("银行卡或证件号"),
    PHONE_OR_PASSWORD("手机号或密码"),
    LOCAL_PATH("本机路径")
}

data class RedactionResult(
    val text: String,
    val findings: Set<SensitiveKind>,
    val modified: Boolean = findings.isNotEmpty()
)

/**
 * Deterministic outbound redaction & inspection gateway for all cloud model and external
 * channels. Safe normal prose passes through untouched; detected secrets, OTPs, payment cards,
 * ID numbers, phone numbers, password assignments, local absolute paths, and hidden bidi/control
 * characters are scrubbed or flagged before leaving the device.
 */
object OutboundPrivacyGateway {
    private const val REDACTED_SECRET = "[已脱敏:密钥]"
    private const val REDACTED_OTP = "[已脱敏:验证码]"
    private const val REDACTED_CARD = "[已脱敏:银行卡]"
    private const val REDACTED_ID = "[已脱敏:证件号]"
    private const val REDACTED_PHONE = "[已脱敏:手机号]"
    private const val REDACTED_PASSWORD = "[已脱敏:密码]"
    private const val REDACTED_PATH = "[已脱敏:本机路径]"

    private val pemPrivateKey = Regex(
        "-".repeat(5) + """BEGIN (?:RSA |EC |OPENSSH |DSA |ENCRYPTED )?PRIVATE KEY""" + "-".repeat(5) + """[\s\S]*?(?:""" + "-".repeat(5) + """END (?:RSA |EC |OPENSSH |DSA |ENCRYPTED )?PRIVATE KEY""" + "-".repeat(5) + """|$)""",
        RegexOption.IGNORE_CASE
    )
    private val knownApiTokens = Regex(
        """\b(?:sk-[A-Za-z0-9_-]{20,}|gh[pousr]_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}|AIza[0-9A-Za-z_-]{30,}|AKIA[0-9A-Z]{16}|xox[baprs]-[A-Za-z0-9-]{10,})\b"""
    )
    private val bearerToken = Regex("""(?i)\bBearer\s+[A-Za-z0-9._~+/-]{16,}=*""")
    private val credentialAssign = Regex(
        """(?i)(api[_-]?key|access[_-]?token|refresh[_-]?token|secret[_-]?key|client[_-]?secret|\bsecret|\btoken|授权码|密钥)["']?\s*[:=：]\s*(?:"[^"\r\n]+"|'[^'\r\n]+'|[^\s,，;；"']{6,})"""
    )
    private val otpWithLabel = Regex(
        """(?i)(验证码|校验码|动态码|一次性口令|认证码|otp(?:\s*code)?|verification\s*code|security\s*code|login\s*code)["']?\s*(?:(?:是|为|is|[:=：])\s*)?["']?(\d{4,8})(?!\d)"""
    )
    private val passwordAssign = Regex(
        """(?i)(password|passwd|pwd|密码|口令)["']?\s*(?:是|为|[:=：])\s*(?:"[^"\r\n]+"|'[^'\r\n]+'|[^\s,，;；"']{4,})"""
    )
    private val idCard18 = Regex("""(?<!\d)[1-9]\d{5}(?:19|20)\d{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\d|3[01])\d{3}[0-9Xx](?!\d)""")
    private val cardCandidate = Regex("""(?<!\d)(?:\d[ -]?){13,18}\d(?!\d)""")
    private val chinaPhone = Regex("""(?<!\d)(?:\+?86[- ]?)?1[3-9]\d{9}(?!\d)""")
    private val winUserPath = Regex("""(?i)[A-Z]:\\""" + "Users" + """\\[^\\\s"'<>|]+(?:\\[^\s"'<>|]*)?""")
    private val androidAppPath = Regex("""(?i)(?:/data/(?:data|user/\d+)/[a-zA-Z0-9._-]+|/storage/emulated/\d+)/[^\s"'<>|]*""")

    private fun isHiddenControl(c: Char): Boolean {
        if (c == '\n' || c == '\r' || c == '\t') return false
        val code = c.code
        return c.isISOControl() ||
            code in 0x202A..0x202E ||
            code in 0x2066..0x2069 ||
            code == 0x200E || code == 0x200F || code == 0x061C ||
            code == 0x200B || code == 0x200C || code == 0x200D || code == 0xFEFF
    }

    private fun stripHiddenAndUnpaired(input: String): Pair<String, Boolean> {
        var changed = false
        val out = StringBuilder(input.length)
        var i = 0
        while (i < input.length) {
            val c = input[i]
            when {
                Character.isHighSurrogate(c) && i + 1 < input.length && Character.isLowSurrogate(input[i + 1]) -> {
                    out.append(c).append(input[i + 1])
                    i += 2
                }
                Character.isHighSurrogate(c) || Character.isLowSurrogate(c) -> {
                    changed = true
                    i++
                }
                isHiddenControl(c) -> {
                    changed = true
                    i++
                }
                else -> {
                    out.append(c)
                    i++
                }
            }
        }
        return if (changed) out.toString() to true else input to false
    }

    private fun luhnValid(raw: String): Boolean {
        val digits = raw.filter { it.isDigit() }
        if (digits.length !in 13..19) return false
        var sum = 0
        var double = false
        for (i in digits.length - 1 downTo 0) {
            var d = digits[i] - '0'
            if (double) {
                d *= 2
                if (d > 9) d -= 9
            }
            sum += d
            double = !double
        }
        return sum % 10 == 0
    }

    /**
     * Scrubs sensitive patterns while keeping surrounding context readable.
     * Note: NFKC normalization is used strictly for detection so normal formatting is preserved
     * when no sensitive content is present.
     */
    fun redact(raw: String): RedactionResult {
        if (raw.isEmpty()) return RedactionResult(raw, emptySet(), false)
        val findings = linkedSetOf<SensitiveKind>()
        val (cleanedControls, controlRemoved) = stripHiddenAndUnpaired(raw)
        var text = cleanedControls
        if (controlRemoved) findings += SensitiveKind.CONTROL_CHARS

        // Normalize only if full-width ASCII digits/letters might disguise tokens or phone numbers.
        val probe = Normalizer.normalize(text, Normalizer.Form.NFKC)
        val hasFullWidthRisk = probe != text && (
            knownApiTokens.containsMatchIn(probe) ||
                bearerToken.containsMatchIn(probe) ||
                cardCandidate.findAll(probe).any { luhnValid(it.value) } ||
                pemPrivateKey.containsMatchIn(probe) ||
                credentialAssign.containsMatchIn(probe) ||
                otpWithLabel.containsMatchIn(probe) ||
                passwordAssign.containsMatchIn(probe) ||
                idCard18.containsMatchIn(probe) ||
                chinaPhone.containsMatchIn(probe) ||
                winUserPath.containsMatchIn(probe) ||
                androidAppPath.containsMatchIn(probe)
            )
        if (hasFullWidthRisk) text = probe

        if (pemPrivateKey.containsMatchIn(text)) {
            findings += SensitiveKind.SECRET_KEY
            text = pemPrivateKey.replace(text, REDACTED_SECRET)
        }
        if (knownApiTokens.containsMatchIn(text)) {
            findings += SensitiveKind.SECRET_KEY
            text = knownApiTokens.replace(text, REDACTED_SECRET)
        }
        if (bearerToken.containsMatchIn(text)) {
            findings += SensitiveKind.SECRET_KEY
            text = bearerToken.replace(text, "Bearer $REDACTED_SECRET")
        }
        if (credentialAssign.containsMatchIn(text)) {
            findings += SensitiveKind.SECRET_KEY
            text = credentialAssign.replace(text) { m -> "${m.groupValues[1]}: $REDACTED_SECRET" }
        }
        if (passwordAssign.containsMatchIn(text)) {
            findings += SensitiveKind.PHONE_OR_PASSWORD
            text = passwordAssign.replace(text) { m -> "${m.groupValues[1]}: $REDACTED_PASSWORD" }
        }
        if (otpWithLabel.containsMatchIn(text)) {
            findings += SensitiveKind.OTP_CODE
            text = otpWithLabel.replace(text) { m -> "${m.groupValues[1]} $REDACTED_OTP" }
        }
        if (idCard18.containsMatchIn(text)) {
            findings += SensitiveKind.PAYMENT_OR_ID
            text = idCard18.replace(text, REDACTED_ID)
        }
        text = cardCandidate.replace(text) { m ->
            if (luhnValid(m.value)) {
                findings += SensitiveKind.PAYMENT_OR_ID
                REDACTED_CARD
            } else m.value
        }
        if (chinaPhone.containsMatchIn(text)) {
            findings += SensitiveKind.PHONE_OR_PASSWORD
            text = chinaPhone.replace(text, REDACTED_PHONE)
        }
        if (winUserPath.containsMatchIn(text)) {
            findings += SensitiveKind.LOCAL_PATH
            text = winUserPath.replace(text, REDACTED_PATH)
        }
        if (androidAppPath.containsMatchIn(text)) {
            findings += SensitiveKind.LOCAL_PATH
            text = androidAppPath.replace(text, REDACTED_PATH)
        }
        return RedactionResult(text, findings, modified = text != raw || findings.isNotEmpty())
    }

    fun redactText(raw: String): String = redact(raw).text

    fun inspect(raw: String): Set<SensitiveKind> = redact(raw).findings

    fun isSafe(raw: String): Boolean = inspect(raw).isEmpty()

    /**
     * Enforces mandatory redaction across all non-empty conversation turns in a [BrainRequest],
     * including [ChatRole.SYSTEM] turns that may carry injected user/note/home excerpts, while
     * leaving clean system prompts and approved image attachments untouched.
     */
    fun redactRequest(request: BrainRequest): BrainRequest {
        var anyModified = false
        val safeTurns = request.turns.map { turn ->
            if (turn.content.isEmpty()) turn
            else {
                val res = redact(turn.content)
                if (res.modified) {
                    anyModified = true
                    turn.copy(content = res.text)
                } else turn
            }
        }
        return if (anyModified) request.copy(turns = safeTurns) else request
    }
}
