// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.connectors.*
import io.sunaro.app.core.connectors.oauth.ConnectorCatalog
import io.sunaro.app.core.connectors.providers.*
import io.sunaro.app.core.privacy.OutboundPrivacyGateway
import io.sunaro.app.ui.panels.SettingsGroupCard
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.theme.SunaroIcon
import kotlinx.coroutines.*
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Owned by the turn above the lazy list so scrolling cannot reset edits or rearm a completed send. */
internal class WorkspaceWriteState(proposal: WorkspaceActionProposal, val scope: CoroutineScope) {
    val providerId = proposal.providerId
    val requiredApprovalActionId = proposal.requiredApprovalActionId
    var draft by mutableStateOf<WorkspaceWriteAction?>(proposal.action)
    var resourceId by mutableStateOf<String?>(null)
    var error by mutableStateOf<Int?>(null)
    var job by mutableStateOf<Job?>(null)

    fun clear() {
        job?.cancel()
        draft = null
        resourceId = null
        error = null
    }
}

@Composable
internal fun rememberWorkspaceWrite(prompt: String, turn: Any? = prompt): WorkspaceWriteState? {
    val scope = rememberCoroutineScope()
    val state = remember(turn, prompt) { WorkspaceActionParser.parse(prompt)?.let { WorkspaceWriteState(it, scope) } }
    if (state != null) {
        LifecycleEventEffect(Lifecycle.Event.ON_STOP) { state.clear() }
        DisposableEffect(state) { onDispose { state.clear() } }
    }
    return state
}

@Composable
internal fun WorkspaceWriteCard(vm: SunaroViewModel, app: HubApp, state: WorkspaceWriteState, dismiss: () -> Unit) {
    val hub = vm.core.connectorHub
    val letters = vm.core.letters
    val box by letters.state.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val browser = LocalUriHandler.current
    val id = state.providerId
    val revision = box.pauseRevision
    val session = remember(state) { hub.oauth.sessionRevision(id) }
    val action = state.draft
    val receipt = state.resourceId
    val busy = state.job != null
    fun active() = lifecycle.currentStateFlow.value == Lifecycle.State.RESUMED && letters.canAct(revision)
    fun connected() = hub.oauth.snapshot(id).connected && hub.oauth.sessionRevision(id) == session
    fun close() { state.clear(); dismiss() }

    SettingsGroupCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SunaroIcon(app.icon(), null, size = 20.dp)
            Text(stringResource(app.title), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            if (action != null) Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
                Text(stringResource(action.badge()), Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    style = MaterialTheme.typography.labelMedium)
            }
        }
        if (receipt != null) {
            Text(stringResource(R.string.ui_workspace_receipt, receipt))
        } else if (action != null) {
            val required = ConnectorCatalog.require(id).workspaceScopes(action)
            val granted = hub.oauth.snapshot(id).scopes.containsAll(required)
            WritePreview(action, !busy) {
                state.draft = it
                state.error = null
            }
            Text(stringResource(R.string.ui_workspace_warning), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary)
            val valid = action.bodyField().isNotBlank() && action.subjectField()?.let(::validGmailSubject) != false
            when {
                box.paused -> HubHint(stringResource(R.string.ui_workspace_paused))
                !granted -> HubHint(stringResource(R.string.ui_workspace_needs_scope))
                !valid -> HubHint(stringResource(R.string.ui_workspace_invalid))
            }
            state.error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            Button(onClick = {
                if (state.job != null || state.draft != action || !active() || !connected()) {
                    state.error = R.string.ui_workspace_denied
                    return@Button
                }
                state.error = null
                val job = state.scope.launch(start = CoroutineStart.LAZY) {
                    try {
                        if (state.draft != action || !active() || !connected()) {
                            state.error = R.string.ui_workspace_denied
                        } else if (!granted) {
                            val error = launchConnectorAuthorization(hub, id, setOf(state.requiredApprovalActionId), browser::openUri)
                            if (error != null) state.error = R.string.ui_cap_oauth_fail
                        } else {
                            val now = System.currentTimeMillis()
                            val approval = WriteApproval.issue(action.provider, action, "foreground", now, now + 120_000L)
                            val foreground = WorkspaceDispatchGuard {
                                active() && hub.oauth.sessionRevision(id) == session
                            }
                            val result = withContext(foreground) { hub.executeApprovedWorkspaceWrite(id, action, approval) }
                            ensureActive()
                            result.onSuccess {
                                state.draft = null
                                state.resourceId = OutboundPrivacyGateway.redact(it.resourceId).text.take(200)
                            }.onFailure {
                                state.error = if (it is ConnectorApprovalException) R.string.ui_workspace_denied
                                    else R.string.ui_workspace_failed
                            }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        state.error = R.string.ui_workspace_failed
                    } finally {
                        state.job = null
                        hub.refresh()
                    }
                }
                state.job = job
                job.start()
            }, enabled = !busy && !box.paused && (!granted || valid)) {
                Text(stringResource(when {
                    busy -> R.string.ui_workspace_sending
                    !granted -> R.string.ui_workspace_authorize
                    else -> R.string.ui_workspace_confirm
                }))
            }
        }
        TextButton(::close, enabled = !busy) { Text(stringResource(R.string.action_close)) }
    }
}

@Composable
private fun WritePreview(action: WorkspaceWriteAction, editable: Boolean, change: (WorkspaceWriteAction) -> Unit) {
    val destination = when (action) {
        is WorkspaceWriteAction.DingTalkTodo, is WorkspaceWriteAction.FeishuTask -> stringResource(R.string.ui_workspace_self)
        is WorkspaceWriteAction.GoogleDriveFile -> stringResource(R.string.ui_workspace_root)
        is WorkspaceWriteAction.DingTalkCalendarEvent, is WorkspaceWriteAction.FeishuCalendarEvent,
        is WorkspaceWriteAction.GoogleCalendarEvent -> stringResource(R.string.ui_workspace_primary)
        else -> action.target
    }
    FieldLabel(R.string.ui_workspace_target, destination)
    action.range()?.let { FieldLabel(R.string.ui_workspace_when, stringResource(R.string.ui_workspace_range, it.first, it.second)) }
    val subject = action.subjectField()
    val body = action.bodyField()
    if (subject != null) {
        OutlinedTextField(subject, { if (it.length <= 250) change(action.edited(body, it)) }, Modifier.fillMaxWidth(),
            enabled = editable, singleLine = true, label = { Text(stringResource(R.string.ui_workspace_subject)) })
    }
    val multiline = subject != null || action is WorkspaceWriteAction.FeishuMessage
    val label = when {
        multiline -> R.string.ui_workspace_content
        action is WorkspaceWriteAction.GoogleDriveFile -> R.string.ui_workspace_name
        else -> R.string.ui_workspace_title
    }
    OutlinedTextField(body, {
        if (it.length <= (if (multiline) 8000 else if (action is WorkspaceWriteAction.GoogleDriveFile) 255 else 500)) {
            change(action.edited(it, subject))
        }
    }, Modifier.fillMaxWidth(), enabled = editable, singleLine = !multiline, maxLines = if (multiline) 6 else 1,
        label = { Text(stringResource(label)) })
    val redacted = remember(subject, body) { listOfNotNull(subject, body).map(OutboundPrivacyGateway::redact) }
    if (redacted.any { it.modified }) {
        FieldLabel(R.string.ui_workspace_redacted, redacted.joinToString("\n") { it.text })
    }
}

@Composable
private fun FieldLabel(label: Int, value: String) {
    Column {
        Text(stringResource(label), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

private fun WorkspaceWriteAction.badge() = when (kind) {
    WorkspaceWriteKind.SEND_MESSAGE -> R.string.ui_workspace_message
    WorkspaceWriteKind.CREATE_TASK -> if (this is WorkspaceWriteAction.DingTalkTodo) R.string.ui_workspace_todo else R.string.ui_workspace_task
    WorkspaceWriteKind.CREATE_EVENT -> R.string.ui_workspace_event
    WorkspaceWriteKind.CREATE_DRAFT -> R.string.ui_workspace_draft
    WorkspaceWriteKind.SEND_EMAIL -> R.string.ui_workspace_send
    WorkspaceWriteKind.CREATE_FILE -> R.string.ui_workspace_file
    WorkspaceWriteKind.CREATE_PAGE -> error("Unsupported action")
}

private fun WorkspaceWriteAction.range(): Pair<String, String>? {
    val formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss XXX").withZone(ZoneId.systemDefault())
    val (start, end) = when (this) {
        is WorkspaceWriteAction.FeishuCalendarEvent -> Instant.ofEpochSecond(startTimestampSec) to Instant.ofEpochSecond(endTimestampSec)
        is WorkspaceWriteAction.DingTalkCalendarEvent -> OffsetDateTime.parse(startIso).toInstant() to OffsetDateTime.parse(endIso).toInstant()
        is WorkspaceWriteAction.GoogleCalendarEvent -> OffsetDateTime.parse(startIso).toInstant() to OffsetDateTime.parse(endIso).toInstant()
        else -> return null
    }
    return formatter.format(start) to formatter.format(end)
}

private fun WorkspaceWriteAction.subjectField() = when (this) {
    is WorkspaceWriteAction.GoogleGmailSend -> subject
    is WorkspaceWriteAction.GoogleGmailDraft -> subject
    else -> null
}

private fun WorkspaceWriteAction.bodyField() = when (this) {
    is WorkspaceWriteAction.GoogleGmailSend -> body
    is WorkspaceWriteAction.GoogleGmailDraft -> body
    is WorkspaceWriteAction.FeishuCalendarEvent -> summary
    is WorkspaceWriteAction.DingTalkCalendarEvent -> summary
    is WorkspaceWriteAction.GoogleCalendarEvent -> summary
    else -> content
}

internal fun WorkspaceWriteAction.edited(value: String, mailSubject: String?): WorkspaceWriteAction = when (this) {
    is WorkspaceWriteAction.FeishuMessage -> copy(text = value)
    is WorkspaceWriteAction.FeishuTask -> copy(summary = value)
    is WorkspaceWriteAction.FeishuCalendarEvent -> copy(summary = value)
    is WorkspaceWriteAction.DingTalkTodo -> copy(subject = value)
    is WorkspaceWriteAction.DingTalkCalendarEvent -> copy(summary = value)
    is WorkspaceWriteAction.GoogleCalendarEvent -> copy(summary = value)
    is WorkspaceWriteAction.GoogleDriveFile -> copy(name = value)
    is WorkspaceWriteAction.GoogleGmailSend -> copy(subject = checkNotNull(mailSubject), body = value)
    is WorkspaceWriteAction.GoogleGmailDraft -> copy(subject = checkNotNull(mailSubject), body = value)
    else -> error("Unsupported action")
}
