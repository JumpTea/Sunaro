// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.connectors

import io.sunaro.app.R
import io.sunaro.app.uiString
import io.sunaro.app.core.mail.MailAccount
import io.sunaro.app.core.mail.MailCheck
import io.sunaro.app.core.world.DiscoveryState
import io.sunaro.app.core.world.NodeKind
import io.sunaro.app.core.world.PhysicalNode
import io.sunaro.app.core.world.isOfflineOrUnavailable

internal enum class CoreLoopKind(private val labelRes: Int) {
    MAIL(R.string.ui_scope_mail), CALENDAR(R.string.ui_scope_calendar), NOTEBOOK(R.string.ui_health_notebook), TASKS(R.string.ui_health_tasks), SMART_HOME(R.string.ui_scope_smart_home);

    val displayName get() = uiString(labelRes)
}

internal enum class CoreLoopStatus(private val labelRes: Int) {
    READY(R.string.ui_health_ready), READ_ONLY(R.string.ui_health_read_only), NEEDS_AUTH(R.string.ui_health_awaiting_authorization), NEEDS_REAUTH(R.string.ui_scope_reauthorization_required),
    PARTIAL_OFFLINE(R.string.ui_scope_partially_offline), UNCONFIGURED(R.string.ui_scope_disconnected);

    val label get() = uiString(labelRes)
}

internal data class CoreLoopHealth(
    val loop: CoreLoopKind,
    val status: CoreLoopStatus,
    val summary: String,
    val nextStep: String,
    val label: String = status.label
)

internal data class FiveLoopHealthReport(val loops: List<CoreLoopHealth>, val paused: Boolean) {
    operator fun get(loop: CoreLoopKind) = loops.first { it.loop == loop }
    val readyCount get() = loops.count { it.status == CoreLoopStatus.READY }
    val attentionCount get() = loops.count {
        it.status == CoreLoopStatus.NEEDS_AUTH || it.status == CoreLoopStatus.NEEDS_REAUTH ||
            it.status == CoreLoopStatus.PARTIAL_OFFLINE
    }
}

/** Only aggregate counts and fixed copy leave this snapshot. No live probes, content or identifiers. */
internal object FiveLoopHealth {
    fun evaluate(
        mailAccounts: List<MailAccount>,
        calendarGranted: Boolean,
        noteCount: Int,
        pendingTaskCount: Int,
        worldNodes: List<PhysicalNode>,
        paused: Boolean = false,
        mailUnavailable: Int = 0,
        mailFailed: Boolean = false,
        homeEnabled: Boolean = false,
        homeDiscovery: DiscoveryState = DiscoveryState()
    ): FiveLoopHealthReport {
        if (paused) {
            val loops = CoreLoopKind.entries.map { loop ->
                CoreLoopHealth(loop, CoreLoopStatus.READ_ONLY, uiString(R.string.ui_health_nim_is_paused), uiString(R.string.ui_health_resume_nim_check, loop.displayName), uiString(R.string.ui_scope_paused))
            }
            return FiveLoopHealthReport(loops, paused = true)
        }
        val notes = noteCount.coerceAtLeast(0)
        val tasks = pendingTaskCount.coerceAtLeast(0)
        val calendar = if (calendarGranted) {
            CoreLoopHealth(CoreLoopKind.CALENDAR, CoreLoopStatus.READ_ONLY,
                uiString(R.string.ui_health_calendar_access_granted_save_events), uiString(R.string.ui_health_try_am_i_free_tomorrow))
        } else {
            CoreLoopHealth(CoreLoopKind.CALENDAR, CoreLoopStatus.NEEDS_AUTH,
                uiString(R.string.ui_health_cannot_read_calendar_yet), uiString(R.string.ui_health_allow_access_when_checking_availability))
        }
        // An empty notebook or agenda is still usable without account setup.
        val notebook = CoreLoopHealth(CoreLoopKind.NOTEBOOK, CoreLoopStatus.READY,
            uiString(R.string.ui_health_local_notes, notes), if (notes == 0) uiString(R.string.ui_health_create_first_note) else uiString(R.string.ui_health_search_by_title_notebook))
        val agenda = CoreLoopHealth(CoreLoopKind.TASKS, CoreLoopStatus.READY,
            uiString(R.string.ui_health_unfinished_tasks, tasks), if (tasks == 0) uiString(R.string.ui_health_extract_tasks_from_an_email) else uiString(R.string.ui_health_try_my_todos))
        return FiveLoopHealthReport(listOf(
            mail(mailAccounts, mailUnavailable.coerceAtLeast(0), mailFailed), calendar, notebook, agenda,
            home(worldNodes, homeEnabled, homeDiscovery)
        ), paused = false)
    }

    private fun mail(accounts: List<MailAccount>, unavailable: Int, failed: Boolean): CoreLoopHealth {
        val loop = CoreLoopKind.MAIL
        val scope = ConnectorScopes.mailScope(accounts, unavailable, failed)
        if (failed) return CoreLoopHealth(loop, CoreLoopStatus.NEEDS_REAUTH,
            uiString(R.string.ui_health_cannot_read_local_credentials), uiString(R.string.ui_health_unlock_phone_retry))
        if (unavailable > 0) return CoreLoopHealth(loop, CoreLoopStatus.NEEDS_REAUTH,
            uiString(R.string.ui_health_cannot_read_credentials_accounts, unavailable), uiString(R.string.ui_health_unlock_retry_reauthorize))
        val active = accounts.filterNot { it.paused }
        val read = active.count { it.incoming == MailCheck.OK }
        val write = active.count { it.outgoing == MailCheck.OK }
        val checks = uiString(R.string.ui_health_last_check_accounts_can_receive, accounts.size, read, write)
        return when (scope.authState) {
            ConnectorAuthState.DISCONNECTED -> CoreLoopHealth(loop, CoreLoopStatus.UNCONFIGURED,
                uiString(R.string.ui_health_no_mailbox_linked), uiString(R.string.ui_health_choose_connect_mail_add_an))
            ConnectorAuthState.PAUSED -> CoreLoopHealth(loop, CoreLoopStatus.READ_ONLY,
                uiString(R.string.ui_health_all_accounts_paused, accounts.size), uiString(R.string.ui_health_resume_an_account_manage_mail), uiString(R.string.ui_scope_paused))
            ConnectorAuthState.NEEDS_REAUTH -> CoreLoopHealth(loop, CoreLoopStatus.NEEDS_REAUTH,
                checks, uiString(R.string.ui_health_reauthorize_rejected_accounts_manage_mail))
            ConnectorAuthState.CONNECTED -> CoreLoopHealth(loop, CoreLoopStatus.READY,
                checks, uiString(R.string.ui_health_read_draft_emails_confirm_before))
            ConnectorAuthState.LIMITED, ConnectorAuthState.OFFLINE -> when {
                read > 0 && write == 0 -> CoreLoopHealth(loop, CoreLoopStatus.READ_ONLY,
                    checks, uiString(R.string.ui_health_check_outgoing_settings_manage_mail))
                else -> CoreLoopHealth(loop, CoreLoopStatus.PARTIAL_OFFLINE, checks,
                    if (active.size < accounts.size) uiString(R.string.ui_health_check_paused_accounts_manage_mail) else uiString(R.string.ui_health_check_network_verify_accounts_again),
                    uiString(R.string.ui_scope_limited))
            }
        }
    }

    private fun home(nodes: List<PhysicalNode>, enabled: Boolean, discovery: DiscoveryState): CoreLoopHealth {
        val loop = CoreLoopKind.SMART_HOME
        val scope = ConnectorScopes.smartHomeScope(enabled, nodes, discovery)
        val offline = nodes.count { it.isOfflineOrUnavailable() }
        val count = nodes.size
        return when {
            scope.authState == ConnectorAuthState.NEEDS_REAUTH -> CoreLoopHealth(loop, CoreLoopStatus.NEEDS_REAUTH,
                uiString(R.string.ui_health_home_access_expired_cached_devices, count), uiString(R.string.ui_health_reauthorize_smart_home))
            discovery.failures.isNotEmpty() -> CoreLoopHealth(loop, CoreLoopStatus.PARTIAL_OFFLINE,
                uiString(R.string.ui_health_connections_failed_refresh_saved_devices, discovery.failures.size, count), uiString(R.string.ui_health_check_connections_refresh), uiString(R.string.ui_scope_connection_error))
            discovery.loading -> CoreLoopHealth(loop, CoreLoopStatus.READ_ONLY,
                uiString(R.string.ui_health_refreshing_saved_devices, count), uiString(R.string.ui_health_wait_refresh_finish), uiString(R.string.ui_health_refreshing))
            count == 0 -> CoreLoopHealth(loop, CoreLoopStatus.UNCONFIGURED, uiString(R.string.ui_health_no_devices_found),
                if (enabled) uiString(R.string.ui_health_refresh_devices_smart_home) else uiString(R.string.ui_health_add_connection_smart_home),
                if (enabled) uiString(R.string.ui_health_awaiting_discovery) else uiString(R.string.ui_scope_disconnected))
            offline > 0 -> CoreLoopHealth(loop, CoreLoopStatus.PARTIAL_OFFLINE,
                uiString(R.string.ui_health_devices_found_offline_unknown, count, offline), uiString(R.string.ui_health_check_power_network_then_refresh),
                if (offline == count) uiString(R.string.ui_health_all_unavailable) else uiString(R.string.ui_scope_partially_offline))
            scope.authState == ConnectorAuthState.LIMITED -> CoreLoopHealth(loop, CoreLoopStatus.READ_ONLY,
                uiString(R.string.ui_health_devices_found_with_duplicate_names, count), uiString(R.string.ui_health_check_device_ids_rename_devices), uiString(R.string.ui_scope_duplicate_names))
            nodes.none { it.kind == NodeKind.LIGHT || it.kind == NodeKind.SWITCH || it.kind == NodeKind.SCENE } ->
                CoreLoopHealth(loop, CoreLoopStatus.READ_ONLY,
                    uiString(R.string.ui_health_devices_found_without_lights_switches, count), uiString(R.string.ui_health_view_device_status))
            else -> CoreLoopHealth(loop, CoreLoopStatus.READY,
                uiString(R.string.ui_health_devices_found, count), uiString(R.string.ui_health_refresh_status_confirm_before_controlling))
        }
    }
}
