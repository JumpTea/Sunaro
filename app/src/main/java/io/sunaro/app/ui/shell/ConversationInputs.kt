// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.shell

import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.core.brain.isTemporaryChat
import io.sunaro.app.core.letters.ProjectRecipient
import io.sunaro.app.core.letters.sameSources
import io.sunaro.app.ui.home.HomeAttachments
import io.sunaro.app.ui.home.rememberAttachments
import io.sunaro.app.ui.letters.NimDraft

/** Survives page animations, never process death. No file handles, text or media go into a Bundle. */
internal class ConversationInputs(
    val scope: ConversationScope,
    val chat: HomeAttachments,
    val nim: HomeAttachments,
    val recipient: ProjectRecipient?,
    val nimDraft: NimDraft,
    val temporary: TemporaryInput?
)

internal class TemporaryInput {
    var text by mutableStateOf("")
}

internal val LocalConversationInputs = compositionLocalOf<ConversationInputs?> { null }

@Composable
internal fun rememberConversationInputs(vm: SunaroViewModel): ConversationInputs {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val profile by vm.core.profileBase.state.collectAsStateWithLifecycle()
    val session by vm.activeSessionId.collectAsStateWithLifecycle()
    val account by vm.core.deepSeekChat.signedIn.collectAsStateWithLifecycle()
    val mode by vm.brainMode.collectAsStateWithLifecycle()
    val owner = ConversationScope(session, settings.persona, settings.cardId)
    val recipient = remember(settings.letters, settings.brain, account, mode) {
        ProjectRecipient.from(settings.letters, vm.core.letters.target())
    }
    val chat = key(settings.cardId, profile.generation) { rememberAttachments(vm, session, settings.persona) }
    val nim = key(profile.generation) { rememberAttachments(vm, session, recipient = recipient) }
    val draft = remember(vm, profile.generation) { NimDraft() }
    val temporary = remember(owner) { if (session.isTemporaryChat) TemporaryInput() else null }
    val grant = rememberUpdatedState(settings.letters)
    DisposableEffect(draft, settings.letters, recipient) {
        val previous = settings.letters
        onDispose {
            if (!previous.sameSources(grant.value) || recipient != ProjectRecipient.from(grant.value, vm.core.letters.target())) {
                draft.clearProtected()
            }
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        draft.clearProtected()
        vm.homeDrafts.requests.cancel()
    }

    return remember(owner, chat, nim, draft) {
        ConversationInputs(owner, chat, nim, recipient, draft, temporary)
    }
}
