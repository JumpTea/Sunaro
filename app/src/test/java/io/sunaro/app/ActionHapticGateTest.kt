// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.ui.theme.ActionHapticGate
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ActionHapticGateTest {
    @Test fun nestedActionsGiveOnePulseWithoutDelayingTheNextTap() {
        val gate = ActionHapticGate()
        assertTrue(gate.accept(0))
        assertFalse(gate.accept(0))
        assertFalse(gate.accept(69))
        assertTrue(gate.accept(70))
        assertTrue(gate.accept(180))
    }
}
