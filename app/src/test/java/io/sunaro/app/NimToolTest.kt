// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.letters.*
import io.sunaro.app.core.mail.*
import io.sunaro.app.core.digest.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import java.io.*
import java.time.*
import java.util.zip.*

class NimToolTest {
    private val seed = ArticleAddress.parse("https://docs.example.org/guide")!!
    private fun page(body: String) = PublicArticle.decode(seed, body.toByteArray(), true)

    @Test fun crawlStaysOnOriginAndDoesNotFollowActionsOrScripts() {
        val p = page("""<a href='/guide/more'>more</a><a href='https://others.org/'>other</a>
            <script><a href='/fake'>fake</a></script><a href='/logout'>exit</a>
            <a href='/buy'>buy</a><a href='/path?secret'>query</a>""")
        assertEquals(listOf("/guide/more"), p.links.map { it.url.encodedPath })
    }

    @Test fun researchIsBoundedAndRanksQuestionBeforeUnrelatedLinks() = runTest {
        val calls = mutableListOf<String>()
        val result = PageResearch.investigate(seed, "battery life") { addr ->
            calls += addr.url.encodedPath
            if (addr == seed) page(listOf("a", "b", "battery", "c", "d").joinToString("") { "<a href='/$it'>$it</a>" })
            else if (addr.url.encodedPath == "/a") throw IOException()
            else ArticlePreview(addr, addr.url.encodedPath, false)
        }
        assertEquals(4, calls.size)
        assertEquals("/battery", calls[1])
        assertEquals(1, result.failures)
        assertEquals(3, result.sources.size)
    }

    @Test fun supportRequiresAnExactSentenceAndFlagsContradiction() {
        val source = "本次试验电池续航达到12小时。"
        assertEquals(CitationReview.EXACT, assessCitation("本次试验电池续航达到12小时[S1]。", 1, source))
        assertEquals(CitationReview.NUMBER, assessCitation("本次试验电池续航达到15小时[S1]", 1, source))
        assertEquals(CitationReview.POLARITY, assessCitation("本次试验电池续航未达到12小时[S1]", 1, source))
        assertEquals(CitationReview.REVIEW, assessCitation("电池寿命[S1]", 1, source))
    }

    @Test fun pageChangesOutsideKeywordAreIgnored() {
        val initial = PageMonitor(seed.url.toString(), "库存", "", 0).compare(page("库存 2\n广告"), 1)
        assertEquals("", initial.change)
        assertEquals("", initial.compare(page("库存 2\n其他"), 2).change)
        assertEquals("库存 1", initial.compare(page("库存 1"), 3).change)
    }

    @Test fun revocationDuringCheckDropsResultAndStopsAlerts() = runTest {
        val start = PageMonitor(seed.url.toString(), "", "", 0).compare(page("old"), 1)
        var state = Mailbox(monitor = start)
        val delivery = object : MailDelivery {
            override fun notifyUser() = fail("revoked")
            override fun dismiss() {}
            override fun schedule(time: Long) {}
        }
        val noon = LocalDate.now().atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val tools = NimTools(Mutex(), { state }, { state = it; true }, delivery, { true }, { noon })
        tools.check {
            assertTrue(tools.monitor(start, null))
            page("new")
        }
        assertNull(state.monitor)
        tools.check { error("read after revoke") }
        tools.grant(NimTool.SMS, true)
        assertEquals(setOf("SMS"), state.grants)
        tools.grant(NimTool.SMS, false)
        assertTrue(state.grants.isEmpty())
    }

    @Test fun oldMailboxesHaveNoToolPermissions() {
        val old = Json.decodeFromString(Mailbox.serializer(), "{}")
        assertTrue(old.grants.isEmpty())
        assertNull(old.monitor)
    }

    private fun archive(vararg entries: Pair<String, String>): InputStream {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            entries.forEach { (name, value) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(value.toByteArray())
                zip.closeEntry()
            }
        }
        return bytes.toByteArray().inputStream()
    }

    @Test fun officeReadsOnlyTextAndCachedValues() {
        val word = archive("word/document.xml" to "<p><t>标题</t><t>正文</t></p>", "word/comments.xml" to "hidden")
        assertEquals("标题正文", OfficeText.extract(word, OfficeText.WORD))
        val sheet = archive("xl/worksheets/sheet1.xml" to
            """<row><c r="A1" t="s"><v>0</v></c><c r="B1"><f>1+1</f><v>2</v></c></row>""",
            "xl/sharedStrings.xml" to "<si><t>数量</t></si>")
        assertTrue(OfficeText.extract(sheet, OfficeText.SHEET).contains("A1=数量\tB1=2"))
        val ppt = archive("ppt/slides/slide1.xml" to "<p><t>第一页</t></p>")
        assertTrue(OfficeText.extract(ppt, OfficeText.SLIDES).endsWith("第一页"))
    }

    @Test fun officeRejectsEntitiesAndOversizeArchive() {
        assertThrows(ProjectDocument.Unsupported::class.java) {
            OfficeText.extract(archive("word/document.xml" to "<!DOCTYPE p><p/>"), OfficeText.WORD)
        }
        assertThrows(ProjectDocument.Oversize::class.java) {
            OfficeText.extract(archive("ignored" to "x".repeat(8388609)), OfficeText.WORD)
        }
    }

    @Test fun communicationNeverAcceptsServiceCodesOrExtraRecipients() {
        assertFalse(AppStep(NimTool.PHONE, "*123#", "").valid())
        assertFalse(AppStep(NimTool.SMS, "123,456", "ok").valid())
        assertTrue(AppStep(NimTool.PHONE, "+12345", "").valid())
        assertFalse(AppStep(NimTool.EMAIL, "a@example.org\nb@example.org", "ok").valid())
    }

    @Test fun channelReplyIsBoundToAppNotificationAndOneApproval() {
        val item = InfoItem("a", InfoSourceKind.NOTIFICATION, "com.Slack", "Slack", "Team", "Lunch?")
        val access = InboxAccess(notifications = true)
        assertFalse(MailReply.eligible(item, access, NimTool.SMS))
        assertFalse(MailReply.eligible(item, InboxAccess(), NimTool.SLACK))
        val reply = MailReply(item, NimTool.SLACK) { MailReplyResult.HANDED_OFF }
        assertEquals(MailReplyResult.HANDED_OFF, reply.confirm(item, "ok", "ok", access))
        assertEquals(MailReplyResult.EXPIRED, reply.confirm(item, "ok", "ok", access))
    }
}
