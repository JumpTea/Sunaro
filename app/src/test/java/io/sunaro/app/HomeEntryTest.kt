// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.desk.DeskLaunchContract
import io.sunaro.app.ui.shell.HomeHint
import io.sunaro.app.ui.shell.ShellPhase
import io.sunaro.app.ui.shell.deskDestination
import io.sunaro.app.ui.shell.initialPhase
import org.junit.Assert.*
import org.junit.Test

class HomeEntryTest {
    @Test fun bothDeskEntriesRespectFirstRunAndReopenTheirOwnDestination() {
        for ((target, expected) in mapOf(
            DeskLaunchContract.TARGET_INFO_CENTER to ShellPhase.INFO_CENTER,
            DeskLaunchContract.TARGET_LETTERS to ShellPhase.LETTERS
        )) {
            assertEquals(ShellPhase.SPLASH, initialPhase(target, completed = false, splash = true))
            assertEquals(ShellPhase.ONBOARDING, initialPhase(target, completed = false, splash = false))
            assertEquals(expected, deskDestination(target))
            assertEquals(expected, initialPhase(target, completed = true, splash = true))
        }
    }

    @Test fun ordinaryLaunchUsesSavedPreferences() {
        assertNull(deskDestination("unknown"))
        assertEquals(ShellPhase.HOME, initialPhase("unknown", completed = true, splash = false))
        assertEquals(ShellPhase.SPLASH, initialPhase(null, completed = true, splash = true))
    }

    @Test fun failingOrDelayedHintWriteDoesNotBlockAnotherSendOrRepeatTheCard() {
        val hint = HomeHint()
        assertTrue(hint.dismissOnce(saved = false))
        assertTrue(hint.dismissed.value)
        assertFalse(hint.dismissOnce(saved = false))
        assertFalse(HomeHint().dismissOnce(saved = true))
        assertTrue(HomeHint().dismissOnce(saved = false))
    }
}
