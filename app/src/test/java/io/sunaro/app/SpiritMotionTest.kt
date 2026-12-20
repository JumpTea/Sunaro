// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.ui.home.windFlightTarget
import io.sunaro.app.ui.home.windReplyY
import org.junit.Assert.assertEquals
import org.junit.Test

class SpiritMotionTest {
    @Test fun keyboardAndReadingOverrideBothBusyAndWriting() {
        for (edge in listOf(true, false)) {
            assertEquals(0f, windFlightTarget(edge, true, true, true, false), 0f)
            assertEquals(0f, windFlightTarget(edge, true, false, false, true), 0f)
            assertEquals(0f, windFlightTarget(edge, false, true, false, true), 0f)
            assertEquals(1f, windFlightTarget(edge, true, false, false, false), 0f)
            assertEquals(if (edge) .38f else .6f, windFlightTarget(edge, false, true, false, false), 0f)
            assertEquals(0f, windFlightTarget(edge, false, false, false, false), 0f)
        }
    }

    @Test fun replyAnchorIncludesListPaddingButFallbackUsesViewport() {
        assertEquals(130f, windReplyY(100, 16, 600f, 14f), 0f)
        assertEquals(164f, windReplyY(null, 16, 600f, 14f), 0f)
        assertEquals(14f, windReplyY(-500, 16, 600f, 14f), 0f)
        assertEquals(586f, windReplyY(593, 16, 600f, 14f), 0f)
        assertEquals(8f, windReplyY(77, 16, 16f, 14f), 0f)
        assertEquals(0f, windReplyY(null, 16, 0f, 14f), 0f)
    }
}
