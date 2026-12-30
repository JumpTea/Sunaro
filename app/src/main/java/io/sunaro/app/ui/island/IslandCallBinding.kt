// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.island

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.res.stringResource
import io.sunaro.app.core.surface.IslandActivityKind
import io.sunaro.app.core.surface.LiveIslandHub
import io.sunaro.app.core.surface.LiveIslandSnapshot
import io.sunaro.app.core.surface.islandLabel

internal class IslandCallActions(
    val expand: () -> Unit,
    val camera: (() -> Unit)?,
    val mute: (() -> Unit)?,
    val end: () -> Unit
)

/** The shell routes to exactly one live owner even while two pages overlap in a transition. */
internal class IslandCalls {
    val owners = mutableMapOf<Pair<IslandActivityKind, String>, State<IslandCallActions>>()

    operator fun get(snapshot: LiveIslandSnapshot): IslandCallActions? {
        val key = (snapshot.kind ?: return null) to (snapshot.launchTarget ?: return null)
        return owners[key]?.value
    }
}

internal val LocalIslandCalls = staticCompositionLocalOf { IslandCalls() }

@Composable
internal fun BindIslandCall(
    kind: IslandActivityKind,
    target: String,
    actions: IslandCallActions
) {
    val calls = LocalIslandCalls.current
    val current = rememberUpdatedState(actions)
    DisposableEffect(calls, kind, target) {
        val key = kind to target
        calls.owners[key] = current
        onDispose { calls.owners.remove(key, current) }
    }
}

/** Home voice is published by core. Nim voice and both lenses have a composition lifetime. */
@Composable
internal fun PublishIslandCall(
    hub: LiveIslandHub,
    slotId: String,
    kind: IslandActivityKind,
    target: String,
    status: String,
    startedAtMs: Long,
    muted: Boolean,
    energy: Float,
    actions: IslandCallActions
) {
    BindIslandCall(kind, target, actions)
    val title = stringResource(kind.islandLabel())
    DisposableEffect(hub, slotId) {
        onDispose { hub.clear(slotId) }
    }
    SideEffect {
        hub.publish(slotId, kind, title, subtitle = status, safeLockscreenTitle = title,
            startedAtMs = startedAtMs, muted = muted, audioEnergy = if (muted) 0f else energy,
            cameraOn = kind == IslandActivityKind.VIDEO_CALL, launchTarget = target,
            canToggleMute = actions.mute != null, canToggleCamera = actions.camera != null, canEndCall = true)
    }
}
