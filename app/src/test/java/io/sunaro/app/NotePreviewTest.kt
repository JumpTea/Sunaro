// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.ui.notebook.notePreviewChunks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NotePreviewTest {
    @Test fun longMarkdownPreservesFencedBlocksAndTheEndOfTheDocument() {
        val before = List(23) { "# Heading $it" }
        val code = listOf("```kt") + List(48) { "  example($it)" } + "```"
        val after = List(52) { "Paragraph $it" }
        val source = before + code + after
        val parts = notePreviewChunks(source.joinToString("\r\n"))
        assertEquals(4, parts.size)
        assertEquals(before + code, parts.first().lines())
        assertEquals(source, parts.flatMap { it.lines() })
        assertEquals("Paragraph 51", parts.last().lines().last())
    }

    @Test fun blankPagesAndUnclosedCodeAreHandled() {
        assertTrue(notePreviewChunks(" \n".repeat(200)).isEmpty())
        val open = "  ```\n" + "x\n".repeat(80)
        assertEquals(listOf(open), notePreviewChunks(open))
    }
}
