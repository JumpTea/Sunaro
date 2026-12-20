// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import kotlinx.coroutines.CancellationException

/** A notice may surface headers from its own watched account, never open a message or start a reply. */
@Composable
internal fun MailArrivalHint(chat: ConnectorChat, idle: Boolean) {
    val accounts = chat.accounts
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val notices by accounts.mailNotices.collectAsStateWithLifecycle()
    LaunchedEffect(accounts) {
        try {
            accounts.directory()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A locked vault must not interrupt the conversation.
        }
    }
    LaunchedEffect(notices, idle, lifecycle) {
        if (idle && lifecycle == Lifecycle.State.RESUMED && notices.isNotEmpty() && !chat.active)
            chat.arrivals(notices)
    }
}
