// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.AccessOptions
import io.sunaro.app.core.brain.*
import io.sunaro.app.core.digest.MessageBrief
import io.sunaro.app.core.evolution.MemoryStore
import io.sunaro.app.core.notebook.*
import io.sunaro.app.core.session.*
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.random.Random

class Fuzz_T34_CoreNotebook_Test {

    private val weirdPieces = listOf(
        "", " ", "\u0000", "\u0001", "\u001F", "\u007F",
        "a", "Z", "我", "文", "😀", "🎉", "\uD83D", "\uDE00",
        "\u202E", "\u200F", "\uFEFF", "é", "€",
        "\n", "\r\n", "\r", "\t", "  ", "    ",
        "../", "..\\", "/etc/passwd", "C:\\x", "\"", "\\", "'", "{", "}", "[", "]",
        "<note_draft>", "</note_draft>", "```", "~~~", "```kotlin", "~~~\n",
        "- ", "* ", "+ ", "1. ", "2) ", "- [ ] ", "- [x] ", "□ ", "☐ ", "☑ ",
        "已完成：", "已取消", "待办：TODO: ", "未完成：", "取消：", "登录码", "验证码", "密码",
        "123456", "token=abc", "# 标题", "## ", "😀🎉", "👨‍👩‍👧‍👦"
    )

    private fun tempDir(prefix: String): File = Files.createTempDirectory(prefix).toFile()

    private fun randomText(rnd: Random, maxPieces: Int = 24, allowHuge: Boolean = true): String {
        val sb = StringBuilder()
        val count = rnd.nextInt(0, maxPieces + 1)
        repeat(count) { sb.append(weirdPieces[rnd.nextInt(weirdPieces.size)]) }
        if (allowHuge && rnd.nextInt(60) == 0) {
            sb.append("文".repeat(rnd.nextInt(200, 1500)))
            if (rnd.nextBoolean()) sb.append("\uD83D")
        }
        return sb.toString()
    }

    private fun randomTitle(rnd: Random, tag: Int): String = when (rnd.nextInt(7)) {
        0 -> ""
        1 -> "  \t"
        2 -> "a".repeat(rnd.nextInt(60, 85))
        3 -> "a".repeat(63) + "😀"
        4 -> randomText(rnd, 4, false)
        5 -> "标题-$tag"
        else -> "x".repeat(rnd.nextInt(0, 70)) + "\u202E"
    }

    private fun hasUnpairedSurrogate(s: String): Boolean {
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c.isHighSurrogate()) {
                if (i + 1 >= s.length || !s[i + 1].isLowSurrogate()) return true
                i += 2
            } else if (c.isLowSurrogate()) {
                return true
            } else {
                i++
            }
        }
        return false
    }

    private fun describeText(s: String, max: Int = 100): String {
        val escaped = buildString {
            for (c in s) {
                when {
                    c == '\u0000' -> append("\\0")
                    c == '\n' -> append("\\n")
                    c == '\r' -> append("\\r")
                    c.code < 0x20 || c.code == 0x7F -> append("\\u").append(c.code.toString(16).padStart(4, '0'))
                    else -> append(c)
                }
            }
        }
        return if (escaped.length <= max) escaped else escaped.take(max) + "..."
    }

    private fun assertNoFailures(title: String, failures: List<String>) {
        assertTrue(
            "$title 发现 ${failures.size} 个问题:\n" + failures.take(10).joinToString("\n"),
            failures.isEmpty()
        )
    }

    private fun writeRaw(dir: File, storeName: String, text: String) {
        val safeName = if (storeName.endsWith(".json")) storeName else "$storeName.json"
        File(dir, safeName).writeText(text, Charsets.UTF_8)
    }

    private fun expectedAppend(current: String, extra: String): String = when {
        current.isEmpty() -> extra
        current.endsWith("\n\n") -> current + extra
        current.endsWith('\n') -> current + "\n" + extra
        else -> current + "\n\n" + extra
    }

    private fun validateReady(
        result: NoteOpenResult.Ready,
        store: JsonStore,
        failures: MutableList<String>,
        label: String
    ) {
        val notes = result.index.notes
        if (notes.isEmpty()) {
            failures += "$label: Ready 但 notes 为空"
            return
        }
        val ids = notes.map { it.id }
        if (ids.toSet().size != ids.size) failures += "$label: 索引存在重复 id=$ids"
        if (ids.any { it.isBlank() || '/' in it || '\\' in it || '\u0000' in it }) {
            failures += "$label: 非法 id 被接受 ids=${ids.map { describeText(it, 30) }}"
        }
        val active = result.index.activeNoteId
        if (active == null || active !in ids) failures += "$label: activeNoteId=$active 不在 ids=$ids"
        if (result.document.id != active) failures += "$label: document.id=${result.document.id} != active=$active"
        if (sortNotes(notes) != notes) failures += "$label: Ready 返回的 notes 未按 pinned/updatedAt 排序"
        val files = ids.map { store.fileFor(shardName(it)).canonicalFile }
        if (files.toSet().size != files.size) {
            failures += "$label: 不同 note id 映射到同一 shard 文件 ids=${ids.map { describeText(it, 40) }} files=$files"
        }
    }

    @Test
    fun fuzzLocalNotebookCleanAndExtract() {
        val rnd = Random(3401)
        val failures = mutableListOf<String>()
        val limit = MessageBrief.INPUT_LIMIT

        val boundaryContents = listOf(
            "",
            "\n\n\n",
            "a".repeat(limit),
            "a".repeat(limit + 1),
            "line\n".repeat(limit / 5),
            "x\n".repeat(limit / 2),
            "```\n" + "a\n".repeat((limit - 7) / 2) + "```",
            "```kotlin\n# h\n- [ ] t\n```\n" + "b".repeat(limit - 30)
        )
        for ((idx, content) in boundaryContents.withIndex()) {
            val doc = NoteDocument("boundary-$idx", "边界", content, idx.toLong())
            for (checklist in listOf(false, true)) {
                try {
                    val result = LocalNotebook.extract(doc, checklist) { "L$it" }
                    if (content.length > limit && result.localProposal != null) {
                        failures += "超限文档#$idx(len=${content.length}, checklist=$checklist) 仍生成提案"
                    }
                    val proposal = result.localProposal
                    if (proposal != null) {
                        if (proposal.suggestedText.isBlank()) failures += "boundary#$idx 提案文本为空"
                        if (proposal.targetNoteId != doc.id || proposal.targetUpdatedAt != doc.updatedAt) {
                            failures += "boundary#$idx 提案目标不匹配"
                        }
                        if (!proposal.local) failures += "boundary#$idx 提案未标记 local"
                    }
                } catch (e: Exception) {
                    failures += "boundary#$idx(len=${content.length}, checklist=$checklist) 抛出 ${e::class.simpleName}: ${e.message}"
                }
            }
        }

        for (i in 0 until 360) {
            val text = randomText(rnd, maxPieces = 30)
            val title = randomText(rnd, maxPieces = 6, allowHuge = false)
            val doc = NoteDocument("doc-$i", title, text, rnd.nextLong())
            try {
                val cleaned = LocalNotebook.clean(text.lines())
                val cleanedAgain = LocalNotebook.clean(cleaned.lines())
                if (cleaned != cleanedAgain) {
                    failures += "clean 不幂等 i=$i input=${describeText(text)} first=${describeText(cleaned)} second=${describeText(cleanedAgain)}"
                }
                for (checklist in listOf(false, true)) {
                    val result = LocalNotebook.extract(doc, checklist) { "L$it" }
                    val proposal = result.localProposal
                    if (proposal != null) {
                        if (proposal.suggestedText.isBlank()) {
                            failures += "extract 生成空白提案 i=$i checklist=$checklist input=${describeText(text)}"
                        }
                        if (proposal.id.isBlank()) failures += "extract 提案 id 为空 i=$i"
                        if (proposal.targetNoteId != doc.id) failures += "extract 提案 targetNoteId 漂移 i=$i"
                        if (proposal.targetUpdatedAt != doc.updatedAt) failures += "extract 提案 targetUpdatedAt 漂移 i=$i"
                        if (!proposal.local) failures += "extract 提案未标记 local i=$i"
                    }
                    if (text.length > limit && proposal != null) {
                        failures += "随机超限输入仍生成提案 i=$i len=${text.length}"
                    }
                }
            } catch (e: Exception) {
                failures += "LocalNotebook 异常 i=$i input=${describeText(text)} ${e::class.simpleName}: ${e.message}"
            }
        }
        assertNoFailures("LocalNotebook.clean/extract", failures)
    }

    @Test
    fun fuzzLocalNotebookTaskParser() {
        val rnd = Random(3402)
        val failures = mutableListOf<String>()

        for (fence in listOf("```", "~~~", "````")) {
            val content = "$fence\n# 假标题\n- [ ] 围栏内待办\n$fence\n- [ ] 真正待办"
            try {
                val out = LocalNotebook.extract(NoteDocument("f-$fence", "t", content, 1), true) { "L$it" }
                    .localProposal?.suggestedText ?: ""
                if ("围栏内待办" in out) failures += "围栏内任务被提取 fence=$fence out=$out"
                if ("真正待办" !in out) failures += "围栏后正常任务丢失 fence=$fence out=$out"
            } catch (e: Exception) {
                failures += "围栏用例异常 fence=$fence ${e::class.simpleName}: ${e.message}"
            }
        }

        val secretDoc = NoteDocument("sec", "t", "验证码\n- [ ] 123456\n- [ ] 正常待办", 9)
        try {
            val secretOut = LocalNotebook.extract(secretDoc, true) { "L$it" }
                .localProposal?.suggestedText ?: ""
            if ("123456" in secretOut) failures += "隐藏凭据场景仍提取独立数字待办 out=$secretOut"
            if ("正常待办" !in secretOut) failures += "隐藏凭据场景误删正常待办 out=$secretOut"
        } catch (e: Exception) {
            failures += "隐藏凭据用例异常 ${e::class.simpleName}: ${e.message}"
        }

        val completionDoc = NoteDocument("done", "t", "- [ ] 任务X\n- [x] 任务X", 11)
        try {
            val completionRes = LocalNotebook.extract(completionDoc, true) { "L$it" }
            if (completionRes.localProposal != null) {
                failures += "已完成事项未从待办清单移除 out=${completionRes.localProposal?.suggestedText}"
            }
        } catch (e: Exception) {
            failures += "完成后移除用例异常 ${e::class.simpleName}: ${e.message}"
        }

        val templates = listOf(
            "- [ ] 写报告", "* [ ] 买咖啡", "+ [ ] 发邮件", "1. [ ] 排队", "2) ☐ 订票", "□ 取快递",
            "待办：还书", "TODO: 叫早", "未完成：交作业",
            "- [x] 写报告", "- [X] 买咖啡", "☑ 取快递", "✓ 发邮件", "已完成：叫早",
            "- [ ] 已完成报告", "- [ ] 取消会议", "- [ ] 无需处理",
            "- [ ] 任务 123456", "- [ ] 2026年计划", "普通文本", "```", "~~~", "# 标题"
        )

        for (i in 0 until 400) {
            val lineCount = rnd.nextInt(1, 16)
            val content = buildString {
                for (n in 0 until lineCount) {
                    if (n > 0) append('\n')
                    if (rnd.nextInt(4) == 0) {
                        append(randomText(rnd, 4, false))
                    } else {
                        append(templates[rnd.nextInt(templates.size)])
                    }
                }
            }
            val doc = NoteDocument("task-$i", "t", content, rnd.nextLong())
            try {
                val result = LocalNotebook.extract(doc, true) { "L$it" }
                val out = result.localProposal?.suggestedText
                if (out != null) {
                    val outLines = out.lines()
                    if (outLines.any { !it.startsWith("- [ ] ") || it.removePrefix("- [ ] ").isBlank() }) {
                        failures += "checklist 输出格式非法 i=$i input=${describeText(content)} out=${describeText(out)}"
                    }
                    if (outLines.size != outLines.distinct().size) {
                        failures += "checklist 输出包含重复项 i=$i out=${describeText(out)}"
                    }
                    if (out.isBlank()) failures += "checklist 输出空白提案 i=$i"
                }
            } catch (e: Exception) {
                failures += "task parser 异常 i=$i input=${describeText(content)} ${e::class.simpleName}: ${e.message}"
            }
        }
        assertNoFailures("LocalNotebook 任务解析", failures)
    }

    @Test
    fun fuzzBuiltinSkillsAndRegistry() = runTest {
        val rnd = Random(3403)
        val failures = mutableListOf<String>()
        val builtins: List<NotebookSkill> = listOf(
            PolishNotebookSkill(),
            FormatNotebookSkill(),
            RewriteNotebookSkill(),
            ContinueNotebookSkill(),
            ChecklistNotebookSkill(),
            SummaryOutlineNotebookSkill(),
            LocalCleanStatsNotebookSkill()
        )
        val registry = NotebookSkillRegistry(builtins)

        val fenceDoc = NoteDocument("fence-stat", "t", "```\n# 代码标题\n- [ ] 代码待办\n```\n正文", 1)
        val fenceNotice = LocalCleanStatsNotebookSkill()
            .prepare(NotebookSkillContext(fenceDoc, "字数", emptyList())).localNotice ?: ""
        if ("节" in fenceNotice || "待办" in fenceNotice) {
            failures += "LocalCleanStats 将围栏代码内标题/待办计入统计: $fenceNotice"
        }

        for (i in 0 until 400) {
            val prompt = randomText(rnd, 12)
            val doc = NoteDocument("skill-$i", "标题$i", randomText(rnd, 18), rnd.nextLong())
            val ctx = NotebookSkillContext(doc, prompt, listOf(NoteMeta(doc.id, doc.title)))
            for (skill in builtins) {
                try {
                    val m1 = skill.matches(ctx)
                    val m2 = skill.matches(ctx)
                    if (m1 != m2) failures += "${skill.id} matches 非确定性 i=$i"
                    val res = skill.prepare(ctx)
                    if (res.extraSystemContext.isEmpty() && res.effectivePrompt.isEmpty() &&
                        res.localProposal == null && res.localNotice == null
                    ) {
                        failures += "${skill.id} prepare 返回全空结果 i=$i"
                    }
                    val p = res.localProposal
                    if (p != null) {
                        if (p.suggestedText.isBlank()) failures += "${skill.id} 返回空白提案 i=$i"
                        if (p.targetNoteId != doc.id) failures += "${skill.id} 提案 targetNoteId 漂移 i=$i"
                        if (p.targetUpdatedAt != doc.updatedAt) failures += "${skill.id} 提案 targetUpdatedAt 漂移 i=$i"
                        if (!p.local) failures += "${skill.id} 本地提案未标记 local i=$i"
                    }
                    if (skill is LocalCleanStatsNotebookSkill) {
                        if (res.localNotice.isNullOrBlank()) failures += "LocalCleanStats 缺少 localNotice i=$i"
                        if (p != null) {
                            if (LocalNotebook.clean(p.suggestedText.lines()) != p.suggestedText) {
                                failures += "LocalCleanStats 提案非 clean 幂等输出 i=$i out=${describeText(p.suggestedText)}"
                            }
                        } else {
                            val shouldPropose = doc.content.isNotBlank() &&
                                LocalNotebook.clean(doc.content.lines()) != doc.content
                            if (shouldPropose) failures += "LocalCleanStats 应生成规整提案却为 null i=$i"
                        }
                    }
                } catch (e: Exception) {
                    failures += "${skill.id} 异常 i=$i prompt=${describeText(prompt)} ${e::class.simpleName}: ${e.message}"
                }
            }

            try {
                val sid = when (rnd.nextInt(4)) {
                    0 -> ""
                    1 -> "id-${rnd.nextInt(5)}"
                    2 -> "😀\u0000$i"
                    else -> randomText(rnd, 3, false)
                }
                val capturedPrompt = prompt
                val fake = object : NotebookSkill {
                    override val id: String = sid
                    override val title: String = "t"
                    override val description: String = "d"
                    override val defaultPrompt: String = capturedPrompt
                    override fun matches(ctx: NotebookSkillContext): Boolean =
                        ctx.userPrompt == capturedPrompt || '\u0000' in ctx.userPrompt
                    override suspend fun prepare(ctx: NotebookSkillContext): NotebookSkillResult =
                        NotebookSkillResult(extraSystemContext = "ok")
                }
                registry.register(fake)
                val all = registry.all()
                if (all.map { it.id }.size != all.map { it.id }.toSet().size) {
                    failures += "registry 出现重复 id i=$i ids=${all.map { it.id }}"
                }
                val found = registry.findById(sid)
                if (found == null || found.id != sid) failures += "registry.findById 失效 i=$i sid=${describeText(sid)}"
                if (rnd.nextInt(5) == 0) {
                    registry.unregister(sid)
                    if (registry.findById(sid) != null) failures += "registry.unregister 未移除 i=$i"
                }
                val resolved = registry.resolve(ctx)
                if (resolved != null && !resolved.matches(ctx)) {
                    failures += "registry.resolve 返回不匹配技能 id=${resolved.id} i=$i"
                }
            } catch (e: Exception) {
                failures += "registry 异常 i=$i ${e::class.simpleName}: ${e.message}"
            }
        }
        assertNoFailures("内置技能与注册表", failures)
    }

    @Test
    fun fuzzNoteStorageMalformedAndAliasing() {
        val rnd = Random(3404)
        val failures = mutableListOf<String>()
        val root = tempDir("t34_storage_")

        val malformedIndexPayloads = listOf(
            "", " ", "null", "[]", "{}", "{\"notes\":[]}",
            "{",
            "{\"activeNoteId\":\"a\",\"notes\":[{\"id\":\"a\",\"title\":\"t\"}",
            "{\"activeNoteId\":\"a\",\"notes\":[{\"id\":\"a\",\"title\":\"t\"}]} trailing",
            "{\"activeNoteId\":\"a\",\"notes\":[{\"id\":\"a\"}]}",
            "{\"activeNoteId\":null,\"notes\":null}",
            "{\"activeNoteId\":\"a\",\"notes\":[{\"id\":\"a\",\"title\":\"t\",\"updatedAt\":9223372036854775808}]}",
            "{\"activeNoteId\":\"a\",\"notes\":[{\"id\":\"a\",\"title\":\"t\",\"updatedAt\":NaN}]}",
            "{\"activeNoteId\":\"a\",\"notes\":[{\"id\":\"a\",\"title\":\"t\",\"updatedAt\":1e999}]}",
            "{\"activeNoteId\":\"a\",\"notes\":[{\"id\":\"a\",\"title\":\"t\",\"pinned\":\"yes\"}]}",
            "{\"activeNoteId\":\"../x\",\"notes\":[{\"id\":\"../x\",\"title\":\"t\"}]}",
            "{\"activeNoteId\":\"a/b\",\"notes\":[{\"id\":\"a/b\",\"title\":\"t\"}]}",
            "{\"activeNoteId\":\"a\\\\b\",\"notes\":[{\"id\":\"a\\\\b\",\"title\":\"t\"}]}",
            "{\"activeNoteId\":\"a\\u0000b\",\"notes\":[{\"id\":\"a\\u0000b\",\"title\":\"t\"}]}",
            "{\"activeNoteId\":\"a\",\"notes\":[{\"id\":\"a\",\"title\":\"t\"},{\"id\":\"a\",\"title\":\"t2\"}]}",
            "{\"activeNoteId\":\"missing\",\"notes\":[{\"id\":\"a\",\"title\":\"t\"}]}",
            "[".repeat(150) + "]".repeat(150),
            "{\"activeNoteId\":\"a\",\"notes\":[{\"id\":\"a\",\"title\":\"t\",\"updatedAt\":123,\"preview\":\"\\uD83D\"}]}",
            "\u0000\u0001bad",
            "{\"activeNoteId\":\"a\",\"notes\":[{\"id\":\"a\",\"title\":\"t\"}],\"unknown\":{\"deep\":" +
                "[".repeat(120) + "]".repeat(120) + "}}"
        )

        for (i in 0 until 260) {
            val dir = File(root, "case-$i").apply { mkdirs() }
            val store = JsonStore(dir)
            val scenario = rnd.nextInt(7)
            when (scenario) {
                0 -> {
                    val payload = malformedIndexPayloads[rnd.nextInt(malformedIndexPayloads.size)]
                    writeRaw(dir, INDEX_STORE, payload)
                }
                1 -> {
                    val base = "note$i"
                    val alias = "$base.json"
                    val idx = NoteIndex(
                        activeNoteId = base,
                        notes = listOf(
                            NoteMeta(base, "base", updatedAt = 100),
                            NoteMeta(alias, "alias", updatedAt = 50)
                        )
                    )
                    store.write(INDEX_STORE, NoteIndex.serializer(), idx)
                    store.write(shardName(base), NoteDocument.serializer(), NoteDocument(base, "base", "body", 100))
                }
                2 -> {
                    val idA = "id-😀-\u202E-€-$i-a"
                    val idB = "id-我-\uFEFF-$i-b"
                    val idx = NoteIndex(
                        activeNoteId = idB,
                        notes = listOf(
                            NoteMeta(idA, "A", updatedAt = 10),
                            NoteMeta(idB, "B", pinned = true, updatedAt = 5)
                        )
                    )
                    store.write(INDEX_STORE, NoteIndex.serializer(), idx)
                    store.write(shardName(idB), NoteDocument.serializer(), NoteDocument(idB, "B", "正文$i", 5))
                }
                3 -> {
                    val badId = when (rnd.nextInt(4)) {
                        0 -> "../evil$i"
                        1 -> "a/b$i"
                        2 -> "a\\b$i"
                        else -> "\u0000$i"
                    }
                    store.write(
                        INDEX_STORE,
                        NoteIndex.serializer(),
                        NoteIndex(activeNoteId = badId, notes = listOf(NoteMeta(badId, "t")))
                    )
                }
                4 -> {
                    val id = "ok-$i"
                    store.write(
                        INDEX_STORE,
                        NoteIndex.serializer(),
                        NoteIndex(activeNoteId = id, notes = listOf(NoteMeta(id, "t")))
                    )
                    writeRaw(dir, shardName(id), "{broken-json")
                }
                5 -> {
                    val id = "ok-$i"
                    store.write(
                        INDEX_STORE,
                        NoteIndex.serializer(),
                        NoteIndex(activeNoteId = id, notes = listOf(NoteMeta(id, "t")))
                    )
                    store.write(shardName(id), NoteDocument.serializer(), NoteDocument("other-$i", "t", "body", 1))
                }
                else -> {
                    val id = "plain-$i"
                    val idx = NoteIndex(
                        activeNoteId = null,
                        notes = listOf(
                            NoteMeta("z-$i", "z", pinned = false, updatedAt = 10),
                            NoteMeta(id, "a", pinned = false, updatedAt = 20),
                            NoteMeta("p-$i", "p", pinned = true, updatedAt = 1)
                        )
                    )
                    store.write(INDEX_STORE, NoteIndex.serializer(), idx)
                    store.write(shardName("p-$i"), NoteDocument.serializer(), NoteDocument("p-$i", "p", "pinned", 1))
                }
            }

            try {
                val result = store.openNotebook()
                when (result) {
                    is NoteOpenResult.New -> {
                        if (File(dir, "notes_index.json").exists() || File(dir, "notes_index.json.bak").exists()) {
                            failures += "i=$i 已有索引文件却返回 New"
                        }
                    }
                    is NoteOpenResult.Unavailable -> {
                        if (result.issue == null) failures += "i=$i Unavailable 缺少 issue"
                    }
                    is NoteOpenResult.Ready -> validateReady(result, store, failures, "i=$i scenario=$scenario")
                }
            } catch (e: Throwable) {
                failures += "i=$i scenario=$scenario openNotebook 抛出 ${e::class.simpleName}: ${e.message}"
            }

            try {
                val metas = List(rnd.nextInt(0, 9)) {
                    NoteMeta("m$it", "t$it", rnd.nextBoolean(), "p$it", rnd.nextLong(), rnd.nextLong())
                }
                val sorted = sortNotes(metas)
                if (sorted.size != metas.size || sorted.toSet() != metas.toSet()) {
                    failures += "sortNotes 丢失/改变元素 i=$i"
                }
                val expected = metas.sortedWith(
                    compareByDescending<NoteMeta> { it.pinned }.thenByDescending { it.updatedAt }
                )
                if (sorted != expected) failures += "sortNotes 排序顺序错误 i=$i"
            } catch (e: Exception) {
                failures += "sortNotes 异常 i=$i ${e::class.simpleName}: ${e.message}"
            }
        }
        assertNoFailures("NoteStorage 存储校验", failures)
    }

    @Test
    fun fuzzNoteRepositoryStateMachineAndRoundtrip() {
        val rnd = Random(3405)
        val failures = mutableListOf<String>()
        val root = tempDir("t34_repo_")
        val dir = File(root, "main").apply { mkdirs() }
        val store = JsonStore(dir)
        val repo = NoteRepository(store)

        for (i in 0 until 300) {
            try {
                val notes = repo.index.value.notes
                val activeBefore = repo.activeDoc.value
                when (rnd.nextInt(12)) {
                    0 -> repo.createNote(randomTitle(rnd, i), randomText(rnd, 20))
                    1 -> repo.updateNote(randomTitle(rnd, i), randomText(rnd, 20))
                    2 -> repo.undo()
                    3 -> repo.redo()
                    4 -> {
                        val target = if (notes.isNotEmpty() && rnd.nextInt(4) != 0) {
                            notes[rnd.nextInt(notes.size)].id
                        } else {
                            "missing-${rnd.nextInt(1000)}"
                        }
                        val selected = repo.selectNote(target)
                        if (selected != null) {
                            if (selected.id != target) failures += "selectNote 返回了错误文档 i=$i target=$target got=${selected.id}"
                        } else if (notes.any { it.id == target }) {
                            failures += "selectNote 对存在的 note 返回 null i=$i target=$target"
                        }
                    }
                    5 -> {
                        val target = if (notes.isNotEmpty() && rnd.nextInt(3) != 0) {
                            notes[rnd.nextInt(notes.size)].id
                        } else {
                            "missing-${rnd.nextInt(1000)}"
                        }
                        repo.deleteNote(target)
                    }
                    6 -> repo.togglePin(
                        if (notes.isNotEmpty() && rnd.nextBoolean()) notes[rnd.nextInt(notes.size)].id else "missing"
                    )
                    7 -> repo.importDraft(randomTitle(rnd, i), randomText(rnd, 20))
                    8 -> {
                        val makeMatching = rnd.nextBoolean()
                        val text = if (rnd.nextInt(8) == 0) "   " else randomText(rnd, 10)
                        val prop = NoteEditProposal(
                            id = "p-$i",
                            actionLabel = "fuzz",
                            suggestedText = text,
                            targetNoteId = if (makeMatching) activeBefore.id else "other-$i",
                            targetUpdatedAt = if (makeMatching) activeBefore.updatedAt else activeBefore.updatedAt - 1,
                            local = rnd.nextBoolean()
                        )
                        val append = rnd.nextBoolean()
                        val shouldApply = prop.matches(activeBefore) && text.isNotBlank()
                        val applied = repo.applyReviewed(prop, append)
                        if (applied != shouldApply) {
                            failures += "applyReviewed 返回 $applied 但期望 $shouldApply i=$i"
                        } else if (applied) {
                            val expected = if (append) expectedAppend(activeBefore.content, text) else text
                            if (repo.activeDoc.value.content != expected) {
                                failures += "applyReviewed 内容不匹配 i=$i append=$append"
                            }
                        } else if (repo.activeDoc.value.content != activeBefore.content) {
                            failures += "被拒绝的 applyReviewed 修改了内容 i=$i"
                        }
                    }
                    9 -> {
                        val q = randomText(rnd, 6)
                        val current = repo.index.value
                        val res = repo.search(q)
                        if (q.trim().isEmpty()) {
                            if (res != current.notes) failures += "search 空查询未返回全部 i=$i"
                        } else {
                            val trimmed = q.trim()
                            if (res.any {
                                    !(it.title.contains(trimmed, ignoreCase = true) ||
                                        it.preview.contains(trimmed, ignoreCase = true))
                                }
                            ) {
                                failures += "search 返回不匹配项 i=$i q=${describeText(q)}"
                            }
                            val expectedCount = current.notes.count {
                                it.title.contains(trimmed, ignoreCase = true) ||
                                    it.preview.contains(trimmed, ignoreCase = true)
                            }
                            if (res.size != expectedCount) failures += "search 遗漏匹配项 i=$i"
                        }
                    }
                    10 -> repo.flush()
                    else -> repo.createNote("", "")
                }
            } catch (e: Exception) {
                failures += "repository 操作异常 i=$i ${e::class.simpleName}: ${e.message}"
            }

            val idx = repo.index.value
            val act = repo.activeDoc.value
            if (act.id.isBlank()) failures += "activeDoc.id 为空 i=$i"
            if (idx.notes.none { it.id == act.id }) {
                failures += "activeDoc.id=${describeText(act.id)} 不在 index i=$i"
            }
            if (idx.notes.map { it.id }.toSet().size != idx.notes.size) {
                failures += "index 出现重复 id i=$i"
            }
            if (sortNotes(idx.notes) != idx.notes) failures += "index 未保持排序 i=$i"
            if (idx.activeNoteId != act.id) {
                failures += "index.activeNoteId=${idx.activeNoteId} 与 activeDoc.id=${act.id} 不一致 i=$i"
            }

            if (i % 20 == 0) {
                try {
                    repo.flush()
                    val reloaded = NoteRepository(JsonStore(dir))
                    if (reloaded.loadIssue.value != null) failures += "reload 出现 loadIssue i=$i"
                    if (reloaded.activeDoc.value != repo.activeDoc.value) {
                        failures += "reload activeDoc 不一致 i=$i before=${describeText(repo.activeDoc.value.content)} after=${describeText(reloaded.activeDoc.value.content)}"
                    }
                    if (reloaded.index.value != repo.index.value) {
                        failures += "reload index 不一致 i=$i"
                    }
                } catch (e: Exception) {
                    failures += "reload 异常 i=$i ${e::class.simpleName}: ${e.message}"
                }
            }
        }
        assertNoFailures("NoteRepository 状态机", failures)
    }

    @Test
    fun fuzzTitlePreviewSanitizationAndPersistenceUnicode() {
        val rnd = Random(3406)
        val failures = mutableListOf<String>()
        val dir = tempDir("t34_title_")
        val store = JsonStore(dir)
        val repo = NoteRepository(store)
        val atoms = listOf("a", "Z", "我", "😀", "🎉", "👨‍👩‍👧‍👦", "\u202E", "é", "\uFEFF", "\t", " ")

        for (i in 0 until 280) {
            val title = if (rnd.nextInt(4) == 0) {
                "a".repeat(63) + "😀"
            } else {
                buildString {
                    repeat(rnd.nextInt(0, 90)) { append(atoms[rnd.nextInt(atoms.size)]) }
                }
            }
            val content = if (rnd.nextInt(4) == 0) {
                "a".repeat(63) + "🎉"
            } else {
                buildString {
                    repeat(rnd.nextInt(0, 45)) { append(atoms[rnd.nextInt(atoms.size)]) }
                }
            }
            try {
                when (rnd.nextInt(4)) {
                    0 -> {
                        val doc = repo.createNote(title, content)
                        if (doc.title.length > 64) {
                            failures += "createNote 标题未截断到64 i=$i len=${doc.title.length} title=${describeText(title)}"
                        }
                        if (hasUnpairedSurrogate(doc.title)) {
                            failures += "createNote 标题含孤立代理对 i=$i title=${describeText(doc.title)}"
                        }
                        if (title.isBlank() && doc.title.isBlank()) {
                            failures += "createNote 空白标题未归一化 i=$i"
                        }
                        val meta = repo.index.value.notes.firstOrNull { it.id == doc.id }
                        if (meta != null) {
                            if (meta.title.length > 64) {
                                failures += "createNote 索引标题未截断到64 i=$i len=${meta.title.length}"
                            }
                            if (meta.preview.length > 64) {
                                failures += "createNote preview 超过64 i=$i len=${meta.preview.length}"
                            }
                            if (hasUnpairedSurrogate(meta.preview)) {
                                failures += "createNote 预览截断产生孤立代理对 i=$i preview=${describeText(meta.preview)}"
                            }
                        } else {
                            failures += "createNote 后索引找不到文档 i=$i"
                        }
                    }
                    1 -> {
                        val beforeIds = repo.index.value.notes.map { it.id }.toSet()
                        val ok = repo.importDraft(title, content)
                        if (!ok) failures += "importDraft 失败 i=$i"
                        val meta = repo.index.value.notes.firstOrNull { it.id !in beforeIds }
                        if (meta != null) {
                            if (meta.title.length > 64) {
                                failures += "importDraft 标题未截断到64 i=$i len=${meta.title.length}"
                            }
                            if (hasUnpairedSurrogate(meta.title)) {
                                failures += "importDraft 标题截断产生孤立代理对 i=$i title=${describeText(meta.title)}"
                            }
                            if (hasUnpairedSurrogate(meta.preview)) {
                                failures += "importDraft 预览截断产生孤立代理对 i=$i preview=${describeText(meta.preview)}"
                            }
                        } else {
                            failures += "importDraft 后索引没有新增记录 i=$i"
                        }
                    }
                    2 -> {
                        val active = repo.activeDoc.value
                        val targetContent = if (content == active.content) content + "x" else content
                        repo.updateNote(title, targetContent)
                        val updated = repo.activeDoc.value
                        val meta = repo.index.value.notes.firstOrNull { it.id == updated.id }
                        if (updated.title.length > 64) {
                            failures += "updateNote 标题未截断到64 i=$i len=${updated.title.length}"
                        }
                        if (hasUnpairedSurrogate(updated.title)) {
                            failures += "updateNote 标题含孤立代理对 i=$i title=${describeText(updated.title)}"
                        }
                        if (meta != null && meta.title != updated.title) {
                            failures += "updateNote 活动文档标题与索引标题不一致 i=$i doc=${describeText(updated.title, 40)} meta=${describeText(meta.title, 40)}"
                        }
                        if (meta != null && hasUnpairedSurrogate(meta.preview)) {
                            failures += "updateNote 预览含孤立代理对 i=$i preview=${describeText(meta.preview)}"
                        }
                    }
                    else -> {
                        val active = repo.activeDoc.value
                        repo.flush()
                        val reloaded = NoteRepository(JsonStore(dir))
                        if (reloaded.activeDoc.value != active) {
                            failures += "有效 Unicode 往返不一致 i=$i before=${describeText(active.content, 60)} after=${describeText(reloaded.activeDoc.value.content, 60)}"
                        }
                    }
                }
            } catch (e: Exception) {
                failures += "标题/预览测试异常 i=$i ${e::class.simpleName}: ${e.message}"
            }
        }

        for (i in 0 until 20) {
            val content = "A\uD83DB-$i"
            val title = "标题\uDE00-$i"
            try {
                repo.updateNote(title, content)
                repo.flush()
                val before = repo.activeDoc.value
                val reloaded = NoteRepository(JsonStore(dir))
                val after = reloaded.activeDoc.value
                if (after.content != before.content) {
                    failures += "孤立代理对正文往返被破坏 i=$i before=${describeText(before.content)} after=${describeText(after.content)}"
                }
                if (after.title != before.title) {
                    failures += "孤立代理对标题往返被破坏 i=$i before=${describeText(before.title)} after=${describeText(after.title)}"
                }
            } catch (e: Exception) {
                failures += "孤立代理对往返异常 i=$i ${e::class.simpleName}: ${e.message}"
            }
        }
        assertNoFailures("标题/预览净化与持久化", failures)
    }

    @Test
    fun fuzzExtremeTimestampsProposalAndHistory() {
        val rnd = Random(3407)
        val failures = mutableListOf<String>()
        val extremeTimes = longArrayOf(
            Long.MAX_VALUE, Long.MIN_VALUE, Long.MAX_VALUE - 1, -1L, 0L, 1L, 1_700_000_000_000L
        )
        val root = tempDir("t34_time_")
        val dir = File(root, "hist").apply { mkdirs() }
        val store = JsonStore(dir)
        val repo = NoteRepository(store)

        for (i in 0 until 300) {
            val t = if (rnd.nextInt(5) == 0) extremeTimes[rnd.nextInt(extremeTimes.size)] else rnd.nextLong()
            val meta = NoteMeta(
                id = "m-${rnd.nextInt(5)}",
                title = randomText(rnd, 3, false),
                pinned = rnd.nextBoolean(),
                preview = randomText(rnd, 3, false),
                createdAt = t,
                updatedAt = t
            )
            val doc = NoteDocument(
                id = "d-${rnd.nextInt(5)}",
                title = randomText(rnd, 3, false),
                content = randomText(rnd, 5),
                updatedAt = t
            )
            val prop = NoteEditProposal(
                id = "p$i",
                actionLabel = "a",
                suggestedText = randomText(rnd, 4),
                targetNoteId = doc.id,
                targetUpdatedAt = t,
                local = rnd.nextBoolean()
            )
            try {
                val expected = doc.id.isNotBlank() && prop.targetNoteId == doc.id &&
                    prop.targetUpdatedAt == doc.updatedAt
                if (prop.matches(doc) != expected) failures += "matches 结果异常 i=$i"
                if (meta.updatedAt != t) failures += "NoteMeta 时间戳被改变 i=$i"
            } catch (e: Exception) {
                failures += "纯模型测试异常 i=$i ${e::class.simpleName}: ${e.message}"
            }

            if (i % 15 == 0) {
                val ts = extremeTimes[rnd.nextInt(extremeTimes.size)]
                val sub = File(root, "ext$i").apply { mkdirs() }
                val st = JsonStore(sub)
                val id = "doc-$i"
                try {
                    st.write(
                        INDEX_STORE,
                        NoteIndex.serializer(),
                        NoteIndex(activeNoteId = id, notes = listOf(NoteMeta(id, "标题", updatedAt = ts)))
                    )
                    st.write(shardName(id), NoteDocument.serializer(), NoteDocument(id, "标题", "old-$i", ts))
                    val r = NoteRepository(st)
                    if (r.activeDoc.value.updatedAt != ts) {
                        failures += "极端时间戳加载失败 i=$i expected=$ts got=${r.activeDoc.value.updatedAt}"
                    }
                    val before = r.activeDoc.value
                    r.updateNote(before.title, "new-$i")
                    val after = r.activeDoc.value
                    val monotonic = if (before.updatedAt == Long.MAX_VALUE) {
                        after.updatedAt == Long.MAX_VALUE
                    } else {
                        after.updatedAt > before.updatedAt
                    }
                    if (!monotonic) {
                        failures += "updateNote 时间戳回退或非单调递增 i=$i before=${before.updatedAt} after=${after.updatedAt}"
                    }
                } catch (e: Exception) {
                    failures += "极端时间戳 updateNote 异常 i=$i ${e::class.simpleName}: ${e.message}"
                }

                val sub2 = File(root, "rep$i").apply { mkdirs() }
                val st2 = JsonStore(sub2)
                val id2 = "doc2-$i"
                try {
                    st2.write(
                        INDEX_STORE,
                        NoteIndex.serializer(),
                        NoteIndex(activeNoteId = id2, notes = listOf(NoteMeta(id2, "标题", updatedAt = ts)))
                    )
                    st2.write(shardName(id2), NoteDocument.serializer(), NoteDocument(id2, "标题", "old2-$i", ts))
                    val r2 = NoteRepository(st2)
                    val before2 = r2.activeDoc.value
                    val ok = r2.replaceReviewed(before2, "replaced-$i")
                    val after2 = r2.activeDoc.value
                    if (!ok) failures += "replaceReviewed 对合法极端时间戳文档失败 i=$i"
                    val monotonic2 = if (before2.updatedAt == Long.MAX_VALUE) {
                        after2.updatedAt == Long.MAX_VALUE
                    } else {
                        after2.updatedAt > before2.updatedAt
                    }
                    if (!monotonic2) {
                        failures += "replaceReviewed 时间戳回退或非单调递增 i=$i before=${before2.updatedAt} after=${after2.updatedAt}"
                    }
                } catch (e: Exception) {
                    failures += "极端时间戳 replaceReviewed 异常 i=$i ${e::class.simpleName}: ${e.message}"
                }
            }

            try {
                when (rnd.nextInt(6)) {
                    0 -> {
                        val before = repo.activeDoc.value
                        val newContent = "content-$i-${rnd.nextInt(100000)}"
                        val newTitle = "标题-$i"
                        repo.updateNote(newTitle, newContent)
                        val after = repo.activeDoc.value
                        if (after.content != newContent) failures += "updateNote 内容未生效 i=$i"
                        if (after.updatedAt <= before.updatedAt) failures += "history 更新时间戳未递增 i=$i"
                        if (!repo.canUndo.value) failures += "updateNote 后 canUndo=false i=$i"
                        if (repo.undo()) {
                            val undone = repo.activeDoc.value
                            if (undone.content != before.content || undone.title != before.title) {
                                failures += "undo 未恢复快照 i=$i"
                            }
                            if (!repo.canRedo.value) failures += "undo 后 canRedo=false i=$i"
                            if (repo.redo()) {
                                val redone = repo.activeDoc.value
                                if (redone.content != newContent || redone.title != newTitle) {
                                    failures += "redo 未恢复更新 i=$i"
                                }
                            } else {
                                failures += "redo 返回 false i=$i"
                            }
                        } else {
                            failures += "undo 返回 false i=$i"
                        }
                    }
                    1 -> {
                        val before = repo.activeDoc.value
                        if (repo.undo()) {
                            if (repo.activeDoc.value.updatedAt <= before.updatedAt) {
                                failures += "undo 时间戳未递增 i=$i"
                            }
                            if (!repo.canRedo.value) failures += "undo 后 canRedo=false i=$i"
                        } else if (repo.activeDoc.value != before) {
                            failures += "失败 undo 改变了状态 i=$i"
                        }
                    }
                    2 -> {
                        val before = repo.activeDoc.value
                        if (repo.redo()) {
                            if (repo.activeDoc.value.updatedAt <= before.updatedAt) {
                                failures += "redo 时间戳未递增 i=$i"
                            }
                            if (!repo.canUndo.value) failures += "redo 后 canUndo=false i=$i"
                        } else if (repo.activeDoc.value != before) {
                            failures += "失败 redo 改变了状态 i=$i"
                        }
                    }
                    3 -> {
                        val before = repo.activeDoc.value
                        val append = rnd.nextBoolean()
                        val text = "prop-$i"
                        val p = NoteEditProposal(
                            id = "pp-$i",
                            actionLabel = "a",
                            suggestedText = text,
                            targetNoteId = before.id,
                            targetUpdatedAt = before.updatedAt
                        )
                        val ok = repo.applyReviewed(p, append)
                        if (!ok) {
                            failures += "匹配提案未被应用 i=$i"
                        } else {
                            val expected = if (append) expectedAppend(before.content, text) else text
                            if (repo.activeDoc.value.content != expected) failures += "提案应用内容不符 i=$i"
                            if (repo.activeDoc.value.updatedAt <= before.updatedAt) {
                                failures += "提案应用时间戳未递增 i=$i"
                            }
                        }
                    }
                    4 -> {
                        val before = repo.activeDoc.value
                        val staleTs = if (before.updatedAt == Long.MAX_VALUE) Long.MAX_VALUE - 1 else before.updatedAt + 1
                        val stale = NoteEditProposal(
                            id = "stale-$i",
                            actionLabel = "a",
                            suggestedText = "stale-$i",
                            targetNoteId = before.id,
                            targetUpdatedAt = staleTs
                        )
                        if (repo.applyReviewed(stale, false)) failures += "过期提案被应用 i=$i"
                        if (repo.activeDoc.value != before) failures += "过期提案改变了状态 i=$i"
                    }
                    else -> {
                        repo.flush()
                        repo.search(randomText(rnd, 5))
                    }
                }
            } catch (e: Exception) {
                failures += "history 操作异常 i=$i ${e::class.simpleName}: ${e.message}"
            }
        }
        assertNoFailures("极端时间戳与历史栈", failures)
    }

    @Test
    fun fuzzNotebookAgentOfflineLifecycle() {
        val rnd = Random(3408)
        val failures = mutableListOf<String>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val store = JsonStore(tempDir("t34_agent_"))
        val notes = NoteRepository(store)
        var providerRequests = 0
        val provider = object : BrainProvider {
            override val mode = BrainMode.CLOUD
            override fun isReady() = true
            override fun stream(request: BrainRequest) = flow<BrainChunk> { providerRequests++ }
        }
        val router = BrainRouter(provider, MimicBrain())
        val sessions = SessionRepository(store)
        val engine = ScopedConversationEngine(
            SessionScope.NOTEBOOK,
            "hello",
            "system",
            BrainPurpose.NOTEBOOK_ASSIST,
            router,
            MemoryStore(store) { AccessOptions() },
            sessions,
            SessionTitleGenerator(router, sessions),
            scope
        )
        val builtins: List<NotebookSkill> = listOf(
            PolishNotebookSkill(),
            FormatNotebookSkill(),
            RewriteNotebookSkill(),
            ContinueNotebookSkill(),
            ChecklistNotebookSkill(),
            SummaryOutlineNotebookSkill(),
            LocalCleanStatsNotebookSkill()
        )
        val skills = NotebookSkillRegistry(builtins)
        val agent = NotebookAgent(engine, notes, skills, scope, { true }, Int::toString)

        try {
            if (!agent.usesLocal(LocalCleanStatsNotebookSkill())) {
                failures += "纯本地技能 usesLocal 应为 true"
            }
            if (agent.usesLocal(PolishNotebookSkill())) {
                failures += "离线时 Polish 技能不应走本地 extract 分支"
            }
            if (!agent.usesLocal(SummaryOutlineNotebookSkill())) {
                failures += "离线时 SummaryOutline 应走本地分支"
            }

            for (i in 0 until 200) {
                val prompt = if (rnd.nextInt(5) == 0) {
                    when (rnd.nextInt(3)) {
                        0 -> ""
                        1 -> "   \t\n"
                        else -> "\u0000\uD83D"
                    }
                } else {
                    randomText(rnd, 12)
                }
                try {
                    when (rnd.nextInt(8)) {
                        0 -> agent.ask(prompt, "AI-$i")
                        1 -> agent.ask(prompt)
                        2 -> agent.runSkill(builtins[rnd.nextInt(builtins.size)].id)
                        3 -> agent.runSkill(if (rnd.nextBoolean()) "missing-$i" else randomText(rnd, 3))
                        4 -> if (agent.pendingProposal.value != null) agent.applyReplace() else agent.dismissProposal()
                        5 -> if (agent.pendingProposal.value != null) agent.applyAppend() else agent.clearNotice()
                        6 -> agent.dismissProposal()
                        else -> {
                            val cur = notes.activeDoc.value
                            notes.updateNote(cur.title, "body-$i")
                        }
                    }
                } catch (e: Exception) {
                    failures += "agent 操作异常 i=$i prompt=${describeText(prompt)} ${e::class.simpleName}: ${e.message}"
                }

                val pending = agent.pendingProposal.value
                val active = notes.activeDoc.value
                if (pending != null && !pending.matches(active)) {
                    failures += "pendingProposal 与活动文档不匹配 i=$i target=${pending.targetNoteId} active=${active.id}"
                }
                if (active.id.isBlank() || notes.index.value.notes.none { it.id == active.id }) {
                    failures += "agent 测试后活动文档/索引不一致 i=$i"
                }
                val currentSkills = agent.registeredSkills.value
                if (currentSkills.map { it.id }.size != currentSkills.map { it.id }.toSet().size) {
                    failures += "registeredSkills 出现重复 id i=$i"
                }
                if (i % 40 == 39) {
                    agent.dismissProposal()
                    notes.updateNote("重置-$i", "重置正文-$i")
                }
            }
            if (providerRequests != 0) {
                failures += "offline=true 仍调用了 provider $providerRequests 次"
            }
        } finally {
            scope.cancel()
        }
        assertNoFailures("NotebookAgent 离线生命周期", failures)
    }
}
