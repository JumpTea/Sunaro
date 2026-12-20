// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import android.content.Context
import io.sunaro.app.core.mail.*
import io.sunaro.app.core.store.SecretStore
import kotlinx.coroutines.runBlocking
import java.util.UUID

/** Offline emulator only. Never replace an existing account or use the real network provider. */
internal fun verifyMailVault(context: Context) = runBlocking {
    verifyAndroidMailParsing()
    val attempts = mutableListOf<MailSubmission>()
    val fake = object : MailProvider {
        override suspend fun check(channel: MailChannel, address: String, code: String) = MailCheck.OK

        override suspend fun send(message: MailSubmission, code: String): Delivery {
            attempts += message
            return Delivery.UNKNOWN
        }
    }
    fun open() = MailAccounts(LocalMailVault(SecretStore(context)), fake)
    val accounts = open()
    check(accounts.list().isEmpty())
    val marker = UUID.randomUUID().toString()
    val addresses = listOf("one@qq.com", "two@qq.com", "one@163.com")
    try {
        addresses.forEach { check(accounts.connect(it, marker).change == MailChange.SAVED) }
        val author = accounts.list().first()
        val letter = MailDraft("office@example.org", "Review", "Draft remains local",
            "other@example.org", "cc@example.org", "blind@example.org", DraftAttachment("团队计划.csv", "Demo,Plan"))
        check(accounts.editDraft(author, checkNotNull(accounts.draft(author)), letter) == MailChange.SAVED)
        check(open().draft(author)?.draft == letter)
        check(open().draft(accounts.list().last())?.draft == null)
        val approved = checkNotNull(accounts.draft(author))
        check(accounts.sendConfirmed(author, approved) == Delivery.UNKNOWN)
        val attempt = attempts.single()
        check(attempt.sender == author.address && attempt.letter == letter)
        val reopened = open()
        val pending = checkNotNull(reopened.draft(author))
        check(pending.dispatch == attempt.record && pending.draft == letter && !pending.canSubmit)
        check(reopened.sendConfirmed(author, approved) == null)
        check(reopened.sendConfirmed(author, pending) == null)
        check(reopened.editDraft(author, pending, null) == MailChange.STALE)
        check(attempts.size == 1)
        val slots = context.getSharedPreferences("sunaro_secrets", Context.MODE_PRIVATE)
            .all.filterKeys { it.startsWith("mail.v1.") }
        check(slots.size == 3)
        check((addresses + marker + letter.body + letter.recipients + listOf("团队计划.csv", "Demo,Plan") + attempt.record.operation).none {
            slots.toString().contains(it)
        })
        check(reopened.reconcile(author, pending, sent = true) == MailChange.SAVED)
        val checked = checkNotNull(open().draft(author))
        check(checked.dispatch == attempt.record.copy(result = Delivery.CHECKED_SENT))
        check(!checked.canSubmit && attempts.size == 1)
        val store = SecretStore(context)
        val slot = "mail.v1." + accounts.list().first().id
        val original = checkNotNull(store.get(slot))
        try {
            check(store.replaceSlot(slot, "{"))
            val isolated = open()
            val directory = isolated.directory()
            check(directory.unavailable == 1 && directory.accounts == accounts.list().drop(1))
            check(store.replaceSlot(slot, original))
            check(isolated.directory(retry = true).accounts == accounts.list())
        } finally {
            check(store.replaceSlot(slot, original))
        }
        val restored = open()
        val rows = restored.list()
        check(rows.map { it.address } == addresses.sorted())
        check(restored.change(rows.first(), false) == MailChange.SAVED)
        check(open().list().single { it.paused }.address == rows.first().address)
        check(restored.change(rows.last(), true) == MailChange.SAVED)
        check(open().list().map { it.id } == rows.dropLast(1).map { it.id })
    } finally {
        val vault = LocalMailVault(SecretStore(context))
        vault.load().entries.filter { it.code == marker }.forEach { check(vault.write(it.account.id, null)) }
    }
    check(open().list().isEmpty())
}

// Android ICU and the JVM differ on unescaped closing braces in IMAP literal patterns.
private fun verifyAndroidMailParsing() {
    val account = MailAccount("fixture", "sample@qq.com", MailCheck.OK, MailCheck.OK, 0)
    val open = "* 1 EXISTS\r\n* OK [UIDVALIDITY 5] ready\r\nE1 OK ready\r\n"
    fun server(data: String) = MailExchange(data.byteInputStream(), java.io.ByteArrayOutputStream())
    fun part(tag: String, field: String, value: String) =
        "* 1 FETCH (UID 3 BODY[$field] {" + value.toByteArray().size + "}\r\n$value)\r\n$tag OK done\r\n"
    val page = server(open + "* 1 FETCH (UID 3)\r\nF1 OK done\r\n" +
        part("H1", "HEADER.FIELDS (SUBJECT FROM DATE MESSAGE-ID REFERENCES IN-REPLY-TO)", "Subject: Sample\r\n\r\n")).readPage(account, null)
    val header = page.rows.single()
    check(header.subject == "Sample")
    val tree = """(("TEXT" "HTML" NIL NIL NIL "8BIT" 99 1)("TEXT" "CSV" NIL NIL NIL "BASE64" 4 1 NIL ("ATTACHMENT" ("FILENAME*" "UTF-8''%E4%B8%AD.csv"))) "MIXED")"""
    val parts = server(open + "* 1 FETCH (UID 3 BODYSTRUCTURE $tree)\r\nB1 OK done\r\n").listParts(account, header)
    check(parts.items.size == 2 && !parts.items.first().readable && parts.items.last().attachment)
    check(parts.items.last().displayName == "中.csv")
    val csv = "Content-Type: text/csv\r\nContent-Disposition: attachment;\r\n filename*=UTF-8''%E4%B8%AD.csv\r\nContent-Transfer-Encoding: base64\r\n\r\n"
    val preview = server(open + part("P1", "2.MIME", csv) +
        "* 1 FETCH (UID 3 BODY[2]<0> {4}\r\nYSxi)\r\nT1 OK done\r\n").readPart(account, header, parts.items.last())
    check(preview.text == "a,b" && preview.firstPartOnly)
    val literalTree = tree.replace("\"FILENAME*\" \"UTF-8''%E4%B8%AD.csv\"", "\"FILENAME\" {7}\r\n中.csv")
    val literal = server(open + "* 1 FETCH (UID 3 BODYSTRUCTURE $literalTree)\r\nB1 OK done\r\n")
        .listParts(account, header).items.last()
    check(literal.displayName == "中.csv" && literal.section == "2")
    val raw = csv.replace("filename*=UTF-8''%E4%B8%AD.csv", "filename=\"中.csv\"")
    check(server(open + part("P1", "2.MIME", raw) + part("T1", "2", "YSxi").replace("[2]", "[2]<0>"))
        .readPart(account, header, literal).text == "a,b")
    check(DraftAttachment.read("中.csv", "\uFEFFa,b".byteInputStream()).size == 6)
    val fields = "HEADER.FIELDS (CONTENT-TYPE CONTENT-TRANSFER-ENCODING CONTENT-DISPOSITION FROM REPLY-TO MESSAGE-ID REFERENCES IN-REPLY-TO)"
    val meta = "Content-Type: text/plain\r\nFrom: team@example.org\r\nMessage-ID: <parent@example.org>\r\n" +
        "References: <root@example.org>\r\n <next@example.org>\r\n\r\n"
    val body = server(open + part("M1", fields, meta) +
        part("T1", "TEXT", "Sample").replace("[TEXT]", "[TEXT]<0>")).readBody(account, header)
    check(body.text == "Sample")
    check(body.reply?.references == listOf("<root@example.org>", "<next@example.org>", "<parent@example.org>"))
    val nested = server(open + part("M1", fields, "Content-Type: multipart/mixed; boundary=x\r\n\r\n") +
        part("P1", "1.MIME", "Content-Type: multipart/alternative; boundary=y\r\n\r\n") +
        part("P2", "1.1.MIME", "Content-Type: text/plain; charset=utf-8\r\n\r\n") +
        part("T1", "1.1", "Nested").replace("[1.1]", "[1.1]<0>")).readBody(account, header)
    check(nested.text == "Nested" && nested.firstPartOnly)
    check(ForwardDraft.prepare(account, header, nested) == null)
    val sent = server("S0 OK ready\r\n* SEARCH\r\nQ1 OK done\r\n")
    check(sent.checkSent(account, UUID.randomUUID().toString(), "sample@example.org") == SentEvidence.ABSENT)
}

/** Run in two separate instrumentation processes. Never modify a non-fixture mailbox. */
internal fun verifyRestartDraft(context: Context, phase: String) = runBlocking {
    val vault = LocalMailVault(SecretStore(context))
    val manager = MailAccounts(vault, MailProvider { _, _, _ -> MailCheck.OK })
    val address = "restart-fixture@qq.com"
    val fixture = "offline-restart-only"
    val file = DraftAttachment("恢复.csv", "\uFEFF序号,内容\r\n" + "1,测试\r\n".repeat(700))
    val draft = MailDraft("review@example.org", "Restart", "Offline", attachment = file)
    val snapshot = vault.load()
    check(snapshot.unavailable == 0)
    when (phase) {
        "prepare" -> {
            check(snapshot.entries.isEmpty())
            check(manager.connect(address, fixture).change == MailChange.SAVED)
        }
        "picked" -> {
            val record = snapshot.entries.single()
            check(record.account.address == address && record.code == fixture)
            val restored = checkNotNull(manager.draft(record.account))
            check(restored.draft == MailDraft("one@example.org", "Test", "Hello",
                attachment = file.copy(name = "NimRecovery.csv")))
            check(restored.dispatch == null && restored.remote == null)
            check(manager.change(record.account, true) == MailChange.SAVED)
        }
        "write" -> {
            check(snapshot.entries.isEmpty())
            check(manager.connect(address, fixture).change == MailChange.SAVED)
            val author = manager.list().single()
            check(manager.editDraft(author, checkNotNull(manager.draft(author)), draft) == MailChange.SAVED)
        }
        "read" -> {
            val record = snapshot.entries.single()
            check(record.account.address == address && record.code == fixture)
            val restored = checkNotNull(manager.draft(record.account))
            check(restored.draft == draft && restored.dispatch == null)
            check(manager.change(record.account, true) == MailChange.SAVED)
            check(vault.load().entries.isEmpty())
        }
        else -> error("Unknown test phase")
    }
}
