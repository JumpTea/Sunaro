// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

import kotlinx.serialization.Serializable

/** Only one unambiguous address and one ASCII message id. Never take addresses from decoded display names. */
@Serializable
internal class ReplyOrigin(
    val accountId: String, val version: String, val validity: Long, val uid: Long,
    val replyTo: String, val messageId: String,
    private val ancestors: List<String> = emptyList()
) {
    val references: List<String> get() = ancestors + messageId

    fun sameMessage(other: ReplyOrigin?) = other != null && accountId == other.accountId &&
        version == other.version && validity == other.validity && uid == other.uid &&
        replyTo == other.replyTo && references == other.references

    fun current(account: MailAccount, recipient: String) =
        accountId == account.id && version == account.version &&
            validity in 1..4294967295L && uid in 1..4294967295L &&
            validTarget(recipient)

    fun validTarget(recipient: String) =
        replyTo == recipient && MailDraft.validAddress(recipient) && validIdentifier(messageId) &&
            ancestors.size <= MAX_ANCESTORS && validChain(ancestors, messageId)

    companion object {
        private val identifier = Regex("""^<([A-Za-z0-9._+-]{1,128})@([A-Za-z0-9.-]{1,190})>$""")
        private val folded = Regex("""\r\n[ \t]+""")
        private const val MAX_ANCESTORS = 20

        private fun validIdentifier(value: String): Boolean {
            val match = identifier.matchEntire(value) ?: return false
            val local = match.groupValues[1]
            val domain = match.groupValues[2]
            if (local.startsWith('.') || local.endsWith('.') || ".." in local) return false
            if (domain.startsWith('.') || domain.endsWith('.') || ".." in domain) return false
            return domain.split('.').all {
                it.isNotEmpty() && it.length <= 63 && !it.startsWith('-') && !it.endsWith('-')
            }
        }

        private fun validChain(ids: List<String>, parent: String) =
            ids.all { validIdentifier(it) } && parent !in ids && ids.distinct().size == ids.size

        // Never pass through raw headers. Keep the root and most recent ancestors on long threads.
        private fun chain(values: Map<String, String>, parent: String): List<String> {
            val raw = values["references"] ?: values["in-reply-to"]?.takeIf { validIdentifier(it) }
                ?: return emptyList()
            val ids = raw.split(Regex("""[ \t]+"""))
            if (!validChain(ids, parent)) return emptyList()
            return if (ids.size <= MAX_ANCESTORS) ids else ids.take(1) + ids.takeLast(MAX_ANCESTORS - 1)
        }

        fun threadIds(unfolded: String): ThreadIds? {
            val fields = mutableMapOf<String, String>()
            for (line in unfolded.split("\r\n")) {
                val name = line.substringBefore(':').lowercase()
                if (name !in setOf("message-id", "references", "in-reply-to")) continue
                if (fields.put(name, line.substringAfter(':', "").trim()) != null) return null
            }
            val id = fields["message-id"]?.takeIf { validIdentifier(it) } ?: return null
            val ancestors = chain(fields, id)
            if (ancestors.isEmpty() && fields.size > 1) return null
            return ThreadIds(id, ancestors)
        }

        fun parse(header: InboxHeader, bytes: ByteArray): ReplyOrigin? {
            if (header.key.folder != "INBOX") return null
            val values = mutableMapOf<String, String>()
            var ambiguousThread = false
            val lines = bytes.toString(Charsets.US_ASCII).replace(folded, " ").split("\r\n")
            for (line in lines) {
                if (line.isEmpty()) continue
                if (':' !in line) return null
                val name = line.substringBefore(':').lowercase()
                if (values.put(name, line.substringAfter(':').trim()) != null) {
                    if (name != "references" && name != "in-reply-to") return null
                    ambiguousThread = true
                }
            }
            val id = values["message-id"]?.takeIf { validIdentifier(it) } ?: return null
            val from = values["from"] ?: return null
            val sender = MailDraft.addressFrom(from).ifEmpty { return null }
            val address = MailDraft.addressFrom(values["reply-to"] ?: from).takeIf { it.isNotEmpty() } ?: return null
            val key = header.key
            val previous = if (!ambiguousThread && address == sender) chain(values, id) else emptyList()
            return ReplyOrigin(key.accountId, key.version, key.validity, header.uid, address, id, previous)
        }
    }
}
