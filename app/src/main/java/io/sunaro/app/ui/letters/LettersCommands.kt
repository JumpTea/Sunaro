// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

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

    fun acceptConnector(text: String, request: HomeMailRequest?, intent: AgentIntent? = null) =
        connector.accept(text, request, intent) { action ->
            action.localResult(service.state.value) { NimHome.describeDevices(vm.worldNodes.value) }
        }

    private fun handleHome(words: String, command: NimHome) {
        if (homeRequest != null || panels.homeWorking != null || connector.editing) {
            vm.showBanner("请先处理当前确认或邮件草稿，未操作设备。")
            return
        }
        if (command !in listOf(NimHome.Manage, NimHome.ListDevices) && !service.canAct(revision)) {
            feedback = ConnectorChat.Turn(words, "Nim 已暂停，恢复后再操作设备。", System.currentTimeMillis())
            return
        }
        val answer = when (command) {
            NimHome.Manage -> { manageHome = true; return }
            NimHome.ListDevices -> {
                val list = io.sunaro.app.core.mail.NimPlan.Devices.localResult(box) { NimHome.describeDevices(devices) }
                val issue = discovery.homeAssistantMessage()
                if (issue != null && devices.isNotEmpty()) "$list\n连接提示：$issue"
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
        if (manageHome) SunaroSheet("智能家居", { manageHome = false }) {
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
                    val reason = if (unavailableNow) "已取消，未操作设备。" else "确认已过期，未操作设备。"
                    feedback = ConnectorChat.Turn(words, reason, System.currentTimeMillis())
                }
            }
            fun answer(action: suspend () -> String) {
                if (homeRequest !== pendingHome || panels.homeWorking != null) return
                homeRequest = null
                if (!service.canAct(revision) || connector.editing) {
                    feedback = ConnectorChat.Turn(words, "已取消，未操作设备。", System.currentTimeMillis())
                    return
                }
                panels.homeWorking = turnScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                    try {
                        if (!service.canAct(revision)) return@launch
                        val result = try { action() }
                            catch (e: kotlinx.coroutines.CancellationException) { throw e }
                            catch (_: Exception) { "操作未完成，请检查设备连接。" }
                        feedback = ConnectorChat.Turn(words, result, System.currentTimeMillis())
                    } finally {
                        if (panels.homeWorking === coroutineContext[Job]) panels.homeWorking = null
                    }
                }
                panels.homeWorking?.start()
            }
            fun cancel() { homeRequest = null; feedback = ConnectorChat.Turn(words, "已取消，未操作设备。", System.currentTimeMillis()) }
            when (command) {
                is NimHome.Lights -> SunaroSheet("确认灯光操作", ::cancel) {
                    io.sunaro.app.ui.home.LightChoices(command.request, devices, discovery.loading, {
                        homeRequest = null
                        manageHome = true
                    }) { lamp, _ ->
                        if (lamp == null) cancel()
                        else answer { vm.core.controlDispatcher.confirmLamp(command.request, lamp) }
                    }
                }
                is NimHome.Device -> AlertDialog(onDismissRequest = ::cancel, title = { Text("确认智能家居操作") },
                    text = { Text(command.request.label) },
                    confirmButton = { TextButton(enabled = !discovery.loading && !box.paused, onClick = {
                        answer { vm.core.controlDispatcher.confirm(command.request) }
                    }) { Text("确认") } },
                    dismissButton = { TextButton(onClick = ::cancel) { Text("取消") } })
                else -> Unit
            }
        }
    }

    private fun taskQuery(text: String) {
        val followup = NimConnectorCommands.parse(text) == NimConnectorCommands.ConnectorCommand.ProactiveCheck
        val status = vm.core.connectorHub.overview.value
        val report = when {
            followup -> ""
            box.paused -> "Nim 已暂停。"
            box.meeting != null -> "有一场会议在等你核对。确认日历已保存后，我才能添加提醒。"
            status.activeWorkflowCount > 0 -> "有 ${status.activeWorkflowCount} 个流程进行中，${status.pendingApprovalCount} 步等你确认。"
            else -> "没有正在进行的跨应用操作。"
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
                    box.paused -> feedback = ConnectorChat.Turn(words, "Nim 已暂停，恢复后再修改记忆共享。", System.currentTimeMillis())
                    !box.memory.active(config) -> feedback = ConnectorChat.Turn(words, "当前没有生效的共享记忆。", System.currentTimeMillis())
                    !box.memory.shareHome && !box.memory.shareWithHome && box.memory.links.isEmpty() ->
                        feedback = ConnectorChat.Turn(words, "当前没有正在共享的主页记忆。", System.currentTimeMillis())
                    else -> turnScope.launch {
                        val ok = service.updateMemory(box.memory, config) { it.revokeAllSharing() }
                        feedback = ConnectorChat.Turn(
                            words,
                            if (ok) "已撤销全部主页记忆共享。Nim 专属记忆和画像底座的设置保持不变。"
                            else "未能更新记忆共享，请打开「管理记忆」重试。",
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
                    feedback = ConnectorChat.Turn(words, "Nim 已暂停，恢复后再保存例行任务。", System.currentTimeMillis())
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
                            else "未能保存例行任务：可能已存在同名规则、已达上限或 Nim 已暂停。",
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
                        "未找到唯一匹配的例行任务，请先说「管理例行任务」查看或选择。",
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
                        "未找到唯一匹配的例行任务，请先说「管理例行任务」查看或选择。",
                        System.currentTimeMillis()
                    )
                } else {
                    turnScope.launch {
                        val ok = service.tools.setRoutinePaused(target.id, cmd.pause)
                        val msg = when {
                            !ok -> "未能更新状态，请确认 Nim 未处于暂停状态。"
                            cmd.pause -> "已暂停例行任务「${target.title}」。"
                            else -> "已恢复例行任务「${target.title}」。"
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
        if (box.paused) return "Nim 已暂停，恢复后再核对跨设备进度。"
        if (!vm.core.connectorHub.overview.value.syncEnabled) {
            return "跨设备加密同步尚未开启，请在「应用 → 跨设备加密同步」开启后再核对。"
        }
        val records = vm.core.connectorHub.syncTaskRecords()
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
                turnScope.launch {
                    val summary = runSyncReconcile()
                    feedback = ConnectorChat.Turn(words, summary, System.currentTimeMillis())
                }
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
            is NimLocalSkill.HomeIssue -> respondHere(if (box.paused) "Nim 已暂停，恢复后再操作设备。" else skill.message)
            is NimLocalSkill.Connector -> {
                val connectorCmd = skill.command
                val ov = connectorHub.overview.value
                when (connectorCmd) {
                    NimConnectorCommands.ConnectorCommand.Overview ->
                        respondHere(connectorHub.statusSummaryText() + "\n智能家居 · 已发现 ${devices.size} 台设备")
                    NimConnectorCommands.ConnectorCommand.McpList -> {
                        val summary = if (ov.mcpServers.isEmpty()) "当前尚未添加自定义 MCP 服务，点右上角「应用」即可添加 HTTPS MCP 网关。"
                        else "已配置 ${ov.mcpServers.size} 个 MCP 服务：" + ov.mcpServers.joinToString("、") { "${it.name}（${it.statusLabel}）" }
                        respondHere(summary)
                    }
                    is NimConnectorCommands.ConnectorCommand.WorkspaceRecent -> {
                        val app = ov.oauthApps.firstOrNull { it.id == connectorCmd.providerId }
                        val msg = if (app == null) "未找到对应连接器，可在右上角「应用」查看连接器目录。"
                        else if (app.connected) "${app.displayName} 已授权连接，可拉取近期只读摘要；所有写操作均需人工审批确认。"
                        else "${app.displayName} 当前状态：${app.statusLabel}。${app.statusDetail}（点右上角「应用」可配置并完成 OAuth2 PKCE 接入）"
                        respondHere(msg)
                    }
                    NimConnectorCommands.ConnectorCommand.RemotePcStatus ->
                        respondHere("远程电脑桥接状态：${ov.remotePcState.name}" +
                            (ov.remotePcHostName?.let { " · 主机 $it" } ?: "（点右上角「应用」发起安全配对，所有高危动作强制审批）"))
                    NimConnectorCommands.ConnectorCommand.ProxyMailStatus ->
                        respondHere(ov.proxyMailboxAddress?.let { "代理收信身份：$it（与私人发信账户严格隔离，绝不静默切换发信人）" }
                            ?: "尚未配置代理邮箱（nim+<alias>@<domain>），可在右上角「应用」中设置。")
                    NimConnectorCommands.ConnectorCommand.DeviceSyncStatus ->
                        respondHere("跨设备端到端加密同步（AES-GCM-256）：${if (ov.syncEnabled) "已开启" else "未开启"} · 待同步 ${ov.syncPendingCount} 条。隐私硬红线：仅同步任务板与摘要，不上传明文邮件正文与密钥。")
                    NimConnectorCommands.ConnectorCommand.WorkflowStatus,
                    NimConnectorCommands.ConnectorCommand.ProactiveCheck -> {
                        taskQuery(text)
                    }
                    NimConnectorCommands.ConnectorCommand.ExtractForm ->
                        respondHere(mailFormPreview?.let { "已在本机提取表单预览「${it.title}」（共 ${it.fields.size} 项字段，仅预览不自动提交），见上方卡片。" }
                            ?: "当前未打开包含表单或回执的邮件。打开邮件后会自动展示本机表单预览卡。")
                    NimConnectorCommands.ConnectorCommand.ExtractTrip ->
                        respondHere(mailTripItinerary?.let { "已在本机提取多段行程「${it.title}」（共 ${it.segments.size} 段，冲突 ${it.conflicts.size} 处），见上方行程时间轴。" }
                            ?: "当前未打开包含航班/列车/酒店行程的邮件。打开行程邮件后会自动生成时间轴卡片。")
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
                        io.sunaro.app.core.connectors.extract.FormPreviewState.ACTIVE -> "待确认表单"
                        io.sunaro.app.core.connectors.extract.FormPreviewState.CANCELLED -> "活动已取消"
                        io.sunaro.app.core.connectors.extract.FormPreviewState.EXPIRED -> "已过截止时间"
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
                                io.sunaro.app.core.connectors.extract.TripSegmentKind.FLIGHT -> "航班"
                                io.sunaro.app.core.connectors.extract.TripSegmentKind.TRAIN -> "列车"
                                io.sunaro.app.core.connectors.extract.TripSegmentKind.HOTEL -> "酒店"
                                io.sunaro.app.core.connectors.extract.TripSegmentKind.MEETING -> "会议"
                                io.sunaro.app.core.connectors.extract.TripSegmentKind.TRANSFER -> "接驳"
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
