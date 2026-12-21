// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

import java.io.InputStream
import java.nio.charset.CharacterCodingException
import java.util.Base64
import kotlinx.serialization.Serializable

/** An immutable, reviewed copy. No URI, persistent read permission or filesystem path. */
@Serializable
internal data class DraftAttachment(val name: String, val text: String) {
    val size get() = text.toByteArray().size
    val type get() = if (name.endsWith(".csv", true)) "text/csv" else "text/plain"

    init {
        require(name.length in 5..64 && name.first() != '.' && name.matches(fileName))
        require(attachmentName(listOf("name", name), null) == name && quickBlocked(name) == null)
        require(text.length <= LIMIT && size <= LIMIT)
        // Keep the original bytes for review, storage and delivery. Only the initial signature is exempt.
        val content = text.removePrefix("\uFEFF")
        require(quickBlocked(content) == null)
        require('\r' !in content.replace("\r\n", "") && !hidden.containsMatchIn(content))
    }

    override fun toString() = "DraftAttachment(redacted)"

    fun mimePart(): String {
        val filename = name.toByteArray().joinToString("") {
            val byte = it.toInt() and 255
            "%" + HEX[byte shr 4] + HEX[byte and 15]
        }
        val encoded = Base64.getMimeEncoder(76, "\r\n".toByteArray()).encodeToString(text.toByteArray())
        return "Content-Type: $type; charset=UTF-8\r\nContent-Disposition: attachment;\r\n" +
            " filename*=UTF-8''$filename\r\nContent-Transfer-Encoding: base64\r\n\r\n$encoded"
    }

    companion object {
        const val LIMIT = 8192
        private const val HEX = "0123456789ABCDEF"
        private val fileName = Regex("""[\p{L}\p{N} _().-]+\.(txt|csv)""", RegexOption.IGNORE_CASE)
        private val hidden = Regex("""[\p{Cf}\p{Zl}\p{Zp}\uFFFD]""")

        fun read(name: String, stream: InputStream): DraftAttachment {
            val buffer = ByteArray(LIMIT + 1)
            var at = 0
            while (at < buffer.size) {
                val n = stream.read(buffer, at, buffer.size - at)
                if (n < 0) break
                require(n > 0)
                at += n
            }
            require(at <= LIMIT)
            val decoded = try {
                buffer.decodeToString(0, at, throwOnInvalidSequence = true)
            } catch (error: CharacterCodingException) {
                throw IllegalArgumentException("Malformed UTF-8", error)
            }
            return DraftAttachment(name, decoded)
        }
    }
}
