// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.shell

import io.sunaro.app.appearance.AppearanceConfig
import io.sunaro.app.core.desk.DeskLaunchContract
import io.sunaro.app.ui.onboarding.WelcomeAction
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class ShellPhase {
    ONBOARDING, HOME, LETTERS, INFO_CENTER, BRIEF, MAIL, NOTEBOOK, GALLERY, SETTINGS, THEME_GALLERY
}

internal fun deskDestination(target: String?) = when (target) {
    DeskLaunchContract.TARGET_HOME -> ShellPhase.HOME
    DeskLaunchContract.TARGET_VIDEO_CALL,
    DeskLaunchContract.TARGET_VOICE_LIVE -> ShellPhase.HOME
    DeskLaunchContract.TARGET_INFO_CENTER -> ShellPhase.INFO_CENTER
    DeskLaunchContract.TARGET_LETTERS,
    DeskLaunchContract.TARGET_MORNING,
    DeskLaunchContract.TARGET_AGENDA,
    DeskLaunchContract.TARGET_NIM_CALL,
    DeskLaunchContract.TARGET_NIM_VIDEO_CALL -> ShellPhase.LETTERS
    DeskLaunchContract.TARGET_NOTEBOOK -> ShellPhase.NOTEBOOK
    else -> null
}

internal fun shouldPlayOpening(launcherStart: Boolean, target: String?, config: AppearanceConfig) =
    launcherStart && target == null && config.playMeetOnLaunch

internal fun initialPhase(target: String?, completed: Boolean): ShellPhase {
    if (completed) deskDestination(target)?.let { return it }
    return when {
        !completed -> ShellPhase.ONBOARDING
        else -> ShellPhase.HOME
    }
}

/** A failed or slow disk write must not turn an optional hint into a blocker. */
internal class HomeHint {
    private val handled = MutableStateFlow(false)
    val dismissed = handled.asStateFlow()

    fun dismissOnce(saved: Boolean) = !saved && handled.compareAndSet(false, true)
}


internal fun afterWelcome(action: WelcomeAction, pending: ShellPhase?): ShellPhase = when (action) {
    WelcomeAction.START -> pending ?: ShellPhase.HOME
    WelcomeAction.DIGEST -> ShellPhase.INFO_CENTER
    WelcomeAction.REMINDER -> ShellPhase.LETTERS
    WelcomeAction.HOME -> ShellPhase.HOME
}
