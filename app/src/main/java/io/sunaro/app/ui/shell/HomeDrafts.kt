// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.shell

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.sunaro.app.core.brain.isTemporaryChat

/** Main-thread UI state, scoped to the activity ViewModel. Never part of saved state or history. */
internal class HomeDrafts(private val activeSession: () -> String) {
    private val entries = mutableStateMapOf<String, String>()

    operator fun get(session: String): String = entries[session].orEmpty()

    /** One live input field. A disposed keyboard connection must stay invalid even after A → B → A. */
    inner class Editor(private val session: String) {
        private var closed = false
        private var transientText by mutableStateOf("")
        private val temporary = session.isTemporaryChat
        val text: String get() = if (temporary) transientText else get(session)

        fun edit(value: String) {
            if (closed || session != activeSession()) return
            if (temporary) transientText = value else edit(session, value)
        }

        fun submit(displayed: String, accept: (String) -> Boolean): Boolean {
            if (closed || session != activeSession()) return false
            if (!temporary) return submit(session, displayed, accept)
            if (displayed.isBlank() || transientText != displayed || !accept(displayed.trim())) return false
            if (transientText == displayed) transientText = ""
            return true
        }

        fun close() {
            closed = true
            transientText = ""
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
