// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.AccessOptions
import io.sunaro.app.core.brain.*
import io.sunaro.app.core.digest.MessageBrief
import io.sunaro.app.core.evolution.MemoryStore
import io.sunaro.app.core.notebook.*
import io.sunaro.app.core.session.*
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalNotebookTest {
    @get:Rule val temp = TemporaryFolder()
    private fun extract(text: String, checklist: Boolean = false) =
        LocalNotebook.extract(NoteDocument("sample", "用例", text, 5), checklist, Int::toString)

    @Test fun summaryRanksExactExcerptsAndDoesNotCopyPrivateLinesOrCode() {
        val result = extract("记得带上书。\n聚会改到周五。\n验证码\n123456\n~~~\n请回复代码示例。\n~~~")
        val proposal = requireNotNull(result.localProposal)
        assertEquals("- 聚会改到周五。\n- 记得带上书。", proposal.suggestedText)
        assertEquals(5L, proposal.targetUpdatedAt)
        assertTrue(proposal.local)
        assertEquals(R.string.notebook_local_private.toString(), result.localNotice)
        assertNull(extract("谢谢！").localProposal)
        val long = extract("文".repeat(MessageBrief.INPUT_LIMIT + 1))
        assertNull(long.localProposal)
        assertEquals(R.string.notebook_local_too_long.toString(), long.localNotice)
    }

    @Test fun extractsOnlyExplicitUnfinishedItemsAndHonorsLaterCorrections() {
        val result = extract("""
            今天开会，聊了新计划
            - [ ] 核对地址
            - [X] 核对地址
            - [x] 排练
            待办：订票
            □ 订票
            * [ ] 会场已取消
            2. TODO: 买两本书
            未完成：交给小组
            - [ ] 登录码 123456
            ~~~
            - [ ] 示例条目
            ~~~
        """.trimIndent(), checklist = true)
        assertEquals("- [ ] 订票\n- [ ] 买两本书\n- [ ] 交给小组", result.localProposal?.suggestedText)
        val none = extract("周末过得怎么样？\n- [x] 已寄出", checklist = true)
        assertNull(none.localProposal)
        assertEquals(R.string.notebook_local_no_tasks.toString(), none.localNotice)
    }

    @Test fun cleanupPreservesMarkdownBreaksIndentationAndCode() {
        val source = "\n  缩进 \n\n\n换行  \n下一行\n~~~text\n示例  \n\n\n末行\n~~~\n\n"
        val cleaned = LocalNotebook.clean(source.lines())
        assertEquals("  缩进\n\n换行  \n下一行\n~~~text\n示例  \n\n\n末行\n~~~", cleaned)
        assertEquals(cleaned, LocalNotebook.clean(cleaned.lines()))
    }

    @Test fun reviewedProposalCannotOverwriteEditsUndoOrAnotherOpenPage() {
        val notes = NoteRepository(JsonStore(temp.newFolder()))
        val first = notes.createNote("原稿", "正文")
        val proposal = NoteEditProposal("sample", "本机", "建议", first.id, targetUpdatedAt = first.updatedAt)
        notes.updateNote("原稿", "新正文")
        assertFalse(notes.applyReviewed(proposal, append = false))
        assertEquals("新正文", notes.activeDoc.value.content)
        assertTrue(notes.undo())
        assertFalse(notes.applyReviewed(proposal, append = true))
        val other = notes.createNote("另一本", "独立内容")
        assertFalse(notes.applyReviewed(proposal, append = false))
        assertEquals(other, notes.activeDoc.value)
    }

    @Test fun offlineTapsAndPromptsNeverInvokeProviderOrModifyBeforeReview() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val store = JsonStore(temp.newFolder())
        val notes = NoteRepository(store)
        var requests = 0
        val provider = object : BrainProvider {
            override val mode = BrainMode.CLOUD
            override fun isReady() = true
            override fun stream(request: BrainRequest) = flow<BrainChunk> { requests++ }
        }
        val router = BrainRouter(provider, MimicBrain())
        val sessions = SessionRepository(store)
        val engine = ScopedConversationEngine(SessionScope.NOTEBOOK, "hello", "system", BrainPurpose.NOTEBOOK_ASSIST,
            router, MemoryStore(store) { AccessOptions() }, sessions, SessionTitleGenerator(router, sessions), scope)
        val skills = NotebookSkillRegistry(listOf(SummaryOutlineNotebookSkill(), ChecklistNotebookSkill(),
            LocalCleanStatsNotebookSkill(), FormatNotebookSkill(), PolishNotebookSkill()))
        val agent = NotebookAgent(engine, notes, skills, scope, { true }, Int::toString)
        try {
            val page = notes.createNote("读书会", "周五出发。\n\n\n待办：还书  ")
            val original = engine.lines.value
            agent.runSkill("note.summary")
            assertNotNull(agent.pendingProposal.value)
            assertEquals(page, notes.activeDoc.value)
            agent.dismissProposal()
            agent.ask("帮我提取未完成项")
            assertEquals("- [ ] 还书", agent.pendingProposal.value?.suggestedText)
            agent.applyAppend()
            assertEquals(page.content + "\n\n- [ ] 还书", notes.activeDoc.value.content)
            assertTrue(notes.undo())
            assertEquals(page.content, notes.activeDoc.value.content)
            assertTrue(agent.usesLocal(FormatNotebookSkill()))
            agent.runSkill("note.format")
            assertTrue(agent.pendingProposal.value?.local == true)
            assertEquals("周五出发。\n\n待办：还书  ", agent.pendingProposal.value?.suggestedText)
            agent.dismissProposal()
            agent.ask("清理多余空行")
            assertEquals("周五出发。\n\n待办：还书  ", agent.pendingProposal.value?.suggestedText)
            agent.applyReplace()
            assertTrue(notes.undo())
            assertEquals(page.content, notes.activeDoc.value.content)
            agent.runSkill("note.summary")
            notes.updateNote(page.title, "用户的新内容")
            assertNull(agent.pendingProposal.value)
            agent.applyReplace()
            assertEquals("用户的新内容", notes.activeDoc.value.content)
            val release = CompletableDeferred<Unit>()
            val late = object : NotebookSkill by LocalCleanStatsNotebookSkill() {
                override val id = "fixture.delayed"
                override suspend fun prepare(ctx: NotebookSkillContext): NotebookSkillResult {
                    release.await()
                    return NotebookSkillResult(localProposal = NoteEditProposal("late", "test", "old"))
                }
            }
            skills.register(late)
            agent.runSkill(late.id)
            val latest = notes.createNote("另一篇", "保持不变")
            release.complete(Unit)
            assertNull(agent.pendingProposal.value)
            assertEquals(latest, notes.activeDoc.value)
            agent.ask("请润色")
            assertEquals(R.string.notebook_local_options.toString(), agent.lastNotice.value)
            assertEquals(original, engine.lines.value)
            assertEquals(0, requests)
        } finally {
            scope.cancel()
        }
    }
}
