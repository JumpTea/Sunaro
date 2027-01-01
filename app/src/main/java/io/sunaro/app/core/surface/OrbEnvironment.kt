// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.surface

import io.sunaro.app.core.desk.DeskLaunchContract

internal data class OrbEnvironment(val visible: Boolean, val locked: Boolean, val live: Boolean) {
    fun canShow(enabled: Boolean, allowed: Boolean) = enabled && allowed && !visible && !locked && !live
}

/** The existing session owners keep conversation identity and drafts. Only remember the last surface. */
internal class OrbReturn {
    var target = DeskLaunchContract.TARGET_HOME
        private set

    fun rememberNim(nim: Boolean) {
        target = if (nim) DeskLaunchContract.TARGET_LETTERS else DeskLaunchContract.TARGET_HOME
    }
}

/** Call notifications belong exclusively to the foreground service. */
internal fun LiveIslandSnapshot.publicNonCall(): LiveIslandSnapshot = when (kind) {
    null, IslandActivityKind.VIDEO_CALL, IslandActivityKind.VOICE_CALL -> LiveIslandSnapshot()
    else -> LiveIslandSnapshot(active = active, kind = kind, safeLockscreenTitle = safeLockscreenTitle,
        launchTarget = launchTarget)
}
