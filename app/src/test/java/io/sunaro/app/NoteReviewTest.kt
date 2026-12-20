// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.ui.notebook.NoteReviewResult
import io.sunaro.app.ui.notebook.commitNoteReview
import io.sunaro.app.ui.notebook.noteTextParts
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NoteReviewTest {
    @Test fun failedSaveDoesNotApplyAndRetryCommitsExactlyOnce() = runTest {
        var saves = 0
        var replacements = 0
        suspend fun attempt() = commitNoteReview(
            current = { true },
            saveOriginal = { ++saves == 2 },
            apply = { replacements++ }
        )
        assertEquals(NoteReviewResult.SAVE_FAILED, attempt())
        assertEquals(0, replacements)
        assertEquals(NoteReviewResult.APPLIED, attempt())
        assertEquals(1, replacements)
    }

    @Test fun staleReviewCannotWriteOrApply() = runTest {
        val result = commitNoteReview({ false }, { error("unexpected save") }, { error("unexpected apply") })
        assertEquals(NoteReviewResult.CHANGED, result)
    }

    @Test fun switchingOrClosingDuringSaveAbandonsReview() = runTest {
        var open = true
        val result = commitNoteReview(
            current = { open },
            saveOriginal = { open = false; true },
            apply = { error("unexpected apply") }
        )
        assertEquals(NoteReviewResult.CHANGED, result)
    }

    @Test fun longReviewPreservesSingleParagraphLineEndingsAndSupplementaryUnicode() {
        val body = "文".repeat(1023) + "🌅" + "a".repeat(1023) + "\r\n" +
            "\n".repeat(1200) + "文字🌌".repeat(10000) + "最后一行"
        val parts = noteTextParts(body)
        assertEquals(body, parts.joinToString(""))
        assertTrue(parts.all { it.length <= 1025 && it.count { c -> c == '\n' } <= 24 })
        assertTrue(parts.none { it.first().isLowSurrogate() || it.last().isHighSurrogate() || it.endsWith('\r') })
        assertTrue(noteTextParts("").isEmpty())
    }
}
