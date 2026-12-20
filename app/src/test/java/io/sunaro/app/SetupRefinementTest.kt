// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.ui.onboarding.WelcomeAction
import io.sunaro.app.ui.shell.ShellPhase
import io.sunaro.app.ui.shell.afterWelcome
import org.junit.Assert.assertEquals
import org.junit.Test

class SetupRefinementTest {
    @Test fun startContinuesWithoutChoosingAThemeOrGrantingAccess() {
        assertEquals(ShellPhase.HOME, afterWelcome(WelcomeAction.START, null))
        assertEquals(ShellPhase.LETTERS, afterWelcome(WelcomeAction.START, ShellPhase.LETTERS))
        assertEquals(ShellPhase.INFO_CENTER, afterWelcome(WelcomeAction.START, ShellPhase.INFO_CENTER))
    }

    @Test fun concreteTaskBeatsAnOldPendingLaunch() {
        assertEquals(ShellPhase.HOME, afterWelcome(WelcomeAction.HOME, ShellPhase.LETTERS))
        assertEquals(ShellPhase.LETTERS, afterWelcome(WelcomeAction.REMINDER, ShellPhase.INFO_CENTER))
        assertEquals(ShellPhase.INFO_CENTER, afterWelcome(WelcomeAction.DIGEST, ShellPhase.LETTERS))
    }
}
