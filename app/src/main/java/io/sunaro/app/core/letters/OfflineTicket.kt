// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import java.security.MessageDigest
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive

internal enum class ReceiptIssue { EXPIRED, VERSION, FORMAT, MISMATCH, CONTENT, SIZE }

internal sealed interface ReceiptReview {
    data class Rejected(val issue: ReceiptIssue) : ReceiptReview
    data class Preview(val output: String) : ReceiptReview
}

@Serializable
internal data class OfflineTicket(
    val operation: String,
    val left: String,
    val right: String,
    val expires: Long,
    val id: String = UUID.randomUUID().toString(),
    val protocol: Int = 1
) {
    fun encode() = codec.encodeToString(serializer(), this)
    companion object {
        private val codec = Json { encodeDefaults = true }
        const val WINDOW = 86_400_000L
        const val MAX_RECEIPT = 32768

        fun plain(value: String, max: Int) = value.length in 1..max && value.isNotBlank() &&
            value.none { it.isISOControl() && it !in "\t\r\n" } &&
            runCatching { value.encodeToByteArray(throwOnInvalidSequence = true) }.isSuccess

        // The v1 envelope is flat. A map decoder alone retains only the last duplicate field.
        private fun singleEnvelope(raw: String): Boolean {
            var quoted = false
            var escaped = false
            var fields = 0
            var objects = 0
            for (ch in raw) {
                if (escaped) escaped = false
                else if (quoted && ch == '\\') escaped = true
                else if (ch == '"') quoted = !quoted
                else if (!quoted) when (ch) {
                    ':' -> fields++
                    '{' -> objects++
                    '[', ']' -> return false
                }
            }
            return !quoted && fields == 4 && objects == 1
        }
    }

    fun valid(now: Long) = protocol == 1 && operation in setOf("diff", "outline") &&
        id.length == 36 && runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false) &&
        plain(left, 4000) && (if (operation == "diff") plain(right, 4000) else right.isEmpty()) &&
        now >= 0 && expires > now && expires - now <= WINDOW

    fun verify(raw: String, now: Long) = (inspect(raw, now) as? ReceiptReview.Preview)?.output

    fun inspect(raw: String, now: Long): ReceiptReview {
        if (now < 0) return ReceiptReview.Rejected(ReceiptIssue.FORMAT)
        if (expires <= now || expires - now > WINDOW) return ReceiptReview.Rejected(ReceiptIssue.EXPIRED)
        if (!valid(now)) return ReceiptReview.Rejected(ReceiptIssue.FORMAT)
        if (raw.length > MAX_RECEIPT || raw.toByteArray().size > MAX_RECEIPT)
            return ReceiptReview.Rejected(ReceiptIssue.SIZE)
        if (!singleEnvelope(raw)) return ReceiptReview.Rejected(ReceiptIssue.FORMAT)
        val receipt = runCatching { Json.decodeFromString(OfflineReceipt.serializer(), raw) }.getOrNull()
            ?: return ReceiptReview.Rejected(ReceiptIssue.FORMAT)
        if (receipt.protocol.isString || receipt.protocol.content != "1")
            return ReceiptReview.Rejected(ReceiptIssue.VERSION)
        if (receipt.id != id) return ReceiptReview.Rejected(ReceiptIssue.MISMATCH)
        val digest = MessageDigest.getInstance("SHA-256").digest(encode().toByteArray())
            .joinToString("") { "%02x".format(it) }
        if (receipt.digest != digest) return ReceiptReview.Rejected(ReceiptIssue.MISMATCH)
        if (!plain(receipt.output, 12000)) return ReceiptReview.Rejected(ReceiptIssue.CONTENT)
        return ReceiptReview.Preview(receipt.output)
    }
}

@Serializable
private data class OfflineReceipt(val id: String, val digest: String, val output: String, val protocol: JsonPrimitive)
