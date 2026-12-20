// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.shell

import android.app.Application
import androidx.lifecycle.viewModelScope
import io.sunaro.app.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import io.sunaro.app.core.DeferralPermission
import io.sunaro.app.core.brain.ChatLine
import io.sunaro.app.core.brain.HomePersona
import io.sunaro.app.core.session.SessionMeta
import kotlinx.coroutines.launch

fun SunaroViewModel.selectPersona(persona: HomePersona) {
    if (settings.value.persona == persona) return
    core.voiceLive.stopSession()
    viewModelScope.launch(Dispatchers.IO) {
        val selected = core.conversation.selectPersona(persona) {
            core.settings.update { it.copy(persona = persona) }
        }
        if (!selected) postBanner(getApplication<Application>().getString(R.string.whale_switch_error))
    }
}

fun SunaroViewModel.newSession() = core.conversation.newSession()

fun SunaroViewModel.switchSession(sessionId: String) = core.conversation.switchSession(sessionId)

fun SunaroViewModel.deleteSession(sessionId: String) {
    viewModelScope.launch(Dispatchers.IO) {
        core.conversation.deleteSession(sessionId)
        if (core.sessions.getMeta(sessionId) != null) {
            postBanner(getApplication<Application>().getString(R.string.history_error_delete))
        } else {
            withContext(Dispatchers.Main.immediate) { homeDrafts.discard(sessionId) }
        }
    }
}

fun SunaroViewModel.renameSession(sessionId: String, title: String) = core.conversation.renameSession(sessionId, title)

fun SunaroViewModel.togglePinSession(sessionId: String) = core.conversation.togglePinSession(sessionId)

fun SunaroViewModel.searchMainSessions(query: String): List<SessionMeta> =
    core.sessions.search(core.conversation.historyScope, query)

fun SunaroViewModel.loadSessionLines(sessionId: String): List<ChatLine> =
    if (core.sessions.getMeta(sessionId)?.scope == core.conversation.historyScope)
        core.sessions.loadLines(sessionId) else emptyList()

fun SunaroViewModel.setDreamingEnabled(enabled: Boolean) {
    core.settings.update { it.copy(dreamingEnabled = enabled) }
}

fun SunaroViewModel.setMemoryDeferral(allowed: Boolean) {
    core.settings.update {
        it.copy(memoryDeferral = if (allowed) DeferralPermission.ALLOWED else DeferralPermission.DECLINED)
    }
}

fun SunaroViewModel.triggerDreamNow() {
    viewModelScope.launch {
        val result = withContext(Dispatchers.IO) { core.dreamer.dream(trigger = "manual") }
        result.onSuccess { record -> postBanner(record.summary) }
            .onFailure { err -> postBanner(err.message ?: "记忆整理未完成") }
    }
}

private fun SunaroViewModel.changeMemory(clear: Boolean = false, write: () -> Boolean) {
    viewModelScope.launch {
        val saved = withContext(Dispatchers.IO) { write() }
        val message = when {
            !saved -> R.string.memory_remove_failed
            clear -> R.string.memory_cleared
            else -> return@launch
        }
        postBanner(getApplication<Application>().getString(message))
    }
}

fun SunaroViewModel.removeMemoryFact(factId: String) = changeMemory { core.memory.removeFact(factId) }

fun SunaroViewModel.removeMemoryTrait(traitKey: String) = changeMemory { core.memory.removeTrait(traitKey) }

fun SunaroViewModel.removeMemoryRoutine(label: String) = changeMemory { core.memory.removeRoutine(label) }

fun SunaroViewModel.clearAllMemory() = changeMemory(clear = true) { core.memory.clearAllMemory() }
