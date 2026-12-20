// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

import kotlinx.coroutines.runBlocking
import io.sunaro.app.core.CoreSettings
import io.sunaro.app.core.withIntelligence
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class NimMailFlowTest {
    private val account = MailAccount("fixture", "owner@qq.com", MailCheck.OK, MailCheck.OK, 1,
        alerts = true, watchId = "fixture-watch")
    private var raw = Json.encodeToString(MailCredential(account, "fixture-only"))
    private var writable = true
    private val vault = object : MailVault {
        override fun load() = readMailSlots(listOf(account.id)) { raw }
        override fun write(id: String, value: MailCredential?): Boolean {
            if (!writable) return false
            raw = Json.encodeToString(requireNotNull(value))
            return true
        }
    }
    private var uid = 1L
    private var validity = 7L
    private val submissions = mutableListOf<MailSubmission>()
    private var outcome = Delivery.ACCEPTED
    private val provider = object : MailProvider {
        override suspend fun check(channel: MailChannel, address: String, code: String) = MailCheck.OK
        override suspend fun page(account: MailAccount, code: String, cursor: InboxCursor?): InboxPage {
            val key = InboxKey(account.id, account.version, validity)
            return InboxPage(MailCheck.OK, (uid downTo 1L).take(10).map {
                InboxHeader(key, it, "Plan", "Team", "Friday")
            })
        }
        override suspend fun body(account: MailAccount, code: String, header: InboxHeader) =
            MailBody(MailCheck.OK, "Sample", reply = ReplyOrigin(account.id, account.version,
                header.key.validity, header.uid, "team@example.org", "<msg@example.org>"))
        override suspend fun send(message: MailSubmission, code: String): Delivery {
            submissions += message
            return outcome
        }
    }
    private fun restart() = MailAccounts(vault, provider)

    @Test fun globalLevelsApplyTogetherWithoutGrantingAccess() {
        val original = CoreSettings()
        for (level in 0..2) {
            val next = original.withIntelligence(level)
            assertEquals(level > 0, next.streamReply)
            assertEquals(level > 0, next.voice.smartDuplex)
            assertEquals(level == 2, next.voice.quickReply)
            assertEquals(level == 2, next.letters.checksMail)
            assertEquals(level > 0, next.letters.notify)
            assertEquals(original.access, next.access)
            assertEquals("", next.letters.destination)
            assertFalse(next.letters.watchesHome)
        }
    }

    @Test fun defaultOrangeAndSavedLooksSurviveLevelChanges() {
        val initial = io.sunaro.app.core.letters.LetterAccess()
        assertEquals(1, initial.shape)
        for (look in 0..2) {
            val saved = initial.copy(shape = look)
            val loaded = Json.decodeFromString<io.sunaro.app.core.letters.LetterAccess>(Json.encodeToString(saved))
            assertEquals(look, loaded.withInitiative(2).withInitiative(1).shape)
        }
    }

    @Test fun systemAlertRequiresBothCurrentPermissions() {
        val legacy = io.sunaro.app.core.letters.LetterAccess()
        val high = legacy.withInitiative(2)
        assertTrue(mayNotifyMail(high))
        assertFalse(mayNotifyMail(high.copy(notify = false)))
        assertTrue(high.copy(notify = false).checksMail)
        assertFalse(mayNotifyMail(high.withInitiative(1)))
        assertFalse(mayNotifyMail(legacy))
        assertTrue(mayNotifyMail(legacy.copy(notify = true)))
    }

    @Test fun burstCoalescesAndStaleDismissalCannotHideLaterMail() = runBlocking {
        val service = restart()
        assertFalse(service.pollWatch(account, 1))
        assertTrue(service.mailNotices.value.isEmpty())
        uid = 30
        assertTrue(service.pollWatch(account, 2))
        val shown = service.mailNotices.value
        assertEquals(1, shown.size)
        val next = restart()
        next.directory()
        assertEquals(shown, next.mailNotices.value)
        assertFalse(next.pollWatch(account, 3))
        uid++
        assertTrue(next.pollWatch(account, 4))
        val latest = next.mailNotices.value
        assertNotEquals(shown, latest)
        assertTrue(next.dismissNotices(shown))
        assertEquals(latest, next.mailNotices.value)
        writable = false
        assertFalse(next.dismissNotices(latest))
        assertEquals(latest, next.mailNotices.value)
        writable = true
        assertTrue(next.dismissNotices(latest))
        val reopened = restart()
        reopened.directory()
        assertTrue(reopened.mailNotices.value.isEmpty())
        assertFalse(reopened.pollWatch(account, 5))
        assertTrue(submissions.isEmpty())
    }

    @Test fun revokeOrMailboxResetRemovesHintAndFailedWriteDoesNotPublish() = runBlocking {
        val service = restart()
        assertFalse(service.pollWatch(account, 1))
        uid++
        writable = false
        assertFalse(service.pollWatch(account, 2))
        assertTrue(service.mailNotices.value.isEmpty())
        writable = true
        assertTrue(service.pollWatch(account, 3))
        validity++
        assertFalse(service.pollWatch(account, 4))
        assertTrue(service.mailNotices.value.isEmpty())
        uid++
        assertTrue(service.pollWatch(account, 5))
        assertEquals(MailChange.SAVED, service.configureWatch(account, false, ""))
        assertTrue(service.mailNotices.value.isEmpty())
        assertFalse(service.pollWatch(account, 6))
    }

    @Test fun composeRequiresReviewOfLatestRevisionAndCannotReplay() = runBlocking {
        val service = restart()
        val draft = requireNotNull(HomeMailRequest.nim("写邮件给team@example.org，主题：计划，正文：周五见")?.compose)
        val empty = requireNotNull(service.draft(account))
        assertEquals(MailChange.SAVED, service.editDraft(account, empty, draft))
        assertEquals(MailChange.STALE, service.editDraft(account, empty, draft.copy(subject = "替换")))
        val first = requireNotNull(service.draft(account))
        val revised = draft.copy(body = "周六见")
        assertEquals(MailChange.SAVED, service.editDraft(account, first, revised))
        assertNull(service.sendConfirmed(account, first))
        val reviewed = requireNotNull(service.draft(account))
        assertTrue(submissions.isEmpty())
        assertEquals(Delivery.ACCEPTED, service.sendConfirmed(account, reviewed))
        val next = restart()
        assertNull(next.sendConfirmed(account, reviewed))
        assertFalse(requireNotNull(next.draft(account)).canSubmit)
        assertEquals(revised, submissions.single().letter)
    }

    @Test fun replyBindsSelectedMessageAndUnknownResultSurvivesRestart() = runBlocking {
        val service = restart()
        val text = requireNotNull(HomeMailRequest.nim("回复邮件：好的")?.replyText)
        val row = requireNotNull(service.page(account)).rows.single()
        val origin = requireNotNull(service.body(account, row)?.reply)
        val draft = MailDraft(origin.replyTo, "Re: " + row.subject, text)
        val empty = requireNotNull(service.draft(account))
        assertEquals(MailChange.STALE, service.editDraft(account, empty, draft.copy(to = "other@example.org"), origin))
        assertEquals(MailChange.SAVED, service.editDraft(account, empty, draft, origin))
        val reviewed = requireNotNull(service.draft(account))
        assertTrue(origin.sameMessage(reviewed.reply))
        assertTrue(submissions.isEmpty())
        outcome = Delivery.UNKNOWN
        assertEquals(Delivery.UNKNOWN, service.sendConfirmed(account, reviewed))
        val next = restart()
        val pending = requireNotNull(next.draft(account))
        assertFalse(pending.canSubmit)
        assertNull(next.sendConfirmed(account, pending))
        assertEquals(MailChange.STALE, next.editDraft(account, pending, null))
        assertTrue(submissions.single().wire().contains("In-Reply-To: <msg@example.org>"))
    }
}
