// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.ui.letters.RowPreview
import io.sunaro.app.ui.letters.projectRowPreview
import org.junit.Assert.assertEquals
import org.junit.Test

class NimReadingTest {
    @Test fun pastedBlankLinesDoNotHideTheSecondPartOfAProjectTitle() {
        val text = "  整理第一组记录\r\n\n\t　核对 [S1]   "
        assertEquals(RowPreview("整理第一组记录 核对 [S1]", false), projectRowPreview(text))
        assertEquals(RowPreview("", false), projectRowPreview("\t \u3000\n"))
    }

    @Test fun longDocumentsStayBoundedAndWhitespaceAloneDoesNotMarkAPreviewAsShortened() {
        val prefix = "文".repeat(160)
        assertEquals(RowPreview(prefix, false), projectRowPreview(prefix + "\n".repeat(500)))
        assertEquals(RowPreview(prefix, true), projectRowPreview("文".repeat(4000)))
        assertEquals(RowPreview("草稿", false), projectRowPreview("草稿"))
    }

    @Test fun truncationDoesNotSplitAnEmojiOrExposeAnOrphanedHighSurrogateFromTheActivityFeed() {
        val prefix = "文".repeat(159)
        assertEquals(RowPreview(prefix, true), projectRowPreview(prefix + "🌙正文"))
        assertEquals(RowPreview("稿", true), projectRowPreview("稿\uD83C"))
        val fits = "文".repeat(158) + "🌙"
        assertEquals(RowPreview(fits, false), projectRowPreview(fits))
    }
}
