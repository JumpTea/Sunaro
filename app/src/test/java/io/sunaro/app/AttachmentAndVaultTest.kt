// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.CoreSettingsRepository
import io.sunaro.app.core.AccessOptions
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.evolution.MemoryStore
import io.sunaro.app.core.session.SessionTitleGenerator
import io.sunaro.app.core.brain.*
import io.sunaro.app.core.letters.*
import io.sunaro.app.core.privacy.OutboundPrivacyGateway
import io.sunaro.app.core.session.SessionRepository
import io.sunaro.app.core.store.HistoryCipher
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.core.vault.*
import io.sunaro.app.ui.shell.HomeDrafts
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.DeflaterOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.crypto.KeyGenerator
import kotlin.random.Random
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AttachmentAndVaultTest {
    @get:Rule val temp = TemporaryFolder()
    private val key = KeyGenerator.getInstance("AES").generateKey()
    private fun store() = JsonStore(temp.root, HistoryCipher { key })
    private fun text(value: String, title: String = "record.txt") = LocalDocumentParser.read(title, value.byteInputStream())
    private fun image() = LocalAttachment("local.jpg", "image/jpeg", byteArrayOf(-1, -40, -1, -39), dimensions = "2 × 2")
    private fun slot(photo: Boolean) = AttachmentSlot("name", photo,
        read = { ReviewedAttachment(if (photo) image() else text("body")) })
    private val config = BrainConfig("https://fixture.invalid", "test")
    private val target = requireNotNull(LetterTarget.api(config))
    private val vision = requireNotNull(VisionTarget.from(config))

    @Test fun attachmentBylineFollowsVisionOrDocumentRouteAndUserTextStaysClean() = runBlocking {
        withTimeout(10_000) {
            val store = store()
            val sessions = SessionRepository(store)
            val account = Model(VisionTarget.account(Any()))
            var accountVision = true
            val router = BrainRouter(Model(vision), MimicBrain(), account) { accountVision }
            val chat = ConversationEngine(router, SignalBus(), MemoryStore(store) { AccessOptions() },
                sessions, SessionTitleGenerator(router, sessions), this, identity = { signedIn, visual ->
                    if (signedIn) ModelIdentity(ModelBrand.DEEPSEEK)
                    else ModelIdentity(customName = if (visual) "Lens" else "Text")
                })
            val id = chat.activeSessionId.value
            for ((photo, expected) in listOf(true to "DeepSeek", true to "Lens", false to "DeepSeek")) {
                val file = if (photo) image() else text("private excerpt")
                val batch = AttachmentBatch(listOf(ReviewedAttachment(file)), target, router.visionTarget().takeIf { photo })
                assertTrue(chat.sendAttachment(id, HomePersona.DEFAULT, "Question", {}, batch) { "Done" })
                chat.busy.first { !it }
                val user = chat.lines.value.takeLast(2).first()
                assertEquals("Question", user.text)
                assertEquals(file.title, SentAttachment.from(user.tags["attachments"]).single().title)
                assertFalse(user.tags.toString().contains("private excerpt"))
                assertEquals(expected, chat.lines.value.last().authorName)
                assertNull(chat.lines.value.last().tags["attachments"])
                accountVision = false
            }
        }
    }

    @Test fun privateThumbnailsAreEncryptedBoundedAndClearedWithTheirOwners() {
        val store = store()
        val cache = store.thumbnails
        val data = ByteArray(480) { it.toByte() }
        val sessions = SessionRepository(store)
        val id = sessions.createSession(io.sunaro.app.core.session.SessionScope.MAIN).id
        val item = SentAttachment(id + "_" + java.util.UUID.randomUUID(), "a.jpg", true, data.size, "digest")
        cache.save(item, data)
        val file = temp.root.resolve("chat_thumbs").listFiles()!!.single()
        assertFalse(file.readBytes().contentEquals(data))
        assertArrayEquals(data, store().thumbnails.read(item))
        assertNull(cache.read(item.copy(id = "../escape")))
        val temporary = item.copy(id = "temporary-example_0", temporary = true)
        repeat(40) { cache.save(temporary.copy(id = "temporary-example_$it"), data) }
        assertNull(cache.read(temporary))
        val newest = temporary.copy(id = "temporary-example_39")
        assertArrayEquals(data, cache.read(newest))
        assertNull(store().thumbnails.read(newest))
        assertEquals(1, file.parentFile!!.listFiles()!!.size)
        cache.clear("temporary-example")
        assertNull(cache.read(newest))
        sessions.deleteSession(id)
        assertFalse(file.exists())
        assertTrue(SentAttachment.from("bad json").isEmpty())
        assertTrue(SentAttachment.from(null).isEmpty())
    }

    @Test fun mixedLimitsRemoveAndRetryIgnoreStaleCompletions() {
        var queue = AttachmentQueue()
        repeat(9) { queue = checkNotNull(queue.add(slot(it % 3 != 0))) }
        assertEquals(6, queue.images)
        assertNull(queue.add(slot(false)))
        assertNull(queue.add(slot(true)))
        for (entry in queue.slots.drop(1)) queue = queue.replace(entry, entry.finish(entry.read(), null))
        val pending = queue.slots.first()
        assertTrue(queue.loading)
        val failed = pending.finish(null, IOException())
        queue = queue.replace(pending, failed)
        assertFalse(queue.loading || queue.canSend)
        val retry = failed.retry()
        queue = queue.replace(failed, retry)
        assertTrue(queue.loading)
        assertSame(queue, queue.replace(pending, failed))
        queue = queue.replace(retry, retry.finish(retry.read(), null))
        assertTrue(queue.canSend)
        val smaller = queue.remove(queue.slots.first())
        assertNotNull(smaller.add(slot(false)))
        assertNull(smaller.add(slot(true)))
        assertFalse(AttachmentQueue().canSend)
    }

    @Test fun strictUtf8TextAndSourceCodeBoundaries() {
        val value = "Header,body\n🍊,摘要\n"
        for (ext in listOf("TXT", "md", "json", "csv", "log", "xml", "yaml", "kt", "java", "py", "js", "ts", "html", "css")) {
            val doc = text("\uFEFF$value", "a.$ext")
            assertEquals(value, doc.excerpt)
            assertEquals(3 + value.toByteArray().size, doc.size)
            assertFalse(doc.truncated)
        }
        assertThrows(Exception::class.java) { text("raw", "../bad.txt") }
        assertThrows(ProjectDocument.Unsupported::class.java) { text("script", "test.exe") }
        assertThrows(ProjectDocument.Unsupported::class.java) { text("bad\u0000") }
        assertThrows(ProjectDocument.Empty::class.java) { text(" \n") }
        assertThrows(java.nio.charset.CharacterCodingException::class.java) {
            LocalDocumentParser.parse("b.txt", byteArrayOf(-1))
        }
        assertThrows(ProjectDocument.InputTooLarge::class.java) { text("a".repeat(LocalDocumentParser.TEXT_BYTES + 1)) }
        val big = text("a".repeat(LocalDocumentParser.EXCERPT_CHARS - 1) + "🍊extra")
        assertTrue(big.truncated)
        assertFalse(big.excerpt.last().isHighSurrogate())
        val boundary = text("a".repeat(LocalDocumentParser.EXCERPT_CHARS - 8) + " 4111 1111 1111 1111")
        assertFalse("4111" in boundary.excerpt)
    }

    private fun docx(xml: String, extra: Int = 0): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("word/document.xml"))
            zip.write(xml.toByteArray())
            zip.closeEntry()
            if (extra > 0) {
                zip.putNextEntry(ZipEntry("media/ignored"))
                zip.write(ByteArray(extra))
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    @Test fun wordExtractsOnlyMainContentAndRejectsBombsAndEntities() {
        val xml = """<w:document xmlns:w="urn:word"><w:p><w:t>Body &amp; notes</w:t></w:p></w:document>"""
        assertEquals("Body & notes", LocalDocumentParser.parse("x.docx", docx(xml)).excerpt)
        assertThrows(ProjectDocument.ArchiveTooLarge::class.java) {
            LocalDocumentParser.parse("x.docx", docx(xml, OfficeText.MAX_ENTRY_BYTES + 1))
        }
        assertThrows(ProjectDocument.ArchiveTooLarge::class.java) {
            LocalDocumentParser.parse("x.docx", docx("x".repeat(OfficeText.MAX_ENTRY_BYTES + 1)))
        }
        assertThrows(ProjectDocument.Unsupported::class.java) {
            LocalDocumentParser.parse("x.docx", docx("<!DOCTYPE x [<!ENTITY demo 'no'>]>$xml"))
        }
        assertThrows(Exception::class.java) { LocalDocumentParser.parse("x.docx", byteArrayOf(1, 2)) }
    }

    private fun pdf(body: String, compressed: Boolean): ByteArray {
        val data = if (!compressed) body.toByteArray() else ByteArrayOutputStream().also { out ->
            DeflaterOutputStream(out).use { it.write(body.toByteArray()) }
        }.toByteArray()
        val filter = if (compressed) "/Filter /FlateDecode" else ""
        return ("%PDF-1.5\n1 0 obj\n<< /Type /Page /Contents 2 0 R >>\nendobj\n" +
            "2 0 obj\n<< /Length ${data.size} $filter >>\nstream\n").toByteArray() +
            data + "\nendstream\nendobj\n%%EOF".toByteArray()
    }

    @Test fun portablePdfCountsPagesAndNeverTreatsBinaryAsText() {
        for (deflate in listOf(true, false)) {
            val doc = LocalDocumentParser.parse("x.pdf", pdf("BT (Hello) Tj [(Doc) 5 (ument)] TJ ET", deflate))
            assertEquals("Hello\nDocument", doc.excerpt)
            assertEquals(1, doc.pages)
        }
        val scan = LocalDocumentParser.parse("scan.pdf", pdf("q /Im0 Do Q", false))
        assertTrue(scan.scanned)
        assertThrows(IllegalArgumentException::class.java) { AttachmentBatch(listOf(ReviewedAttachment(scan)), target, null) }
        assertThrows(Exception::class.java) { LocalDocumentParser.parse("bad.pdf", "garbage".toByteArray()) }
    }

    private class Model(private val vision: VisionTarget) : BrainProvider, MailDelivery {
        val calls = mutableListOf<BrainRequest>()
        override val mode = BrainMode.CLOUD
        override fun isReady() = true
        override fun visionTarget() = vision
        override fun stream(request: BrainRequest) = flow {
            calls += request
            emit(BrainChunk.Token("Reviewed"))
            emit(BrainChunk.Done)
        }
        override fun schedule(time: Long) = Unit
        override fun dismiss() = Unit
        override fun notifyUser() = Unit
    }

    @Test fun oneMixedRequestRedactsAllExcerptsAndExcludesNames() = runBlocking {
        val model = Model(vision)
        val router = BrainRouter(model, MimicBrain())
        val token = "sk-" + "a".repeat(30)
        val json = "{" + listOf("\"api" + "_key\":\"test_credential_123\"", "\"o" + "tp\":\"482910\"", "\"pass" + "word\":\"badvalue\"").joinToString(", ") + "}"
        val secrets = listOf(token, "test_credential_123", "482910", "badvalue", "4111 1111", "718293")
        val docs = listOf(text(json, "sensitive.json"), text("credit 4111 1111 1111 1111", "card.csv"),
            text("safe text $token 验证码 718293", "notes.md"))
        val items = (docs + List(6) { image() }).map { ReviewedAttachment(it) }
        assertTrue("482910" !in OutboundPrivacyGateway.redactText(json))
        var saved = 0
        val batch = AttachmentBatch(items, null, vision, remember = { saved += it.size })
        assertEquals("Reviewed", batch.analyze(router, "Read") { true })
        val request = model.calls.single()
        val turn = request.turns.last()
        assertTrue(request.validVisionTurn())
        assertEquals(6, turn.images.size)
        assertEquals(9, saved)
        assertTrue("safe text" in turn.content && "Read" in turn.content)
        assertTrue((secrets + docs.map { it.title }).none { it in turn.content })
        assertFalse(request.copy(turns = listOf(turn.copy(images = turn.images + turn.images.first()))).validVisionTurn())
        assertThrows(IllegalArgumentException::class.java) { AttachmentBatch(items + items.last(), null, vision) }
        assertThrows(IllegalArgumentException::class.java) { AttachmentBatch(items + items.first(), null, vision) }
        assertTrue(runCatching { batch.analyze(router, "skip") { false } }.isFailure)
        assertEquals(1, model.calls.size)
    }

    @Test fun nimUsesTheReviewedModelAndDoesNotPersistTheExcerptInLetters() = runBlocking {
        withTimeout(10_000L) {
            val store = store()
            val settings = CoreSettingsRepository(store)
            val grant = LetterAccess().allowModel(target.id, 1)
            check(settings.update { it.copy(brain = config) })
            check(settings.update { it.copy(letters = grant) })
            val model = Model(vision)
            val service = LetterBox(model, { "" }, { arrayOf("Nim") }, settings, store, BrainRouter(model, MimicBrain()),
                SessionRepository(store), this)
            val dest = requireNotNull(ProjectRecipient.from(grant, service.target()))
            val vault = LocalVaultRepository(store)
            val docs = listOf(ReviewedAttachment(text("local sample otp: 675431")), ReviewedAttachment(image()))
            val batch = AttachmentBatch(docs, target, vision, remember = { vault.save(it, false) })
            assertTrue(service.continueChat("Check", dest, attachments = batch))
            service.busy.first { !it }
            val turn = model.calls.single().turns.last()
            assertTrue(turn.images.size == 1 && "675431" !in turn.content && "local sample" in turn.content)
            assertEquals(2, vault.list().size)
            assertEquals(listOf("Check", "Reviewed"), service.state.value.messages.map { it.text })
            val delivered = service.state.value.messages
            assertTrue(delivered.all { it.chatOnly })
            assertEquals(listOf(false, true), delivered.first().attachments.map { it.image })
            assertTrue(delivered.last().attachments.isEmpty())
            val restored = requireNotNull(store.read("letters", Mailbox.serializer()))
            assertEquals(delivered.first().attachments, restored.messages.first().attachments)
            assertTrue(delivered.first().attachments.none { it.id in turn.content || it.title in turn.content })
            assertTrue(service.state.value.tasks.isEmpty())
            service.pause(true).join()
            assertFalse(service.continueChat("More", dest, attachments = batch))
            assertEquals(1, model.calls.size)
        }
    }

    @Test fun referenceSurvivesToolsPageDisposalOnlyForItsIntendedChat() {
        var active = "first"
        val drafts = HomeDrafts { active }
        val vault = LocalVaultRepository(store())
        vault.save(listOf(text("review")), false)
        val row = vault.list().single()
        assertTrue(drafts.reference(active, HomePersona.DEFAULT, row))
        assertEquals(row, drafts.takeReference(active, HomePersona.DEFAULT))
        assertNull(drafts.takeReference(active, HomePersona.DEFAULT))
        assertTrue(drafts.reference(active, HomePersona.DEFAULT, row))
        assertNull(drafts.takeReference(active, HomePersona.WHALE))
        assertTrue(drafts.reference(active, HomePersona.DEFAULT, row))
        active = "temporary-new"
        assertNull(drafts.takeReference(active, HomePersona.DEFAULT))
        assertFalse(drafts.reference("first", HomePersona.DEFAULT, row))
        assertFalse(drafts.reference(active, HomePersona.NATIVE, row))
    }

    @Test fun boundedExpansionAndRedactionBeforeAnyProvider() {
        val quoted = text("""{"secret":"two word secret", "password":"another phrase"}""", "doc.json")
        assertFalse("two word" in quoted.excerpt || "another phrase" in quoted.excerpt)
        val fullWidth = text("４１１１ １１１１ １１１１ １１１１")
        assertFalse("４１１１" in fullWidth.excerpt || "4111" in fullWidth.excerpt)
        assertThrows(ProjectDocument.InputTooLarge::class.java) {
            LocalDocumentParser.parse("large.pdf", pdf("a".repeat(4 * 1024 * 1024 + 1), true))
        }
        val vault = LocalVaultRepository(store())
        assertThrows(LocalVaultRepository.Full::class.java) {
            vault.save(List(LocalVaultRepository.MAX_FILES + 1) { text("sample $it") }, false)
        }
        assertTrue(vault.list().isEmpty())
    }

    @Test fun vaultDeduplicatesEncryptsSearchesAndDeletes() {
        val store = store()
        var now = 1L
        val vault = LocalVaultRepository(store) { now++ }
        val doc = text("pineapple notes", "secret-title.md")
        vault.save(listOf(doc, doc), true)
        assertTrue(temp.root.list().orEmpty().isEmpty())
        vault.save(listOf(doc, doc), false)
        val only = vault.list().single()
        vault.toggleFavorite(only.id)
        vault.save(listOf(doc, image()), false)
        val reopened = LocalVaultRepository(store())
        assertEquals(2, reopened.list().size)
        assertTrue(reopened.search("PINEAPPLE").single().favorite)
        assertEquals(only.id, reopened.search("TITLE", VaultFilter.FAVORITES).single().id)
        assertEquals(only.id, reopened.search("", VaultFilter.RECOMMENDED).first().id)
        assertEquals(2L, reopened.search("text/markdown").single().timestamp)
        val snapshot = reopened.list()
        reopened.save(listOf(doc), true)
        assertEquals(snapshot, reopened.list())
        assertArrayEquals(doc.bytes, reopened.reuse(only.id).bytes)
        assertTrue(reopened.reuse(snapshot.single { it.image }.id).image)
        val files = temp.root.walkTopDown().filter { it.isFile }.toList()
        assertEquals(3, files.size)
        for (file in files) {
            assertFalse(doc.digest in file.name || doc.title in file.name)
            val raw = file.readText()
            assertFalse(doc.excerpt in raw || doc.title in raw || doc.digest in raw)
        }
        val copy = files.single { it.name == only.id }
        reopened.delete(only.id)
        assertFalse(copy.exists())
        assertTrue(vault.search("notes").isEmpty())
        assertThrows(Exception::class.java) { vault.reuse(only.id) }
    }

    @Test fun corruptOrUnencryptedIndexIsNeverResetOrSilentlyOverwritten() {
        val store = store()
        val vault = LocalVaultRepository(store)
        val doc = text("sentinel")
        assertThrows(Exception::class.java) { LocalVaultRepository(JsonStore(temp.root)).save(listOf(doc), false) }
        val index = store.fileFor(LocalVaultRepository.INDEX)
        index.writeText("""{"version":1,"entries":[]}""")
        val bad = index.readBytes()
        assertThrows(Exception::class.java) { vault.list() }
        assertThrows(Exception::class.java) { vault.save(listOf(doc), false) }
        assertArrayEquals(bad, index.readBytes())
    }

    @Test fun corruptedCopyCannotBeReusedDeletedOrReplaced() {
        val vault = LocalVaultRepository(store())
        val doc = text("hello")
        vault.save(listOf(doc), false)
        val entry = vault.list().single()
        val copy = temp.root.walkTopDown().single { it.name == entry.id }
        val bytes = copy.readBytes()
        bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
        copy.writeBytes(bytes)
        assertThrows(Exception::class.java) { vault.reuse(entry.id) }
        assertThrows(Exception::class.java) { vault.delete(entry.id) }
        assertThrows(Exception::class.java) { vault.save(listOf(doc), false) }
        assertArrayEquals(bytes, copy.readBytes())
    }

    @Test fun randomTraySequencesNeverExceedIndependentCaps() {
        val rng = Random(6351)
        var queue = AttachmentQueue()
        repeat(5000) {
            val selected = queue.slots.randomOrNull(rng)
            if (selected == null || rng.nextBoolean()) queue = queue.add(slot(rng.nextBoolean())) ?: queue
            else if (rng.nextBoolean()) queue = queue.remove(selected)
            else if (selected.loading) queue = queue.replace(selected, selected.finish(null, IOException()))
            else if (selected.failure != null) queue = queue.replace(selected, selected.retry())
            assertTrue(queue.images in 0..6 && queue.slots.size - queue.images in 0..3)
        }
    }
}
