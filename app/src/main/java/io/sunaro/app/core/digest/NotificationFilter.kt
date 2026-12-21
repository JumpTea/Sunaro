// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.digest

import io.sunaro.app.core.NotificationFilterConfig
import java.util.concurrent.ConcurrentHashMap

/**
 * Zero-token local notification filter:
 * - Drops muted packages
 * - Optionally blocks OTP / verification code notifications so sensitive codes are never persisted or sent to cloud
 * - Collapses rapid-fire bursts from the same app within [NotificationFilterConfig.collapseBurstWindowSec]
 */
class NotificationFilter(
    private val configProvider: () -> NotificationFilterConfig
) {
    private data class BurstEntry(val signature: String, val atMs: Long)

    private val recentByPkg = ConcurrentHashMap<String, BurstEntry>()

    /** Apply current choices to cached items without mutating burst detection. */
    fun includes(item: InfoItem): Boolean = item.kind != InfoSourceKind.NOTIFICATION ||
        shouldAccept(item.sourcePkg, item.title, item.body, item.timestamp, bypassRateLimit = true)

    fun shouldAccept(
        pkg: String,
        title: String,
        body: String,
        postTime: Long,
        bypassRateLimit: Boolean = false
    ): Boolean {
        val cfg = configProvider()
        if (pkg in cfg.mutedPackages) return false

        val combined = "$title $body"
        if (cfg.blockOtpCodes && isSensitiveOtp(combined)) {
            return false
        }
        if (bypassRateLimit) return true

        val windowMs = cfg.collapseBurstWindowSec.coerceIn(0, 120) * 1000L
        if (windowMs > 0L) {
            if (recentByPkg.size >= MAX_BURST_CACHE_SIZE && postTime > Long.MIN_VALUE + STALE_ENTRY_AGE_MS) {
                val cutoff = postTime - STALE_ENTRY_AGE_MS
                recentByPkg.entries.removeIf { it.value.atMs < cutoff }
            }
            val sig = "${title.trim()}|${safePrefix(body.trim(), 48)}"
            val prev = recentByPkg[pkg]
            if (prev != null && postTime >= prev.atMs &&
                (postTime - prev.atMs) in 0L..windowMs && prev.signature == sig
            ) {
                return false
            }
            recentByPkg[pkg] = BurstEntry(sig, postTime)
        }
        return true
    }

    private fun isSensitiveOtp(text: String): Boolean {
        if (!OTP_KEYWORD_REGEX.containsMatchIn(text)) return false
        return OTP_CODE_REGEX.containsMatchIn(text) || OTP_SPACED_CODE_REGEX.containsMatchIn(text)
    }

    companion object {
        private const val MAX_BURST_CACHE_SIZE = 128
        private const val STALE_ENTRY_AGE_MS = 5 * 60_000L
        private val OTP_KEYWORD_REGEX = Regex(
            """验证码|校验码|安全码|密码|口令|动态码|登录码|取款码|支付码|密钥|动态密码|动态口令|(?:otp|pin|passcode|password|token|api[ _-]?key|one[ -]time|(?:verification|security|login|sign[ -]?in)[ -]?code)(?![A-Za-z])""",
            RegexOption.IGNORE_CASE
        )
        // Android ICU rejects the JVM Unicode character class flag. Use explicit Unicode categories.
        private val OTP_CODE_REGEX = Regex("(?<!\\p{Nd})\\p{Nd}{4,8}(?!\\p{Nd})")
        private val OTP_SPACED_CODE_REGEX = Regex("(?<!\\p{Nd})\\p{Nd}{3}[\\s\\p{Z}\\x85-]\\p{Nd}{3}(?!\\p{Nd})")

        private val KNOWN_APP_LABELS = mapOf(
            "com.tencent.mm" to "微信",
            "com.tencent.mobileqq" to "QQ",
            "com.tencent.tim" to "TIM",
            "com.ss.android.lark" to "飞书",
            "com.alibaba.android.rimet" to "钉钉",
            "com.eg.android.AlipayGphone" to "支付宝",
            "com.taobao.taobao" to "淘宝",
            "com.jingdong.app.mall" to "京东",
            "tv.danmaku.bili" to "哔哩哔哩",
            "com.xingin.xhs" to "小红书",
            "com.ss.android.ugc.aweme" to "抖音",
            "com.android.mms" to "短信",
            "com.xiaomi.mirror" to "小米互联",
            "com.miui.securitycenter" to "安全中心",
            "com.google.android.gm" to "Gmail",
            "org.telegram.messenger" to "Telegram"
        )

        private val GENERIC_PKG_SEGMENTS = setOf(
            "com", "org", "net", "cn", "io", "android", "google",
            "activity", "app", "mobile", "client", "main", "service",
            "ui", "core", "system"
        )

        private fun safePrefix(raw: String, maxCodeUnits: Int): String {
            if (raw.length <= maxCodeUnits) return raw
            var end = maxCodeUnits
            if (raw[end - 1].isHighSurrogate() && end < raw.length && raw[end].isLowSurrogate()) {
                end++
            }
            return raw.substring(0, end)
        }

        private fun Char.isBidiControl(): Boolean =
            this in '\u202A'..'\u202E' || this in '\u2066'..'\u2069' ||
                this == '\u200E' || this == '\u200F' || this == '\u061C'

        fun resolveReadableAppLabel(
            pkg: String,
            pmLabel: String?,
            substName: String? = null
        ): String {
            val trimmedPkg = pkg.trim()
            val cleanPm = pmLabel?.trim()?.let { sanitizeLabel(it) }
                ?.takeIf { it.isNotEmpty() && !it.equals(trimmedPkg, ignoreCase = true) }
            if (cleanPm != null) return cleanPm

            val cleanSubst = substName?.trim()?.let { sanitizeLabel(it) }?.takeIf { it.isNotEmpty() }
            if (cleanSubst != null) return cleanSubst

            KNOWN_APP_LABELS[pkg]?.let { return it }
            if (pkg.isEmpty()) return ""

            val segments = pkg.split('.').filter { it.isNotBlank() }
            val meaningful = segments.filterNot { it.trim().lowercase() in GENERIC_PKG_SEGMENTS }
            val candidate = meaningful.lastOrNull() ?: segments.lastOrNull() ?: pkg
            val sanitized = sanitizeLabel(candidate)
            if (sanitized.isEmpty()) return "?"
            return sanitized.replaceFirstChar { it.uppercaseChar() }
        }

        private fun sanitizeLabel(raw: String): String {
            val sb = StringBuilder(raw.length)
            var pendingSpace = false
            for (ch in raw) {
                if (ch.isISOControl() || ch.isBidiControl() || ch.isWhitespace() ||
                    Character.isWhitespace(ch) || Character.isSpaceChar(ch)
                ) {
                    if (sb.isNotEmpty()) pendingSpace = true
                } else {
                    if (pendingSpace) {
                        sb.append(' ')
                        pendingSpace = false
                    }
                    sb.append(ch)
                }
            }
            return sb.toString()
        }
    }
}
