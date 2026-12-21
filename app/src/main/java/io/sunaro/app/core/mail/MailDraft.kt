// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

import io.sunaro.app.R
import java.util.Locale

internal enum class ReplyTone(val title: Int, val content: Int) {
    RECEIVED(R.string.mail_ack, R.string.mail_ack_body),
    ACCEPT(R.string.mail_accept, R.string.mail_accept_body),
    ASK(R.string.mail_ask, R.string.mail_ask_body),
    LATER(R.string.mail_later, R.string.mail_later_body);

    fun draft(mail: MailPreview, strings: (Int) -> String): String {
        val template = when {
            mail.canConfirmTime && this == ACCEPT -> R.string.mail_accept_time
            mail.canConfirmTime && this == ASK -> R.string.mail_ask_time
            else -> content
        }
        return strings(template).replace("%1\$s", mail.timeCue)
    }
}

/** Only direct SMTP drafts can have additional recipients. Keep the system mailto path single-address. */
internal data class MailDraft(
    val to: String, val subject: String, val body: String,
    val extraTo: String = "", val cc: String = "", val bcc: String = "",
    val attachment: DraftAttachment? = null
) {
    val multiple get() = extraTo.isNotEmpty() || cc.isNotEmpty() || bcc.isNotEmpty()
    val visibleTo get() = listOf(to) + addresses(extraTo)
    val copies get() = addresses(cc)
    val blindCopies get() = addresses(bcc)
    val recipients get() = visibleTo + copies + blindCopies
    val validTo get(): Boolean {
        if (!validAddress(to) || listOf(extraTo, cc, bcc).any {
                it.length > 2300 || it.any(Char::isISOControl) || it.count { c -> c == ',' || c == '，' } > 8
            }) return false
        val all = recipients
        return all.size <= 10 && all.all(::validAddress) && all.distinctBy { it.lowercase(Locale.ROOT) }.size == all.size
    }

    private fun addresses(raw: String) =
        if (raw.isEmpty()) emptyList() else raw.split(',', '，').map { it.trim(' ') }

    override fun toString() = "MailDraft(redacted)"
    val validSubject get() = subject.isNotBlank() && subject.length <= SUBJECT_LIMIT &&
        MailIntake.blocked(subject) == null && subject.none(Char::isISOControl) && !encodedBreak.containsMatchIn(subject)
    val validBody get() = body.length <= BODY_LIMIT && MailIntake.blocked(body) == null &&
        !body.replace("\r\n", "").contains('\r')

    fun mailto(): String? {
        if (attachment != null || multiple || !validTo || !validSubject || !validBody) return null
        val normalized = body.trim().replace("\r\n", "\n").replace("\n", "\r\n")
        return "mailto:" + encode(to.substringBefore("@")) + "@" + to.substringAfter("@") +
            "?subject=" + encode(subject.trim()) + "&body=" + encode(normalized)
    }

    companion object {
        const val SUBJECT_LIMIT = 160
        const val BODY_LIMIT = 2_000
        private val local = Regex("[a-zA-Z0-9._+'-]{1,64}")
        private val label = Regex("[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?")
        private val suffix = Regex("[a-zA-Z]{2,63}")
        private val wrapped = Regex("""^[^@<>;,\r\n]{0,120}<([^<>]+)>$""")
        private val encodedBreak = Regex("%(?:25)*(?:0d|0a)", RegexOption.IGNORE_CASE)
        private val reply = Regex("^(?:re|回复|答复)\\s*[:：]", RegexOption.IGNORE_CASE)
        private const val HEX = "0123456789ABCDEF"

        fun from(mail: MailPreview, text: String): MailDraft {
            val subject = mail.subject
            return MailDraft(mail.address,
                if (subject.isEmpty() || reply.containsMatchIn(subject)) subject else "Re: $subject", text)
        }

        fun validAddress(value: String): Boolean {
            if (value.length > 254 || value.count { it == '@' } != 1 || ".." in value) return false
            val user = value.substringBefore("@")
            if (!local.matches(user) || user.first() == '.' || user.last() == '.') return false
            val domain = value.substringAfter("@").split('.')
            return domain.size >= 2 && domain.all(label::matches) && suffix.matches(domain.last())
        }

        fun addressFrom(value: String): String {
            if (value.length > 380) return ""
            val email = wrapped.matchEntire(value)?.groupValues?.get(1) ?: value
            return email.takeIf(::validAddress).orEmpty()
        }

        // RFC 6068 query values use percent encoding, not application/x-www-form-urlencoded.
        private fun encode(input: String) = buildString {
            for (byte in input.toByteArray(Charsets.UTF_8)) {
                val index = byte.toInt() and 255
                val c = index.toChar()
                if (c in '0'..'9' || c in 'A'..'Z' || c in 'a'..'z' || c in "-._~") append(c)
                else append('%').append(HEX[index / 16]).append(HEX[index % 16])
            }
        }
    }
}
