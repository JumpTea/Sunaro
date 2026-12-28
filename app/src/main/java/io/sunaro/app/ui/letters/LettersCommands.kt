// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import io.sunaro.app.uiString
import io.sunaro.app.R
import androidx.compose.ui.res.stringResource
import io.sunaro.app.core.mail.localResult
import io.sunaro.app.core.connectors.NimHome
import io.sunaro.app.core.world.homeAssistantMessage
import io.sunaro.app.core.connectors.NimConnectorCommands
import io.sunaro.app.core.mail.NimPlan
import io.sunaro.app.core.mail.HomeMailRequest
import io.sunaro.app.core.brain.AgentIntent
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import androidx.compose.material3.*
import androidx.compose.runtime.*
import io.sunaro.app.core.letters.*
import io.sunaro.app.ui.panels.*
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.core.CoreSettings
import io.sunaro.app.core.profile.UserProfileBase
import io.sunaro.app.core.world.PhysicalNode
import io.sunaro.app.core.world.DiscoveryState
import io.sunaro.app.core.connectors.extract.MailFormPreview
import io.sunaro.app.core.connectors.extract.TripItinerary
import kotlinx.coroutines.CoroutineScope

internal class MailPreviews(val form: MailFormPreview?, val trip: TripItinerary?)

internal data class PendingChat(
    val at: Long, val text: String, val before: Letter?, val privateInput: Boolean, val token: Long, val skill: Boolean
) {
    fun recorded(messages: List<Letter>) = messages.lastOrNull { it.mine }?.let {
        it !== before && it.text == text.trim()
    } == true
}

@Composable
internal fun rememberMailPreviews(connector: ConnectorChat): MailPreviews {
    val mailFormPreview = remember(connector.selected?.header?.subject, connector.body?.text) {
        val subject = connector.selected?.header?.subject.orEmpty()
        val bodyText = connector.body?.text.orEmpty()
        if (bodyText.isBlank()) null
        else io.sunaro.app.core.connectors.extract.MailFormExtractor.extract(subject, bodyText)
    }
    val mailTripItinerary = remember(connector.selected?.header?.subject, connector.body?.text) {
        val subject = connector.selected?.header?.subject.orEmpty()
        val bodyText = connector.body?.text.orEmpty()
        if (bodyText.isBlank()) null
        else io.sunaro.app.core.connectors.extract.TripItineraryExtractor.extract(subject, bodyText)
    }
    return MailPreviews(mailFormPreview, mailTripItinerary)
}

/** Each composition captures the current grant and keeps live reads of the same state delegates. */
internal class LettersCommands(
    private val panels: LettersPanels,
    private val vm: SunaroViewModel,
    private val connector: ConnectorChat,
    private val turnScope: CoroutineScope,
    boxState: State<Mailbox>,
    settingsState: State<CoreSettings>,
    profileBaseState: State<UserProfileBase>,
    private val config: LetterAccess,
    private val connected: Boolean,
    private val morning: BriefState?,
    devicesState: State<List<PhysicalNode>>,
    discoveryState: State<DiscoveryState>,
    feedbackState: MutableState<ConnectorChat.Turn?>,
    homeRequestState: MutableState<Pair<String, NimHome>?>,
    manageHomeState: MutableState<Boolean>,
    previews: MailPreviews
) {
    private val mailFormPreview = previews.form
    private val mailTripItinerary = previews.trip
    private val service = vm.core.letters
    private val connectorHub = vm.core.connectorHub
    private val box by boxState
    private val settings by settingsState
    private val profileBase by profileBaseState
    private val devices by devicesState
    private val discovery by discoveryState
    private var feedback by feedbackState
    private var homeRequest by homeRequestState
    private var manageHome by manageHomeState
    private val revision = box.pauseRevision

    fun handleCapability(text: String): Boolean {
        if (connector.editing || connector.writing || connector.capture != null || box.paused) return false
        val item = vm.chatCapability(text) ?: return false
        feedback = ConnectorChat.Turn(text, "", System.currentTimeMillis(), capability = item)
        return true
    }

    /** Reviewable shortcut drafts bypass every local command parser and model tool inference. */
    fun sendSkill(text: String, recipient: ProjectRecipient?): Boolean {
        val error = when {
            box.paused || connector.active || !AgentIntent.shareable(text) ->
                R.string.ui_letters_screen_kept_device_try_read_first
            recipient == null -> R.string.ui_letters_screen_no_chat_model_connected_mail
            service.continueChat(text, recipient, profileGeneration = profileBase.generation, textOnly = true) -> return true
            else -> R.string.ui_letters_screen_model_busy_access_changed_text
        }
        vm.showBanner(uiString(error))
        return false
    }

    fun acceptConnector(text: String, request: HomeMailRequest?, intent: AgentIntent? = null) =
        connector.accept(text, request, intent) { action ->
            action.localResult(service.state.value) { NimHome.describeDevices(vm.worldNodes.value) }
        }

    private fun handleHome(words: String, command: NimHome) {
        if (homeRequest != null || panels.homeWorking != null || connector.editing) {
            vm.showBanner(uiString(R.string.ui_letters_commands_finish_current_confirmation_email_draft))
            return
        }
        if (command !in listOf(NimHome.Manage, NimHome.ListDevices) && !service.canAct(revision)) {
            feedback = ConnectorChat.Turn(words, uiString(R.string.ui_letters_commands_resume_nim_control_devices), System.currentTimeMillis())
            return
        }
        val answer = when (command) {
            NimHome.Manage -> { manageHome = true; return }
            NimHome.ListDevices -> {
                val list = io.sunaro.app.core.mail.NimPlan.Devices.localResult(box) { NimHome.describeDevices(devices) }
                val issue = discovery.homeAssistantMessage()
                if (issue != null && devices.isNotEmpty()) uiString(R.string.ui_letters_commands_nconnection_tip, list, issue)
                else if (issue != null) "$list\n$issue"
                else list
            }
            NimHome.Missing -> NimHome.missingLightsNotice(words, devices, discovery)
            is NimHome.Lights, is NimHome.Device -> {
                homeRequest = words to command
                return
            }
        }
        feedback = ConnectorChat.Turn(words, answer, System.currentTimeMillis())
    }

    @Composable
    fun HomeDialogs() {
        if (manageHome) SunaroSheet(uiString(R.string.ui_letters_commands_smart_home), { manageHome = false }) {
            io.sunaro.app.ui.home.StatusBanner(vm)
            io.sunaro.app.ui.settings.WorldSettingsSection(vm)
        }
        homeRequest?.let { pendingHome ->
            val (words, command) = pendingHome
            LaunchedEffect(pendingHome, box.paused, connector.editing) {
                val unavailableNow = box.paused || connector.editing
                if (!unavailableNow) kotlinx.coroutines.delay(io.sunaro.app.core.world.ConfirmationWindow.LIFETIME_MS)
                if (homeRequest === pendingHome) {
                    homeRequest = null
                    val reason = if (unavailableNow) uiString(R.string.ui_letters_commands_canceled_no_device_action_taken) else uiString(R.string.ui_letters_commands_confirmation_expired_no_device_action)
                    feedback = ConnectorChat.Turn(words, reason, System.currentTimeMillis())
                }
            }
            fun answer(action: suspend () -> String) {
                if (homeRequest !== pendingHome || panels.homeWorking != null) return
                homeRequest = null
                if (!service.canAct(revision) || connector.editing) {
                    feedback = ConnectorChat.Turn(words, uiString(R.string.ui_letters_commands_canceled_no_device_action_taken), System.currentTimeMillis())
                    return
                }
                panels.homeWorking = turnScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                    try {
                        if (!service.canAct(revision)) return@launch
                        val result = try { action() }
                            catch (e: kotlinx.coroutines.CancellationException) { throw e }
                            catch (_: Exception) { uiString(R.string.ui_letters_commands_action_incomplete_check_device_connection) }
                        feedback = ConnectorChat.Turn(words, result, System.currentTimeMillis())
                    } finally {
                        if (panels.homeWorking === coroutineContext[Job]) panels.homeWorking = null
                    }
                }
                panels.homeWorking?.start()
            }
            fun cancel() { homeRequest = null; feedback = ConnectorChat.Turn(words, uiString(R.string.ui_letters_commands_canceled_no_device_action_taken), System.currentTimeMillis()) }
            when (command) {
                is NimHome.Lights -> SunaroSheet(uiString(R.string.ui_letters_commands_confirm_lighting_change), ::cancel) {
                    io.sunaro.app.ui.home.LightChoices(command.request, devices, discovery.loading, {
                        homeRequest = null
                        manageHome = true
                    }) { lamp, _ ->
                        if (lamp == null) cancel()
                        else answer { vm.core.controlDispatcher.confirmLamp(command.request, lamp) }
                    }
                }
                is NimHome.Device -> AlertDialog(onDismissRequest = ::cancel, title = { Text(stringResource(R.string.ui_letters_commands_confirm_smart_home_action)) },
                    text = { Text(command.request.label) },
                    confirmButton = { TextButton(enabled = !discovery.loading && !box.paused, onClick = {
                        answer { vm.core.controlDispatcher.confirm(command.request) }
                    }) { Text(stringResource(R.string.ui_letters_commands_confirm)) } },
                    dismissButton = { TextButton(onClick = ::cancel) { Text(stringResource(R.string.ui_capture_sheet_cancel)) } })
                else -> Unit
            }
        }
    }

    private fun taskQuery(text: String) {
        val followup = NimConnectorCommands.parse(text) == NimConnectorCommands.ConnectorCommand.ProactiveCheck
        val status = vm.core.connectorHub.overview.value
        val report = when {
            followup -> ""
            box.paused -> uiString(R.string.ui_letters_commands_nim_paused)
            box.meeting != null -> uiString(R.string.ui_letters_commands_review_pending_meeting_confirm_you)
            status.activeWorkflowCount > 0 -> uiString(R.string.ui_letters_commands_workflows_active_steps_awaiting_confirmation, status.activeWorkflowCount, status.pendingApprovalCount)
            else -> uiString(R.string.ui_letters_commands_no_cross_app_actions_progress)
        }
        feedback = ConnectorChat.Turn(text, report, System.currentTimeMillis(), followup = followup)
    }
    private fun handleMemoryCommand(words: String, cmd: NimMemoryCommand) {
        when (cmd) {
            NimMemoryCommand.MANAGE -> { panels.memories = true; return }
            NimMemoryCommand.EXPLAIN -> {
                val facts = vm.core.memory.profile.value.facts
                val audit = NimMemoryAudit.inspect(
                    box.memory, config, facts, settings.access.shares("MAIN"), box.currentGuidance(),
                    profileBase = if (connected && !box.paused) profileBase else profileBase.copy(
                        sharePolicy = profileBase.sharePolicy.copy(nim = false))
                )
                feedback = ConnectorChat.Turn(words, NimMemoryAudit.formatExplanation(audit), System.currentTimeMillis())
            }
            NimMemoryCommand.REVOKE_SHARING -> {
                when {
                    box.paused -> feedback = ConnectorChat.Turn(words, uiString(R.string.ui_letters_commands_resume_nim_change_memory_sharing), System.currentTimeMillis())
                    !box.memory.active(config) -> feedback = ConnectorChat.Turn(words, uiString(R.string.ui_letters_commands_no_active_shared_memories), System.currentTimeMillis())
                    !box.memory.shareHome && !box.memory.shareWithHome && box.memory.links.isEmpty() ->
                        feedback = ConnectorChat.Turn(words, uiString(R.string.ui_letters_commands_no_home_memories_are_being), System.currentTimeMillis())
                    else -> turnScope.launch {
                        val ok = service.updateMemory(box.memory, config) { it.revokeAllSharing() }
                        feedback = ConnectorChat.Turn(
                            words,
                            if (ok) uiString(R.string.ui_letters_commands_all_home_memory_sharing_revoked)
                            else uiString(R.string.ui_letters_commands_could_not_update_sharing_try),
                            System.currentTimeMillis()
                        )
                    }
                }
            }
        }
    }
    private fun handleRoutineCommand(words: String, cmd: RoutineCommand) {
        when (cmd) {
            RoutineCommand.OpenPanel -> panels.showRoutines = true
            is RoutineCommand.SaveRule -> {
                if (box.paused) {
                    feedback = ConnectorChat.Turn(words, uiString(R.string.ui_letters_commands_resume_nim_save_routines), System.currentTimeMillis())
                } else {
                    val now = System.currentTimeMillis()
                    val routine = NimRoutine(
                        title = cmd.title,
                        schedule = cmd.schedule,
                        steps = cmd.steps,
                        createdAt = now
                    )
                    turnScope.launch {
                        val ok = service.tools.saveRoutine(routine)
                        feedback = ConnectorChat.Turn(
                            words,
                            if (ok) NimRoutines.formatSavedReply(routine.normalized())
                            else uiString(R.string.ui_letters_commands_could_not_save_check_duplicate),
                            System.currentTimeMillis()
                        )
                    }
                }
            }
            is RoutineCommand.DryRun -> {
                val target = NimRoutines.matchRoutine(box.routines, cmd.query)
                if (target == null) {
                    feedback = ConnectorChat.Turn(
                        words,
                        uiString(R.string.ui_letters_commands_no_unique_match_say_manage),
                        System.currentTimeMillis()
                    )
                } else {
                    val now = System.currentTimeMillis()
                    val tier = effectiveRoutineTier(config)
                    val report = NimRoutines.dryRun(target, box, now, tier = tier, boxPaused = box.paused,
                        cloudRevoked = service.tools.isCloudRevoked(),
                        trustCurrent = service.tools.isRoutineTrustCurrent(target), sources = morning)
                    val record = RoutineRunRecord(
                        at = now,
                        mode = RoutineRunMode.DRY_RUN,
                        summary = report.summaryLine,
                        autoSteps = report.autoPreviewLines.size - report.trustedAutoCount,
                        confirmationSteps = report.confirmStepLabels.size,
                        pausedBlocked = target.paused || box.paused,
                        tierAtRun = tier,
                        trustedAutoSteps = report.trustedAutoCount
                    )
                    val revision = box.pauseRevision
                    if (!box.paused) turnScope.launch { service.tools.recordRoutineRun(target.id, record, revision) }
                    feedback = ConnectorChat.Turn(words, report.formatText(), now)
                }
            }
            is RoutineCommand.TogglePause -> {
                val target = NimRoutines.matchRoutine(box.routines, cmd.query)
                if (target == null) {
                    feedback = ConnectorChat.Turn(
                        words,
                        uiString(R.string.ui_letters_commands_no_unique_match_say_manage),
                        System.currentTimeMillis()
                    )
                } else {
                    turnScope.launch {
                        val ok = service.tools.setRoutinePaused(target.id, cmd.pause)
                        val msg = when {
                            !ok -> uiString(R.string.ui_letters_commands_could_not_update_status_check)
                            cmd.pause -> uiString(R.string.ui_letters_commands_paused_routine, target.title)
                            else -> uiString(R.string.ui_letters_commands_resumed_routine, target.title)
                        }
                        feedback = ConnectorChat.Turn(words, msg, System.currentTimeMillis())
                    }
                }
            }
            RoutineCommand.History -> {
                feedback = ConnectorChat.Turn(
                    words,
                    NimRoutines.formatHistoryReply(box.routines),
                    System.currentTimeMillis()
                )
            }
        }
    }
    suspend fun runSyncReconcile(): String {
        if (!service.canAct(revision)) return uiString(R.string.ui_letters_commands_resume_nim_check_cross_device)
        if (!vm.core.connectorHub.overview.value.syncEnabled) {
            return uiString(R.string.ui_letters_commands_enable_encrypted_sync_apps_before)
        }
        val records = vm.core.connectorHub.syncTaskRecords()
        if (!service.canAct(revision) || !vm.core.connectorHub.overview.value.syncEnabled)
            return uiString(R.string.ui_connector_ecosystem_sheets_verification_incomplete_try_later)
        val report = service.tasks.reconcileFromSync(records, vm.core.connectorHub.overview.value.syncDeviceId)
        return report.formatSummary()
    }
    private fun handleContinuityCommand(words: String, cmd: ContinuityCommand) {
        when (cmd) {
            ContinuityCommand.ProjectUpdates -> {
                feedback = ConnectorChat.Turn(
                    words,
                    ProjectContinuity.formatChangeDigest(box),
                    System.currentTimeMillis()
                )
            }
            ContinuityCommand.ReconcileSync -> {
                // Progress reconciliation may update local tasks. Only the explicit sheet action can merge.
                feedback = ConnectorChat.Turn(words, "", System.currentTimeMillis(),
                    capability = io.sunaro.app.core.connectors.HubApp.SYNC)
            }
        }
    }
    fun handleSkill(text: String, skill: NimLocalSkill) {
        fun respondHere(answer: String) {
            feedback = ConnectorChat.Turn(text, answer, System.currentTimeMillis())
        }
        when (skill) {
            is NimLocalSkill.Memory -> handleMemoryCommand(text, skill.command)
            is NimLocalSkill.Routine -> handleRoutineCommand(text, skill.command)
            is NimLocalSkill.Project -> handleContinuityCommand(text, skill.command)
            is NimLocalSkill.Note -> resolveNoteCommand(
                cmd = skill.command, notes = vm.core.notes, paused = box.paused,
                onFeedback = ::respondHere, onDialog = { panels.noteDialog = it }
            )
            is NimLocalSkill.Home -> handleHome(text, skill.command)
            is NimLocalSkill.HomeIssue -> respondHere(if (box.paused) uiString(R.string.ui_letters_commands_resume_nim_control_devices) else skill.message)
            is NimLocalSkill.Connector -> {
                val connectorCmd = skill.command
                val ov = connectorHub.overview.value
                when (connectorCmd) {
                    NimConnectorCommands.ConnectorCommand.Overview ->
                        respondHere(connectorHub.statusSummaryText() + uiString(R.string.ui_letters_commands_nsmart_home_devices_found, devices.size))
                    NimConnectorCommands.ConnectorCommand.McpList -> {
                        val summary = if (ov.mcpServers.isEmpty()) uiString(R.string.ui_letters_commands_no_custom_mcp_servers_add)
                        else uiString(R.string.ui_letters_commands_mcp_servers_configured, ov.mcpServers.size) + ov.mcpServers.joinToString("、") { "${it.name}（${it.statusLabel}）" }
                        respondHere(summary)
                    }
                    is NimConnectorCommands.ConnectorCommand.WorkspaceRecent -> {
                        val app = ov.oauthApps.firstOrNull { it.id == connectorCmd.providerId }
                        val msg = if (app == null) uiString(R.string.ui_letters_commands_connector_missing_check_apps_at)
                        else if (app.connected) uiString(R.string.ui_letters_commands_connected_recent_summaries_are_read, app.displayName)
                        else uiString(R.string.ui_letters_commands_set_up_oauth2_pkce_apps, app.displayName, app.statusLabel, app.statusDetail)
                        respondHere(msg)
                    }
                    NimConnectorCommands.ConnectorCommand.RemotePcStatus ->
                        respondHere(uiString(R.string.ui_letters_commands_remote_pc_bridge, ov.remotePcState.name) +
                            (ov.remotePcHostName?.let { uiString(R.string.ui_letters_commands_host, it) } ?: uiString(R.string.ui_letters_commands_pair_securely_apps_all_high)))
                    NimConnectorCommands.ConnectorCommand.ProxyMailStatus ->
                        respondHere(ov.proxyMailboxAddress?.let { uiString(R.string.ui_letters_commands_proxy_inbox_isolated_from_personal, it) }
                            ?: uiString(R.string.ui_letters_commands_set_up_proxy_mailbox_nim))
                    NimConnectorCommands.ConnectorCommand.DeviceSyncStatus ->
                        respondHere(uiString(R.string.ui_letters_commands_end_end_encrypted_sync_aes, if (ov.syncEnabled) uiString(R.string.ui_connected_apps_on) else uiString(R.string.ui_letters_commands_disabled), ov.syncPendingCount))
                    NimConnectorCommands.ConnectorCommand.WorkflowStatus,
                    NimConnectorCommands.ConnectorCommand.ProactiveCheck -> {
                        taskQuery(text)
                    }
                    NimConnectorCommands.ConnectorCommand.ExtractForm ->
                        respondHere(mailFormPreview?.let { uiString(R.string.ui_letters_commands_local_preview_above_fields_no, it.title, it.fields.size) }
                            ?: uiString(R.string.ui_letters_commands_open_an_email_containing_form))
                    NimConnectorCommands.ConnectorCommand.ExtractTrip ->
                        respondHere(mailTripItinerary?.let { uiString(R.string.ui_letters_commands_local_itinerary_segments_conflicts_see, it.title, it.segments.size, it.conflicts.size) }
                            ?: uiString(R.string.ui_letters_commands_open_flight_rail_hotel_email))
                }
            }
        }
    }

    fun extractedCards(): List<InlineTurn> = buildList {
        if (connector.tool == NimPlan.Meeting || connector.tool == NimPlan.Capture) return@buildList
        val at = connector.at
        mailFormPreview?.let { form ->
            add(InlineTurn("mail-form-${connector.at}", at) {
                MailFormPreviewCard(
                    title = form.title,
                    deadline = form.deadline,
                    location = form.location,
                    fields = form.fields.map { it.label to it.value },
                    stateLabel = when (form.state) {
                        io.sunaro.app.core.connectors.extract.FormPreviewState.ACTIVE -> uiString(R.string.ui_letters_commands_form_awaiting_review)
                        io.sunaro.app.core.connectors.extract.FormPreviewState.CANCELLED -> uiString(R.string.ui_letters_commands_event_canceled)
                        io.sunaro.app.core.connectors.extract.FormPreviewState.EXPIRED -> uiString(R.string.ui_letters_commands_deadline_passed)
                    },
                    statusNote = form.statusNote
                )
            })
        }
        mailTripItinerary?.let { trip ->
            add(InlineTurn("mail-trip-${connector.at}", at + 1L) {
                TripItineraryCard(
                    title = trip.title,
                    segments = trip.segments.map { seg ->
                        TripSegmentUi(
                            kindLabel = when (seg.kind) {
                                io.sunaro.app.core.connectors.extract.TripSegmentKind.FLIGHT -> uiString(R.string.ui_letters_commands_flight)
                                io.sunaro.app.core.connectors.extract.TripSegmentKind.TRAIN -> uiString(R.string.ui_letters_commands_train)
                                io.sunaro.app.core.connectors.extract.TripSegmentKind.HOTEL -> uiString(R.string.ui_letters_commands_hotel)
                                io.sunaro.app.core.connectors.extract.TripSegmentKind.MEETING -> uiString(R.string.ui_letters_commands_meeting)
                                io.sunaro.app.core.connectors.extract.TripSegmentKind.TRANSFER -> uiString(R.string.ui_letters_commands_transfer)
                            },
                            title = if (seg.code.isNotBlank()) "${seg.title} · ${seg.code}" else seg.title,
                            timeLabel = listOfNotNull(seg.startTimeIso, seg.endTimeIso).joinToString(" → "),
                            routeLabel = listOfNotNull(seg.origin, seg.destination).joinToString(" → ")
                                .ifBlank { seg.location.orEmpty() }
                        )
                    },
                    conflicts = trip.conflicts.map { it.reason },
                    missingInfo = trip.missingInfo
                )
            })
        }
    }
}
