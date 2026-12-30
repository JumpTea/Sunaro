// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.connectors

import io.sunaro.app.core.connectors.oauth.ConnectorCatalog
import io.sunaro.app.core.connectors.oauth.OAuthConnector
import io.sunaro.app.core.connectors.providers.WorkspaceWriteAction

/** Always derive the scope from the actual typed action, never from chat or a UI-supplied scope. */
internal val WorkspaceWriteAction.approvalActionId: String?
    get() = when (this) {
        is WorkspaceWriteAction.FeishuMessage -> "send-message"
        is WorkspaceWriteAction.FeishuTask -> "update-task"
        is WorkspaceWriteAction.DingTalkTodo -> "update-todo"
        is WorkspaceWriteAction.FeishuCalendarEvent, is WorkspaceWriteAction.DingTalkCalendarEvent -> "update-calendar"
        is WorkspaceWriteAction.GoogleGmailDraft -> "modify-mail"
        is WorkspaceWriteAction.GoogleGmailSend -> "send-mail"
        is WorkspaceWriteAction.GoogleCalendarEvent -> "write-events"
        is WorkspaceWriteAction.GoogleDriveFile -> "edit-app-files"
        is WorkspaceWriteAction.SlackMessage, is WorkspaceWriteAction.NotionPage -> null
    }

// offline_access enables refresh, not data access. DingTalk business grants live in the tenant console.
internal fun OAuthConnector.workspaceScopes(write: WorkspaceWriteAction? = null): Set<String> {
    val action = write?.let {
        require(it.provider.id == id)
        approvalActions.single { entry -> entry.id == it.approvalActionId }
    }
    if (id == ConnectorCatalog.DINGTALK) return readOnlyActions.first().scopes.toSet()
    return (readOnlyActions.flatMap { it.scopes } + action?.scopes.orEmpty()).toSet()
}
