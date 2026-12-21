// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import androidx.compose.ui.MotionDurationScale
import io.sunaro.app.core.brain.ChatLine
import io.sunaro.app.core.brain.ChatLineKind
import io.sunaro.app.core.brain.ChatRole
import io.sunaro.app.core.brain.HomePersona
import io.sunaro.app.core.brain.Ring
import io.sunaro.app.core.brain.WindSpirit
import io.sunaro.app.core.brain.authorName
import io.sunaro.app.core.letters.ProjectDocument
import io.sunaro.app.ui.home.GreetingLayout
import io.sunaro.app.ui.home.HomeAttachment
import io.sunaro.app.ui.home.HomePanel
import io.sunaro.app.ui.home.isOfflineReply
import io.sunaro.app.ui.home.portraitOwner
import io.sunaro.app.ui.home.withoutHomeGreeting
import io.sunaro.app.ui.onboarding.WelcomeAction
import io.sunaro.app.ui.shell.DragProgress
import io.sunaro.app.ui.shell.HomeDrafts
import io.sunaro.app.ui.shell.HomeHint
import io.sunaro.app.ui.shell.MainTab
import io.sunaro.app.ui.shell.ShellPhase
import io.sunaro.app.ui.shell.afterWelcome
import io.sunaro.app.ui.shell.deskDestination
import io.sunaro.app.ui.shell.initialPhase
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

private val SPECIAL_TEXTS = listOf(
    "",
    " ",
    "\t\n\r",
    "\u0000",
    "\u0000\u0001\u001F\u007F",
    "😀👨‍👩‍👧‍👦",
    "مرحبا بالعالم",
    "שלום",
    "\uD83D",
    "\uDE00",
    "../".repeat(4) + "etc/passwd",
    "C:\\Windows\\..\\..\\secret",
    "{\"a\":[[[[[{\"b\":NaN}]]]]}",
    "夜色刚好，我在这里。想聊什么，或者需要我帮你留意些什么，直接告诉我。",
    "a".repeat(4096)
)

private val EXTREME_FLOATS = listOf(
    Float.NaN,
    Float.POSITIVE_INFINITY,
    Float.NEGATIVE_INFINITY,
    0f,
    -0f,
    1f,
    -1f,
    0.5f,
    0.001f,
    -0.001f,
    1.0001f,
    Float.MIN_VALUE,
    -Float.MIN_VALUE,
    Float.MAX_VALUE,
    -Float.MAX_VALUE,
    60f,
    72f,
    96f,
    100f,
    106f,
    112f,
    142f,
    150f,
    162f,
    182f,
    206f,
    270f,
    280f,
    400f,
    430f,
    720f
)

private fun randomText(rnd: Random, maxLen: Int = 64): String {
    if (rnd.nextInt(6) == 0) return SPECIAL_TEXTS[rnd.nextInt(SPECIAL_TEXTS.size)]
    val len = rnd.nextInt(0, maxLen + 1)
    val sb = StringBuilder(len)
    repeat(len) {
        when (rnd.nextInt(8)) {
            0 -> sb.append('\u0000')
            1 -> sb.append(rnd.nextInt(0x01, 0x20).toChar())
            2 -> sb.append(rnd.nextInt(0x20, 0x7F).toChar())
            3 -> sb.appendCodePoint(0x1F300 + rnd.nextInt(0x200))
            4 -> sb.appendCodePoint(0x0590 + rnd.nextInt(0x80))
            5 -> sb.appendCodePoint(0x4E00 + rnd.nextInt(0x100))
            6 -> sb.append(
                if (rnd.nextBoolean()) ('\uD800'.code + rnd.nextInt(0x400)).toChar()
                else ('\uDC00'.code + rnd.nextInt(0x400)).toChar()
            )
            else -> sb.append(('a'.code + rnd.nextInt(26)).toChar())
        }
    }
    return sb.toString()
}

private fun randomExtremeFloat(rnd: Random): Float =
    if (rnd.nextInt(3) == 0) EXTREME_FLOATS[rnd.nextInt(EXTREME_FLOATS.size)]
    else when (rnd.nextInt(4)) {
        0 -> Float.fromBits(rnd.nextInt())
        1 -> -rnd.nextDouble(0.0, 500.0).toFloat()
        2 -> rnd.nextDouble(0.0, 500.0).toFloat()
        else -> rnd.nextInt(-500, 501).toFloat()
    }

private fun String.isTemporarySession(): Boolean = startsWith("temporary-")

class Fuzz_T48_UiShellHomeLogic_Test {

    @Test
    fun homeEntryPhaseAndHintStateMachineFuzz() {
        val rnd = Random(0x4801)
        val targets = listOf(
            null, "", " ", "letters", "info_center", "LETTERS", "info_center ",
            "../letters", "\u0000letters", "😀", "信息中心", "letters\u0000"
        )
        repeat(300) { round ->
            val target = if (round < targets.size) {
                targets[round]
            } else if (rnd.nextInt(3) == 0) {
                randomText(rnd, 64)
            } else {
                targets[rnd.nextInt(targets.size)]
            }
            val completed = rnd.nextBoolean()
            val splash = rnd.nextBoolean()

            val expectedDestination = when (target) {
                "info_center" -> ShellPhase.INFO_CENTER
                "letters" -> ShellPhase.LETTERS
                else -> null
            }
            assertEquals(expectedDestination, deskDestination(target))

            val phase = initialPhase(target, completed, splash)
            val expectedPhase = if (completed && expectedDestination != null) {
                expectedDestination
            } else {
                when {
                    splash -> ShellPhase.SPLASH
                    !completed -> ShellPhase.ONBOARDING
                    else -> ShellPhase.HOME
                }
            }
            assertEquals(expectedPhase, phase)
            if (!completed) assertTrue(phase == ShellPhase.SPLASH || phase == ShellPhase.ONBOARDING)
            if (completed && expectedDestination == null && !splash) assertEquals(ShellPhase.HOME, phase)
            if (completed && expectedDestination == null && splash) assertEquals(ShellPhase.SPLASH, phase)

            val action = WelcomeAction.entries[rnd.nextInt(WelcomeAction.entries.size)]
            val pending = if (rnd.nextBoolean()) ShellPhase.entries[rnd.nextInt(ShellPhase.entries.size)] else null
            val after = afterWelcome(action, pending)
            val expectedAfter = when (action) {
                WelcomeAction.START -> pending ?: ShellPhase.HOME
                WelcomeAction.DIGEST -> ShellPhase.INFO_CENTER
                WelcomeAction.REMINDER -> ShellPhase.LETTERS
                WelcomeAction.HOME -> ShellPhase.HOME
            }
            assertEquals(expectedAfter, after)
        }

        repeat(200) {
            val hint = HomeHint()
            var consumed = false
            repeat(12) {
                val saved = rnd.nextInt(3) == 0
                val expected = !saved && !consumed
                val actual = hint.dismissOnce(saved)
                if (expected) consumed = true
                assertEquals(expected, actual)
                assertEquals(consumed, hint.dismissed.value)
            }
            if (hint.dismissOnce(true)) fail("dismissOnce(saved=true) must never return true")
        }

        repeat(20) {
            val hint = HomeHint()
            val emitted = AtomicInteger(0)
            val threads = List(8) {
                Thread { if (hint.dismissOnce(false)) emitted.incrementAndGet() }
            }
            threads.forEach { it.start() }
            threads.forEach { it.join(5_000) }
            assertEquals(1, emitted.get())
            assertTrue(hint.dismissed.value)
            assertFalse(hint.dismissOnce(false))
        }
    }

    @Test
    fun homeDraftsStateMachineFuzz() {
        val rnd = Random(0x4802)
        val pool = listOf(
            "main-a", "main-b", "temporary-1", "temporary-x",
            "", "会话-1", "\u0000s", "../s", "main-" + "a".repeat(512)
        )
        repeat(300) { round ->
            var active = pool[rnd.nextInt(pool.size)]
            val drafts = HomeDrafts { active }
            val sessions = List(4) { pool[rnd.nextInt(pool.size)] }
            val editors = sessions.map { drafts.Editor(it) }
            val closed = BooleanArray(sessions.size)
            val transient = Array(sessions.size) { "" }
            val model = mutableMapOf<String, String>()

            repeat(24) { step ->
                val index = rnd.nextInt(sessions.size)
                val session = sessions[index]
                val editor = editors[index]
                val temp = session.isTemporarySession()
                when (rnd.nextInt(9)) {
                    0 -> active = pool[rnd.nextInt(pool.size)]
                    1 -> {
                        val text = randomText(rnd, 96)
                        val wasActive = active
                        drafts.edit(session, text)
                        if (!temp && session == wasActive) {
                            if (text.isEmpty()) model.remove(session) else model[session] = text
                        }
                    }
                    2 -> {
                        val text = randomText(rnd, 96)
                        val wasActive = active
                        editor.edit(text)
                        if (!closed[index] && session == wasActive) {
                            if (temp) transient[index] = text
                            else if (text.isEmpty()) model.remove(session) else model[session] = text
                        }
                    }
                    3 -> {
                        editor.close()
                        closed[index] = true
                        if (temp) transient[index] = ""
                    }
                    4 -> {
                        drafts.discard(session)
                        model.remove(session)
                    }
                    5 -> {
                        val currentText = if (temp) transient[index] else model[session].orEmpty()
                        val displayed = when (rnd.nextInt(5)) {
                            0 -> currentText.ifEmpty { randomText(rnd, 24) }
                            1 -> randomText(rnd, 24)
                            2 -> " "
                            3 -> currentText + " "
                            else -> currentText
                        }
                        val acceptResult = rnd.nextBoolean()
                        var called = false
                        var received: String? = null
                        val result = editor.submit(displayed) {
                            called = true
                            received = it
                            acceptResult
                        }
                        val eligible = !closed[index] && session == active &&
                            !displayed.isBlank() && currentText == displayed
                        assertEquals("editor submit gate round=$round step=$step", eligible, called)
                        if (called) assertEquals(displayed.trim(), received)
                        val expected = eligible && acceptResult
                        assertEquals(expected, result)
                        if (expected) {
                            if (temp) transient[index] = "" else model.remove(session)
                        }
                    }
                    6 -> {
                        val currentText = if (temp) "" else model[session].orEmpty()
                        val displayed = when (rnd.nextInt(5)) {
                            0 -> currentText.ifEmpty { randomText(rnd, 24) }
                            1 -> randomText(rnd, 24)
                            2 -> " "
                            3 -> currentText + " "
                            else -> currentText
                        }
                        val acceptResult = rnd.nextBoolean()
                        var called = false
                        var received: String? = null
                        val result = drafts.submit(session, displayed) {
                            called = true
                            received = it
                            acceptResult
                        }
                        val eligible = session == active && !temp && !displayed.isBlank() &&
                            model[session] == displayed
                        assertEquals("global submit gate round=$round step=$step", eligible, called)
                        if (called) assertEquals(displayed.trim(), received)
                        val expected = eligible && acceptResult
                        assertEquals(expected, result)
                        if (expected) model.remove(session)
                    }
                    7 -> {
                        // Snapshot/read-only round: just force an active switch.
                        active = pool[rnd.nextInt(pool.size)]
                    }
                    else -> {
                        assertEquals(if (temp) "" else model[session].orEmpty(), drafts[session])
                    }
                }

                sessions.forEachIndexed { i, s ->
                    if (s.isTemporarySession()) {
                        assertEquals("", drafts[s])
                        assertEquals(transient[i], editors[i].text)
                    } else {
                        val expected = model[s].orEmpty()
                        assertEquals(expected, drafts[s])
                        assertEquals(expected, editors[i].text)
                    }
                }
            }
        }
    }

    @Test
    fun chatLinePortraitOwnerAndAuthorFuzz() {
        val rnd = Random(0x4803)
        val tagKeys = listOf(
            "persona", "spirit", "companion", "ring", "visit", "offlineReply",
            "source", "retryPrompt", "error", "param", "feedback", "unknown"
        )
        val tagValues = listOf(
            "", " ", "SOLANO", "NATIVE", "WHALE", "REFOLO", "CORONA", "TIDE",
            "solano", "native", "whale", "refolo", "corona", "true", "false",
            "\u0000", "😀", "../x", "مرحبا", "a".repeat(2048)
        )
        repeat(500) { round ->
            val role = ChatRole.entries[rnd.nextInt(ChatRole.entries.size)]
            val kind = ChatLineKind.entries[rnd.nextInt(ChatLineKind.entries.size)]
            val tags = mutableMapOf<String, String>()
            repeat(rnd.nextInt(0, 7)) {
                tags[tagKeys[rnd.nextInt(tagKeys.size)]] =
                    if (rnd.nextInt(10) == 0) randomText(rnd, 32)
                    else tagValues[rnd.nextInt(tagValues.size)]
            }
            val line = ChatLine(
                id = "line-$round",
                role = role,
                text = randomText(rnd, 48),
                streaming = rnd.nextBoolean(),
                thinking = rnd.nextBoolean(),
                kind = kind,
                tags = tags
            )

            val isGuest = role == ChatRole.ASSISTANT && tags["visit"] == "refolo"
            val isReply = role == ChatRole.ASSISTANT && kind == ChatLineKind.TEXT && !isGuest
            val expectedOffline = isReply && tags["offlineReply"] == "true"
            val expectedOwner: HomePersona? = if (!isReply) {
                null
            } else if (tags["persona"] != null) {
                HomePersona.entries.firstOrNull { it.name == tags["persona"] }
            } else if (tags["spirit"] == WindSpirit.SOLANO.name) {
                HomePersona.SOLANO
            } else if (tags["companion"].isNullOrBlank()) {
                null
            } else if (tags["spirit"] == WindSpirit.REFOLO.name) {
                HomePersona.SOLANO
            } else if (Ring.entries.any { it.name == tags["ring"] }) {
                HomePersona.SOLANO
            } else {
                null
            }
            assertEquals("round=$round tags=$tags", expectedOwner, line.portraitOwner)
            assertEquals("round=$round tags=$tags", expectedOffline, line.isOfflineReply)
            if (!isReply) {
                assertNull(line.portraitOwner)
                assertFalse(line.isOfflineReply)
            }
            if (line.isOfflineReply) assertTrue(isReply)

            val expectedAuthor = when {
                isGuest -> "Refolo"
                tags.containsKey("companion") -> tags["companion"]!!.ifBlank { "伙伴" }
                else -> when (tags["spirit"]) {
                    WindSpirit.SOLANO.name -> "Solano"
                    WindSpirit.REFOLO.name -> "Refolo"
                    else -> Ring.entries.firstOrNull { it.name == tags["ring"] }?.displayName ?: "助手"
                }
            }
            assertEquals("round=$round tags=$tags", expectedAuthor, line.authorName)
            assertTrue(line.authorName.isNotEmpty())
        }

        val base = ChatLine(id = "det", role = ChatRole.ASSISTANT, text = "hi")
        assertNull(base.copy(role = ChatRole.USER).portraitOwner)
        assertNull(base.copy(kind = ChatLineKind.NOTICE).portraitOwner)
        assertNull(base.copy(tags = mapOf("visit" to "refolo")).portraitOwner)
        assertEquals(HomePersona.SOLANO, base.copy(tags = mapOf("persona" to "SOLANO")).portraitOwner)
        assertEquals(HomePersona.WHALE, base.copy(tags = mapOf("persona" to "WHALE")).portraitOwner)
        assertEquals(HomePersona.SOLANO, base.copy(tags = mapOf("spirit" to "SOLANO")).portraitOwner)
        assertEquals(
            HomePersona.SOLANO,
            base.copy(tags = mapOf("companion" to "阿星", "spirit" to "REFOLO")).portraitOwner
        )
        assertEquals(
            HomePersona.SOLANO,
            base.copy(tags = mapOf("companion" to "阿星", "ring" to "CORONA")).portraitOwner
        )
        assertNull(base.copy(tags = mapOf("companion" to "   ", "ring" to "CORONA")).portraitOwner)
        assertFalse(base.copy(tags = mapOf("offlineReply" to "TRUE")).isOfflineReply)
        assertTrue(base.copy(tags = mapOf("offlineReply" to "true")).isOfflineReply)
        assertNull(base.copy(tags = mapOf("visit" to "REFOLO")).portraitOwner)
        // Corrupt persona tag currently suppresses the legacy companion/spirit fallback.
        assertNull(
            base.copy(tags = mapOf("persona" to "solano", "companion" to "阿星", "spirit" to "REFOLO"))
                .portraitOwner
        )
    }

    @Test
    fun homeGreetingStripFuzz() {
        val rnd = Random(0x4804)
        val greeting = "我在这里。想聊什么，或者需要我帮你留意些什么，直接告诉我。"
        val texts = listOf(
            greeting,
            "夜色刚好，$greeting",
            "夜色刚好，夜色刚好，$greeting",
            " $greeting",
            "$greeting ",
            greeting + "\u0000",
            "夜色刚好，",
            "",
            "a".repeat(4096),
            "夜色刚好，$greeting\u0000"
        )
        repeat(400) { round ->
            val count = rnd.nextInt(0, 6)
            val lines = List(count) { index ->
                val text = if (index == 0 && rnd.nextInt(3) != 0) {
                    texts[rnd.nextInt(texts.size)]
                } else {
                    randomText(rnd, 64)
                }
                val role = if (index == 0 && rnd.nextBoolean()) {
                    ChatRole.ASSISTANT
                } else {
                    ChatRole.entries[rnd.nextInt(ChatRole.entries.size)]
                }
                val kind = if (index == 0 && rnd.nextBoolean()) {
                    ChatLineKind.TEXT
                } else {
                    ChatLineKind.entries[rnd.nextInt(ChatLineKind.entries.size)]
                }
                ChatLine(
                    id = "greet-$round-$index",
                    role = role,
                    text = text,
                    streaming = rnd.nextInt(5) == 0,
                    thinking = rnd.nextInt(5) == 0,
                    kind = kind,
                    tags = if (rnd.nextInt(4) == 0) mapOf("k" to randomText(rnd, 8)) else emptyMap()
                )
            }
            val first = lines.firstOrNull()
            val shouldStrip = first != null &&
                first.role == ChatRole.ASSISTANT &&
                first.kind == ChatLineKind.TEXT &&
                !first.streaming &&
                !first.thinking &&
                first.tags.isEmpty() &&
                first.text.removePrefix("夜色刚好，") == greeting
            val result = lines.withoutHomeGreeting()
            assertEquals(if (shouldStrip) lines.size - 1 else lines.size, result.size)
            if (shouldStrip) {
                assertEquals(lines.drop(1), result)
            } else {
                assertSame(lines, result)
            }
            assertTrue(result.size <= lines.size)
        }

        // Two persisted greetings: the helper removes only the leading one.
        val duplicate = listOf(
            ChatLine(id = "g1", role = ChatRole.ASSISTANT, text = greeting),
            ChatLine(id = "g2", role = ChatRole.ASSISTANT, text = greeting)
        )
        assertEquals(1, duplicate.withoutHomeGreeting().size)
        assertEquals(greeting, duplicate.withoutHomeGreeting().first().text)
    }

    @Test
    fun greetingLayoutExtremeFloatFuzz() {
        val rnd = Random(0x4805)
        val violations = mutableListOf<String>()
        var violationCount = 0

        fun checkHalo(height: Float, keyboard: Boolean, compact: Boolean) {
            val value = GreetingLayout.haloDp(height, keyboard, compact)
            val min = if (keyboard) 60f else if (compact) 72f else 112f
            val max = if (keyboard) 96f else if (compact) 142f else 182f
            if (!value.isFinite() || value < min || value > max) {
                violationCount++
                if (violations.size < 6) {
                    violations += "haloDp(height=$height, keyboard=$keyboard, compact=$compact)=$value not in [$min,$max]"
                }
            }
        }

        for (height in EXTREME_FLOATS) {
            for (keyboard in booleanArrayOf(false, true)) {
                for (compact in booleanArrayOf(false, true)) {
                    checkHalo(height, keyboard, compact)
                }
            }
        }

        repeat(300) { round ->
            val width = randomExtremeFloat(rnd)
            val height = randomExtremeFloat(rnd)
            val fontScale = randomExtremeFloat(rnd)
            val layout = GreetingLayout.forSpace(width, height, fontScale)
            assertNotNull(layout)
            val side = GreetingLayout.sideBySide(width, fontScale)
            if (width.isFinite() && fontScale.isFinite()) {
                val scale = fontScale.coerceAtLeast(1f)
                assertEquals("width=$width fontScale=$fontScale", width >= 100f + 160f * scale, side)
            } else if (width.isNaN() || fontScale.isNaN()) {
                assertFalse(side)
            }
            if (width.isFinite() && height.isFinite() && fontScale.isFinite()) {
                val scale = fontScale.coerceAtLeast(1f)
                val expected = when {
                    height < 106f + 100f * scale -> GreetingLayout.ACTIONS
                    height < 162f + 136f * scale -> GreetingLayout.COMPACT
                    width < 270f * scale || height < 280f + 150f * scale -> GreetingLayout.BALANCED
                    else -> GreetingLayout.EXPANDED
                }
                assertEquals("width=$width height=$height fontScale=$fontScale", expected, layout)
            }
            checkHalo(height, keyboard = rnd.nextBoolean(), compact = rnd.nextBoolean())
        }

        assertTrue(
            "haloDp produced $violationCount non-finite/out-of-range result(s): " +
                violations.joinToString("; "),
            violationCount == 0
        )
    }

    @Test
    fun dragProgressExtremeFloatFuzz() = runTest {
        val rnd = Random(0x4806)
        val reducedMotion = object : MotionDurationScale {
            override val scaleFactor: Float = 0f
        }
        val scope = CoroutineScope(coroutineContext + reducedMotion)
        val progress = DragProgress(scope)
        repeat(400) { round ->
            val position = randomExtremeFloat(rnd)
            progress.move(position)
            val expectedMove = if (position.isFinite()) position.coerceIn(0f, 1f) else 0f
            assertEquals(
                "round=$round position=$position",
                expectedMove.toDouble(),
                progress.value.toDouble(),
                0.0
            )
            assertTrue(progress.value.isFinite())
            assertTrue(progress.value >= 0f && progress.value <= 1f)

            if (rnd.nextInt(5) == 0) progress.grab()

            val target = if (rnd.nextInt(2) == 0) randomExtremeFloat(rnd) else rnd.nextDouble(-0.5, 1.5).toFloat()
            val velocity = randomExtremeFloat(rnd)
            progress.settle(target, velocity)
            testScheduler.advanceUntilIdle()
            val expectedGoal = if (target.isFinite()) target.coerceIn(0f, 1f) else 0f
            assertEquals(
                "round=$round target=$target velocity=$velocity",
                expectedGoal.toDouble(),
                progress.value.toDouble(),
                0.0001
            )
            assertTrue(progress.value.isFinite())
            assertTrue(progress.value >= 0f && progress.value <= 1f)
        }

        val rapid = DragProgress(scope)
        rapid.move(0.2f)
        rapid.settle(1f, 1e9f)
        rapid.settle(Float.NaN, Float.POSITIVE_INFINITY)
        testScheduler.advanceUntilIdle()
        assertEquals(0.0, rapid.value.toDouble(), 0.0)

        val grabbed = DragProgress(scope)
        grabbed.move(0.3f)
        grabbed.settle(1f, 0f)
        grabbed.grab()
        testScheduler.advanceUntilIdle()
        assertEquals(0.3, grabbed.value.toDouble(), 0.0001)
    }

    @Test
    fun homeAttachmentMetadataAndEmptyPagesAudit() {
        val rnd = Random(0x4807)
        repeat(300) { round ->
            val document = randomText(rnd, 400)
            val truncated = rnd.nextBoolean()
            val meta = if (truncated) {
                ProjectDocument.PreviewMeta.truncated(128 * 1024, 4096, document.length)
            } else {
                ProjectDocument.PreviewMeta.ready(document.length, document.length)
            }
            val attachment = HomeAttachment(document = document, meta = meta)
            val expectedTitle = buildString {
                append("文档 · ").append(document.length).append(" 字")
                if (truncated) append(" · 已截断")
            }
            assertEquals("round=$round", expectedTitle, attachment.title)
            assertEquals(truncated, attachment.truncated)
            assertEquals(meta.hint, attachment.hint)
            assertNull(attachment.destination)
            attachment.release()
        }

        val emptyDocument = HomeAttachment(document = "")
        assertEquals("文档 · 0 字", emptyDocument.title)
        assertFalse(emptyDocument.truncated)
        assertNull(emptyDocument.hint)
        assertNull(emptyDocument.destination)
        emptyDocument.release()
        emptyDocument.release()

        val defaultAttachment = HomeAttachment()
        assertNull(defaultAttachment.destination)
        assertNull(defaultAttachment.hint)
        assertFalse(defaultAttachment.truncated)
        defaultAttachment.release()
        val failure = runCatching { defaultAttachment.title }.exceptionOrNull()
        assertNull(
            "HomeAttachment().title must not throw; actual=" +
                "${failure?.javaClass?.name}: ${failure?.message}",
            failure
        )
    }

    @Test
    fun staticAuditMarker() {
        // Android/Compose-bound fragments (ViewModel extensions, composables, content resolvers,
        // drag animations) were statically audited; only Android-free contract tables are checked here.
        assertEquals(listOf("HOME", "NIM", "TOOLS"), MainTab.entries.map { it.name })
        assertEquals("主页", MainTab.HOME.title)
        assertEquals(
            listOf(
                "SPLASH", "ONBOARDING", "HOME", "LETTERS", "INFO_CENTER", "BRIEF",
                "MAIL", "NOTEBOOK", "GALLERY", "SETTINGS", "THEME_GALLERY"
            ),
            ShellPhase.entries.map { it.name }
        )
        assertEquals(
            setOf("TOOLS", "DEVICE", "HOME", "MARKET", "SAVED", "STUDIO"),
            HomePanel.entries.map { it.name }.toSet()
        )
        assertEquals(
            listOf("START", "DIGEST", "REMINDER", "HOME"),
            WelcomeAction.entries.map { it.name }
        )
    }
}
