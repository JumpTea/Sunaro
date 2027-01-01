// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.shell

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.sunaro.app.core.brain.HomePersona
import io.sunaro.app.core.brain.isTemporaryChat
import io.sunaro.app.core.digest.InfoItem
import io.sunaro.app.core.digest.InfoPriority
import io.sunaro.app.core.digest.priority
import io.sunaro.app.core.session.SessionMeta
import io.sunaro.app.core.session.historyScope
import io.sunaro.app.ui.home.Feature

internal data class ConversationScope(val session: String, val persona: HomePersona, val cardId: String) {
    val personal get() = !session.isTemporaryChat && persona == HomePersona.DEFAULT
    val history get() = !session.isTemporaryChat && persona != HomePersona.NATIVE

    fun shows(meta: SessionMeta) = history && meta.scope == persona.historyScope && meta.cardId == cardId

    fun allows(feature: Feature, origin: MainTab = MainTab.HOME) = when (feature) {
        Feature.INFO, Feature.PLANS, Feature.ACTIVITY, Feature.PROJECTS -> origin == MainTab.NIM || personal
        Feature.HISTORY -> personal
        Feature.VIDEO_CALL -> origin == MainTab.NIM || persona != HomePersona.NATIVE
        Feature.TEMPORARY -> origin == MainTab.HOME && persona != HomePersona.NATIVE
        else -> true
    }
}

internal fun SunaroViewModel.conversationScope() = settings.value.let {
    ConversationScope(activeSessionId.value, it.persona, it.cardId)
}

internal enum class ConversationAction { VOICE, VIDEO, ACTIVITY, PROJECTS, DRAWER }

/** Identity distinguishes rapid taps targeting the same conversation. Never persisted or replayed. */
internal class ConversationRequest(
    val tab: MainTab, val scope: ConversationScope, val action: ConversationAction
) {
    init { require(tab != MainTab.TOOLS) }
}

internal fun Feature.destination(origin: MainTab, owner: ConversationScope): ConversationRequest = when (this) {
    Feature.VIDEO_CALL -> ConversationRequest(origin, owner, ConversationAction.VIDEO)
    Feature.ACTIVITY -> ConversationRequest(MainTab.NIM, owner, ConversationAction.ACTIVITY)
    Feature.PROJECTS -> ConversationRequest(MainTab.NIM, owner, ConversationAction.PROJECTS)
    else -> error("Not a conversation destination")
}

internal class ConversationRequests {
    var pending by mutableStateOf<ConversationRequest?>(null)
        private set

    fun open(tab: MainTab, scope: ConversationScope, action: ConversationAction) =
        open(ConversationRequest(tab, scope, action))

    fun open(request: ConversationRequest) = request.also { pending = it }

    fun destination(tab: MainTab, scope: ConversationScope, active: Boolean) =
        pending?.takeIf { active && it.tab == tab && it.scope == scope }

    fun cancel() { pending = null }

    fun cancel(request: ConversationRequest) {
        if (pending === request) cancel()
    }

    fun retainFor(tab: MainTab?, scope: ConversationScope) {
        val request = pending ?: return
        if (request.tab != tab || request.scope != scope) cancel(request)
    }

    fun accept(request: ConversationRequest, current: ConversationScope, start: (ConversationAction) -> Unit): Boolean {
        if (request !== pending) return false
        if (current != request.scope) {
            cancel()
            return false
        }
        start(request.action)
        if (pending === request) cancel()
        return true
    }
}

/** Viewing the summary clears attention only for that snapshot, never the user's handled state. */
internal class SummaryAttention {
    private var seen by mutableStateOf(emptySet<Pair<String, Long>>())

    private fun InfoItem.important(weights: Map<String, Double>) =
        !handled && when (priority(weights)) {
            InfoPriority.IMPORTANT, InfoPriority.MISSED -> true
            InfoPriority.NORMAL, InfoPriority.LESS -> false
        }

    fun hasNew(items: List<InfoItem>, weights: Map<String, Double>) =
        items.any { it.important(weights) && (it.id to it.timestamp) !in seen }

    fun viewed(items: List<InfoItem>, weights: Map<String, Double>) {
        seen = items.filter { it.important(weights) }.mapTo(mutableSetOf()) { it.id to it.timestamp }
    }
}

internal fun canOfferLiveCalls(draft: String, attached: Boolean, busy: Boolean) =
    draft.isEmpty() && !attached && !busy
