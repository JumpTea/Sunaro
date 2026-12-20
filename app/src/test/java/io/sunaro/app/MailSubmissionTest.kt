// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class MailSubmissionTest {
    private val account = MailAccount("a", "sample@qq.com", MailCheck.OK, MailCheck.OK, 1)
    private val draft = MailDraft("team@example.org", "会议确认一起讨论下周的方案🌤", "第一行\n.\n第二行")
    private val record = DispatchRecord(UUID.randomUUID().toString(), account.version, 1800000000000L)
    private val message = MailSubmission(account.address, draft, record)
    private val output = ByteArrayOutputStream()
    private fun smtp(raw: String) = MailExchange(raw.replace("\n", "\r\n").byteInputStream(), output)
    private val success = "250 ok\n250 ok\n354 start\n"

    @Test fun remoteDraftUsesUniqueSpecialUseFolderAndExactLiteralWithoutSmtpTerminator() {
        val folder = "* LIST (\\HasNoChildren \\Drafts) \"/\" \"My Drafts\"\n"
        val mime = message.wire().removeSuffix(".")
        val done = "L1 OK done\n+ ready\nD1 OK saved\n"
        assertEquals(RemoteDraft.SAVED, smtp(folder + done).appendDraft(account, message))
        assertEquals("L1 LIST \"\" \"*\"\r\nD1 APPEND \"My Drafts\" (\\Draft) {${mime.length}}\r\n$mime\r\n",
            output.toString("US-ASCII"))
        for (invalid in listOf("", folder + folder, folder.replace("My Drafts", "INBOX"),
            folder.replace("\\Drafts", "\\Noselect \\Drafts"))) {
            output.reset()
            assertEquals(RemoteDraft.REFUSED, smtp(invalid + done).appendDraft(account, message))
            assertFalse(output.toString().contains("APPEND"))
        }
        output.reset()
        assertEquals(RemoteDraft.REFUSED, smtp(folder + "L1 OK done\nD1 NO denied\n").appendDraft(account, message))
        assertFalse(output.toString().contains("From:"))
        assertEquals(RemoteDraft.UNKNOWN, smtp(folder + done.replace("D1 OK saved", "* BYE gone"))
            .appendDraft(account, message))
    }

    @Test fun plainMessageHasOneRecipientAndOneTerminator() {
        assertEquals(Delivery.ACCEPTED, smtp(success + "250-accepted\n250 queued\n").submit(message) {})
        val stream = output.toString("US-ASCII")
        assertTrue(stream.startsWith("MAIL FROM:<sample@qq.com>\r\nRCPT TO:<team@example.org>\r\nDATA\r\n"))
        assertTrue(stream.contains("Message-ID: <" + record.operation + "@qq.com>"))
        assertEquals(1, stream.split("\r\n").count { it == "." })
        val body = stream.substringAfter("\r\n\r\n").substringBefore("\r\n.")
        assertEquals(draft.body.replace("\n", "\r\n"), Base64.getMimeDecoder().decode(body).toString(Charsets.UTF_8))
        val header = stream.substringAfter("DATA\r\n").substringBefore("\r\n\r\n")
        assertEquals(draft.subject, decodeHeader(InboxKey("a", "v", 1), 4, header.toByteArray()).subject)
    }

    private val group = draft.copy(extraTo = "second@example.org， third@example.org",
        cc = "copy@example.org", bcc = "private@example.org")

    @Test fun everyRecipientIsAcceptedBeforeDataAndBlindCopyIsEnvelopeOnly() {
        val reply = "250 ok\n".repeat(6) + "354 ready\n250 queued\n"
        val groupMessage = MailSubmission(account.address, group, record)
        assertEquals(Delivery.ACCEPTED, smtp(reply).submit(groupMessage) {})
        val envelope = output.toString("US-ASCII").substringBefore("DATA\r\n")
        assertEquals(5, envelope.lines().count { it.startsWith("RCPT TO:") })
        group.recipients.forEach { assertTrue(envelope.contains("RCPT TO:<$it>\r\n")) }
        val wire = groupMessage.wire()
        assertTrue(wire.contains("To: <team@example.org>,\r\n <second@example.org>,\r\n <third@example.org>"))
        assertTrue(wire.contains("Cc: <copy@example.org>"))
        assertFalse(wire.contains("Bcc:", true))
        assertFalse(wire.contains(group.bcc))
        assertFalse(group.toString().contains(group.bcc))
        assertNull(group.mailto())
    }

    @Test fun attachmentRoundTripPreservesTheReviewedBytesAndBlindCopyPrivacy() {
        val file = DraftAttachment("团队计划.csv", "Team,Plan\r\n甲,乙\n.\n")
        val attached = group.copy(attachment = file)
        val stored = DraftSlot.encode(attached)
        assertEquals(attached, DraftSlot.read(stored).draft)
        assertTrue(DraftSlot.read(stored.replace(".csv", ".exe")).damaged)
        assertNull(DraftSlot.read(DraftSlot.encode(draft)).draft!!.attachment)
        assertNull(draft.copy(attachment = file).mailto())
        assertFalse(file.toString().contains(file.name))
        val wire = MailSubmission(account.address, attached, record).wire()
        assertFalse(wire.contains(group.bcc))
        assertTrue(wire.all { it.code < 128 })
        assertEquals(1, wire.lines().count { it == "." })
        val sections = wire.split("--sunaro-" + record.operation)
        assertEquals(4, sections.size)
        assertEquals("--\r\n.", sections.last())
        val mime = sections[2].substringBefore("\r\n\r\n").trim()
        assertEquals(file.name, mimeAttachmentName(mime.toByteArray()))
        val encoded = sections[2].substringAfter("\r\n\r\n")
        assertArrayEquals(file.text.toByteArray(), Base64.getMimeDecoder().decode(encoded))
    }

    @Test fun csvPreservesOneLeadingBomWithinTheOriginalByteLimit() {
        fun read(text: String) = DraftAttachment.read("计划.csv", text.byteInputStream())
        val csv = "\uFEFF甲,乙\r\n" + "a".repeat(8180)
        val file = read(csv)
        assertEquals(8192, file.size)
        assertArrayEquals(csv.toByteArray(), Base64.getMimeDecoder().decode(file.mimePart().substringAfter("\r\n\r\n")))
        for (bad in listOf(csv + "x", "\uFEFF", "\uFEFF  ", "\uFEFF$csv", "a\uFEFFb", "\uFEFF验证码 123456")) {
            assertTrue(runCatching { read(bad) }.isFailure)
        }
    }

    @Test fun fileSelectionRejectsInvalidBytesOversizeAndUnsafeContent() {
        fun read(bytes: ByteArray) = DraftAttachment.read("plan.txt", bytes.inputStream())
        assertEquals(8192, read(ByteArray(8192) { 65 }).size)
        for (bytes in listOf(ByteArray(8193) { 65 }, byteArrayOf(0xff.toByte()), byteArrayOf(),
            "a\u0000b".toByteArray(), "验证码 123456".toByteArray(), "a\u202Eb".toByteArray())) {
            assertTrue(runCatching { read(bytes) }.isFailure)
        }
        for (name in listOf("../a.txt", "a.pdf", "x\r\nBcc: a.txt", "a".repeat(61) + ".csv")) {
            assertTrue(runCatching { DraftAttachment(name, "text") }.isFailure)
        }
    }

    @Test fun rejectionOfFinalRecipientStopsBeforeData() {
        val result = smtp("250 ok\n".repeat(5) + "550 denied\n")
            .submit(MailSubmission(account.address, group, record)) { fail() }
        assertEquals(Delivery.REJECTED, result)
        assertFalse(output.toString().contains("DATA"))
    }

    @Test fun rejectsAmbiguousDuplicateInjectedAndExcessRecipients() {
        val nine = (1..9).joinToString(",") { "r$it@example.org" }
        assertTrue(draft.copy(cc = nine).validTo)
        for (bad in listOf(group.copy(bcc = "TEAM@example.org"), group.copy(cc = "a@test.org,"),
            group.copy(extraTo = "test@example.org\r\nBcc: other@test.org"),
            group.copy(bcc = " bad "), group.copy(cc = nine), group.copy(cc = group.bcc))) {
            assertFalse(bad.validTo)
            assertTrue(runCatching { MailSubmission(account.address, bad, record) }.isFailure)
        }
        val reply = ReplyOrigin(account.id, account.version, 1, 1, group.to, "<sample@example.org>")
        assertTrue(runCatching { MailSubmission(account.address, group, record, reply) }.isFailure)
        assertTrue(DraftSlot.read(DraftSlot.encode(group, reply = reply)).damaged)
    }

    @Test fun legacyDraftDecodesAndCopiesSurviveUnknownWithoutSingleRecipientEvidence() = runBlocking {
        val old = """{"revision":"test","to":"old@example.org","subject":"Old","body":"Old body"}"""
        assertEquals(MailDraft("old@example.org", "Old", "Old body"), DraftSlot.read(old).draft)
        val service = manager { Delivery.UNKNOWN }
        val before = service.draft(account)!!
        assertEquals(MailChange.SAVED, service.editDraft(account, before, group))
        assertNull(service.sendConfirmed(account, before))
        val current = service.draft(account)!!
        assertEquals(group, current.draft)
        assertEquals(Delivery.UNKNOWN, service.sendConfirmed(account, current))
        val pending = service.draft(account)!!
        assertEquals(group, pending.draft)
        assertNull(service.evidence(account, pending))
        assertNull(service.sendConfirmed(account, pending))
        assertEquals(1, calls)
    }

    @Test fun explicitRejectionStopsAndMalformedFinalReplyIsUnknown() {
        assertEquals(Delivery.REJECTED, smtp("250 ok\n550 denied\n").submit(message) { fail() })
        assertFalse(output.toString().contains("DATA"))
        assertEquals(Delivery.REJECTED, smtp(success + "451 deferred\n").submit(message) {})
        assertEquals(Delivery.UNKNOWN, smtp(success + "250-queued\n550 bad\n").submit(message) {})
        assertEquals(Delivery.UNKNOWN, smtp(success + "bogus\n").submit(message) {})
    }

    @Test fun invalidOrInjectedFieldsCannotBeSubmitted() {
        for (invalid in listOf(draft.copy(subject = "test\r\nBcc: user@example.org"),
            draft.copy(to = "two@example.org,other@example.org"), draft.copy(body = "验证码 123456"))) {
            assertTrue(runCatching { MailSubmission(account.address, invalid, record) }.isFailure)
        }
    }

    private inner class Vault : MailVault {
        var saved: MailCredential? = MailCredential(account, "fake-only", draft = DraftSlot.encode(draft))
        var fail = false
        override fun load() = VaultSnapshot(listOfNotNull(saved))
        override fun write(id: String, value: MailCredential?): Boolean {
            if (fail) return false
            saved = value
            return true
        }
    }
    private val vault = Vault()
    private var calls = 0
    private fun manager(reply: suspend () -> Delivery) = MailAccounts(vault, object : MailProvider {
        override suspend fun check(channel: MailChannel, address: String, code: String) = MailCheck.OK
        override suspend fun send(message: MailSubmission, code: String): Delivery {
            calls++
            assertEquals(message.record, DraftSlot.read(vault.saved!!.draft).dispatch)
            return reply()
        }
    })

    @Test fun reserveBeforeNetworkAndOldReviewIsSingleUse() = runBlocking {
        val service = manager { Delivery.ACCEPTED }
        val review = service.draft(account)!!
        vault.fail = true
        assertNull(service.sendConfirmed(account, review))
        assertEquals(0, calls)
        vault.fail = false
        assertEquals(Delivery.ACCEPTED, service.sendConfirmed(account, review))
        assertNull(service.sendConfirmed(account, review))
        val restored = manager { Delivery.ACCEPTED }
        assertNull(restored.sendConfirmed(account, restored.draft(account)!!))
        assertEquals(1, calls)
    }

    @Test fun failureToSaveReceiptRemainsUnknownAcrossRestart() = runBlocking {
        val service = manager { vault.fail = true; Delivery.ACCEPTED }
        val review = service.draft(account)!!
        assertEquals(Delivery.UNKNOWN, service.sendConfirmed(account, review))
        vault.fail = false
        val after = manager { Delivery.REJECTED }
        val unknown = after.draft(account)!!
        assertEquals(Delivery.UNKNOWN, unknown.dispatch!!.result)
        assertNull(after.sendConfirmed(account, unknown))
        assertEquals(MailChange.STALE, after.editDraft(account, unknown, null))
        assertEquals(MailChange.SAVED, after.reconcile(account, unknown, sent = false))
        assertEquals(1, calls)
        assertNull(after.sendConfirmed(account, review))
        assertEquals(Delivery.REJECTED, after.sendConfirmed(account, after.draft(account)!!))
        assertEquals(2, calls)
    }

    @Test fun pauseDuringTransmissionLeavesUncertainReceiptAndBlocksDuplicate() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val end = CompletableDeferred<Unit>()
        val service = manager {
            started.complete(Unit)
            withContext(NonCancellable) { end.await() }
            Delivery.ACCEPTED
        }
        val review = service.draft(account)!!
        val job = async { service.sendConfirmed(account, review) }
        try {
            withTimeout(5000) { started.await() }
            assertNull(service.sendConfirmed(account, review))
            assertEquals(MailChange.STALE, service.reconcile(account, service.draft(account)!!, false))
            assertEquals(MailChange.SAVED, service.change(account, false))
        } finally { end.complete(Unit) }
        job.join()
        assertTrue(job.isCancelled)
        service.change(service.list().single(), false)
        val resumed = service.list().single()
        val uncertain = service.draft(resumed)!!
        assertEquals(Delivery.UNKNOWN, uncertain.dispatch!!.result)
        assertEquals(MailChange.SAVED, service.reconcile(resumed, uncertain, true))
        assertNull(service.sendConfirmed(resumed, service.draft(resumed)!!))
        assertEquals(1, calls)
    }

    @Test fun replacingOnlyTheFileInvalidatesApprovalEvenAtTheSameSize() = runBlocking {
        val service = manager { Delivery.ACCEPTED }
        val first = draft.copy(attachment = DraftAttachment("demo.txt", "one"))
        assertEquals(MailChange.SAVED, service.editDraft(account, service.draft(account)!!, first))
        val reviewed = service.draft(account)!!
        val replacement = first.copy(attachment = DraftAttachment("demo.txt", "two"))
        assertEquals(MailChange.SAVED, service.editDraft(account, reviewed, replacement))
        assertNull(service.sendConfirmed(account, reviewed))
        assertEquals(0, calls)
        assertEquals(replacement, service.draft(account)!!.draft)
    }

    @Test fun changedContentOrRecipientInvalidatesPriorApproval() = runBlocking {
        val service = manager { Delivery.ACCEPTED }
        val original = service.draft(account)!!
        assertEquals(MailChange.SAVED, service.editDraft(account, original, draft.copy(to = "other@example.org")))
        assertNull(service.sendConfirmed(account, original))
        assertEquals(0, calls)
    }

    @Test fun explicitInboxCommandsStayLocalEvenForMalformedOrSensitiveFilters() {
        assertEquals("", HomeMailRequest.parse("查看最近邮件")!!.filter)
        assertEquals("通知", HomeMailRequest.parse("搜索邮件：通知")!!.filter)
        assertEquals("team", HomeMailRequest.parse("/mail team")!!.filter)
        for (input in listOf("查邮件 验证码 123456", "搜索邮件 密码：abc", "查邮件\n转发", "查邮件" + "a".repeat(105))) {
            assertTrue(HomeMailRequest.parse(input)!!.invalid)
            assertEquals("", HomeMailRequest.parse(input)!!.filter)
        }
        assertNull(HomeMailRequest.parse("告诉我如何查邮件"))
        assertNull(HomeMailRequest.parse("回复第二封邮件"))
    }

    @Test fun replyUsesOnlyOneRealAddressAndFoldsNoUntrustedHeaders() {
        val header = InboxHeader(InboxKey(account.id, account.version, 5), 23, "Notice", "Team", "")
        val fields = "From: Team <notice@example.org>\r\nMessage-ID: <Parent-1@example.org>\r\n"
        fun parse(extra: String) = ReplyOrigin.parse(header, (fields + extra).toByteArray())
        val reply = parse("Reply-To: Team <team@example.org>\r\n")!!
        assertEquals("notice@example.org", parse("")!!.replyTo)
        assertEquals("team@example.org", reply.replyTo)
        assertTrue(reply.current(account, draft.to))
        assertFalse(reply.current(account.copy(version = "new"), draft.to))
        assertFalse(reply.current(account, "other@example.org"))
        val wire = MailSubmission(account.address, draft, record, reply).wire()
        assertTrue(wire.contains("In-Reply-To: <Parent-1@example.org>\r\nReferences: <Parent-1@example.org>"))
        assertFalse(wire.contains("notice@example.org"))
        for (ambiguous in listOf("Reply-To: team@example.org,other@example.org", "Message-ID: <other@example.org>",
            "Reply-To: team@example.org\r\nReply-To: someone@example.org", "Reply-To: invalid")) assertNull(parse(ambiguous))
    }

    private fun threaded(extra: String): ReplyOrigin {
        val header = InboxHeader(InboxKey(account.id, account.version, 5), 23, "Notice", "Team", "")
        return ReplyOrigin.parse(header, ("From: team@example.org\r\nMessage-ID: <p@example.org>\r\n" +
            extra + "\r\n\r\n").toByteArray())!!
    }

    @Test fun referencesSurviveDraftRoundTripAndAreFoldedWithoutCopyingRawHeaders() {
        val reply = threaded("References: <a@example.org>\r\n\t<b@example.org>\r\nIn-Reply-To: <other@example.org>")
        val slot = DraftSlot.read(DraftSlot.encode(draft, reply = reply))
        val restored = slot.reply!!
        assertEquals(listOf("<a@example.org>", "<b@example.org>", "<p@example.org>"), restored.references)
        val wire = MailSubmission(account.address, draft, record, restored).wire()
        assertTrue(wire.contains("In-Reply-To: <p@example.org>\r\nReferences: <a@example.org>\r\n <b@example.org>\r\n <p@example.org>\r\n"))
        assertFalse(wire.contains("other@example.org"))
    }

    @Test fun missingReferencesUseOnlyOneUnambiguousParent() {
        assertEquals(listOf("<a@example.org>", "<p@example.org>"),
            threaded("In-Reply-To: <a@example.org>").references)
        for (extra in listOf("In-Reply-To: <a@example.org> <b@example.org>",
            "References: <a@example.org>\r\nReferences: <b@example.org>",
            "References: <a@example.org> <p@example.org>", "References: <a@example.org> <a@example.org>",
            "References: <a@example.org>\r\n Bcc: test@example.org",
            "References: <a@example.org>\r\nReply-To: other@example.org")) {
            assertEquals(listOf("<p@example.org>"), threaded(extra).references)
        }
    }

    @Test fun boundedThreadKeepsRootAndLatestAndRejectsCorruptedDraft() {
        val refs = (1..40).map { "<m$it@example.org>" }
        val reply = threaded("References: " + refs.joinToString(" "))
        assertEquals(refs.take(1) + refs.takeLast(19) + "<p@example.org>", reply.references)
        val bad = ReplyOrigin(account.id, account.version, 1, 1, draft.to, "<p@example.org>",
            listOf("<a@example.org>\r\nBcc: someone@example.org"))
        assertFalse(bad.current(account, draft.to))
        assertThrows(IllegalArgumentException::class.java) { MailSubmission(account.address, draft, record, bad) }
    }

    @Test fun storedReplyRemainsBoundAcrossRestartAndCannotSendAfterReauthorization() = runBlocking {
        val reply = ReplyOrigin(account.id, account.version, 10, 5, draft.to, "<Parent@example.org>")
        vault.saved = MailCredential(account, "fake-only")
        val editor = manager { Delivery.ACCEPTED }
        assertEquals(MailChange.SAVED, editor.editDraft(account, editor.draft(account)!!, draft, reply))
        val after = manager { Delivery.ACCEPTED }
        val slot = after.draft(account)!!
        assertEquals(reply.messageId, slot.reply!!.messageId)
        assertEquals(MailChange.STALE, after.editDraft(account, slot, draft.copy(to = "other@example.org")))
        assertEquals(MailChange.SAVED, after.connect(account.address, "changed-only", account).change)
        val changed = after.list().single()
        assertNull(after.sendConfirmed(changed, after.draft(changed)!!))
        assertEquals(0, calls)
    }

    @Test fun sentLookupOnlyExaminesOneUsableFolderAndExactHeaders() {
        val id = "<" + record.operation + "@qq.com>"
        val prefix = "S0 NO missing\n* 2 EXISTS\nS1 OK selected\n* SEARCH 7\nQ1 OK done\n"
        fun lookup(to: String): SentEvidence {
            val fields = "Message-ID: $id\nFrom: <sample@qq.com>\nTo: <$to>\n\n"
            val length = fields.replace("\n", "\r\n").length
            return smtp(prefix + "* 1 FETCH (BODY[HEADER.FIELDS (MESSAGE-ID FROM TO)] {$length}\n" +
                fields + " UID 7)\nQ2 OK done\n").checkSent(account, record.operation, draft.to)
        }
        assertEquals(SentEvidence.MATCH, lookup(draft.to))
        assertEquals(SentEvidence.UNAVAILABLE, lookup("wrong@example.org"))
        assertTrue(output.toString().contains("UID FETCH 7 (UID BODY.PEEK[HEADER.FIELDS (MESSAGE-ID FROM TO)])"))
        assertFalse(output.toString().contains("BODY.PEEK[TEXT]"))
    }

    @Test fun missingAmbiguousOrInvalidEvidenceNeverReleasesSendLock() {
        fun find(row: String) = smtp("S0 OK selected\n$row\nQ1 OK done\n").checkSent(account, record.operation, draft.to)
        assertEquals(SentEvidence.ABSENT, find("* SEARCH"))
        assertEquals(SentEvidence.MULTIPLE, find("* SEARCH 1 6"))
        assertEquals(SentEvidence.UNAVAILABLE, find("* SEARCH 1:6"))
        assertFalse(output.toString().contains("UID FETCH"))
        assertEquals(SentEvidence.UNAVAILABLE, smtp("").checkSent(account, "bad\r\nNOOP", draft.to))
    }

    private val missingFolders = "S0 NO missing\nS1 NO missing\nS2 NO missing\n"

    @Test fun uniqueSpecialSentFolderIsReadOnlyAfterExplicitRefusals() {
        val listing = "* LIST (\\Trash) \"/\" Trash\n* LIST (\\Sent \\HasNoChildren) \"/\" \"Mail/Sent Items\"\n"
        val server = smtp(missingFolders + listing + "L1 OK listed\nL2 OK selected\n* SEARCH\nQ1 OK done\n")
        assertEquals(SentEvidence.ABSENT, server.checkSent(account, record.operation, draft.to))
        assertTrue(output.toString().contains("L1 LIST (SPECIAL-USE) \"\" \"*\"\r\nL2 EXAMINE \"Mail/Sent Items\""))
        assertFalse(output.toString().contains("UID FETCH"))
    }

    @Test fun ambiguousOrUnsafeFoldersNeverReachExamine() {
        val row = "* LIST (\\Sent) \"/\" Outgoing\n"
        for (listing in listOf(row + row, row.replace("\\Sent", "\\Sent \\Noselect"),
            row.replace("Outgoing", "INBOX"), row.replace("Outgoing", "Foo\" BAD"),
            row.replace("\\Sent", "\\Trash"), row.replace("Outgoing", "{9}"))) {
            val server = smtp(missingFolders + listing + "L1 OK listed\n")
            assertEquals(SentEvidence.UNAVAILABLE, server.checkSent(account, record.operation, draft.to))
        }
        assertFalse(output.toString().contains("L2 EXAMINE"))
        output.reset()
        assertEquals(SentEvidence.UNAVAILABLE, smtp("S0 BAD unexpected\n").checkSent(account, record.operation, draft.to))
        assertFalse(output.toString().contains("L1 LIST"))
    }

    @Test fun positiveEvidenceIsAdvisoryAndStillRequiresManualReconciliation() = runBlocking {
        val service = manager { Delivery.UNKNOWN }
        val before = service.draft(account)!!
        assertNull(service.evidence(account, before))
        service.sendConfirmed(account, before)
        val after = MailAccounts(vault, object : MailProvider {
            override suspend fun check(channel: MailChannel, address: String, code: String) = MailCheck.OK
            override suspend fun evidence(account: MailAccount, code: String, operation: String, recipient: String) =
                SentEvidence.MATCH
        })
        val pending = after.draft(account)!!
        assertEquals(SentEvidence.MATCH, after.evidence(account, pending))
        assertEquals(Delivery.UNKNOWN, after.draft(account)!!.dispatch!!.result)
        assertNull(after.sendConfirmed(account, pending))
        assertEquals(MailChange.SAVED, after.reconcile(account, pending, true))
        assertEquals(SentEvidence.UNAVAILABLE, after.evidence(account, pending))
    }

    private val original = InboxHeader(InboxKey(account.id, account.version, 1), 42, "Plan", "source@example.org", "")
    private val plain = MailBody(MailCheck.OK, "Sample body", reply = ReplyOrigin(
        account.id, account.version, 1, 42, "source@example.org", "<origin@example.org>"))

    @Test fun forwardingDoesNotInheritRecipientsOrThreadAndRejectsPartialOrUnsafeText() {
        val prepared = ForwardDraft.prepare(account, original, plain)!!
        assertEquals(MailDraft("", "Fwd: Plan", "Sample body"), prepared.draft)
        for (body in listOf(MailBody(MailCheck.OK, "part", firstPartOnly = true), MailBody(MailCheck.OK, "验证码 123456"),
            MailBody(MailCheck.OK, "a".repeat(2001)), MailBody(MailCheck.OK, "gone", expired = true),
            MailBody(MailCheck.NETWORK, "no"))) {
            assertNull(ForwardDraft.prepare(account, original, body))
        }
        assertNull(ForwardDraft.prepare(account.copy(version = "changed"), original, plain))
        assertNull(ForwardDraft.prepare(account.copy(paused = true), original, plain))
        assertNull(ForwardDraft.prepare(account, InboxHeader(original.key, 42, "a".repeat(160), "", ""), plain))
    }

    @Test fun forwardingSurvivesRestartAndUnknownOutcomeWithoutBecomingAReply() = runBlocking {
        vault.saved = MailCredential(account, "fake-only")
        val prepared = ForwardDraft.prepare(account, original, plain)!!
        val mail = prepared.draft.copy(to = draft.to)
        val service = manager { Delivery.UNKNOWN }
        val empty = service.draft(account)!!
        assertEquals(MailChange.STALE, service.editDraft(account, empty, mail, plain.reply, prepared.source))
        assertEquals(MailChange.SAVED, service.editDraft(account, empty, mail, forward = prepared.source))
        assertEquals(MailChange.STALE, service.editDraft(account, empty, mail, forward = prepared.source))
        val restored = manager { Delivery.UNKNOWN }
        val review = restored.draft(account)!!
        assertTrue(review.forward!!.current(account))
        assertNull(review.reply)
        assertEquals(MailChange.STALE, restored.editDraft(account, review, mail, forward = null))
        assertEquals(Delivery.UNKNOWN, restored.sendConfirmed(account, review))
        val pending = restored.draft(account)!!
        assertNull(restored.sendConfirmed(account, pending))
        assertEquals(MailChange.SAVED, restored.reconcile(account, pending, false))
        assertTrue(restored.draft(account)!!.forward!!.current(account))
        assertEquals(1, calls)
    }

    @Test fun renewedAccountCannotSendOldForwardOrChangeItsOrigin() = runBlocking {
        val prepared = ForwardDraft.prepare(account, original, plain)!!
        val updated = account.copy(version = "renewed")
        vault.saved = MailCredential(updated, "fake-only", draft = DraftSlot.encode(draft, forward = prepared.source))
        val service = manager { Delivery.ACCEPTED }
        val saved = service.draft(updated)!!
        assertNull(service.sendConfirmed(updated, saved))
        assertEquals(MailChange.STALE, service.editDraft(updated, saved, draft.copy(body = "Changed")))
        assertEquals(0, calls)
        assertEquals(MailChange.SAVED, service.editDraft(updated, saved, null))
    }
}
