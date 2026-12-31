// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import androidx.compose.animation.*
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import io.sunaro.app.R
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.shell.rememberReduceMotion
import io.sunaro.app.ui.theme.SunaroMotion
import io.sunaro.app.ui.vision.CameraConversation
import io.sunaro.app.ui.vision.NimVideoCall
import io.sunaro.app.uiString

/** Voice owns the call lifetime. Only the camera layer is created and destroyed on a switch. */
@Composable
internal fun NimCallHost(
    vm: SunaroViewModel, connector: ConnectorChat, panels: LettersPanels,
    videoRequested: Boolean = false, videoRequestConsumed: () -> Unit = {}, record: (String) -> Unit
) {
    val reduced = rememberReduceMotion()
    val enter = if (reduced) EnterTransition.None else fadeIn(SunaroMotion.enter())
    val exit = if (reduced) ExitTransition.None else fadeOut(SunaroMotion.exit())
    AnimatedVisibility(panels.conversation, Modifier.fillMaxSize(), enter, exit) {
        fun edit(text: String) {
            panels.draft = listOf(panels.draft, text).filter(String::isNotBlank).distinct().joinToString("\n")
            panels.protectedInput = true
            vm.showBanner(uiString(R.string.ui_letters_screen_moved_text_field_review_before))
        }
        NimConversation(vm, connector, panels.collapsed, { panels.collapsed = it }, record,
            onEditInText = ::edit, videoRequested = videoRequested,
            videoRequestConsumed = videoRequestConsumed, close = { panels.conversation = false }
        ) { call, muted, returnToVoice, end ->
            androidx.compose.animation.AnimatedVisibility(call != null, Modifier.fillMaxSize(), enter, exit) {
                Surface(Modifier.fillMaxSize()) {
                    if (call != null) NimCamera(vm, call, muted, returnToVoice, end, ::edit) {
                        panels.collapsed = true
                    }
                }
            }
        }
    }
}

@Composable
private fun NimCamera(vm: SunaroViewModel, call: NimVideoCall, muted: Boolean, back: () -> Unit,
    end: () -> Unit, edit: (String) -> Unit, minimize: () -> Unit) {
    CameraConversation(vm, preferVoice = !muted, onVoiceMic = {}, onCloseCamera = back, onEnd = end,
        makeSpeech = { plan, _ -> vm.core.voiceLive.nimSpeaker(plan, call.allowed, callAudio = true) },
        onMinimize = { back(); minimize() },
        onEditInText = { text -> end(); edit(text) }, nim = call)
}
