// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.brain

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class NativeBookTest {
    private fun profile(id: String) = NativeProfile(id, id, BrainConfig("https://example.org/v1", id), memory = "note$id")
    private val book = NativeBook().add(profile("A")).append("A", "privateA", "answerA").add(profile("B")).add(profile("C"))

    @Test fun isolatedByDefaultAndSharedOnlyForNotes() {
        val b = book.select("B").selected!!
        assertFalse(b.request("hi").turns.any { "noteA" in it.content || "privateA" in it.content })
        val joined = book.transfer("A", "B", MemoryAction.SHARE).transfer("B", "C", MemoryAction.SHARE)
        val saved = Json.decodeFromString<NativeBook>(Json.encodeToString(joined))
        assertTrue(saved.selected!!.memory.contains("noteA"))
        assertTrue(saved.selected!!.history.isEmpty())
        val edited = saved.edit("B", "Bee", "shared")
        assertTrue(edited.items.all { it.memory == "shared" })
        val separate = edited.isolate("C")
        assertTrue(separate.selected!!.memory.isEmpty())
        assertEquals("shared", separate.select("A").selected!!.memory)
        assertEquals("Bee", separate.select("B").selected!!.name)
    }

    @Test fun transferNeverMovesHistoryOrCrossesAGroupSilently() {
        val moved = book.transfer("A", "B", MemoryAction.MOVE)
        assertEquals("", moved.items.first().memory)
        assertEquals(2, moved.items.first().history.size)
        assertEquals("noteB\nnoteA", moved.items[1].memory)
        assertTrue(moved.items[1].history.isEmpty())
        val copied = book.transfer("A", "B", MemoryAction.COPY)
        assertEquals("noteA", copied.items.first().memory)
        val shared = book.transfer("B", "C", MemoryAction.SHARE)
        assertTrue(runCatching { shared.transfer("A", "B", MemoryAction.MOVE) }.isFailure)
        assertTrue(runCatching { book.append("A", "stale", "no") }.isFailure)
        assertTrue(runCatching { book.add(profile("D").copy(config = BrainConfig("http://example.org", "x"))) }.isFailure)
        assertTrue(runCatching { book.edit("C", "B", "") }.isFailure)
    }
}
