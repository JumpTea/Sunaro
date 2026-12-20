// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

import kotlinx.coroutines.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException

class MailAccountsTest {
    private val address = "alpha@qq.com"
    private val code = "sample-only"
    private val ok = MailProvider { _, _, _ -> MailCheck.OK }

    private class Vault : MailVault {
        val data = mutableMapOf<String, MailCredential>()
        var fail = false
        override fun load() = VaultSnapshot(data.values.toList())
        override fun write(id: String, value: MailCredential?): Boolean {
            if (fail) return false
            if (value == null) data.remove(id) else data[id] = value
            return true
        }
    }

    @Test fun remoteDraftRequiresExactReviewAndCannotBeRepeatedAfterDroppedAcknowledgement() = runBlocking {
        val vault = Vault()
        var uploads = 0
        val manager = MailAccounts(vault, object : MailProvider {
            override suspend fun check(channel: MailChannel, address: String, code: String) = MailCheck.OK
            override suspend fun upload(account: MailAccount, message: MailSubmission, code: String): RemoteDraft {
                uploads++
                assertEquals(RemoteDraft.UNKNOWN, MailAccounts(vault, ok).draft(account)?.remote)
                assertEquals("测试", message.letter.attachment?.text)
                throw IOException()
            }
        })
        manager.connect(address, code)
        val author = manager.list().single()
        val mail = MailDraft("test@example.org", "Plan", "body", attachment = DraftAttachment("计划.txt", "测试"))
        val hidden = mail.copy(bcc = "blind@example.org")
        assertEquals(MailChange.SAVED, manager.editDraft(author, manager.draft(author)!!, hidden))
        assertNull(manager.uploadConfirmed(author, manager.draft(author)!!))
        manager.editDraft(author, manager.draft(author)!!, mail)
        val earlier = manager.draft(author)!!
        manager.editDraft(author, earlier, mail.copy(subject = "changed"))
        assertNull(manager.uploadConfirmed(author, earlier))
        val reviewed = manager.draft(author)!!
        assertEquals(RemoteDraft.UNKNOWN, manager.uploadConfirmed(author, reviewed))
        assertNull(manager.uploadConfirmed(author, reviewed))
        val reopened = MailAccounts(vault, ok)
        val pending = reopened.draft(author)!!
        assertEquals(RemoteDraft.UNKNOWN, pending.remote)
        assertNull(reopened.uploadConfirmed(author, pending))
        assertEquals(1, uploads)
    }

    @Test fun newInboxGetsAlertsOnlyAndReplacingCredentialsKeepsOptOut() = runBlocking {
        val manager = MailAccounts(Vault(), ok)
        manager.connect(address, code)
        val fresh = manager.list().single()
        assertTrue(fresh.alerts && fresh.watchId.isNotBlank())
        assertTrue(fresh.autoTo.isEmpty())
        assertEquals(MailChange.SAVED, manager.configureWatch(fresh, false, ""))
        manager.connect(address, "replacement", manager.list().single())
        val off = manager.list().single()
        assertFalse(off.alerts)
        assertTrue(off.watchId.isEmpty())
        val outgoing = MailAccounts(Vault()) { channel, _, _ ->
            if (channel == MailChannel.IMAP) MailCheck.REJECTED else MailCheck.OK
        }
        outgoing.connect(address, code)
        assertFalse(outgoing.list().single().alerts)
    }

    @Test fun restrictedTargetsAndInputs() {
        assertEquals(MailService.QQ, MailService.resolve(address))
        assertEquals(MailService.NETEASE, MailService.resolve("beta@163.com"))
        for (invalid in listOf("a@x.qq.com", "$address.invalid", "a@163.com\r\n", "@qq.com", "a@b@qq.com"))
            assertNull(MailService.resolve(invalid))
        assertFalse(validMailCode("12345678"))
        assertFalse(validMailCode("sample\r\nNOOP"))
    }

    @Test fun separateAccountsSurviveRestartPauseAndDisconnect() = runBlocking {
        val vault = Vault()
        val first = MailAccounts(vault, ok)
        val addresses = listOf(address, "beta@qq.com", "alpha@163.com")
        for (email in addresses) assertEquals(MailChange.SAVED, first.connect(email, code).change)
        assertEquals(MailChange.DUPLICATE, first.connect(address, code).change)
        val manager = MailAccounts(vault, ok)
        val rows = manager.list()
        assertEquals(3, rows.map { it.id }.toSet().size)
        val target = rows.single { it.address == address }
        assertFalse(target.toString().contains(code))
        assertEquals(MailChange.SAVED, manager.change(target, false))
        val restored = MailAccounts(vault, ok)
        val paused = restored.list().single { it.paused }
        assertNotEquals(target.version, paused.version)
        assertEquals(MailChange.STALE, restored.change(target, true))
        assertEquals(MailChange.SAVED, restored.change(paused, true))
        assertEquals(rows - target, MailAccounts(vault, ok).list())
        assertEquals(MailChange.STALE, restored.connect(address, code, target).change)
    }

    @Test fun rotatingAuthorizationCodeDoesNotResumeAPausedMailbox() = runBlocking {
        for (email in listOf("alpha@qq.com", "alpha@163.com")) {
            val vault = Vault()
            val manager = MailAccounts(vault, ok)
            assertEquals(MailChange.SAVED, manager.connect(email, code).change)
            val initial = manager.list().single()
            assertEquals(MailChange.SAVED, manager.change(initial, false))
            val paused = manager.list().single()
            assertEquals(MailChange.SAVED, manager.connect(email, "replacement", paused).change)
            val reopened = MailAccounts(vault, ok)
            val updated = reopened.list().single()
            assertTrue(updated.paused)
            assertEquals(initial.id, updated.id)
            assertNotEquals(paused.version, updated.version)
            assertEquals("replacement", vault.data.getValue(updated.id).code)
            assertNull(reopened.draft(updated))
            assertEquals(MailChange.STALE, reopened.change(paused, false))
            assertEquals(MailChange.SAVED, reopened.change(updated, false))
            assertFalse(reopened.list().single().paused)
        }
    }

    @Test fun partialSuccessAndFailedReplacementPreserveExistingCredential() = runBlocking {
        val vault = Vault()
        val partial = MailAccounts(vault) { channel, _, _ ->
            if (channel == MailChannel.IMAP) MailCheck.OK else MailCheck.REJECTED
        }
        assertEquals(MailChange.SAVED, partial.connect(address, code).change)
        val row = partial.list().single()
        assertEquals(MailCheck.REJECTED, row.outgoing)
        for (error in listOf(MailCheck.TLS, MailCheck.NETWORK, MailCheck.REJECTED)) {
            val failed = MailAccounts(vault) { _, _, _ -> error }
            assertEquals(MailChange.FAILED, failed.connect(address, "different", row).change)
            assertEquals(code, vault.data.getValue(row.id).code)
        }
        vault.fail = true
        assertEquals(MailChange.STORAGE, partial.change(row, true))
        assertEquals(MailChange.STORAGE, partial.connect(address, "different", row).change)
        assertEquals(row, partial.list().single())
    }

    @Test fun disconnectCancelsLateReauthorizationAndDuplicate() = runBlocking {
        val vault = Vault()
        MailAccounts(vault, ok).connect(address, code)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val manager = MailAccounts(vault) { channel, _, _ ->
            if (channel == MailChannel.SMTP) {
                started.complete(Unit)
                withContext(NonCancellable) { release.await() }
            }
            MailCheck.OK
        }
        val row = manager.list().single()
        val late = async { manager.connect(address, code, row) }
        started.await()
        try {
            assertEquals(MailChange.DUPLICATE, manager.connect(address, code, row).change)
            assertEquals(MailChange.SAVED, manager.change(row, true))
        } finally { release.complete(Unit) }
        late.join()
        assertTrue(late.isCancelled)
        assertTrue(vault.data.isEmpty())
    }

    private fun exchange(channel: MailChannel, transcript: String, out: ByteArrayOutputStream) =
        MailExchange(transcript.replace("\n", "\r\n").byteInputStream(), out).authenticate(channel, address, code)

    @Test fun imapRequiresMatchingTag() {
        val out = ByteArrayOutputStream()
        assertEquals(MailCheck.OK, exchange(MailChannel.IMAP, "* OK hi\n* CAPABILITY IMAP4rev1\nA1 OK ready\n", out))
        assertEquals("A1 LOGIN \"$address\" \"$code\"\r\n", out.toString())
        assertEquals(MailCheck.UNSUPPORTED, exchange(MailChannel.IMAP, "* OK hi\nA2 OK unrelated\n", out))
        assertEquals(MailCheck.REJECTED, exchange(MailChannel.IMAP, "* OK hi\nA1 NO denied\n", out))
    }

    @Test fun smtpAuthenticationNeverSendsMail() {
        val out = ByteArrayOutputStream()
        val greeting = "220 ready\n250-test\n250 AUTH LOGIN PLAIN\n"
        assertEquals(MailCheck.OK, exchange(MailChannel.SMTP, greeting + "334 user\n334 password\n235 accepted\n", out))
        assertEquals(listOf("EHLO [127.0.0.1]", "AUTH LOGIN", "YWxwaGFAcXEuY29t", "c2FtcGxlLW9ubHk="),
            out.toString().trim().lines())
        out.reset()
        assertEquals(MailCheck.REJECTED, exchange(MailChannel.SMTP, greeting + "535 denied\n", out))
        assertEquals(2, out.toString().trim().lines().size)
        out.reset()
        assertEquals(MailCheck.UNSUPPORTED, exchange(MailChannel.SMTP, "220 ready\n250 AUTH PLAIN\n", out))
        assertFalse(out.toString().contains("AUTH LOGIN"))
    }

    @Test(expected = IOException::class) fun boundedServerResponse() {
        exchange(MailChannel.IMAP, "* OK " + "a".repeat(4096), ByteArrayOutputStream())
    }

    @Test fun statusRequiresMatchingInboxAndCompletion() {
        val out = ByteArrayOutputStream()
        val line = "* STATUS \"INBOX\" (UIDNEXT 90 MESSAGES 20 UIDVALIDITY 4294967295 UNSEEN 2)\r\n"
        fun status(reply: String) = MailExchange(reply.byteInputStream(), out).status()
        val end = "A2 OK done\r\n"
        assertEquals(InboxCount(20, 2, 4294967295L, 90), status(line + end).count)
        assertEquals("A2 STATUS INBOX (MESSAGES UNSEEN UIDVALIDITY UIDNEXT)\r\n", out.toString())
        for (invalid in listOf(line + line, line.replace("INBOX", "Other"), line.replace("UNSEEN 2", "UNSEEN 21"),
            line.replace("4294967295", "4294967296"), line.replace("UIDNEXT", "MESSAGES"), "")) {
            assertNull(status(invalid + end).count)
        }
        assertNull(status(line + "A2 NO refused\r\n").count)
    }

    @Test fun inboxIsBoundToAccountAndGrantVersion() = runBlocking {
        val vault = Vault()
        val calls = mutableListOf<String>()
        val manager = MailAccounts(vault, object : MailProvider {
            override suspend fun check(channel: MailChannel, address: String, code: String) = MailCheck.OK
            override suspend fun inbox(address: String, code: String): InboxResult {
                calls.add(address)
                return InboxResult(MailCheck.OK, InboxCount(4, 1, 99, 5))
            }
        })
        manager.connect(address, code)
        val original = manager.list().single()
        assertEquals(1L, manager.inbox(original)?.count?.unread)
        assertNull(manager.inbox(original.copy(address = "beta@163.com")))
        manager.change(original, false)
        assertNull(manager.inbox(manager.list().single()))
        manager.change(manager.list().single(), false)
        assertNull(manager.inbox(original))
        assertEquals(listOf(address), calls)
    }

    @Test fun malformedMissingAndConflictingSlotsAreIsolated() {
        val account = MailAccount("a", address, MailCheck.OK, MailCheck.OK, 1)
        fun encoded(row: MailAccount, schema: Int = 1) = Json.encodeToString(MailCredential(row, code, schema))
        val slots = mapOf(
            "a" to encoded(account),
            "b" to encoded(account.copy(id = "b", address = "alias@163.com")),
            "c" to encoded(account.copy(id = "c", address = "alias@163.com")),
            "d" to encoded(account),
            "e" to "{",
            "f" to null,
            "g" to encoded(account.copy(id = "g", address = "other@163.com"), 2)
        )
        val result = readMailSlots(slots.keys.toList() + "h") {
            if (it == "h") throw ClassCastException()
            slots[it]
        }
        assertEquals(7, result.unavailable)
        assertEquals(account, result.entries.single().account)
    }

    @Test fun retryRestoresHiddenAccountsWithoutReplacingTheirSecrets() = runBlocking {
        val vault = Vault()
        val original = MailAccounts(vault, ok)
        original.connect(address, code)
        original.connect("beta@163.com", code)
        val hidden = original.list().first()
        var damaged = true
        val manager = MailAccounts(object : MailVault by vault {
            override fun load() = if (damaged)
                VaultSnapshot(vault.data.values.filterNot { it.account == hidden }, 1) else vault.load()
        }, ok)
        assertEquals(1, manager.directory().unavailable)
        assertEquals(MailChange.STORAGE, manager.connect(address, "replacement").change)
        assertEquals(MailChange.SAVED, manager.change(manager.list().single(), false))
        damaged = false
        val recovered = manager.directory(retry = true)
        assertEquals(0, recovered.unavailable)
        assertEquals(hidden, recovered.accounts.first())
        assertTrue(recovered.accounts.last().paused)
        assertEquals(code, vault.data.getValue(hidden.id).code)
    }

    @Test fun pausingDuringReadDropsLateCountsAndKeepsOtherAccountsAvailable() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val manager = MailAccounts(Vault(), object : MailProvider {
            override suspend fun check(channel: MailChannel, address: String, code: String) = MailCheck.OK
            override suspend fun inbox(address: String, code: String): InboxResult {
                if (address == this@MailAccountsTest.address) {
                    started.complete(Unit)
                    withContext(NonCancellable) { release.await() }
                }
                return InboxResult(MailCheck.OK, InboxCount(5, 2, 8, 6))
            }
        })
        manager.connect(address, code)
        manager.connect("beta@163.com", code)
        val (first, second) = manager.list()
        val read = async { manager.inbox(first) }
        try {
            withTimeout(5000) { started.await() }
            assertNull(manager.inbox(first))
            assertEquals(2L, manager.inbox(second)?.count?.unread)
            assertEquals(MailChange.SAVED, manager.change(first, false))
        } finally { release.complete(Unit) }
        read.join()
        assertTrue(read.isCancelled)
        assertNull(manager.inbox(first))
    }

    @Test fun disconnectDropsLatePageAndDoesNotBlockSecondMailbox() = lateRead(false)

    @Test fun disconnectDropsLateRefreshAndDoesNotBlockSecondMailbox() = lateRead(true)

    private fun lateRead(refresh: Boolean) = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val manager = MailAccounts(Vault(), object : MailProvider {
            override suspend fun check(channel: MailChannel, address: String, code: String) = MailCheck.OK
            override suspend fun page(account: MailAccount, code: String, cursor: InboxCursor?): InboxPage {
                if (account.address == address) {
                    started.complete(Unit)
                    withContext(NonCancellable) { release.await() }
                }
                return InboxPage(MailCheck.OK)
            }
        })
        manager.connect(address, code)
        manager.connect("beta@163.com", code)
        val (first, second) = manager.list()
        val cached = listOf(InboxHeader(InboxKey(first.id, first.version, 8), 1, "old", "", ""))
        val read = async { if (refresh) manager.refresh(first, cached) else manager.page(first) }
        try {
            withTimeout(5000) { started.await() }
            assertNull(manager.page(first))
            assertNull(manager.page(second, InboxCursor(InboxKey(first.id, first.version, 8), listOf(1L))))
            assertEquals(MailCheck.OK, manager.page(second)?.check)
            assertEquals(MailChange.SAVED, manager.change(first, true))
        } finally { release.complete(Unit) }
        read.join()
        assertTrue(read.isCancelled)
        assertNull(manager.page(first))
    }

    @Test fun localDraftIsolationAndStaleEditProtection() = runBlocking {
        val vault = Vault()
        val manager = MailAccounts(vault, ok)
        manager.connect(address, code)
        manager.connect("beta@163.com", code)
        val (a, b) = manager.list()
        val before = manager.draft(a)!!
        val mail = MailDraft("team@example.org", "Meeting", "Next week")
        assertEquals(MailChange.SAVED, manager.editDraft(a, before, mail))
        assertEquals(MailChange.STALE, manager.editDraft(a, before, null))
        assertNull(manager.draft(b)!!.draft)
        assertEquals(mail, MailAccounts(vault, ok).draft(a)!!.draft)
        manager.change(a, false)
        assertNull(manager.draft(a))
        manager.change(manager.list().first(), false)
        val renewed = manager.list().first()
        val stored = manager.draft(renewed)!!
        assertEquals(mail, stored.draft)
        vault.fail = true
        assertEquals(MailChange.STORAGE, manager.editDraft(renewed, stored, null))
        assertEquals(mail, manager.draft(renewed)!!.draft)
        vault.fail = false
        assertEquals(MailChange.SAVED, manager.editDraft(renewed, stored, null))
        assertNull(manager.draft(renewed)!!.draft)
        assertTrue(DraftSlot.read("{").damaged)
        assertEquals(MailChange.FAILED, manager.editDraft(renewed, manager.draft(renewed)!!, mail.copy(to = "invalid")))
        assertEquals(MailChange.SAVED, manager.editDraft(renewed, manager.draft(renewed)!!, mail))
        val encoded = Json.encodeToString(vault.data.getValue(renewed.id))
        val reopened = readMailSlots(listOf(renewed.id)) { encoded }.entries.single()
        assertEquals(mail, DraftSlot.read(reopened.draft).draft)
        assertEquals(MailChange.SAVED, manager.connect(address, "new-test-only", renewed).change)
        assertNull(manager.draft(renewed))
        val replaced = manager.list().first()
        assertEquals(mail, manager.draft(replaced)!!.draft)
        assertEquals(MailChange.SAVED, manager.change(replaced, true))
        assertFalse(vault.data.containsKey(renewed.id))
    }

    @Test fun combinedInboxSortsOnlyChosenAccountsAndRejectsForeignRows() = runBlocking {
        val seen = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val manager = MailAccounts(Vault(), object : MailProvider {
            override suspend fun check(channel: MailChannel, address: String, code: String) = MailCheck.OK
            override suspend fun page(account: MailAccount, code: String, cursor: InboxCursor?): InboxPage {
                seen += account.address
                if (account.address.startsWith("down")) return InboxPage(MailCheck.NETWORK)
                val id = if (account.address.startsWith("wrong")) "foreign" else account.id
                val key = InboxKey(id, account.version, 1)
                val date = if (account.address == address) "18 Dec 2026 12:00:00 +0800" else "18 Dec 2026 05:00:00 +0000"
                return InboxPage(MailCheck.OK, listOf(InboxHeader(key, 42, "Test", "sample", date)))
            }
        })
        listOf(address, "beta@163.com", "down@qq.com", "wrong@163.com").forEach { manager.connect(it, code) }
        val (a, b, down, wrong) = manager.list()
        val result = manager.combined(listOf(a, b, down))
        assertEquals(listOf(b, a), result.rows.map { it.account })
        assertEquals(listOf(down), result.unavailable)
        assertFalse(seen.contains(wrong.address))
        assertEquals(listOf(wrong), manager.combined(listOf(wrong)).unavailable)
        assertTrue(runCatching { manager.combined(listOf(a, a)) }.isFailure)
        assertTrue(runCatching { manager.combined(listOf(a, b, down, wrong)) }.isFailure)
        assertTrue(runCatching { manager.combined(emptyList()) }.isFailure)
    }
}
