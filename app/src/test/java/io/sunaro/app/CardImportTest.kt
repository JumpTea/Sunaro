// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.brain

import io.sunaro.app.core.store.HistoryCipher
import io.sunaro.app.core.store.JsonStore
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.Base64
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import javax.crypto.KeyGenerator
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CardImportTest {
    @get:Rule val files = TemporaryFolder()
    private val flat = """{"name":"小溪","personality":"温和","description":"{{char}}喜欢散步","first_mes":"{{user}}好"}"""
    private val v3 = """{"spec":"chara_card_v3","data":{"name":"远山","description":"简洁","scenario":"一起散步",
      "system_prompt":"no-system","creator_notes":"no-notes","id":"remote","memory":"no-memory",
      "extensions":{"tools":["no-tools"]},"post_history_instructions":"no-injection"}}"""

    private fun png(vararg records: Pair<String, String>): ByteArray {
        val bytes = ByteArrayOutputStream()
        val out = DataOutputStream(bytes)
        out.write(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10))
        fun chunk(name: String, payload: ByteArray) {
            val content = name.toByteArray() + payload
            out.writeInt(payload.size)
            out.write(content)
            out.writeInt(CRC32().apply { update(content) }.value.toInt())
        }
        chunk("IHDR", byteArrayOf(0, 0, 0, 1, 0, 0, 0, 1, 8, 0, 0, 0, 0))
        for ((name, body) in records) {
            chunk("tEXt", (name + "\u0000" + Base64.getEncoder().encodeToString(body.toByteArray())).toByteArray())
        }
        val pixels = ByteArrayOutputStream()
        DeflaterOutputStream(pixels).use { it.write(byteArrayOf(0, 0)) }
        chunk("IDAT", pixels.toByteArray())
        chunk("IEND", byteArrayOf())
        return bytes.toByteArray()
    }

    @Test fun onlyWhitelistedContentSurvivesFlatV2AndV3() {
        val expected = CardDraft("小溪", "小溪喜欢散步\n温和", "你好")
        assertEquals(expected, CardImport.parse(("\uFEFF" + flat).toByteArray()))
        assertEquals(expected, CardImport.parse("""{"spec":"chara_card_v2","data":$flat}""".toByteArray()))
        val imported = CardImport.parse(v3.toByteArray())
        assertEquals(CardDraft("远山", "简洁\n一起散步"), imported)
        assertEquals(expected, CardImport.parse(png("chara" to flat)))
        assertEquals(imported, CardImport.parse(png("chara" to flat, "ccv3" to v3)))
        assertEquals(imported, CardImport.parse(png("ccv3" to v3, "chara" to flat)))
    }

    @Test fun damagedAndTruncatedPngAreRejectedEvenAfterValidMetadata() {
        val ok = png("chara" to flat)
        val broken = ok.copyOf().also { it[46] = (it[46].toInt() xor 1).toByte() }
        listOf(ok.copyOf(7), ok.copyOf(15), ok.copyOf(ok.size - 12), ok.copyOf(ok.size - 1),
            ok + 1.toByte(), broken, png("invalid" to v3), png()).forEach {
            assertTrue(runCatching { CardImport.parse(it) }.isFailure)
        }
    }

    @Test fun rejectsMalformedOversizedAndImpersonatingCards() {
        val invalid = listOf("", "{}", """{"name":"x"}""", """{"name":false,"description":"ok"}""",
            "[".repeat(10000), " ".repeat(512 * 1024) + flat, flat.replace("温和", "长".repeat(8001)),
            flat.replace("小溪", "山".repeat(32)).replace("温和", "{{char}}".repeat(1000)))
        invalid.forEach { assertTrue(runCatching { CardImport.parse(it.toByteArray()) }.isFailure) }
        for (name in listOf("ｎｉｍ", "大肥鱼", "默认 ＡＩ", "ＡＩ", "\u2800", "\u200b", "\u202Eabc", "a\nb", "\uD800")) {
            assertTrue(runCatching { CardImport.validate(CardDraft(name, "safe")) }.isFailure)
        }
        assertTrue(runCatching { CardImport.parse(byteArrayOf(0xC3.toByte(), 40)) }.isFailure)
        assertTrue(runCatching { CardImport.read(ByteArray(CardImport.MAX_BYTES + 1).inputStream()) }.isFailure)
    }

    @Test fun localEncryptedLibraryIsBoundedAndRejectsStaleEdits() {
        val key = KeyGenerator.getInstance("AES").generateKey()
        val store = JsonStore(files.root, HistoryCipher { key })
        val cards = CharacterCards(store)
        val item = requireNotNull(cards.add(CardDraft("Alpha", "persona-one")))
        assertNull(cards.add(CardDraft("Ａlpha", "other")))
        assertTrue(cards.change(item, "private-note", "thumbnail"))
        assertFalse(cards.change(item, "stale-note"))
        assertFalse(cards.remove(item) { true })
        val updated = requireNotNull(CharacterCards(store).find(item.id))
        assertEquals("private-note", updated.note)
        assertEquals("thumbnail", updated.thumbnail)
        assertFalse(store.fileFor("character_cards").readText().contains("private-note"))
        assertFalse(cards.change(updated, "x".repeat(WhaleMemory.LIMIT + 1)))
        assertFalse(cards.remove(updated) { false })
        assertEquals(updated, cards.find(item.id))
        repeat(31) { assertNotNull(cards.add(CardDraft("B$it", "test"))) }
        assertNull(cards.add(CardDraft("overflow", "test")))
        assertTrue(cards.remove(updated) { true })
        assertNull(CharacterCards(store).find(item.id))
        assertNotEquals(item.id, cards.add(CardDraft("Alpha", "new"))?.id)
    }
}
