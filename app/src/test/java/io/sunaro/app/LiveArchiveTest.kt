// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.brain.*
import io.sunaro.app.core.session.*
import io.sunaro.app.core.store.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import java.util.UUID
import javax.crypto.KeyGenerator

class LiveArchiveTest {
    @get:Rule val temp = TemporaryFolder()
    private val key = KeyGenerator.getInstance("AES").generateKey()
    private val cipher = HistoryCipher { key }
    private val scope = CoroutineScope(SupervisorJob())
    private val session = UUID.randomUUID().toString()
    private val other = UUID.randomUUID().toString()
    private var free = Long.MAX_VALUE
    private var enabled = true
    private fun archive() = LiveArchive(temp.root.resolve("media"), cipher, scope, { free }) { enabled }
    @After fun close() { scope.cancel() }

    @Test fun legacyJsonMigratesAndAuthenticationFailureDoesNotClobberExistingData() {
        val legacy = JsonStore(temp.root)
        val old = SessionRepository(legacy)
        val id = old.createSession(SessionScope.MAIN).id
        val transcript = listOf(ChatLine(role = ChatRole.USER, text = "fixture-text-371"))
        old.saveLines(id, SessionScope.MAIN, transcript)
        val file = legacy.fileFor("session_$id")
        assertTrue(file.readText().contains("fixture-text-371"))
        val reader = SessionRepository(JsonStore(temp.root, cipher))
        assertEquals(transcript, reader.loadLines(id))
        val good = file.readBytes()
        assertFalse(file.readText().contains("fixture-text-371"))
        assertFalse(legacy.fileFor("sessions_index").readText().contains("fixture-text-371"))
        assertFalse(cipher.seal("one", good).contentEquals(cipher.seal("one", good)))
        assertTrue(runCatching { cipher.open("wrong", good) }.isFailure)
        val damaged = good.copyOf().apply { this[lastIndex] = (last() + 1).toByte() }
        file.writeBytes(damaged)
        val store = JsonStore(temp.root, cipher)
        val restart = SessionRepository(store)
        assertTrue(restart.loadLines(id).isEmpty())
        assertTrue(store.historyProblem.value)
        assertFalse(restart.saveLines(id, SessionScope.MAIN, emptyList()))
        assertArrayEquals(damaged, file.readBytes())
        file.writeBytes(good)
        assertEquals(transcript, restart.loadLines(id))
    }

    @Test fun conversationPagesRetainOlderTextAcrossRestartsSearchAndDeletion() {
        val initial = SessionRepository(JsonStore(temp.root, cipher))
        val id = initial.createSession(SessionScope.MAIN).id
        val lines = List(322) { ChatLine(role = ChatRole.USER, text = "fixture-$it-end") }
        assertTrue(initial.saveLines(id, SessionScope.MAIN, lines))
        val reopened = SessionRepository(JsonStore(temp.root, cipher))
        val recent = reopened.loadLines(id, recentOnly = true)
        assertEquals(lines.takeLast(82), recent)
        assertEquals(lines, reopened.loadLines(id))
        val next = ChatLine(role = ChatRole.USER, text = "new")
        assertTrue(reopened.saveLines(id, SessionScope.MAIN, recent + next))
        assertEquals(lines + next, reopened.loadLines(id))
        assertEquals(323, reopened.getMeta(id)?.messageCount)
        assertEquals(id, reopened.search(SessionScope.MAIN, "fixture-44-end").single().id)
        assertEquals(6, reopened.recentSnippetsAcrossScopes().size)
        reopened.deleteSession(id)
        assertFalse(reopened.saveLines(id, SessionScope.MAIN, lines))
        assertFalse(temp.root.listFiles()!!.any { id in it.name })
    }

    @Test fun mediaStaysEncryptedAndDetachedFromTranscriptAndDeletionRevokesPendingWork() = runBlocking {
        val vault = archive()
        assertNull(vault.recording("temporary-$session"))
        assertNull(vault.recording("../relative"))
        enabled = false
        assertNull(vault.recording(session))
        enabled = true
        val writer = checkNotNull(vault.recording(session))
        val picture = ImageAttachment(base64Data = "eHl6")
        writer.frame(picture, "fixture-question")("fixture-answer")
        val sound = "fixture-audio".toByteArray()
        writer.sound(sound, "wav", true)
        sound.fill(0)
        withTimeout(5000) { vault.version.first { it >= 3 } }
        val restarted = archive()
        val index = restarted.index(session)
        assertEquals(2, index.records.size)
        assertTrue(index.bytes > 0 && index.allBytes == index.bytes)
        val items = index.records.map { checkNotNull(restarted.read(it)) }
        val image = items.single { it.kind == LiveMediaKind.FRAME }
        assertEquals(picture, image.asFrame())
        assertEquals("fixture-question", image.question)
        assertEquals("fixture-answer", image.caption)
        assertEquals("fixture-audio", items.single { it.kind == LiveMediaKind.INPUT }.bytes.decodeToString())
        assertTrue(temp.root.walkTopDown().filter { it.isFile }.none { it.readText().contains("fixture-") })
        assertTrue(restarted.index(other).records.isEmpty())
        assertTrue(vault.clear(session))
        assertNull(vault.read(index.records.first()))
        assertNull(vault.problem.value)
        writer.frame(picture, "late")("must not restore")
        checkNotNull(vault.recording(other)).frame(picture, null)
        withTimeout(5000) { vault.version.first { it >= 5 } }
        assertTrue(vault.index(session).records.isEmpty())
        assertEquals(1, vault.index(other).records.size)
        assertTrue(vault.clear())
        assertEquals(0L, vault.index(other).allBytes)
    }

    @Test fun refusalAndLowSpaceKeepPreviousRecordIntact() = runBlocking {
        val vault = archive()
        val writer = checkNotNull(vault.recording(session))
        writer.sound(byteArrayOf(4), "wav", false)
        withTimeout(5000) { vault.version.first { it == 1L } }
        free = 1
        writer.sound(byteArrayOf(9), "wav", true)
        withTimeout(5000) { vault.problem.first { it == ArchiveProblem.LOW_SPACE } }
        val ref = vault.index(session).records.single()
        assertArrayEquals(byteArrayOf(4), vault.read(ref)?.bytes)
        assertFalse(vault.clear("../"))
        assertNull(vault.read(ref.copy(key = "../")))
        val file = temp.root.resolve("media/$session/${ref.key}")
        val target = temp.root.resolve("media/$other/${ref.key}")
        checkNotNull(target.parentFile).mkdirs()
        file.copyTo(target)
        assertNull(vault.read(ref.copy(session = other)))
        assertEquals(ArchiveProblem.READ, vault.problem.value)
        assertTrue(file.exists())
    }
}
