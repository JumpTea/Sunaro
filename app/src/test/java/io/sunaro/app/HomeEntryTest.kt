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
    @Test fun openingDefaultsToPlayingOnTheFirstAndFollowingLauncherStartsOnly() {
        val enabled = io.sunaro.app.appearance.AppearanceConfig(onboardingCompleted = true)
        fun plays(start: Boolean, target: String?, config: io.sunaro.app.appearance.AppearanceConfig) =
            io.sunaro.app.ui.shell.shouldPlayOpening(start, target, config)
        assertFalse(plays(true, null, enabled.copy(playMeetOnLaunch = false)))
        assertTrue(plays(true, null, enabled))
        assertFalse(plays(false, null, enabled))
        assertTrue(plays(true, null, enabled.copy(onboardingCompleted = false)))
        assertTrue(plays(true, null, enabled.copy(meetHintShown = true)))
        assertFalse(plays(true, DeskLaunchContract.TARGET_LETTERS, enabled))
        assertFalse(plays(true, DeskLaunchContract.TARGET_INFO_CENTER, enabled))
    }

    @Test fun bothDeskEntriesRespectFirstRunAndReopenTheirOwnDestination() {
        for ((target, expected) in mapOf(
            DeskLaunchContract.TARGET_INFO_CENTER to ShellPhase.INFO_CENTER,
            DeskLaunchContract.TARGET_LETTERS to ShellPhase.LETTERS
        )) {
            assertEquals(ShellPhase.ONBOARDING, initialPhase(target, completed = false))
            assertEquals(expected, deskDestination(target))
            assertEquals(expected, initialPhase(target, completed = true))
        }
    }

    @Test fun ordinaryLaunchUsesSavedPreferences() {
        assertNull(deskDestination("unknown"))
        assertEquals(ShellPhase.HOME, initialPhase("unknown", completed = true))
        assertEquals(ShellPhase.HOME, initialPhase(null, completed = true))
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
