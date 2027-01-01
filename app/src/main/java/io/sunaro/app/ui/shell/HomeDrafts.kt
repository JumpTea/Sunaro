// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.shell

import androidx.compose.runtime.mutableStateMapOf
import io.sunaro.app.core.brain.isTemporaryChat
import io.sunaro.app.core.brain.HomePersona
import io.sunaro.app.core.vault.VaultEntry

/** Main-thread UI state, scoped to the activity ViewModel. Never part of saved state or history. */
internal class HomeDrafts(private val activeSession: () -> String) {
    val requests = ConversationRequests()
    val summary = SummaryAttention()
    private val entries = mutableStateMapOf<String, String>()

    // The tools page and chat are distinct compositions. Hand off one reference, never file bytes.
    private class Reference(val session: String, val persona: HomePersona, val entry: VaultEntry)
    private var reference: Reference? = null

    fun reference(session: String, persona: HomePersona, entry: VaultEntry): Boolean {
        if (session != activeSession() || persona == HomePersona.NATIVE) return false
        reference = Reference(session, persona, entry)
        return true
    }

    fun takeReference(session: String, persona: HomePersona): VaultEntry? {
        val pending = reference ?: return null
        reference = null
        return pending.entry.takeIf { session == activeSession() && pending.session == session && pending.persona == persona }
    }

    operator fun get(session: String): String = entries[session].orEmpty()

    /** One live input field. A disposed keyboard connection must stay invalid even after A → B → A. */
    inner class Editor(private val session: String, temporaryInput: TemporaryInput? = null) {
        private var closed = false
        var active = true
            get() = field && !closed && session == activeSession()
        private var transient = if (session.isTemporaryChat) temporaryInput ?: TemporaryInput() else null
        // Closing releases a temporary buffer. Ordinary drafts belong to their session.
        val text: String get() = transient?.text ?: get(session)

        fun edit(value: String) {
            if (!active) return
            val local = transient
            if (local == null) edit(session, value) else local.text = value
        }

        fun submit(displayed: String, accept: (String) -> Boolean): Boolean {
            if (!active) return false
            val local = transient ?: return submit(session, displayed, accept)
            if (displayed.isBlank() || local.text != displayed || !accept(displayed.trim())) return false
            if (local.text == displayed) local.text = ""
            return true
        }

        fun close() {
            closed = true
            transient = null
        }
    }

    fun edit(session: String, text: String) {
        // An IME can finish an edit after the user has already changed sessions.
        if (session.isTemporaryChat || session != activeSession()) return
        if (text.isEmpty()) discard(session) else entries[session] = text
    }

    fun submit(session: String, displayed: String, accept: (String) -> Boolean): Boolean {
        if (session != activeSession() || session.isTemporaryChat || displayed.isBlank()) return false
        if (entries[session] != displayed || !accept(displayed.trim())) return false
        if (entries[session] == displayed) discard(session)
        return true
    }

    fun discard(session: String) {
        entries.remove(session)
    }
}
