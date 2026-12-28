// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Locale
import java.util.UUID

internal enum class Delivery { UNKNOWN, NOT_SENT, REJECTED, ACCEPTED, CHECKED_SENT, CHECKED_NOT_SENT }

@Serializable
internal data class DispatchRecord(
    val operation: String, val version: String, val created: Long,
    val result: Delivery = Delivery.UNKNOWN
) {
    val reviewable get() = result in setOf(Delivery.REJECTED, Delivery.NOT_SENT, Delivery.CHECKED_NOT_SENT)
}

internal class MailSubmission(val sender: String, val letter: MailDraft, val record: DispatchRecord,
    private val reply: ReplyOrigin? = null, private val automatic: Boolean = false,
    val allowed: () -> Boolean = { true }) {
    init {
        require(MailService.resolve(sender) != null && letter.validTo && letter.validBody && letter.validSubject)
        if (reply != null) require(letter.attachment == null && !letter.multiple && reply.validTarget(letter.to) && reply.version == record.version)
        require(UUID.fromString(record.operation).toString() == record.operation && record.result == Delivery.UNKNOWN)
    }

    fun matches(row: InboxHeader) = automatic && reply?.sameMessage(row.automaticOrigin) == true

    fun contextual(content: MailBody?): MailSubmission? {
        if (!automatic || reply == null || content == null || content.expired ||
            content.check != MailCheck.OK || !reply.sameMessage(content.reply)) return null
        val text = content.text?.takeIf { it.isNotBlank() } ?: return null
        // Untrusted input may select a disclosed sentence, never supply outgoing text or recipients.
        val response = when {
            Regex("会议|开会|邀约|预约|meeting|appointment", RegexOption.IGNORE_CASE).containsMatchIn(text) ->
                "已收到你的安排，具体时间和是否参加还需本人确认。"
            text.any { it == '?' || it == '？' } || "请问" in text ->
                "已收到你的问题，具体答复请以本人回复为准。"
            else -> "您好，邮件已收到。"
        }
        return MailSubmission(sender, letter.copy(body = response + "这是自动回执，请勿回复。"),
            record, reply, automatic = true, allowed = allowed)
    }

    /** Fold between whole UTF-8 code points. Base64 also prevents dot termination in user text. */
    fun wire(): String {
        val date = DateTimeFormatter.ofPattern("EEE, dd MMM yyyy HH:mm:ss Z", Locale.US)
            .withZone(ZoneOffset.UTC).format(Instant.ofEpochMilli(record.created))
        val words = mutableListOf<String>()
        var start = 0
        while (start < letter.subject.length) {
            var end = minOf(start + 12, letter.subject.length)
            if (letter.subject[end - 1].isHighSurrogate()) end--
            val chunk = letter.subject.substring(start, end)
            words += "=?UTF-8?B?" + Base64.getEncoder().encodeToString(chunk.toByteArray()) + "?="
            start = end
        }
        val text = letter.body.replace("\r\n", "\n").replace("\n", "\r\n")
        val encoded = Base64.getMimeEncoder(76, "\r\n".toByteArray()).encodeToString(text.toByteArray())
        val plain = "Content-Type: text/plain; charset=UTF-8\r\nContent-Transfer-Encoding: base64\r\n\r\n$encoded"
        val content = letter.attachment?.let {
            val boundary = "sunaro-" + record.operation
            val file = it.mimePart()
            "Content-Type: multipart/mixed; boundary=\"$boundary\"\r\n\r\n" +
                "--$boundary\r\n$plain\r\n--$boundary\r\n$file\r\n--$boundary--"
        } ?: plain
        return listOfNotNull(
            if (automatic) "Auto-Submitted: auto-replied" else null,
            "From: <$sender>",
            "To: " + letter.visibleTo.joinToString(",\r\n ") { "<$it>" },
            letter.copies.takeIf { it.isNotEmpty() }?.joinToString(",\r\n ", "Cc: ") { "<$it>" },
            "Date: $date",
            "Message-ID: <" + record.operation + "@" + sender.substringAfter('@') + ">",
            reply?.let { "In-Reply-To: " + it.messageId },
            reply?.let { "References: " + it.references.joinToString("\r\n ") },
            "Subject: " + words.joinToString("\r\n "), "MIME-Version: 1.0",
            content, "."
        ).joinToString("\r\n")
    }
}

private fun MailExchange.smtpReply(): Int? {
    var expected: Int? = null
    repeat(32) {
        val reply = line()
        if (reply.length < 3 || !reply.take(3).all { it in '0'..'9' }) return null
        val code = reply.take(3).toInt()
        if (expected != null && expected != code) return null
        expected = code
        when (reply.getOrNull(3)) {
            null, ' ' -> return code
            '-' -> Unit
            else -> return null
        }
    }
    return null
}

internal fun MailExchange.submit(message: MailSubmission, transmitting: () -> Unit): Delivery {
    val payload = message.wire()
    fun step(command: String, vararg success: Int): Delivery? {
        if (!message.allowed()) return Delivery.NOT_SENT
        write(command)
        val code = smtpReply() ?: return Delivery.NOT_SENT
        return when {
            code in success -> null
            code in 400..599 -> Delivery.REJECTED
            else -> Delivery.NOT_SENT
        }
    }
    step("MAIL FROM:<" + message.sender + ">", 250)?.let { return it }
    // No DATA until every envelope recipient was accepted. Bcc never goes into the headers.
    for (recipient in message.letter.recipients) {
        step("RCPT TO:<$recipient>", 250, 251)?.let { return it }
    }
    step("DATA", 354)?.let { return it }
    // Permission can be withdrawn while the server is accepting the envelope.
    if (!message.allowed()) return Delivery.NOT_SENT
    transmitting()
    write(payload)
    return when (smtpReply() ?: return Delivery.UNKNOWN) {
        250 -> Delivery.ACCEPTED
        in 400..599 -> Delivery.REJECTED
        else -> Delivery.UNKNOWN
    }
}
