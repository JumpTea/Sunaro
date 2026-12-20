// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.letters.*
import java.io.ByteArrayOutputStream
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class ReportExportTest {
    private val content = "# 测试报告\n\n说明 [S2] [S1] [S2]"
    private val sources = listOf(
        Evidence("百科", "网页片段", "https://zh.wikipedia.org/?curid=5", 789),
        Evidence("论文", "论文摘要", "https://arxiv.org/abs/2401.12345v2"),
        Evidence("未引用", "其他摘要")
    )
    private val task = AgentTaskState("仅用于内部的项目目标", TaskKind.DRAFT, 1,
        destination = "sample-service", instructions = "旧指示", output = content,
        evidence = sources, versions = listOf("旧稿", content), versionSourceCounts = listOf(1, 3))
        .transition(2, TaskPhase.REVIEW, TaskEvent.READY)
        .transition(3, TaskPhase.DONE, TaskEvent.COMPLETED)

    @Test fun previewMatchesUtf8AndIncludesOnlyCitedVersionedSources() {
        val copy = requireNotNull(ReportExport.preview(task))
        assertEquals(content + "\n\n- [S2] 论文 <https://arxiv.org/abs/2401.12345v2>\n" +
            "\n- [S1] 百科 <https://zh.wikipedia.org/w/index.php?oldid=789>\n", copy.markdown)
        val bytes = ByteArrayOutputStream()
        assertTrue(copy.write({ listOf(task) }) { bytes })
        assertEquals(copy.markdown, bytes.toByteArray().decodeToString())
        assertFalse(copy.write({ listOf(task) }) { error("single use") })
    }

    @Test fun historicalUnknownSourcesCannotAcquireNewLinks() {
        val legacy = task.copy(versionSourceCounts = emptyList())
        assertEquals("$content\n", ReportExport.preview(legacy)?.markdown)
        val earlier = task.copy(versionSourceCounts = listOf(0, 1))
        assertFalse(requireNotNull(ReportExport.preview(earlier)).markdown.contains("论文"))
        val unpinned = task.copy(evidence = listOf(sources[0].copy(revision = 0),
            sources[1].copy(url = "https://arxiv.org/abs/2401.12345")))
        // A broken count must not infer citations. Test valid but unversioned records separately.
        assertEquals("$content\n", ReportExport.preview(unpinned)?.markdown)
        val valid = unpinned.copy(versionSourceCounts = listOf(1, 2))
        val plain = requireNotNull(ReportExport.preview(valid)).markdown
        assertTrue("百科" in plain && "论文" in plain)
        assertFalse("https" in plain)
    }

    @Test fun unreviewedAndSensitiveTextNeverCreateAnExport() {
        for (item in listOf(task.copy(phase = TaskPhase.REVIEW), task.copy(offline = true),
            task.copy(kind = TaskKind.REMINDER), task.copy(timeline = emptyList()))) {
            assertNull(ReportExport.preview(item))
        }
        for (text in listOf("/storage/emulated/0/docs", "D:\\folder\\file", "token: sample",
            "https://example.invalid/report", task.id, task.destination)) {
            assertNull(ReportExport.preview(task.copy(output = text)))
            assertNull(ReportExport.preview(task.copy(evidence = listOf(sources.first().copy(title = text)) +
                sources.drop(1))))
        }
    }

    @Test fun changedOrDeletedTaskRejectsBothBeforeAndDuringOpen() {
        val changed = task.copy(version = task.version + 1)
        val first = requireNotNull(ReportExport.preview(task))
        assertFalse(first.current(listOf(changed)))
        assertFalse(first.current(listOf(task.copy(output = "modified"))))
        assertFalse(first.write({ emptyList() }) { error("must not open") })
        val next = requireNotNull(ReportExport.preview(task))
        var current = task
        val bytes = ByteArrayOutputStream()
        assertFalse(next.write({ listOf(current) }) { current = changed; bytes })
        assertEquals(0, bytes.size())
    }

    @Test fun failedWriteRequiresFreshPreview() {
        val request = requireNotNull(ReportExport.preview(task))
        val failure = runCatching { request.write({ listOf(task) }) { throw IOException() } }
        assertTrue(failure.exceptionOrNull() is IOException)
        assertFalse(request.write({ listOf(task) }) { error("no replay") })
        val next = requireNotNull(ReportExport.preview(task))
        assertTrue(next.write({ listOf(task) }) { ByteArrayOutputStream() })
    }

    private val articles = listOf(
        Evidence("A", "excerpt one", "https://example.com/slow", article = true),
        Evidence("B", "excerpt two", "https://www.example.org/beat", article = true),
        Evidence("C", "excerpt three", "https://example.net/unused", article = true)
    )

    @Test fun ordinaryLinksArePerCitationAndNeverAddedByDefault() {
        val web = task.copy(evidence = articles)
        val shown = requireNotNull(ReportExport.preview(web))
        assertEquals(listOf(2, 1), shown.webSources.keys.toList())
        assertFalse("https" in shown.markdown)
        assertNull(shown.edited(web, content, ReportFormat.JSON, setOf(3)))
        assertNull(shown.edited(web, content + articles.first().url, ReportFormat.EXCEL, setOf(1)))
        val chosen = shown.edited(web, content, ReportFormat.EXCEL, setOf(2))!!
        val bytes = ByteArrayOutputStream()
        assertTrue(chosen.write({ listOf(web) }) { bytes })
        val reopened = OfficeText.extract(bytes.toByteArray().inputStream(), OfficeText.SHEET)
        assertTrue(articles[1].url in reopened)
        assertFalse(articles.first().url in reopened || articles.last().url in reopened || "excerpt" in reopened)
        assertFalse("https" in ReportExport.preview(web)!!.markdown)
    }

    @Test fun sourceChangeDuringSelectionOrSaveRejectsEvenWithSameVersionAndTitle() {
        val web = task.copy(evidence = articles)
        val moved = web.copy(evidence = listOf(articles.first().copy(url = "https://example.com/changed")) + articles.drop(1))
        val preview = ReportExport.preview(web)!!
        assertNull(preview.edited(moved, content, ReportFormat.WORD, setOf(1)))
        val approved = preview.edited(web, content, ReportFormat.WORD, setOf(1))!!
        val bytes = ByteArrayOutputStream()
        var current = web
        assertFalse(approved.write({ listOf(current) }) { current = moved; bytes })
        assertEquals(0, bytes.size())
    }

    @Test fun privateOrEncodedPathsNeverBecomeExportChoices() {
        for (path in listOf("Users/private", "home/test", "docs/123456789", "secret%20text", task.id, task.destination)) {
            val item = articles.first().copy(url = "https://example.com/$path")
            val web = task.copy(evidence = listOf(item) + articles.drop(1))
            val preview = ReportExport.preview(web) ?: continue
            assertFalse(1 in preview.webSources)
            assertNull(preview.edited(web, content, ReportFormat.JSON, setOf(1)))
        }
    }

    @Test fun generatedWwwLabelsStayExportableWithoutAllowingArbitraryLinks() {
        val source = articles[1].copy(title = "www.example.org · 2")
        val web = task.copy(evidence = listOf(articles.first(), source, articles.last()))
        val shown = requireNotNull(ReportExport.preview(web))
        assertTrue("example.org · 2" in shown.markdown)
        assertFalse("https://" in shown.markdown)
        assertTrue(source.url in shown.edited(web, content, ReportFormat.EXCEL, setOf(2))!!.markdown)
        for (other in listOf("www.other.org · 2", "www.example.org/private", "www.example.org · 2 https://example.org")) {
            assertNull(ReportExport.preview(web.copy(evidence = listOf(articles.first(), source.copy(title = other), articles.last()))))
        }
    }
}
