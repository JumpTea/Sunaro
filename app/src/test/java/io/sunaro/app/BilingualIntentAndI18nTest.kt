// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.connectors.NimConnectorCommands
import io.sunaro.app.core.connectors.NimConnectorCommands.ConnectorCommand
import io.sunaro.app.core.connectors.NimHome
import io.sunaro.app.core.letters.*
import io.sunaro.app.core.mail.*
import io.sunaro.app.core.notebook.NoteCommand
import io.sunaro.app.core.notebook.NoteContinuity
import io.sunaro.app.core.world.*
import java.io.File
import java.time.LocalDate
import java.time.ZoneOffset
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.*
import org.junit.Test
import org.w3c.dom.Element

private val resRoot by lazy {
    listOf(File("src/main/res"), File("app/src/main/res")).first { it.isDirectory }
}

private fun File.strings(): Map<String, String> {
    val builder = DocumentBuilderFactory.newInstance().apply {
        setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
    }.newDocumentBuilder()
    val nodes = builder.parse(this).getElementsByTagName("string")
    return buildMap {
        for (i in 0 until nodes.length) {
            val node = nodes.item(i) as Element
            val name = node.getAttribute("name")
            check(put(name, node.textContent.removeSurrounding("\"").replace("\\n", "\n")
                .replace("\\'", "'").replace("\\\"", "\"")) == null) { "Duplicate $name" }
        }
    }
}

private fun modules() = resRoot.resolve("values").listFiles()!!.filter {
    it.name.startsWith("strings_ui_") && it.extension == "xml" || it.name == "wave_strings.xml"
}

/** Plain JVM tests use the exact default resources, with no second copy of the Chinese catalog. */
internal class XmlUiStrings : UiStrings {
    companion object {
        val english = ThreadLocal<Boolean>()
    }

    private val defaults by lazy {
        val names = R.string::class.java.fields.associate { it.name to it.getInt(null) }
        modules().flatMap { it.strings().entries }.associate { names.getValue(it.key) to it.value }
    }
    private val translations by lazy {
        val names = R.string::class.java.fields.associate { it.name to it.getInt(null) }
        modules().flatMap { resRoot.resolve("values-en/${it.name}").strings().entries }
            .associate { names.getValue(it.key) to it.value }
    }

    override fun get(id: Int): String =
        (if (english.get() == true) translations else defaults).getValue(id)
}

class BilingualIntentAndI18nTest {
    private fun resolve(text: String, count: Int = 2) = NimRegistry.default.resolve(
        NimInput(text, HomeMailRequest.nim(text), -1, count, false, ZoneOffset.UTC)
    )

    @Test fun mailUsesExistingDraftAndOrdinalPaths() {
        for (query in listOf("check my email", "recent mail", "check mail", "show my recent emails")) {
            val plan = resolve(query) as NimPlan.Mail
            assertTrue(plan.readOnlyDuringPause())
            assertNull(plan.request.period)
        }
        assertEquals(MailPeriod.TODAY, HomeMailRequest.nim("today's emails")?.period)
        assertEquals(MailPeriod.YESTERDAY, HomeMailRequest.nim("check yesterday’s mail")?.period)
        for (query in listOf("draft an email", "write an email", "compose email")) {
            val plan = resolve(query) as NimPlan.Mail
            assertEquals(MailDraft("", "", ""), plan.request.compose)
            assertFalse(plan.readOnlyDuringPause())
        }
        assertEquals(MailFollow(0, false, ""), (resolve("read first email") as NimPlan.Read).follow)
        val reply = resolve("Reply to the first email") as NimPlan.Read
        assertEquals(MailFollow(0, true, ""), reply.follow)
        assertFalse(reply.readOnlyDuringPause())
        assertSame(NimPlan.Clarify, resolve("read third email"))
        assertEquals("", HomeMailRequest.nim("reply email")?.replyText)
        listOf("do not check my email", "reply to first email and send", "draft an email to a@b.test",
            "read zero email", "write an email?", "check my email\nsend").forEach { assertNull(it, resolve(it)) }
    }

    @Test fun slotRequestsAreBoundedAndReadOnly() {
        val today = LocalDate.of(2026, 12, 28)
        for (text in listOf("find a free slot tomorrow afternoon", "find 30 min slot tomorrow afternoon",
            "am I free tomorrow morning?")) {
            val spec = SlotParser.parseExplicit(text)!!
            val window = NimConnectors.window(text, today, ZoneOffset.UTC)!!
            assertEquals(1, spec.dayOffset)
            assertEquals(30, window.gapMinutes)
            assertEquals(today.plusDays(1).atTime(if ("morning" in text) 8 else 12, 0)
                .toInstant(ZoneOffset.UTC).toEpochMilli(), window.start)
            assertTrue(resolve(text) is NimPlan.Read)
        }
        assertEquals(90, SlotParser.parseExplicit("Find a 90-minute slot today")?.durationMinutes)
        for (text in listOf("find 0 min slot today", "find 241 min slot tomorrow", "am I free tomorrow UTC",
            "find a free slot today or tomorrow", "don't find a free slot tomorrow", "find a free slot tomorrow and book it")) {
            assertNull(text, SlotParser.parseExplicit(text))
            assertNull(text, NimConnectors.window(text, today, ZoneOffset.UTC))
        }
    }

    @Test fun tasksBriefsAndReminders() {
        assertSame(ConnectorCommand.ProactiveCheck, NimConnectorCommands.parse("what needs follow-up?"))
        for (text in listOf("morning brief", "daily brief", "Show me my daily briefing")) {
            assertSame(NimPlan.Brief, resolve(text))
        }
        assertSame(NimPlan.Agenda, resolve("my todos"))
        val now = 1_800_000_000_000L
        val task = NimErrand.from("remind me in 30 minutes to stretch", now)!!
        assertEquals("stretch", task.text)
        assertEquals(now + 1_800_000, task.whenAt)
        assertEquals(TaskKind.REMINDER, task.proposal(now)?.kind)
        assertEquals(TaskKind.CHECKLIST, NimErrand.from("make a checklist: bread, rice", now)?.kind)
        assertEquals("socks", LocalInitiative.checklist("packing checklist", false) { "socks" }?.text)
        for (text in listOf("don't remind me in 1 hour to call", "remind me in 0 minutes to run",
            "remind me in 32 days to run", "remind me in 5 minutes to run?", "remind me in 1 hour to run if it rains")) {
            assertNull(text, NimErrand.from(text, now))
        }
        assertNull(NimErrand.from("remind me in 1 hour to walk", Long.MAX_VALUE))
        assertNull(resolve("explain morning brief"))
        assertNull(resolve("email my todos"))
    }

    @Test fun captureAndNotebookKeepSourceAndTargetSeparate() {
        val mail = CaptureCommand.parse("extract todos from this email")!!
        assertTrue(mail.fromMail)
        assertEquals(CaptureKind.CHECKLIST, mail.kind)
        assertNull(mail.index(-1, 2))
        assertEquals(1, mail.index(1, 2))
        assertSame(NimPlan.Capture, resolve("save unfinished tasks as note"))
        assertTrue(CaptureCommand.parse("save unfinished tasks as a note")!!.fromAgenda)
        assertEquals(0, CaptureCommand.parse("save first email as a note")?.index(-1, 2))
        assertEquals(NoteCommand.Search("travel"), NoteContinuity.parseCommand("find note about travel"))
        assertEquals(NoteCommand.Search("meeting"), NoteContinuity.parseCommand("search my notes for meeting"))
        assertEquals(NoteCommand.Append("Trip", "Buy Tickets!"), NoteContinuity.parseCommand("append to note Trip: Buy Tickets!"))
        assertEquals(NoteCommand.ExtractTodos("Trip"), NoteContinuity.parseCommand("extract todos from note Trip"))
        assertNull(CaptureCommand.parse("extract todos from this email and send"))
        assertNull(CaptureCommand.parse("do not save unfinished tasks as note"))
        for (text in listOf("append to note Trip", "append to note : body", "append to note Trip: really?",
            "do not append to note Trip: buy", "find note about " + "a".repeat(61))) {
            assertNull(text, NoteContinuity.parseCommand(text))
        }
    }

    @Test fun exactDeviceRequestsRequireConfirmation() {
        val living = PhysicalNode("light.living", "ha", WorldProtocol.HOME_ASSISTANT, NodeKind.LIGHT,
            "Living Room Light", mapOf("state" to "on"))
        val bedroom = living.copy(id = "light.bedroom", name = "Bedroom Light")
        val nodes = listOf(living, bedroom)
        assertSame(NimHome.ListDevices, NimHome.parse("list smart home devices", nodes))
        val on = (NimHome.parse("turn on living room light", nodes) as NimHome.Lights).request
        assertEquals(listOf(living), on.options)
        assertEquals(LampOperation.ON, on.operation)
        assertFalse(planLights("turn on living room light", nodes)!!.direct)
        assertEquals(LampOperation.OFF, (NimHome.parse("turn off bedroom light", nodes) as NimHome.Lights).request.operation)
        assertSame(NimHome.Missing, NimHome.parse("turn off bedroom light", listOf(living)))
        assertEquals(.5f, localDevicePlan("set volume to 50%", nodes)!!.action.fraction)
        assertEquals("comfort", (NimHome.parse("turn on eye comfort", nodes) as NimHome.Device).request.action.kind)
        for (text in listOf("turn off bedroom light?", "turn on all lights", "turn on garage light",
            "turn on living room light and bedroom light", "do not turn on eye comfort", "set volume to 101%",
            "set volume to -1%", "set volume to 50% and send", "set volume to 50%\u0000")) {
            assertNull(text, NimHome.parse(text, nodes))
            assertNull(text, localDevicePlan(text, nodes))
        }
    }

    @Test fun managementCommandsStayLocal() {
        fun skill(text: String) = NimLocalSkill.parse(text, emptyList(), DiscoveryState())
        for (text in listOf("manage routines", "list routines")) {
            assertSame(RoutineCommand.OpenPanel, (skill(text) as NimLocalSkill.Routine).command)
        }
        assertSame(NimMemoryCommand.EXPLAIN, NimMemoryCommand.parse("what do you remember?"))
        assertSame(NimMemoryCommand.MANAGE, NimMemoryCommand.parse("manage memory"))
        assertSame(NimMemoryCommand.REVOKE_SHARING, NimMemoryCommand.parse("revoke memory sharing"))
        for (text in listOf("project updates", "what changed in projects?")) {
            assertSame(ContinuityCommand.ProjectUpdates, (skill(text) as NimLocalSkill.Project).command)
        }
        assertSame(ConnectorCommand.Overview, NimConnectorCommands.parse("connected apps"))
        assertSame(ConnectorCommand.McpList, NimConnectorCommands.parse("MCP status"))
        for (text in listOf("revoke memory sharing?", "do not revoke memory sharing", "explain connected apps",
            "list routines and delete them", "forward project updates", "mcp status a@example.com")) {
            assertNull(text, skill(text))
        }
    }

    @Test fun localizedPreviewsKeepTheSameCommandPayloads() {
        val command = "set volume to 50%"
        val chinese = localDevicePlan(command, emptyList())!!
        assertEquals("媒体 音量 50%", chinese.label)
        XmlUiStrings.english.set(true)
        try {
            val english = localDevicePlan(command, emptyList())!!
            assertEquals("Media volume 50%", english.label)
            assertEquals(chinese.action, english.action)
            assertEquals("Tomorrow afternoon · 30 minutes",
                SlotParser.parseExplicit("find a free slot tomorrow afternoon")!!.summary())
            assertEquals("Save remaining tasks as a note", CaptureCommand.parse("把没完成的事存成笔记")!!.label)
            assertEquals("No pending reminders or checklists.", DayBriefRanker.formatTasksSummary(Mailbox(), 1L))
            assertEquals("Turn on light", LampOperation.ON.label)
            assertEquals("Manual only", RoutineSchedule.MANUAL_ONLY.label)
            assertEquals("Added manually", MemorySource.MANUAL.label)
        } finally {
            XmlUiStrings.english.remove()
        }
    }

    @Test fun englishCatalogPreservesEveryFormatArgument() {
        val format = Regex("""%(?:[1-9]\d*\$)?[-#+ 0,(<]*\d*(?:\.\d+)?(?:[tT][a-zA-Z]|[bBhHsScCdoxXeEfgGaAn%])""")
        fun placeholders(value: String) = format.findAll(value).map { it.value }.sorted().toList()
        val files = modules()
        assertTrue(files.map { it.name }.containsAll(listOf("wave_strings.xml", "strings_ui_nim.xml",
            "strings_ui_home.xml", "strings_ui_multimodal.xml")))
        for (file in files) {
            val translated = resRoot.resolve("values-en/${file.name}").strings()
            for ((key, source) in file.strings()) {
                val target = translated.getValue(key)
                assertTrue(key, target.isNotBlank())
                assertEquals(key, placeholders(source), placeholders(target))
            }
        }
    }
}
