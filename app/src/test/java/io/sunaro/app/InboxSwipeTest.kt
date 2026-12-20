// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.ui.home.InboxSwipe
import org.junit.Assert.*
import org.junit.Test

class InboxSwipeTest {
    @Test fun flickNeedsDeliberateTravelAndReversalCancels() {
        assertFalse(InboxSwipe.opens(.03f, 2400f))
        assertFalse(InboxSwipe.opens(.12f, 300f))
        assertTrue(InboxSwipe.opens(.12f, 950f))
        assertTrue(InboxSwipe.opens(.24f, 0f))
        assertFalse(InboxSwipe.opens(.45f, -700f))
        assertFalse(InboxSwipe.opens(-.18f, 1000f))
        assertFalse(InboxSwipe.opens(Float.NaN, 0f))
    }
}
