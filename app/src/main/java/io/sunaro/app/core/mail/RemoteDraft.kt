// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

internal enum class RemoteDraft { SAVED, REFUSED, UNKNOWN }

// Only a uniquely advertised, selectable special-use mailbox. Never guess a localized folder name.
private val folderLine = Regex("""\* LIST \(([^()]*)\) (?:"(?:[^"\\]|\\.)+"|NIL) (.+)""", RegexOption.IGNORE_CASE)
private val safeFolder = Regex("""[A-Za-z0-9_&,+./ -]{1,180}""")
private val validCreated = -62_135_596_800_000L..253_402_300_799_999L

private fun validFolderPath(name: String) =
    ".." !in name && name.split('/').all { it.isNotEmpty() && it != "." && it != ".." }

internal fun MailExchange.appendDraft(account: MailAccount, message: MailSubmission): RemoteDraft {
    if (message.sender != account.address || message.record.version != account.version ||
        message.letter.bcc.isNotEmpty() || message.record.created !in validCreated ||
        !prepareImap(account)) return RemoteDraft.REFUSED
    var folder: String? = null
    if (!command("L1", "LIST \"\" \"*\"") { row ->
            val match = folderLine.matchEntire(row) ?: return@command false
            val flags = match.groupValues[1].lowercase().split(' ')
            val raw = match.groupValues[2]
            if (raw.endsWith('}')) return@command false
            if ("\\drafts" !in flags) return@command true
            val name = raw.removeSurrounding("\"")
            if (folder != null || "\\noselect" in flags || !safeFolder.matches(name) ||
                !validFolderPath(name) || name.isBlank() || name.equals("INBOX", true) ||
                raw == name && ' ' in name) return@command false
            folder = name
            true
        }) return RemoteDraft.REFUSED
    val target = folder ?: return RemoteDraft.REFUSED
    val mime = message.wire().removeSuffix(".")
    if (mime.any { it.code >= 128 }) return RemoteDraft.REFUSED
    write("D1 APPEND \"$target\" (\\Draft) {${mime.length}}")
    val ready = line()
    if (ready != "+" && !ready.startsWith("+ ")) return RemoteDraft.REFUSED
    write(mime)
    repeat(32) {
        val response = line()
        when {
            response.startsWith("D1 OK ", true) -> return RemoteDraft.SAVED
            response.startsWith("D1 BAD ", true) || response.startsWith("D1 NO ", true) -> return RemoteDraft.REFUSED
            !response.startsWith("* ") || response.endsWith('}') || response.startsWith("* BYE", true) ->
                return RemoteDraft.UNKNOWN
        }
    }
    return RemoteDraft.UNKNOWN
}
