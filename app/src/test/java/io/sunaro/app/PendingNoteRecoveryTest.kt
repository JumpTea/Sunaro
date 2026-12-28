// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.letters.*
import io.sunaro.app.core.mail.*
import io.sunaro.app.core.notebook.NoteRepository
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.ui.letters.CaptureCommit
import io.sunaro.app.ui.letters.CaptureReceipt
import io.sunaro.app.ui.letters.CaptureReview
import io.sunaro.app.ui.letters.ConnectorChat
import java.time.ZoneId
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PendingNoteRecoveryTest {
    @get:Rule val files = TemporaryFolder()
    private val store by lazy { JsonStore(files.root) }
    private val notes by lazy { NoteRepository(store) }
    private val now = 1_766_800_000_000L
    private var box = Mailbox()
    private val board = TaskBoard(Mutex(), { box }, { box = it; true }, object : MailDelivery {
        override fun schedule(time: Long) = error("unexpected scheduling")
        override fun dismiss() = Unit
        override fun notifyUser() = error("unexpected notification")
    }, { now }, { LetterAccess() }, { null }, TaskExecutor { error("unexpected execution") }, { "" })

    private suspend fun ConnectorChat.idle() = withTimeout(5_000) { while (busy) delay(5) }

    private suspend fun CoroutineScope.reviewRemaining(): ConnectorChat {
        val account = MailAccount("fixture", "inbox@example.invalid", MailCheck.OK, MailCheck.OK, now, version = "v1")
        val row = InboxHeader(InboxKey(account.id, account.version, 17), 2, "评审准备", "项目组", "")
        val accounts = MailAccounts(object : MailVault {
            override fun load() = VaultSnapshot(listOf(MailCredential(account, "fixture")))
            override fun write(id: String, value: MailCredential?) = false
        }, object : MailProvider {
            override suspend fun check(channel: MailChannel, address: String, code: String) = error("unexpected login")
            override suspend fun page(account: MailAccount, code: String, cursor: InboxCursor?) =
                InboxPage(MailCheck.OK, listOf(row))
            override suspend fun body(account: MailAccount, code: String, header: InboxHeader) =
                MailBody(MailCheck.OK, "待办事项：\n1. 校对图纸\n2. 确认排期")
        })
        val chat = ConnectorChat(accounts, this, { false }) { _, _ -> error("unexpected calendar") }.apply {
            clock = { now }
            localZone = { ZoneId.of("Asia/Shanghai") }
            pendingTasks = { box.tasks }
        }
        suspend fun say(input: String) {
            assertTrue(input, chat.accept(input, HomeMailRequest.nim(input)))
            chat.idle()
        }
        say("查信")
        say("提取第一封的待办")
        val list = requireNotNull(chat.capture)
        assertEquals(listOf("校对图纸", "确认排期"), list.initial.lines)
        chat.saveCapture(list, list.initial) {
            if (board.saveChecklistLines(it.lines)) CaptureCommit.Saved(CaptureReceipt.Checklist) else CaptureCommit.Failed
        }
        chat.idle()
        assertSame(CaptureReceipt.Checklist, chat.captureReceipt)
        assertTrue(board.act(box.tasks.single(), ErrandAction.Toggle(0)))
        say("把没完成的事存成笔记")
        assertEquals("- [ ] 确认排期", chat.capture?.initial?.text)
        assertNull(chat.captureReceipt)
        return chat
    }

    private suspend fun commit(review: CaptureReview, draft: CaptureDraft): CaptureCommit =
        when (val result = board.saveAgendaNote(requireNotNull(review.agenda).stamps) {
            notes.importReviewed(draft.title, draft.text)
        }) {
            is TaskBoard.AgendaNoteSave.Saved -> CaptureCommit.Saved(CaptureReceipt.Note(result.id))
            TaskBoard.AgendaNoteSave.Failed -> CaptureCommit.Failed
            TaskBoard.AgendaNoteSave.Stale -> CaptureCommit.StaleAgenda
            TaskBoard.AgendaNoteSave.Paused -> CaptureCommit.Paused
        }

    @Test fun failedIndexWriteThenEditedRetryCreatesOneNoteAndOpensItByReceiptAfterReload() = runBlocking {
        val chat = reviewRemaining()
        val review = requireNotNull(chat.capture)
        val original = notes.index.value
        val open = notes.activeDoc.value
        val blocked = files.newFolder("notes_index.json.tmp")
        blocked.resolve("held").writeText("fixture")
        chat.saveCapture(review, review.initial) { commit(review, it) }
        chat.idle()
        assertSame(review, chat.capture)
        assertTrue(review.error.isNotBlank())
        assertNull(chat.captureReceipt)
        assertTrue(blocked.deleteRecursively())
        assertEquals(original, NoteRepository(store).index.value)

        val edited = review.initial.copy(title = "评审跟进", text = "- [ ] 确认排期并更新看板")
        chat.saveCapture(review, edited) { commit(review, it) }
        chat.saveCapture(review, review.initial) { commit(review, it) }
        chat.idle()
        assertNull(chat.capture)
        val receipt = chat.captureReceipt as CaptureReceipt.Note
        chat.saveCapture(review, edited) { commit(review, it) }
        chat.idle()
        val reloaded = NoteRepository(store)
        assertEquals(original.notes.size + 1, reloaded.index.value.notes.size)
        assertEquals(open, reloaded.activeDoc.value)
        assertTrue(reloaded.importDraft(edited.title, "同名笔记"))
        var opened = 0
        chat.openCapturedNote(receipt, { reloaded.selectNote(it) != null }) { opened++ }
        chat.idle()
        assertEquals(1, opened)
        assertEquals(receipt.id, reloaded.activeDoc.value.id)
        assertEquals(edited.title, reloaded.activeDoc.value.title)
        assertEquals(edited.text, reloaded.activeDoc.value.content)
        assertEquals(setOf(0), box.tasks.single().checked)
    }

    @Test fun completingAndReopeningBetweenPreviewCheckAndCommitRequiresFreshReview() = runBlocking {
        val chat = reviewRemaining()
        val first = requireNotNull(chat.capture)
        val original = notes.index.value
        val edited = first.initial.copy(text = "旧稿中的补充说明")
        chat.saveCapture(first, edited) {
            // The chat preflight passed. Change the source before the board takes its write lock.
            repeat(2) { assertTrue(board.act(box.tasks.single(), ErrandAction.Toggle(1))) }
            commit(first, it)
        }
        chat.idle()
        val fresh = requireNotNull(chat.capture)
        assertNotSame(first, fresh)
        assertEquals(first.initial, fresh.initial)
        assertNotEquals(first.agenda?.stamps, fresh.agenda?.stamps)
        assertNull(chat.captureReceipt)
        assertEquals(original, notes.index.value)

        chat.saveCapture(first, edited) { commit(first, it) }
        chat.idle()
        assertSame(fresh, chat.capture)
        chat.saveCapture(fresh, fresh.initial) {
            assertTrue(board.act(box.tasks.single(), ErrandAction.Toggle(1)))
            commit(fresh, it)
        }
        chat.idle()
        assertTrue(box.tasks.single().handled)
        assertNull(chat.capture)
        assertNull(chat.captureReceipt)
        assertEquals(original, NoteRepository(store).index.value)
    }
}
