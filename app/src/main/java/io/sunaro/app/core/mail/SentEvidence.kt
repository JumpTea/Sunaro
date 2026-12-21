// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

import java.util.UUID

internal enum class SentEvidence { MATCH, ABSENT, MULTIPLE, UNAVAILABLE }

private val sentFolders = listOf("&XfJT0ZAB-", "Sent", "Sent Messages")
private val headerLine = Regex(
    """\* \d+ FETCH \((?:UID (\d+) )?BODY\[HEADER\.FIELDS \(MESSAGE-ID FROM TO\)] \{(\d+)\}""",
    RegexOption.IGNORE_CASE
)

/** An optional read-only hint. The first recognized folder is not necessarily authoritative. */
internal fun MailExchange.checkSent(account: MailAccount, operation: String, recipient: String): SentEvidence {
    val failed = SentEvidence.UNAVAILABLE
    if (runCatching { UUID.fromString(operation).toString() }.getOrNull() != operation ||
        !MailDraft.validAddress(recipient) || MailService.resolve(account.address) == null) return failed
    if (!prepareImap(account)) return failed
    var selected = false
    for ((index, folder) in sentFolders.withIndex()) {
        val tag = "S$index"
        write("$tag EXAMINE \"$folder\"")
        var refused = false
        for (i in 1..64) {
            val response = line()
            when {
                response.startsWith("$tag OK ", true) -> { selected = true; break }
                response.startsWith("$tag NO ", true) -> { refused = true; break }
                !response.startsWith("* ") || response.startsWith("* BYE", true) || response.endsWith('}') -> return failed
            }
        }
        if (selected) break
        if (!refused) return failed
    }
    if (!selected && !examineSpecialSent()) return failed
    val id = "<" + operation + "@" + account.address.substringAfter('@') + ">"
    var ids: List<String>? = null
    if (!command("Q1", "UID SEARCH HEADER Message-ID \"$id\"") { row ->
            if (ids != null) return failed
            ids = when {
                row.equals("* SEARCH", true) -> emptyList()
                row.startsWith("* SEARCH ", true) -> row.drop(9).trim().split(' ')
                else -> return failed
            }
            true
        }) return failed
    val found = ids ?: return failed
    if (found.isEmpty()) return SentEvidence.ABSENT
    if (found.any { (it.toLongOrNull() ?: 0L) !in 1L..4294967295L || it.any { c -> c !in '0'..'9' } }) return failed
    val uid = found.singleOrNull() ?: return SentEvidence.MULTIPLE
    var verified = false
    if (!command("Q2", "UID FETCH $uid (UID BODY.PEEK[HEADER.FIELDS (MESSAGE-ID FROM TO)])") { row ->
            if (verified) return failed
            val match = headerLine.matchEntire(row) ?: return failed
            val length = match.groupValues[2].toIntOrNull()?.takeIf { it in 1..4096 } ?: return failed
            val raw = literal(length).toString(Charsets.US_ASCII)
            val before = match.groupValues[1]
            if (before.isNotEmpty() && before != uid) return failed
            if (!line().equals(if (before.isEmpty()) " UID $uid)" else ")", true)) return failed
            val fields = mutableMapOf<String, String>()
            for (value in raw.replace(Regex("""\r\n[ \t]+"""), " ").split("\r\n")) {
                if (value.isEmpty()) continue
                val key = value.substringBefore(':').lowercase()
                if (fields.put(key, value.substringAfter(':', "").trim()) != null) return failed
            }
            verified = fields["message-id"] == id &&
                MailDraft.addressFrom(fields["from"].orEmpty()) == account.address &&
                MailDraft.addressFrom(fields["to"].orEmpty()) == recipient
            verified
        }) return failed
    return if (verified) SentEvidence.MATCH else failed
}

// Request special-use folders only. Never interpolate arbitrary server text into a command.
private val specialFolder = Regex(
    """\* LIST \(([^()]*)\) (?:NIL|"(?:[^"\\]|\\.)+") (?:"([^"]+)"|([^ "]+))""", RegexOption.IGNORE_CASE
)
private val safeFolder = Regex("""[A-Za-z0-9&,+._/ -]{1,255}""")

private fun validFolderPath(name: String) =
    ".." !in name && name.split('/').all { it.isNotEmpty() && it != "." && it != ".." }

private fun MailExchange.examineSpecialSent(): Boolean {
    var sent: String? = null
    if (!command("L1", "LIST (SPECIAL-USE) \"\" \"*\"") { row ->
            val match = specialFolder.matchEntire(row) ?: return false
            val flags = match.groupValues[1].lowercase().split(' ')
            if ("\\sent" in flags) {
                if (sent != null || "\\noselect" in flags || "\\nonexistent" in flags) return false
                val name = match.groupValues[2].ifEmpty { match.groupValues[3] }
                if (!safeFolder.matches(name) || !validFolderPath(name) || name.isBlank() ||
                    name.equals("INBOX", true) || name in sentFolders) return false
                sent = name
            }
            true
        }) return false
    val folder = sent ?: return false
    return command("L2", "EXAMINE \"$folder\"") { !it.endsWith('}') }
}
