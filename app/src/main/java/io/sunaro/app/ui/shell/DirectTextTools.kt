// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import io.sunaro.app.core.hub.AndroidContextPort
import io.sunaro.app.ui.home.homeRoute
import io.sunaro.app.core.voice.DirectTextSession
import io.sunaro.app.core.voice.LiveCallCapabilityRouter
import io.sunaro.app.core.voice.ToolSurface

/** A foreground editor owns its own mail selection and ephemeral display, even across brief tab animations. */
@Composable
internal fun rememberDirectTools(
    vm: SunaroViewModel, owner: ConversationScope, surface: ToolSurface, active: Boolean
): DirectTextSession {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val core = vm.core
    val router = remember(core) { LiveCallCapabilityRouter(core, AndroidContextPort(context)) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val state by lifecycle.currentStateAsState()
    val visible = active && state.isAtLeast(Lifecycle.State.RESUMED)
    val settings = vm.settings.collectAsStateWithLifecycle().value
    val generation = core.profileBase.state.collectAsStateWithLifecycle().value.generation
    val mailbox = core.letters.state.collectAsStateWithLifecycle().value
    val revision = mailbox.pauseRevision
    val paused = mailbox.paused
    val grants = mailbox.grants
    val expiry = mailbox.grantEnds
    val unreadable = core.letters.unreadable.collectAsStateWithLifecycle().value
    var epoch by remember { mutableIntStateOf(0) }
    val session = remember(vm, owner, surface, visible, epoch, generation, settings.letters, settings.access,
        settings.homeRoute, revision, paused, grants, expiry, unreadable) {
        DirectTextSession(scope, router, surface, core.liveCalls::unlocked) {
            val latest = vm.settings.value
            val box = core.letters.state.value
            visible && (surface.nim || owner.personal) && owner == vm.conversationScope() &&
                latest.letters == settings.letters && latest.access == settings.access && latest.homeRoute == settings.homeRoute &&
                generation == core.profileBase.current.generation && box.pauseRevision == revision &&
                box.paused == paused && box.grants == grants && box.grantEnds == expiry &&
                unreadable == core.letters.unreadable.value
        }
    }
    DisposableEffect(session) { onDispose { session.close() } }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        session.close()
        epoch++
    }
    return session
}
