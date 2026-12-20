// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.letters.*
import java.io.ByteArrayInputStream
import org.junit.Assert.*
import org.junit.Test

class MaterialBatchTest {
    private val target = LetterTarget("test-service", "Example")
    private val access = LetterAccess(since = 1, destination = target.id, cloudSince = 2)
    private val draft = MaterialContext("比较材料", emptyList(), ProjectRecipient.from(access, target))

    private fun document(text: String) = ProjectDocument.read(text.byteInputStream(), "text/plain", "")
    private fun MaterialBatch.defaults() = initial { "资料 $it" }

    private fun MaterialBatch.reject(
        reason: BatchIssue,
        choices: List<MaterialChoice> = defaults(),
        current: MaterialContext? = original
    ) {
        assertEquals(reason, issue(choices, current))
        assertNull(confirm(choices, current))
    }

    @Test fun keepsOriginalSourcesAndPickerOrderWithoutCopyingFileMetadata() {
        val previous = Evidence("已有来源", "原摘录", "https://zh.wikipedia.org/?curid=9", revision = 12)
        val context = draft.copy(evidence = listOf(previous))
        val source = object : ByteArrayInputStream("  第一个正文  ".toByteArray()) {
            override fun toString() = "content://example.invalid/documents/synthetic-file.md"
        }
        val first = ProjectDocument.read(source, "text/markdown", "")
        val second = document("第二个正文")
        val batch = MaterialBatch(context, listOf(first, second))
        val choices = batch.defaults().toMutableList()
        assertEquals(listOf("资料 2", "资料 3"), choices.map { it.title })
        assertTrue(choices.all { it.included && it.range == MaterialRange(0, 0, 0) })
        choices[1] = choices[1].copy(title = "  自定名称  ")
        val result = requireNotNull(batch.confirm(choices, context))
        assertEquals(listOf(previous, Evidence("资料 2", "第一个正文"), Evidence("自定名称", "第二个正文")), result)
        assertEquals(listOf(previous), context.evidence)
        val prompt = Research.prompt(result)
        assertFalse("synthetic-file.md" in prompt)
        assertFalse("content://" in prompt)
        assertNull(first.excerpt(0, 0, 0))
        assertNull(second.excerpt(0, 0, 0))
        batch.reject(BatchIssue.CHANGED, choices)
    }

    @Test fun skipsUnreadableAndUncheckedFilesAndUsesEachRemainingFilesOwnRange() {
        val skipped = document("不选这篇")
        val batch = MaterialBatch(draft, listOf(document("开头甲结尾"), null, skipped, document("乙中间")))
        val rows = batch.defaults()
        assertEquals(listOf(true, false, true, true), rows.map { it.included })
        batch.reject(BatchIssue.EMPTY, rows.map { it.copy(included = false) })
        batch.reject(BatchIssue.MISSING, rows.map { it.copy(included = true, range = MaterialRange(0, 0, 0)) })
        val choices = listOf(
            rows[0].copy(range = MaterialRange(0, 2, 3)),
            rows[1],
            rows[2].copy(included = false, title = "", range = null),
            rows[3].copy(range = MaterialRange(0, 0, 1))
        )
        assertEquals(listOf(Evidence("资料 1", "甲"), Evidence("资料 4", "乙")), batch.confirm(choices, draft))
        assertNull(skipped.excerpt(0, 0, 0))
    }

    @Test fun multiplePagesRequireSelectionAndCrossPageExcerptsKeepEmojiIntact() {
        val long = document("前".repeat(3998) + "风力发电🌱" + "后".repeat(40))
        val batch = MaterialBatch(draft, listOf(long))
        val choice = batch.defaults().single()
        assertNull(choice.range)
        batch.reject(BatchIssue.MISSING)
        val page = long.find("风力发电").single()
        assertTrue(page >= long.sections.size)
        val text = requireNotNull(long.section(page))
        val start = text.indexOf("风力")
        val split = text.indexOf("🌱") + 1
        fun select(from: Int, to: Int) = listOf(choice.copy(range = MaterialRange(page, from, to)))
        batch.reject(BatchIssue.MISSING, select(start, split))
        batch.reject(BatchIssue.MISSING, select(split, split + 1))
        batch.reject(BatchIssue.MISSING, select(-1, 1))
        batch.reject(BatchIssue.MISSING, select(start, text.length + 1))
        assertEquals(listOf(Evidence("资料 1", "风力发电🌱")), batch.confirm(select(start, split + 1), draft))
    }

    @Test fun invalidTitlesAndDuplicateExcerptsCanBeCorrectedBeforeCommit() {
        val context = draft.copy(evidence = listOf(Evidence("原有", " 原文 ")))
        val batch = MaterialBatch(context, listOf(document("原文"), document("新增"), document(" 新增 ")))
        val rows = batch.defaults()
        batch.reject(BatchIssue.DUPLICATE)
        val withoutFirst = rows.toMutableList()
        withoutFirst[0] = rows[0].copy(included = false)
        batch.reject(BatchIssue.DUPLICATE, withoutFirst)
        withoutFirst[2] = rows[2].copy(included = false)
        val splitEmoji = ("名".repeat(99) + "🌱").take(100)
        for (title in listOf("   ", "甲\n乙", "名".repeat(101), splitEmoji, "\uDC00标题", "甲\uD800乙")) {
            withoutFirst[1] = rows[1].copy(title = title)
            batch.reject(BatchIssue.TITLE, withoutFirst)
        }
        val valid = "名".repeat(98) + "🌱"
        withoutFirst[1] = rows[1].copy(title = valid)
        assertEquals(context.evidence + Evidence(valid, "新增"), batch.confirm(withoutFirst, context))
    }

    @Test fun fileCountAndResearchSlotsIncludeExistingSourcesAndReservedSites() {
        assertThrows(IllegalArgumentException::class.java) { MaterialBatch(draft, emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { MaterialBatch(draft, List(7) { null }) }
        for (sites in listOf(-1, 3)) {
            assertThrows(IllegalArgumentException::class.java) {
                MaterialBatch(draft.copy(lookupSites = sites), listOf(document("正文")))
            }
        }
        for (sites in 0..2) {
            val context = draft.copy(evidence = listOf(Evidence("原有", "原文")), lookupSites = sites)
            val batch = MaterialBatch(context, List(6) { document("新增 $it") })
            val rows = batch.defaults()
            batch.reject(BatchIssue.LIMIT)
            fun include(count: Int) = rows.mapIndexed { i, row -> row.copy(included = i < count) }
            if (sites > 0) batch.reject(BatchIssue.RESERVED, include(6 - sites))
            val accepted = requireNotNull(batch.confirm(include(5 - sites), context))
            assertEquals(6 - sites, accepted.size)
            assertEquals(context.evidence.first(), accepted.first())
        }
    }

    @Test fun exactTextBudgetIsAllowedAndOneExtraCharacterRequiresARevision() {
        val existing = listOf(Evidence("甲", "甲".repeat(4000)), Evidence("乙", "乙".repeat(4000)))
        for ((sites, limit) in listOf(12000, 9600, 8400).withIndex()) {
            val context = draft.copy(evidence = existing, lookupSites = sites)
            val remaining = limit - 8000
            val batch = MaterialBatch(context, listOf(document("丙".repeat(remaining)), document("丁")))
            batch.reject(if (sites == 0) BatchIssue.LIMIT else BatchIssue.RESERVED)
            val rows = batch.defaults()
            val accepted = requireNotNull(batch.confirm(listOf(rows[0], rows[1].copy(included = false)), context))
            assertEquals(limit, accepted.sumOf { it.excerpt.length })
        }
    }

    @Test fun grantRevocationAndReauthorizationInvalidateThePendingSelection() {
        val batch = MaterialBatch(draft, listOf(document("新资料")))
        val other = LetterTarget("second-service", "Example")
        val contexts = listOf(
            draft.copy(recipient = ProjectRecipient.from(access.offline(), target)),
            draft.copy(recipient = ProjectRecipient.from(access.copy(cloudSince = 3), target)),
            draft.copy(recipient = ProjectRecipient.from(access.copy(destination = other.id), other)),
            draft.copy(goal = "另一个目标"),
            draft.copy(evidence = listOf(Evidence("后来加入", "另一个选段"))),
            draft.copy(lookupSites = 1)
        )
        for (changed in contexts) batch.reject(BatchIssue.CHANGED, current = changed)
        batch.reject(BatchIssue.CHANGED, choices = emptyList())
        batch.reject(BatchIssue.CHANGED, current = null)
        val unchanged = draft.copy(recipient = ProjectRecipient.from(access.copy(notify = true), target))
        assertEquals(listOf(Evidence("资料 1", "新资料")), batch.confirm(batch.defaults(), unchanged))
    }

    @Test fun onlyTheCurrentProjectVersionCanAcceptThePreviewWhileTheMailboxIsActive() {
        val task = AgentTaskState(draft.goal, TaskKind.DRAFT, 10, id = "project", version = 4,
            destination = target.id, approvedAt = access.cloudSince, phase = TaskPhase.WAITING)
        val box = Mailbox(tasks = listOf(task))
        val context = draft.copy(project = task.id, version = task.version)
        assertTrue(draft.availableIn(box))
        assertFalse(draft.availableIn(box.copy(paused = true)))
        assertFalse(draft.copy(version = task.version).availableIn(box))
        assertTrue(context.availableIn(box))
        val batch = MaterialBatch(context, listOf(document("新资料")))
        for (changed in listOf(
            box.copy(paused = true),
            box.copy(tasks = emptyList()),
            box.copy(tasks = listOf(task.copy(version = 5))),
            box.copy(tasks = listOf(task.copy(id = "other"))),
            box.copy(tasks = listOf(task.copy(phase = TaskPhase.DONE))),
            box.copy(tasks = listOf(task.copy(kind = TaskKind.REMINDER))),
            box.copy(tasks = listOf(task.copy(offline = true)))
        )) {
            assertFalse(context.availableIn(changed))
            batch.reject(BatchIssue.CHANGED, current = context.takeIf { it.availableIn(changed) })
        }
        batch.reject(BatchIssue.CHANGED, current = context.copy(version = 5))
        batch.reject(BatchIssue.CHANGED, current = context.copy(project = "other"))
        assertNotNull(batch.confirm(batch.defaults(), context))
    }

    @Test fun cancellationDiscardsAllPreviewsWithoutAlteringExistingMaterials() {
        val original = Evidence("已有资料", "原文")
        val context = draft.copy(evidence = listOf(original))
        val file = document("正文")
        val batch = MaterialBatch(context, listOf(file, null))
        val rows = batch.defaults()
        assertNull(batch.issue(rows, context))
        batch.close()
        assertNull(batch.excerpt(0, rows[0]))
        assertNull(file.excerpt(0, 0, 0))
        batch.reject(BatchIssue.CHANGED, rows)
        assertEquals(listOf(original), context.evidence)
    }
}
