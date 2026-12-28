// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.connectors

import io.sunaro.app.R
import io.sunaro.app.uiString
import io.sunaro.app.core.connectors.oauth.ConnectorSetupState
import io.sunaro.app.core.mail.MailAccount
import io.sunaro.app.core.mail.MailCheck
import io.sunaro.app.core.world.DiscoveryIssue
import io.sunaro.app.core.world.DiscoveryState
import io.sunaro.app.core.world.PhysicalNode
import io.sunaro.app.core.world.WorldProtocol
import io.sunaro.app.core.world.homeAssistantMessage
import io.sunaro.app.core.world.isOfflineOrUnavailable

enum class ConnectorAuthState {
    CONNECTED,
    LIMITED,
    NEEDS_REAUTH,
    PAUSED,
    OFFLINE,
    DISCONNECTED
}

data class ConnectorScopeInfo(
    val title: String,
    val authState: ConnectorAuthState,
    val statusLabel: String,
    val readScope: String,
    val writeScope: String,
    val reauthHint: String? = null
) {
    fun compactSummary(): String = listOfNotNull(readScope, writeScope, reauthHint).joinToString(" · ")
}

object ConnectorScopes {
    internal fun mailScope(
        accounts: List<MailAccount>,
        unavailable: Int = 0,
        failed: Boolean = false
    ): ConnectorScopeInfo {
        if (failed || (accounts.isEmpty() && unavailable > 0)) {
            return ConnectorScopeInfo(
                title = uiString(R.string.ui_scope_mail),
                authState = ConnectorAuthState.NEEDS_REAUTH,
                statusLabel = uiString(R.string.ui_scope_reauthorization_required),
                readScope = uiString(R.string.ui_scope_read_access_unavailable),
                writeScope = uiString(R.string.ui_scope_write_access_unavailable),
                reauthHint = uiString(R.string.ui_scope_cannot_read_local_credentials_unlock)
            )
        }
        if (accounts.isEmpty()) {
            return ConnectorScopeInfo(
                title = uiString(R.string.ui_scope_mail),
                authState = ConnectorAuthState.DISCONNECTED,
                statusLabel = uiString(R.string.ui_scope_disconnected),
                readScope = uiString(R.string.ui_scope_no_inbox_connected),
                writeScope = uiString(R.string.ui_scope_sending_disabled)
            )
        }
        val active = accounts.filterNot { it.paused }
        if (active.isEmpty()) {
            return ConnectorScopeInfo(
                title = uiString(R.string.ui_scope_mail),
                authState = ConnectorAuthState.PAUSED,
                statusLabel = uiString(R.string.ui_scope_paused),
                readScope = uiString(R.string.ui_scope_reading_paused),
                writeScope = uiString(R.string.ui_scope_sending_paused)
            )
        }
        val canRead = active.any { it.incoming == MailCheck.OK }
        val canWrite = active.any { it.outgoing == MailCheck.OK }
        val rejected = active.any {
            it.incoming == MailCheck.REJECTED || it.outgoing == MailCheck.REJECTED
        } || unavailable > 0
        val networkIssue = !rejected && active.any {
            it.incoming != MailCheck.OK || it.outgoing != MailCheck.OK
        }
        val (authState, statusLabel) = when {
            rejected -> ConnectorAuthState.NEEDS_REAUTH to uiString(R.string.ui_scope_reauthorization_required)
            canRead && canWrite && !networkIssue && active.size == accounts.size ->
                ConnectorAuthState.CONNECTED to uiString(R.string.ui_scope_ready)
            else -> ConnectorAuthState.LIMITED to uiString(R.string.ui_scope_limited)
        }
        return ConnectorScopeInfo(
            title = uiString(R.string.ui_scope_mail),
            authState = authState,
            statusLabel = statusLabel,
            readScope = if (canRead) uiString(R.string.ui_scope_verified_inbox_access) else uiString(R.string.ui_scope_inbox_verification_failed),
            writeScope = if (canWrite) uiString(R.string.ui_scope_draft_send_with_confirmation) else uiString(R.string.ui_scope_no_permission_send),
            reauthHint = if (rejected) uiString(R.string.ui_scope_reauthorize_rejected_unreadable_mail_accounts) else null
        )
    }

    internal fun mailAccountScopeLabel(account: MailAccount): String {
        if (account.paused) return uiString(R.string.ui_scope_paused_no_read_write_access)
        val incoming = when (account.incoming) {
            MailCheck.OK -> uiString(R.string.ui_scope_inbox_readable)
            MailCheck.REJECTED -> uiString(R.string.ui_scope_reauthorize_incoming_mail)
            else -> uiString(R.string.ui_scope_limited_inbox_access)
        }
        val outgoing = when (account.outgoing) {
            MailCheck.OK -> uiString(R.string.ui_scope_send_with_confirmation)
            MailCheck.REJECTED -> uiString(R.string.ui_scope_reauthorize_outgoing_mail)
            else -> uiString(R.string.ui_scope_sending_limited)
        }
        return "$incoming · $outgoing"
    }

    fun calendarScope(hasReadPermission: Boolean): ConnectorScopeInfo = if (hasReadPermission) {
        ConnectorScopeInfo(
            title = uiString(R.string.ui_scope_calendar),
            authState = ConnectorAuthState.CONNECTED,
            statusLabel = uiString(R.string.ui_scope_read_access_granted),
            readScope = uiString(R.string.ui_scope_read_events_availability),
            writeScope = uiString(R.string.ui_scope_edit_drafts_calendar_save_manually)
        )
    } else {
        ConnectorScopeInfo(
            title = uiString(R.string.ui_scope_calendar),
            authState = ConnectorAuthState.NEEDS_REAUTH,
            statusLabel = uiString(R.string.ui_scope_calendar_access_required),
            readScope = uiString(R.string.ui_scope_no_permission_read_calendar),
            writeScope = uiString(R.string.ui_scope_open_drafts_calendar_only),
            reauthHint = uiString(R.string.ui_scope_allow_calendar_access_find_openings)
        )
    }

    fun smartHomeScope(
        homeEnabled: Boolean,
        nodes: List<PhysicalNode>,
        discovery: DiscoveryState
    ): ConnectorScopeInfo {
        val offline = nodes.count { it.isOfflineOrUnavailable() }
        val dupGroups = nodes.groupingBy { it.name.trim().lowercase() }.eachCount().count { it.value > 1 }
        val haFail = discovery.failures[WorldProtocol.HOME_ASSISTANT]
        return when {
            haFail in setOf(DiscoveryIssue.TOKEN, DiscoveryIssue.ACCESS) -> ConnectorScopeInfo(
                title = uiString(R.string.ui_scope_smart_home),
                authState = ConnectorAuthState.NEEDS_REAUTH,
                statusLabel = uiString(R.string.ui_scope_reauthorization_required),
                readScope = uiString(R.string.ui_scope_credentials_expired_cannot_read_devices),
                writeScope = uiString(R.string.ui_scope_control_locked_reconnect_confirm_each),
                reauthHint = discovery.homeAssistantMessage()
            )
            haFail != null -> ConnectorScopeInfo(
                title = uiString(R.string.ui_scope_smart_home),
                authState = ConnectorAuthState.OFFLINE,
                statusLabel = uiString(R.string.ui_scope_connection_error),
                readScope = uiString(R.string.ui_scope_refresh_failed_cached_devices, nodes.size),
                writeScope = uiString(R.string.ui_scope_device_controls_unavailable_offline),
                reauthHint = discovery.homeAssistantMessage()
            )
            !homeEnabled && nodes.isEmpty() -> ConnectorScopeInfo(
                title = uiString(R.string.ui_scope_smart_home),
                authState = ConnectorAuthState.DISCONNECTED,
                statusLabel = uiString(R.string.ui_scope_disconnected),
                readScope = uiString(R.string.ui_scope_no_devices_connected),
                writeScope = uiString(R.string.ui_scope_confirm_each_action_after_connecting)
            )
            offline > 0 || dupGroups > 0 -> ConnectorScopeInfo(
                title = uiString(R.string.ui_scope_smart_home),
                authState = ConnectorAuthState.LIMITED,
                statusLabel = if (offline > 0) uiString(R.string.ui_scope_partially_offline) else uiString(R.string.ui_scope_duplicate_names),
                readScope = uiString(R.string.ui_scope_devices_found_offline, nodes.size, offline,
                    if (dupGroups > 0) uiString(R.string.ui_scope_duplicate_name_groups, dupGroups) else ""),
                writeScope = uiString(R.string.ui_scope_confirm_each_light_switch_scene)
            )
            else -> ConnectorScopeInfo(
                title = uiString(R.string.ui_scope_smart_home),
                authState = ConnectorAuthState.CONNECTED,
                statusLabel = uiString(R.string.ui_scope_connected),
                readScope = uiString(R.string.ui_scope_read_status_devices, nodes.size),
                writeScope = uiString(R.string.ui_scope_confirm_each_light_switch_scene)
            )
        }
    }

    fun oauthScope(tile: OAuthAppTile): ConnectorScopeInfo {
        val authState = when {
            tile.needsReauth -> ConnectorAuthState.NEEDS_REAUTH
            tile.connected -> ConnectorAuthState.CONNECTED
            tile.statusLabel in setOf("等待授权", "正在刷新授权") -> ConnectorAuthState.LIMITED
            else -> ConnectorAuthState.DISCONNECTED
        }
        val statusLabel = when {
            tile.needsReauth -> uiString(R.string.ui_scope_reauthorization_required)
            tile.connected -> uiString(R.string.ui_scope_connected)
            tile.statusLabel == "等待授权" -> uiString(R.string.ui_oauth_pending)
            tile.statusLabel == "正在刷新授权" -> uiString(R.string.ui_oauth_refreshing)
            tile.setupState == ConnectorSetupState.READY -> uiString(R.string.ui_scope_ready_authorize)
            tile.setupState == ConnectorSetupState.NEEDS_BROKER -> uiString(R.string.ui_scope_server_proxy_required)
            else -> uiString(R.string.ui_scope_setup_needed)
        }
        val readScope = uiString(R.string.ui_scope_read_only_actions, tile.readOnlyCount.coerceAtLeast(0))
        val writeScope = if (tile.approvalCount > 0) uiString(R.string.ui_scope_write_actions_requiring_individual_approval, tile.approvalCount)
            else uiString(R.string.ui_scope_no_write_access)
        val reauthHint = if (tile.needsReauth) uiString(R.string.ui_scope_authorization_expired_revoked_reauthorize) else null
        return ConnectorScopeInfo(
            title = tile.displayName,
            authState = authState,
            statusLabel = statusLabel,
            readScope = readScope,
            writeScope = writeScope,
            reauthHint = reauthHint
        )
    }
}
