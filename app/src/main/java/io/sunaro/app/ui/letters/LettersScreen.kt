// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextOverflow
import io.sunaro.app.core.mail.localResult
import io.sunaro.app.core.connectors.NimHome
import io.sunaro.app.core.world.homeAssistantMessage
import io.sunaro.app.core.connectors.NimConnectorCommands
import io.sunaro.app.core.mail.HomeMailRequest
import io.sunaro.app.core.mail.CaptureCommand
import io.sunaro.app.core.mail.NimPlan
import io.sunaro.app.core.notebook.NoteContinuity
import io.sunaro.app.core.brain.AgentIntent
import io.sunaro.app.core.brain.AgentTool
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import androidx.activity.compose.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.letters.*
import io.sunaro.app.ui.components.ChromeIconButton
import io.sunaro.app.ui.panels.*
import io.sunaro.app.ui.settings.ProfileBaseEditor
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.shell.rememberReduceMotion
import io.sunaro.app.ui.theme.*

@Composable
private fun NimLooks(box: LetterBox, access: LetterAccess) {
    val tap = rememberActionHaptic()
    val names = stringArrayResource(R.array.mail_names)
    val materials = LocalSunaroVisuals.current.materials
    val accent = preferenceAccent()
    Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
        for (index in listOf(1, 0, 2)) {
            val name = names.getOrNull(index) ?: continue
            val chosen = access.shape == index
            var greeting by remember(index) { mutableStateOf<Long?>(null) }
            Surface(onClick = {
                tap()
                greeting = android.os.SystemClock.elapsedRealtime()
                if (!chosen) {
                    box.change { it.copy(shape = index) }
                }
            }, modifier = Modifier.weight(1f).semantics { selected = chosen; role = Role.RadioButton },
                shape = SunaroRadius.Lg,
                border = if (chosen) BorderStroke(1.5.dp, accent) else BorderStroke(.5.dp, materials.hairline),
                color = materials.card, contentColor = MaterialTheme.colorScheme.onSurface) {
                Column(Modifier.padding(vertical = SunaroSpace.md), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
                    Jelly(index, Modifier.size(60.dp), chosen, greeting)
                    Text(name, style = MaterialTheme.typography.labelLarge, color = if (chosen) accent else materials.ink)
                }
            }
        }
    }
}

@Composable
internal fun MailOptions(vm: SunaroViewModel) {
    val box = vm.core.letters
    val settings by vm.settings.collectAsStateWithLifecycle()
    val access = settings.letters
    val tap = rememberActionHaptic()
    val account = vm.core.deepSeekChat.signedIn.collectAsStateWithLifecycle().value
    val mode = vm.brainMode.collectAsStateWithLifecycle().value
    val target = remember(settings.brain, account, mode) { box.target() }
    var budget by remember { mutableStateOf(false) }
    PreferenceGroup(stringResource(R.string.preference_nim_title)) {
        PreferenceToggle(SunaroIcons.Chat, stringResource(R.string.mail_local), access.watchesHome, { enabled ->
            box.change { if (enabled) it.copy(since = System.currentTimeMillis()) else it.withoutHome() }
        }, stringResource(if (access.destination.isNotBlank() && !access.independentChat)
            R.string.nim_home_legacy else R.string.mail_scope))
        NimNotificationOption(access.notify) { enabled -> box.change { it.copy(notify = enabled) } }
        PreferenceDetail(PreferenceIcons.Clock, stringResource(R.string.preference_nim_schedule),
            stringResource(R.string.preference_nim_hours))
    }
    PreferenceGroup(stringResource(R.string.preference_nim_model)) {
        if (target == null) {
            PreferenceDetail(PreferenceIcons.Cloud, stringResource(R.string.preference_nim_offline),
                stringResource(R.string.mail_config))
        } else {
            PreferenceToggle(PreferenceIcons.Cloud, stringResource(R.string.mail_cloud),
                target.id == access.destination, { enabled ->
                    box.change {
                        if (enabled && box.target()?.id == target.id)
                            it.allowModel(target.id, System.currentTimeMillis())
                        else it.offline().copy(useConnectedModel = false)
                    }
                }, stringResource(R.string.mail_target, target.label))
            if (access.destination.isNotBlank() && target.id == access.destination) {
                PreferenceToggle(SunaroIcons.Chat, "接续普通主页的讨论", access.homeHistorySince > 0, { enabled ->
                    box.change { old ->
                        if (old.destination != target.id || old.cloudSince != access.cloudSince || box.target()?.id != target.id) old
                        else old.copy(homeHistorySince = if (enabled) System.currentTimeMillis() else 0L)
                    }
                }, "在本机检索过往与近期普通主页对话。只把相关片段发给 ${target.label}，包括其他模型的回答。临时对话、独立 AI 和角色对话除外。")
                val noteSearchOn = NoteContinuity.isCloudRetrievalEnabled(
                    effectiveRoutineTier(access),
                    hasCloudModel = true,
                    explicitOverride = access.noteSearchEnabled
                )
                PreferenceToggle(SunaroIcons.Note, "按需检索本机笔记", noteSearchOn, { enabled ->
                    box.change { old ->
                        if (old.destination != target.id || old.cloudSince != access.cloudSince || box.target()?.id != target.id) old
                        else old.copy(noteSearchEnabled = enabled)
                    }
                }, "2 档连接模型时默认开启，0/1 档默认关闭。仅在本机选取相关片段并强制脱敏后供本次回答参考，不授予操作权限，也不会自动写入长期记忆。")
                PreferenceToggle(SunaroIcons.Sparkle, stringResource(R.string.nim_thought), access.reflects, { enabled ->
                    box.change { old ->
                        if (old.destination != target.id || old.cloudSince != access.cloudSince) old
                        else old.copy(reflectSince = if (enabled) System.currentTimeMillis() else 0L)
                    }
                }, stringResource(R.string.nim_scope))
            }
        }
    }
    if (access.destination.isNotBlank() && target?.id == access.destination) {
        FilledTonalButton({ budget = true }) {
            Text(if (access.uncapped) stringResource(R.string.task_unlimited_label)
                else stringResource(R.string.mail_limit, access.limit))
        }
        if (budget) BudgetDialog(access, { budget = false }) { limit ->
            tap()
            box.change { old ->
                if (old.cloudSince != access.cloudSince || old.destination != access.destination) old
                else old.copy(limit = limit ?: old.limit, uncapped = limit == null)
            }
            budget = false
        }
    }
}

@Composable
internal fun LettersScreen(vm: SunaroViewModel, openReminder: Boolean = false,
    openMorning: Boolean = false, morningOpened: () -> Unit = {},
    openAgenda: Boolean = false, agendaOpened: () -> Unit = {},
    initialQuery: String? = null, initialIntent: AgentIntent? = null,
    modelIntent: (suspend (String, String) -> AgentIntent?)? = null, consumed: () -> Unit = {},
    embedded: Boolean = false, onOpenNotebook: () -> Unit = {},
    connector: ConnectorChat = LocalMailConversation.current ?: rememberConnectorChat(vm.core.mailAccounts),
    modelWriter: (suspend (String, io.sunaro.app.core.mail.MailDraft?) -> String?)? = null, back: () -> Unit) {
    BackHandler(onBack = back)
    val tap = rememberActionHaptic()
    val context = LocalContext.current
    val service = vm.core.letters
    val box by service.state.collectAsStateWithLifecycle()
    val revision = box.pauseRevision
    val ready = revision >= 0L
    SideEffect {
        connector.bindPause(revision, box.paused) { service.canAct(revision) }
        connector.pendingTasks = { service.state.value.tasks }
        connector.briefSummary = { subjects ->
            DayBriefRanker.formatTasksSummary(
                service.state.value,
                System.currentTimeMillis(),
                mailSubjects = subjects
            )
        }
    }
    connector.capture?.let { review ->
        if (box.paused) LaunchedEffect(review, connector.busy) { connector.cancelCapture(review) }
        else CaptureSheet(connector, review, vm.core.notes, service.tasks, full = box.tasks.size >= 24)
    }
    val busy by service.busy.collectAsStateWithLifecycle()
    val failed by service.problem.collectAsStateWithLifecycle()
    val unreadable by service.unreadable.collectAsStateWithLifecycle()
    val profileBase by vm.core.profileBase.state.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val config = settings.letters
    val account = vm.core.deepSeekChat.signedIn.collectAsStateWithLifecycle().value
    val mode = vm.brainMode.collectAsStateWithLifecycle().value
    val target = remember(settings.brain, account, mode) { service.target() }
    var options by remember { mutableStateOf(false) }
    var memories by remember { mutableStateOf(false) }
    var showRoutines by remember { mutableStateOf(false) }
    var showMorning by remember { mutableStateOf(false) }
    var noteDialog by remember { mutableStateOf<NimNoteDialog?>(null) }
    val briefs = service.briefings
    val morning = briefs?.state?.collectAsStateWithLifecycle()?.value
    val morningProblem = briefs?.problem?.collectAsStateWithLifecycle()?.value == true
    LaunchedEffect(openMorning, ready, embedded) {
        if (!embedded && openMorning && ready) { showMorning = true; morningOpened() }
    }
    if (showMorning && briefs != null) MorningPanel(service, briefs, config, vm.core.mailAccounts) { showMorning = false }
    var editingProfile by remember { mutableStateOf(false) }
    if (editingProfile) ProfileBaseEditor(vm.core.profileBase) { editingProfile = false }
    else if (memories) {
        val profile by vm.core.memory.profile.collectAsStateWithLifecycle()
        MemoryPanel(service, box.memory, config, target,
            if (settings.access.shares("MAIN")) profile.facts.filter(PartnerMemory::eligible) else emptyList(),
            settings.access.shares("MAIN"), { memories = false; options = true },
            profileBase = profileBase,
            onEditProfileBase = { editingProfile = true },
            onExportReport = { report -> vm.core.notes.importDraft("记忆隐私体检报告", report) }
        ) { memories = false }
    }
    var project by remember { mutableStateOf<String?>(null) }
    var seed by remember { mutableStateOf("") }
    var offer by remember { mutableStateOf<ResearchOffer?>(null) }
    project?.let { TaskActivity(vm, it, seed, offer) { project = null; seed = ""; offer = null } }
    var activity by remember { mutableStateOf<String?>(null) }
    activity?.let { id ->
        ActivityPanel(service, box, id, { activity = null; options = true }, { activity = null }) {
            activity = null
            project = it
        }
    }
    var confirm by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    val turnScope = rememberCoroutineScope()
    val streaming by service.live.collectAsStateWithLifecycle()
    val live = streaming?.takeIf { it.profileGeneration == null || it.profileGeneration == profileBase.generation }
    val personal by service.personalReplies.collectAsStateWithLifecycle()
    val actions = remember { NimMessageActions() }
    val voices = remember { VoiceMessages() }
    val timeline = if (embedded) remember(box) { box.copy(messages = emptyList(), calls = emptyList()) } else box
    data class PendingCall(val at: Long, val summary: String)
    var pendingCall by remember { mutableStateOf<PendingCall?>(null) }
    val callRecords = remember(timeline.calls, pendingCall, embedded) {
        val persisted = timeline.calls
        val local = pendingCall?.takeIf { call ->
            !embedded && persisted.none { saved ->
                saved.summary == call.summary && kotlin.math.abs(saved.time - call.at) <= 60_000L
            }
        }
        if (local == null) persisted else persisted + NimCallRecord(local.at, local.summary)
    }
    LaunchedEffect(timeline.calls, pendingCall) {
        val call = pendingCall ?: return@LaunchedEffect
        if (timeline.calls.any { saved ->
                saved.summary == call.summary && kotlin.math.abs(saved.time - call.at) <= 60_000L
            }) pendingCall = null
    }
    val records = callRecords.map { call ->
        InlineTurn("call-" + call.time, call.time) { CallReceipt(call.summary) }
    }
    var listening by remember { mutableStateOf(false) }
    var voiceMenu by remember { mutableStateOf(false) }
    var dictate by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<Pair<Long, String>?>(null) }
    data class PendingReaction(val text: String, val mark: String, val before: Letter?)
    var reaction by remember { mutableStateOf<PendingReaction?>(null) }
    LaunchedEffect(box.messages, reaction, busy, live?.at) {
        val mark = reaction ?: return@LaunchedEffect
        val line = box.messages.lastOrNull { it.mine }
        if (line != null && line !== mark.before && line.text == mark.text && (live?.at == line.time || !service.busy.value)) {
            val number = box.messages.takeWhile { it !== line }.count { it.time == line.time }
            actions.agent[MessageKey("${line.time}-$number", true, line.text)] = mark.mark
            reaction = null
        } else if (!busy && !service.busy.value) reaction = null
    }
    DisposableEffect(Unit) { onDispose { voices.clear() } }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_PAUSE) { voices.stop() }
    var interpreting by remember { mutableStateOf<Job?>(null) }
    var protectedInput by remember { mutableStateOf(false) }
    var feedback by remember(profileBase.generation, config.destination, config.cloudSince, target, box.paused) {
        mutableStateOf<ConnectorChat.Turn?>(null)
    }
    if (showRoutines) RoutinePanel(vm, onHandoffStep = { cmd ->
        showRoutines = false
        draft = cmd
        protectedInput = false
        feedback = ConnectorChat.Turn("例行任务", "已将待确认步骤填入输入框，请核对后再发送。", System.currentTimeMillis())
    }) { showRoutines = false }
    noteDialog?.let { currentNoteDialog ->
        NimNoteDialogHost(
            dialog = currentNoteDialog,
            notes = vm.core.notes,
            tasks = service.tasks,
            paused = box.paused,
            onDismiss = { noteDialog = null },
            onReplace = { noteDialog = it },
            onFeedback = { answer ->
                feedback = ConnectorChat.Turn("笔记", answer, System.currentTimeMillis())
            },
            onOpenNotebook = onOpenNotebook,
            onFindSlotAfterSave = if (!box.paused) {
                { connector.accept("给待办找明天下午半小时的空档", null) }
            } else null
        )
    }
    val devices by vm.worldNodes.collectAsStateWithLifecycle()
    val discovery by vm.discovery.collectAsStateWithLifecycle()
    var homeRequest by remember(revision) { mutableStateOf<Pair<String, NimHome>?>(null) }
    var manageHome by rememberSaveable { mutableStateOf(false) }
    var homeWorking by remember { mutableStateOf<Job?>(null) }
    DisposableEffect(revision) {
        onDispose {
            homeWorking?.cancel()
            interpreting?.cancel()
        }
    }
    val reduceMotion = rememberReduceMotion()
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_STOP) {
        if (connector.active || protectedInput || interpreting != null) draft = ""
        voiceMenu = false
        dictate = false
        voices.clear()
        actions.clear()
        reaction = null
        pending = null
        homeRequest = null
        homeWorking?.cancel()
        homeWorking = null
        interpreting?.cancel()
        interpreting = null
        feedback = null
        protectedInput = false
        connector.stopForBackground()
    }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
        connector.resumeFromBackground()
    }
    var tools by remember { mutableStateOf(false) }
    val photoPicker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia(), connector::picked)
    var agenda by remember { mutableStateOf(false) }
    LaunchedEffect(openAgenda, ready, embedded) {
        if (!embedded && openAgenda && ready) { agenda = true; agendaOpened() }
    }
    if (agenda) NimAgendaSheet(vm) { agenda = false }
    val resources = LocalContext.current.resources
    var errand by remember(openReminder, ready) {
        mutableStateOf(if (openReminder && ready && !box.paused) NimErrand(TaskKind.REMINDER) else null)
    }
    DisposableEffect(revision) { onDispose { errand = null } }
    var sourceDraft by remember { mutableStateOf<String?>(null) }
    val recipient = ProjectRecipient.from(config, target)
    val connected = recipient != null
    LaunchedEffect(target, box.paused, config.useConnectedModel, config.destination) {
        if (!embedded && target != null && !box.paused && config.useConnectedModel && config.destination.isEmpty()) {
            service.change { old ->
                if (service.target() == target) old.connectedTo(target.id, System.currentTimeMillis()) else old
            }
        }
    }
    SideEffect {
        connector.writerTarget = recipient
        connector.writer = modelWriter ?: { instruction, previous ->
            recipient?.let { service.writeLetter(instruction, previous, it) }
        }
    }
    val unavailable = box.paused || box.tasks.size >= 24
    val focus = LocalFocusManager.current
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val typing = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    fun openProject(text: String?) {
        tap()
        focus.clearFocus()
        tools = false
        offer = null
        val create = text != null && !box.paused && box.tasks.size < 24
        seed = if (create) text.orEmpty() else ""
        project = if (create) "new" else ""
    }
    fun quick(value: NimErrand, fromDraft: Boolean = false) {
        focus.clearFocus()
        tools = false
        sourceDraft = draft.takeIf { fromDraft }
        if (unavailable) project = "" else errand = value
    }
    errand?.let { pending ->
        ErrandSheet(service.tasks, pending, config.notify, unavailable, dismiss = { errand = null }) {
            if (draft == sourceDraft) draft = ""
            errand = null
        }
    }
    var center by remember { mutableStateOf(false) }
    fun handleHome(words: String, command: NimHome) {
        if (homeRequest != null || homeWorking != null || connector.editing) return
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
            if (homeRequest !== pendingHome || homeWorking != null) return
            homeRequest = null
            if (!service.canAct(revision) || connector.editing) {
                feedback = ConnectorChat.Turn(words, "已取消，未操作设备。", System.currentTimeMillis())
                return
            }
            homeWorking = turnScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                try {
                    if (!service.canAct(revision)) return@launch
                    val result = try { action() }
                        catch (e: kotlinx.coroutines.CancellationException) { throw e }
                        catch (_: Exception) { "操作未完成，请检查设备连接。" }
                    feedback = ConnectorChat.Turn(words, result, System.currentTimeMillis())
                } finally {
                    if (homeWorking === coroutineContext[Job]) homeWorking = null
                }
            }
            homeWorking?.start()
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
    fun taskQuery(text: String) {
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
    fun handleMemoryCommand(words: String, cmd: NimMemoryCommand) {
        when (cmd) {
            NimMemoryCommand.MANAGE -> { memories = true; return }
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
    fun handleRoutineCommand(words: String, cmd: RoutineCommand) {
        when (cmd) {
            RoutineCommand.OpenPanel -> showRoutines = true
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
    fun handleContinuityCommand(words: String, cmd: ContinuityCommand) {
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
    LaunchedEffect(initialQuery, ready) {
        if (ready && initialQuery != null) {
            val home = NimHome.parse(initialQuery, vm.worldNodes.value)
            val homeIssue = if (home == null && !connector.editing) {
                NimHome.issueNotice(initialQuery, vm.worldNodes.value, discovery)
            } else null
            val memCmd = if (!connector.editing) NimMemoryCommand.parse(initialQuery) else null
            val routineCmd = if (!connector.editing) NimRoutines.parse(initialQuery) else null
            val contCmd = if (!connector.editing) ProjectContinuity.parse(initialQuery) else null
            if (memCmd != null) handleMemoryCommand(initialQuery, memCmd)
            else if (routineCmd != null) handleRoutineCommand(initialQuery, routineCmd)
            else if (contCmd != null) handleContinuityCommand(initialQuery, contCmd)
            else if (CaptureCommand.parse(initialQuery) != null) connector.accept(initialQuery, null)
            else if (NimConnectorCommands.isTaskQuery(initialQuery)) taskQuery(initialQuery)
            else if (home != null) handleHome(initialQuery, home)
            else if (homeIssue != null) {
                feedback = ConnectorChat.Turn(
                    initialQuery,
                    if (box.paused) "Nim 已暂停，恢复后再操作设备。" else homeIssue,
                    System.currentTimeMillis()
                )
            }
            else connector.accept(initialQuery, HomeMailRequest.nim(initialQuery), initialIntent) { action ->
                action.localResult(service.state.value) { NimHome.describeDevices(vm.worldNodes.value) }
            }
            consumed()
        }
    }
    var discover by remember { mutableStateOf(false) }
    val canRead = draft.isBlank() && !connector.busy && !connector.editing && !busy &&
        interpreting == null && !listening && homeWorking == null && homeRequest == null
    val canStart = canRead && !box.paused
    fun startApp(text: String) {
        if (text == "管理例行任务") {
            discover = false
            showRoutines = true
            return
        }
        if (text == "管理智能家居") {
            discover = false
            manageHome = true
            return
        }
        if (!canRead || connector.blockedByPause(text, HomeMailRequest.nim(text))) return
        tap()
        discover = false
        focus.clearFocus()
        keyboard?.hide()
        feedback = null
        if (text == "选择照片") {
            photoPicker.launch(androidx.activity.result.PickVisualMediaRequest(
                androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly))
        } else connector.accept(text, HomeMailRequest.nim(text)) { action ->
            action.localResult(service.state.value) { NimHome.describeDevices(vm.worldNodes.value) }
        }
    }
    val worldCfg by vm.worldConfig.collectAsStateWithLifecycle()
    if (discover) {
        val noteIndex by vm.core.notes.index.collectAsStateWithLifecycle()
        ConnectedApps(connector, canStart, { discover = false }, ::startApp,
            { draft = it; discover = false }, { discover = false; center = true },
            { discover = false; options = true }, hub = vm.core.connectorHub, homeDevices = devices.size,
            homeEnabled = worldCfg.homeAssistant.enabled, homeNodes = devices, homeDiscovery = discovery,
            noteCount = noteIndex.notes.size, pendingTaskCount = NimAgenda.pending(box.tasks).size,
            paused = box.paused, canRead = canRead, onReconcileSync = ::runSyncReconcile,
            onMorning = if (briefs == null) null else { { discover = false; showMorning = true } })
    }
    var conversation by remember { mutableStateOf(false) }
    var collapsed by remember { mutableStateOf(false) }
    if (voiceMenu) VoiceMessageSheet({ voiceMenu = false }, {
        voiceMenu = false
        dictate = true
    }) { clip ->
        voiceMenu = false
        if (voices.clips.size >= 12) voices.remove(voices.clips.first())
        voices.clips.add(clip)
    }
    if (dictate) NimDictationSheet(draft, { dictate = false }) { session, words ->
        val amended = session.confirm(draft, words)
        if (amended != null) {
            draft = amended
            protectedInput = true
            dictate = false
        }
        amended != null
    }
    var manageMail by remember { mutableStateOf(false) }
    fun closeManageMail() {
        if (!manageMail) return
        manageMail = false
        connector.disarmHandoff()
        connector.resumeMailbox()
    }
    PhoneLaunch(connector) { manageMail = true }
    val calendarHandoff = rememberCalendarHandoff()
    if (manageMail) androidx.compose.ui.window.Dialog({ closeManageMail() },
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        io.sunaro.app.ui.mail.MailAssistant(vm, accountsOnly = true) { closeManageMail() }
    }
    if (center) ToolCenter(vm, draft) { center = false }
    if (tools) key(config.destination, config.cloudSince) {
        ComposerProjects(draft, box.paused, box.tasks.size >= 24, connected, dismiss = { tools = false },
            append = { session, text ->
                val amended = session.confirm(draft, text)
                if (amended != null) {
                    draft = amended
                    tools = false
                }
                amended != null
            }, open = ::openProject, quick = { quick(it, draft.isNotBlank()) },
            center = { tools = false; center = true }, conversation = { tools = false; collapsed = false; conversation = true },
            options = { tools = false; options = true })
    }
    if (options) SunaroSheet(stringResource(R.string.mail_settings), { options = false }) {
        TextButton({ options = false; center = true }) { Text(stringResource(R.string.nt_center)) }
        val materials = LocalSunaroVisuals.current.materials
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
            val colors = ButtonDefaults.textButtonColors(containerColor = materials.chrome,
                contentColor = MaterialTheme.colorScheme.onSurface)
            TextButton({ options = false; openProject(null) }, colors = colors) {
                SunaroIcon(SunaroIcons.Note, null, size = 16.dp)
                Spacer(Modifier.width(6.dp))
                val active = remember(box.tasks) { box.tasks.count { it.inProgress } }
                val label = stringResource(R.string.task_open, active)
                Text(if (active == 0) stringResource(R.string.task_all) else stringResource(R.string.nim_project_count, active),
                    Modifier.clearAndSetSemantics { contentDescription = label })
            }
            val count = box.memory.suggestions.size
            if (connected) TextButton({ tap(); options = false; memories = true }, colors = colors) {
                SunaroIcon(SunaroIcons.Sparkle, null, size = 16.dp)
                Spacer(Modifier.width(6.dp))
                val label = if (count == 0) stringResource(R.string.nim_memories)
                    else stringResource(R.string.nim_suggested_count, count)
                Text(if (count == 0) stringResource(R.string.nim_memory_short)
                    else stringResource(R.string.nim_pending_chip, count),
                    Modifier.clearAndSetSemantics { contentDescription = label })
            }
        }
        NimLooks(service, config)
        var advanced by remember { mutableStateOf(false) }
        OutlinedButton({ advanced = !advanced }, Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.nim_advanced))
            SunaroIcon(if (advanced) SunaroIcons.ChevronDown else SunaroIcons.ChevronRight, null)
        }
        if (advanced) {
            MailOptions(vm)
            NimPreference(service, box, config, target)
            val used = if (box.day == LetterPolicy.day(System.currentTimeMillis())) box.attempts else 0
            Text(stringResource(R.string.mail_today, used))
            TextButton({ confirm = true }) { Text(stringResource(R.string.mail_clear),
                color = MaterialTheme.colorScheme.error) }
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text(stringResource(R.string.mail_clear)) },
        text = { Text(stringResource(R.string.mail_clear_info)) },
        confirmButton = { TextButton({ tap(); voices.clear(); actions.clear(); service.clear(); confirm = false; options = false }) {
            Text(stringResource(R.string.setup_confirm))
        } }, dismissButton = { TextButton({ confirm = false }) { Text(stringResource(R.string.setup_cancel)) } })
    val narrow = LocalWindowInfo.current.containerSize.width < with(LocalDensity.current) { 350.dp.roundToPx() }
    val gutter = if (narrow) 8.dp else 12.dp
    Box(Modifier.fillMaxSize().swipeHome(!embedded && !conversation && !typing && !listening && !connector.busy, back)) {
        Surface(Modifier.fillMaxSize(), color = if (embedded) androidx.compose.ui.graphics.Color.Transparent else MaterialTheme.colorScheme.background) {
            val visual = LocalSunaroVisuals.current
            if (!embedded && visual.warmInk && vm.appearance.value.background.kind == io.sunaro.app.appearance.BackgroundKind.AMBIENT) {
                io.sunaro.app.ui.home.SoftOrbGlow(io.sunaro.app.core.brain.Mood.CALM)
            }
            val page = if (embedded) Modifier else if (visual.warmInk) Modifier.safeDrawingPadding().imePadding()
            else Modifier.background(Brush.verticalGradient(listOf(
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = .27f),
                MaterialTheme.colorScheme.surface,
                MaterialTheme.colorScheme.secondaryContainer.copy(alpha = .18f)
            ))).safeDrawingPadding().imePadding()
            Column(page.padding(horizontal = gutter)) {
                if (embedded) Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Nim · 邮件", Modifier.weight(1f).padding(start = 4.dp).semantics { heading() },
                        style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    TextButton(back, enabled = !connector.sending, modifier = Modifier.heightIn(min = 48.dp)) { Text("收起邮件") }
                } else Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                    ChromeIconButton(SunaroIcons.Back, stringResource(R.string.mail_back), back, size = 48.dp, iconSize = 20.dp,
                        container = androidx.compose.ui.graphics.Color.Transparent)
                    CompactPartnerHeader(config, box, busy) { activity = "" }
                    ChromeIconButton(SunaroIcons.Tiles, "应用", {
                        tap()
                        focus.clearFocus()
                        keyboard?.hide()
                        discover = true
                    }, size = 48.dp, iconSize = 20.dp, container = androidx.compose.ui.graphics.Color.Transparent)
                    ChromeIconButton(SunaroIcons.Handset, if (conversation) "返回通话" else "发起语音通话", {
                        tap()
                        focus.clearFocus()
                        keyboard?.hide()
                        voices.stop()
                        collapsed = false
                        conversation = true
                    }, size = 48.dp, iconSize = 20.dp, container = androidx.compose.ui.graphics.Color.Transparent,
                        enabled = conversation || (!listening && !busy && interpreting == null && !connector.busy))
                }
                if (!manageHome && !conversation) {
                    io.sunaro.app.ui.home.StatusBanner(vm, obscured = manageMail || options || tools || homeRequest != null)
                }
                if (config.checksMail && initialQuery == null)
                    MailArrivalHint(connector, interpreting == null && !connector.active && !typing && draft.isBlank() && !options && !manageMail)
                if (!embedded && !typing && !connector.active) LocalSourceHints(vm)
                if (!embedded && box.monitors.any { it.change.isNotEmpty() } && !typing) TextButton({ center = true }) {
                    Text(stringResource(R.string.nt_changed))
                }
                if (box.paused && !typing) Text(stringResource(R.string.task_pause_hint), style = MaterialTheme.typography.bodySmall)
                val connectorHub = vm.core.connectorHub
                val meetingWorkflow = vm.core.meetingWorkflow
                val activeWorkflows by connectorHub.workflows.snapshots.collectAsStateWithLifecycle()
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
                val extractedCards = buildList {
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
                val meeting = box.meeting?.takeIf { !box.paused && calendarHandoff.inFlight != it.id && (!embedded ||
                    connector.tool == io.sunaro.app.core.mail.NimPlan.Meeting) }
                val meetingReview = meeting?.let { ticket ->
                    val shown = activeWorkflows[ticket.workflowId]
                    ReviewOnReturn(ticket, meetingWorkflow)
                    InlineTurn(ticket.workflowId, ticket.at) {
                        MeetingReturn(ticket, meetingWorkflow, shown, service.tasks, config.shape, config.notify)
                    }
                }
                val followup = automaticFollowup(service, box, config, canStart && !embedded && !typing &&
                    !connector.active && feedback == null && !conversation && !options && !agenda && !discover &&
                    !manageMail && project == null && activity == null && !voiceMenu && !dictate && pending == null,
                    open = { agenda = true })
                val replies = personal.filter { reply ->
                    !embedded && connected && !box.paused && (reply.generation == null || reply.generation == profileBase.generation) &&
                        reply.grant.sameSources(config) && box.messages.any { it.mine && it.time == reply.at }
                }.map { reply ->
                    InlineTurn("personal-${reply.at}", reply.at) { NimBubble(reply.text, false, config.shape) }
                }
                val morningCard = morning?.takeIf { !embedded && ready && !unreadable && !morningProblem &&
                    !box.paused && it.grants.isNotEmpty() &&
                    effectiveRoutineTier(config) > 0 && (it.checked > 0 || it.needsReview(System.currentTimeMillis()))
                }?.let { state ->
                    InlineTurn("morning", state.checked) { MorningCard(state) { showMorning = true } }
                }
                val entries = connectorItems(connector, service, calendarHandoff, config.shape, { agenda = true }, {
                    photoPicker.launch(androidx.activity.result.PickVisualMediaRequest(
                        androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly))
                }, manage = { connector.armAccountHandoff(); manageMail = true }, openNote = { receipt ->
                    connector.openCapturedNote(receipt, { id ->
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            vm.core.notes.selectNote(id) != null
                        }
                    }, onOpenNotebook)
                }) + extractedCards + listOfNotNull(morningCard, meetingReview, followup, feedback?.let { turn ->
                    InlineTurn("feedback", turn.at) {
                        NimBubble(turn.ask, true, config.shape)
                        if (turn.followup) FollowupAnswer(turn, connector, connectorHub.proactive,
                            service, box, config, open = { agenda = true })
                        else NimBubble(turn.answer, false, config.shape)
                    }
                }) + records + replies + voices.clips.map { clip ->
                        InlineTurn("audio-" + clip.at, clip.at) { VoiceMessageRow(voices, clip, !conversation) }
                    } + listOfNotNull(
                        pending?.let { (at, text) -> InlineTurn("pending", at) {
                            NimBubble(text, true, config.shape)
                            NimWaiting(config.shape)
                        } },
                        live?.takeIf { !embedded && connected && box.messages.lastOrNull()?.let { m ->
                            m.mine && m.time == it.at
                        } == true }?.let { current -> InlineTurn("live-" + current.at, current.at) {
                            if (current.text.isEmpty()) NimWaiting(config.shape)
                            else NimBubble(current.text, false, config.shape)
                        } }
                    )
                if (entries.isEmpty() && embedded) {
                    Spacer(Modifier.weight(1f))
                } else if (entries.isEmpty() && box.messages.isEmpty()) {
                    EmptyLetters(config.shape, connected, typing, edit = { if (draft.isBlank()) draft = it },
                        brief = if (canStart && !conversation) ({ startApp("今天有什么要处理？") }) else null)
                } else {
                    val covered = manageMail || center || conversation || options || confirm || memories || agenda || showMorning || showRoutines || noteDialog != null || editingProfile || project != null || activity != null || tools || errand != null
                    CompositionLocalProvider(LocalMessageActions provides actions) {
                        LetterStream(timeline, config.shape, if (embedded || covered) null else service::read, { activity = it }, { project = it },
                            { ProjectReply(vm, service, it, config, target, box.paused) },
                            { offer = it; seed = it.goal; project = "new" }, { service.dismissOffer(it) },
                            follow = { seed = it; project = "new" }, board = service.tasks,
                            remind = { letter ->
                                if (letter.suggestedList.isNotEmpty()) quick(NimErrand(TaskKind.CHECKLIST, letter.suggestedList))
                                else quick(NimErrand(TaskKind.REMINDER, box.messages.filter {
                                    it.dispatch.isNotEmpty() && it.dispatch == letter.dispatch
                                }.joinToString("\n") { it.text }.ifBlank { letter.text }.take(600).dropLastWhile(Char::isHighSurrogate)))
                            }, stop = { service.stopRemaining(it) }, inline = entries,
                            anchor = when {
                                pending != null -> "pending"
                                live != null && !embedded -> null
                                followup != null -> followup.key
                                meeting != null && meeting.at >= maxOf(connector.at, feedback?.at ?: 0L,
                                    callRecords.lastOrNull()?.time ?: 0L, voices.clips.lastOrNull()?.at ?: 0L) -> meeting.workflowId
                                !connector.active && connector.handoffReceipt?.at?.let {
                                    it > maxOf(callRecords.lastOrNull()?.time ?: 0L, voices.clips.lastOrNull()?.at ?: 0L,
                                        feedback?.at ?: 0L)
                                } == true -> "handoff"
                                voices.clips.lastOrNull()?.at?.let { it > connector.at && it > (feedback?.at ?: 0L) &&
                                    it > (callRecords.lastOrNull()?.time ?: 0L) } == true -> "audio-" + voices.clips.last().at
                                (callRecords.lastOrNull()?.time ?: 0L) > maxOf(connector.at, feedback?.at ?: 0L) ->
                                    "call-" + requireNotNull(callRecords.lastOrNull()).time
                                feedback != null -> "feedback"
                                else -> connector.anchor
                            })
                    }
                }
                if (!embedded && !connected && target != null && !typing && !box.paused) {
                    TextButton({
                        service.change { old ->
                            if (old == config && service.target() == target)
                                old.allowModel(target.id, System.currentTimeMillis()) else old
                        }
                    }) { Text("允许 Nim 使用 " + target.label + " 理解对话") }
                }
                if (unreadable || failed) Text(if (unreadable) "无法读取本机信箱，原件已保留。可在 Nim 设置中清空后重新使用。"
                    else stringResource(R.string.mail_failed),
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                activeWorkflows.values.firstOrNull {
                    it.workflowId != meeting?.workflowId && (it.state == io.sunaro.app.core.connectors.workflow.WorkflowState.RUNNING ||
                        it.state == io.sunaro.app.core.connectors.workflow.WorkflowState.WAITING_APPROVAL)
                }?.let { wf ->
                    WorkflowProgressCapsule(wf, onClick = { discover = true },
                        modifier = Modifier.padding(vertical = 4.dp))
                }
                LetterComposer(draft, {
                    draft = it
                    protectedInput = it.isNotBlank() && (connector.active || protectedInput)
                }, conversation || busy || connector.busy || interpreting != null || homeWorking != null, send = {
                    val text = draft
                    if (conversation || text.isBlank() || interpreting != null || connector.busy || busy ||
                        homeWorking != null || homeRequest != null) return@LetterComposer
                    tap()
                    keyboard?.hide()
                    feedback = null
                    fun consume() {
                        focus.clearFocus()
                        draft = ""
                        protectedInput = false
                    }
                    fun respondHere(answer: String) {
                        feedback = ConnectorChat.Turn(text, answer, System.currentTimeMillis())
                        consume()
                    }
                    if (connector.pendingSlot != null && !connector.editing && connector.capture == null &&
                        io.sunaro.app.core.letters.SlotParser.parseSwitchCommand(text) != null
                    ) {
                        if (connector.accept(text, null)) consume()
                        return@LetterComposer
                    }
                    CaptureCommand.parse(text)?.let { command ->
                        val problem = command.inputProblem
                        if (connector.editing || connector.writing || connector.choices.isNotEmpty()) {
                            connector.ordinaryTurn()
                            vm.showBanner("请先处理当前邮件。输入已保留。")
                        } else if (box.paused) vm.showBanner("Nim 已暂停，输入已保留。")
                        else if (problem != null) vm.showBanner(problem)
                        else if (connector.accept(text, null)) consume()
                        return@LetterComposer
                    }
                    val local = HomeMailRequest.nim(text)
                    if (connector.blockedByPause(text, local)) {
                        connector.ordinaryTurn()
                        vm.showBanner("Nim 已暂停，输入已保留。")
                        return@LetterComposer
                    }
                    val safe = connector.modelInput(text, local)
                    val context = connector.turnContext()
                    val draftRevision = connector.reply
                    val stamp = connector.at
                    val memCmd = if (!connector.editing) NimMemoryCommand.parse(text) else null
                    if (memCmd != null) {
                        consume()
                        handleMemoryCommand(text, memCmd)
                        return@LetterComposer
                    }
                    val routineCmd = if (!connector.editing) NimRoutines.parse(text) else null
                    if (routineCmd != null) {
                        consume()
                        handleRoutineCommand(text, routineCmd)
                        return@LetterComposer
                    }
                    val contCmd = if (!connector.editing) ProjectContinuity.parse(text) else null
                    if (contCmd != null) {
                        consume()
                        handleContinuityCommand(text, contCmd)
                        return@LetterComposer
                    }
                    val noteCmd = if (!connector.editing) NoteContinuity.parseCommand(text) else null
                    if (noteCmd != null) {
                        consume()
                        resolveNoteCommand(
                            cmd = noteCmd,
                            notes = vm.core.notes,
                            paused = box.paused,
                            onFeedback = { feedback = ConnectorChat.Turn(text, it, System.currentTimeMillis()) },
                            onDialog = { noteDialog = it }
                        )
                        return@LetterComposer
                    }
                    val home = NimHome.parse(text, vm.worldNodes.value)
                    if (home != null && !connector.editing) {
                        if (box.paused && home !in listOf(NimHome.Manage, NimHome.ListDevices)) respondHere("Nim 已暂停，恢复后再操作设备。")
                        else {
                            consume()
                            handleHome(text, home)
                        }
                        return@LetterComposer
                    }
                    val homeIssue = if (!connector.editing) NimHome.issueNotice(text, vm.worldNodes.value, discovery) else null
                    if (homeIssue != null) {
                        if (box.paused) respondHere("Nim 已暂停，恢复后再操作设备。")
                        else {
                            consume()
                            feedback = ConnectorChat.Turn(text, homeIssue, System.currentTimeMillis())
                        }
                        return@LetterComposer
                    }
                    val connectorCmd = io.sunaro.app.core.connectors.NimConnectorCommands.parse(text)
                    if (connectorCmd != null && !connector.editing) {
                        val ov = connectorHub.overview.value
                        when (connectorCmd) {
                            io.sunaro.app.core.connectors.NimConnectorCommands.ConnectorCommand.Overview ->
                                respondHere(connectorHub.statusSummaryText() + "\n智能家居 · 已发现 ${devices.size} 台设备")
                            io.sunaro.app.core.connectors.NimConnectorCommands.ConnectorCommand.McpList -> {
                                val summary = if (ov.mcpServers.isEmpty()) "当前尚未添加自定义 MCP 服务，点右上角「应用」即可添加 HTTPS MCP 网关。"
                                else "已配置 ${ov.mcpServers.size} 个 MCP 服务：" + ov.mcpServers.joinToString("、") { "${it.name}（${it.statusLabel}）" }
                                respondHere(summary)
                            }
                            is io.sunaro.app.core.connectors.NimConnectorCommands.ConnectorCommand.WorkspaceRecent -> {
                                val app = ov.oauthApps.firstOrNull { it.id == connectorCmd.providerId }
                                val msg = if (app == null) "未找到对应连接器，可在右上角「应用」查看连接器目录。"
                                else if (app.connected) "${app.displayName} 已授权连接，可拉取近期只读摘要；所有写操作均需人工审批确认。"
                                else "${app.displayName} 当前状态：${app.statusLabel}。${app.statusDetail}（点右上角「应用」可配置并完成 OAuth2 PKCE 接入）"
                                respondHere(msg)
                            }
                            io.sunaro.app.core.connectors.NimConnectorCommands.ConnectorCommand.RemotePcStatus ->
                                respondHere("远程电脑桥接状态：${ov.remotePcState.name}" +
                                    (ov.remotePcHostName?.let { " · 主机 $it" } ?: "（点右上角「应用」发起安全配对，所有高危动作强制审批）"))
                            io.sunaro.app.core.connectors.NimConnectorCommands.ConnectorCommand.ProxyMailStatus ->
                                respondHere(ov.proxyMailboxAddress?.let { "代理收信身份：$it（与私人发信账户严格隔离，绝不静默切换发信人）" }
                                    ?: "尚未配置代理邮箱（nim+<alias>@<domain>），可在右上角「应用」中设置。")
                            io.sunaro.app.core.connectors.NimConnectorCommands.ConnectorCommand.DeviceSyncStatus ->
                                respondHere("跨设备端到端加密同步（AES-GCM-256）：${if (ov.syncEnabled) "已开启" else "未开启"} · 待同步 ${ov.syncPendingCount} 条。隐私硬红线：仅同步任务板与摘要，不上传明文邮件正文与密钥。")
                            NimConnectorCommands.ConnectorCommand.WorkflowStatus,
                            NimConnectorCommands.ConnectorCommand.ProactiveCheck -> {
                                taskQuery(text)
                                consume()
                            }
                            io.sunaro.app.core.connectors.NimConnectorCommands.ConnectorCommand.ExtractForm ->
                                respondHere(mailFormPreview?.let { "已在本机提取表单预览「${it.title}」（共 ${it.fields.size} 项字段，仅预览不自动提交），见上方卡片。" }
                                    ?: "当前未打开包含表单或回执的邮件。打开邮件后会自动展示本机表单预览卡。")
                            io.sunaro.app.core.connectors.NimConnectorCommands.ConnectorCommand.ExtractTrip ->
                                respondHere(mailTripItinerary?.let { "已在本机提取多段行程「${it.title}」（共 ${it.segments.size} 段，冲突 ${it.conflicts.size} 处），见上方行程时间轴。" }
                                    ?: "当前未打开包含航班/列车/酒店行程的邮件。打开行程邮件后会自动生成时间轴卡片。")
                        }
                        return@LetterComposer
                    }
                    fun handle(intent: AgentIntent?, capabilities: String) {
                        if (local?.invalid == true) {
                            vm.showBanner(resources.getString(if (local.invalidDraft) R.string.nim_write_hint else R.string.home_mail_invalid))
                            return
                        }
                        val proposal = intent?.errand(text)
                        if (proposal != null) {
                            quick(proposal, true)
                            return
                        }
                        if (intent?.tool != AgentTool.CHAT && connector.accept(text, local, intent) { action ->
                                action.localResult(service.state.value) { vm.worldNodes.value.map { it.name } }
                            }) {
                            consume()
                            return
                        }
                        connector.ordinaryTurn()
                        if (safe == null || safe != text.trim() || intent == null && (local != null || connector.privateFollowUp(text)) ||
                            intent != null && intent.tool != AgentTool.CHAT) {
                            respondHere(if (connector.editing) "这封草稿还在，想改哪里？也可以说“不发了”。"
                                else "这句留在本机。可以说“读第一封”或“回复这封，说……”")
                            return
                        }
                        if (embedded) {
                            respondHere("这句没有发到普通对话。收起邮件就能回到主页聊天。")
                            return
                        }
                        if (intent == null && recipient == null) {
                            val offline = LocalInitiative.checklist(text, true) { resources.getString(it) }
                                ?: NimErrand.from(text, System.currentTimeMillis())
                            if (offline != null) quick(offline, true)
                            else respondHere("还没有连接聊天模型。仍可查邮件、写信或查看日历。")
                        } else if (recipient != null && service.continueChat(text, recipient, capabilities,
                                profileGeneration = profileBase.generation)) {
                            reaction = intent?.argument?.takeIf { intent.tool == AgentTool.CHAT && it.isNotBlank() }
                                ?.let { PendingReaction(text.trim(), it, box.messages.lastOrNull { line -> line.mine }) }
                            consume()
                        }
                        else vm.showBanner("模型忙碌或授权已变化，输入已保留。")
                    }
                    if (safe == null || recipient == null && modelIntent == null || !connector.captureAllowed()) {
                        handle(null, "")
                    } else {
                        connector.ordinaryTurn()
                        val profileAtSend = profileBase.generation
                        val allowed = connector.captureAllowed
                        val task = turnScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                            try {
                                val permissions = connector.capabilities()
                                if (!allowed()) return@launch
                                val intent = if (modelIntent != null) modelIntent(safe, permissions + context)
                                    else service.interpret(safe, requireNotNull(recipient), permissions + context)
                                if (vm.core.profileBase.current.generation != profileAtSend ||
                                    text != draft || connector.busy || connector.at != stamp || connector.reply !== draftRevision ||
                                    recipient != ProjectRecipient.from(vm.settings.value.letters, service.target()) ||
                                    !allowed()) return@launch
                                if (intent == null && (local != null || io.sunaro.app.core.mail.NimRegistry.default.resolve(
                                        io.sunaro.app.core.mail.NimInput(text, local, connector.rows.indexOf(connector.selected),
                                            connector.rows.size, connector.editing)) != null)) handle(null, permissions)
                                else if (intent == null) {
                                    vm.showBanner("模型这次没能判断你的意思，输入已保留。")
                                } else handle(intent, permissions)
                            } finally {
                                if (interpreting === coroutineContext[Job]) {
                                    interpreting = null
                                    pending = null
                                }
                            }
                        }
                        pending = System.currentTimeMillis() to text
                        interpreting = task
                        task.start()
                    }
                }, tools = {
                    if (conversation) return@LetterComposer
                    voices.stop()
                    tap()
                    focus.clearFocus()
                    tools = true
                }, online = connected, voice = {
                    focus.clearFocus()
                    voices.stop()
                    voiceMenu = true
                }, beforeListen = {
                    focus.clearFocus()
                    keyboard?.hide()
                    voices.stop()
                }, listening = { listening = it })
                if (!embedded && !conversation && !listening) io.sunaro.app.ui.shell.CompactNavigation()
            }
        }
        // Keep the whole call surface edge-to-edge while the stream positions the receipt underneath.
        AnimatedVisibility(
            visible = conversation,
            modifier = Modifier.fillMaxSize(),
            enter = if (reduceMotion) EnterTransition.None else
                fadeIn(tween(220, easing = SunaroMotion.Standard)),
            exit = if (reduceMotion) ExitTransition.None else
                fadeOut(tween(240, delayMillis = 40, easing = androidx.compose.animation.core.FastOutSlowInEasing))
        ) {
            NimConversation(vm, connector, collapsed, { collapsed = it }, { summary ->
                if (summary.isNotBlank()) {
                    val last = maxOf(service.state.value.calls.lastOrNull()?.time ?: 0L, pendingCall?.at ?: 0L)
                    pendingCall = PendingCall(
                        maxOf(System.currentTimeMillis(), last + 1L, connector.at + 1L, (feedback?.at ?: 0L) + 1L),
                        summary.take(600).dropLastWhile(Char::isHighSurrogate)
                    )
                }
                service.recordCall(summary)
            }, { words, intent ->
                val task = intent?.errand(words)
                val home = NimHome.parse(words, vm.worldNodes.value)
                val homeIssue = if (home == null && !connector.editing) {
                    NimHome.issueNotice(words, vm.worldNodes.value, discovery)
                } else null
                val memCmd = if (!connector.editing) NimMemoryCommand.parse(words) else null
                val routineCmd = if (!connector.editing) NimRoutines.parse(words) else null
                val contCmd = if (!connector.editing) ProjectContinuity.parse(words) else null
                val noteCmd = if (!connector.editing) NoteContinuity.parseCommand(words) else null
                if (memCmd != null) handleMemoryCommand(words, memCmd)
                else if (routineCmd != null) handleRoutineCommand(words, routineCmd)
                else if (contCmd != null) handleContinuityCommand(words, contCmd)
                else if (noteCmd != null) resolveNoteCommand(
                    cmd = noteCmd,
                    notes = vm.core.notes,
                    paused = box.paused,
                    onFeedback = { feedback = ConnectorChat.Turn(words, it, System.currentTimeMillis()) },
                    onDialog = { noteDialog = it }
                )
                else if (connector.pendingSlot != null && !connector.editing && connector.capture == null &&
                    io.sunaro.app.core.letters.SlotParser.parseSwitchCommand(words) != null
                ) connector.accept(words, null)
                else if (CaptureCommand.parse(words) != null) connector.accept(words, null)
                else if (NimConnectorCommands.isTaskQuery(words)) taskQuery(words)
                else if (home != null) handleHome(words, home)
                else if (homeIssue != null) {
                    feedback = ConnectorChat.Turn(
                        words,
                        if (box.paused) "Nim 已暂停，恢复后再操作设备。" else homeIssue,
                        System.currentTimeMillis()
                    )
                }
                else if (task != null) quick(task)
                else {
                    val liveBridge = io.sunaro.app.core.voice.LiveFiveLoopBridge.route(
                        rawUtterance = words,
                        paused = box.paused,
                        notes = vm.core.notes,
                        tasks = box.tasks,
                        worldNodes = vm.worldNodes.value
                    )
                    when (liveBridge) {
                        is io.sunaro.app.core.voice.LiveFiveLoopAction.ReadOnlySummary -> {
                            feedback = ConnectorChat.Turn(words, liveBridge.spokenReply, System.currentTimeMillis())
                        }
                        is io.sunaro.app.core.voice.LiveFiveLoopAction.ForegroundConfirm -> {
                            draft = liveBridge.promptCommand
                            protectedInput = true
                            feedback = ConnectorChat.Turn(words, liveBridge.spokenNotice, System.currentTimeMillis())
                        }
                        null -> connector.accept(words, HomeMailRequest.nim(words), intent) { action ->
                            action.localResult(service.state.value) { NimHome.describeDevices(vm.worldNodes.value) }
                        }
                    }
                }
            }, onEditInText = { text ->
                draft = text
                protectedInput = true
            // Preserve the pill during exit. Both launch paths expand the next call.
            }) { conversation = false }
        }
    }
}

/** Meta Muse style compact single-row status: 28dp mark + one title/status block with a 48dp hit target. */
@Composable
private fun RowScope.CompactPartnerHeader(config: LetterAccess, box: Mailbox, busy: Boolean, open: () -> Unit) {
    val pending = box.thoughts.count { it.pending }
    val decisions = remember(box.tasks, box.thoughts) { box.activities(true).size }
    val tap = rememberActionHaptic()
    val thinking = box.tasks.any { it.phase == TaskPhase.RUNNING } ||
        box.thoughts.any { it.stage == ThoughtStage.CONSIDERING }
    val status = when {
        box.paused -> stringResource(R.string.nim_status_paused)
        decisions > 0 -> stringResource(R.string.nim_awaiting_count, stringResource(R.string.nim_status_more), decisions)
        thinking || busy -> stringResource(R.string.nim_status_thinking)
        pending > 0 -> stringResource(R.string.nim_status_active, pending)
        else -> stringResource(R.string.nim_status_idle)
    }
    val density = LocalDensity.current
    val compact = LocalWindowInfo.current.containerSize.width < with(density) { 350.dp.roundToPx() } || density.fontScale >= 1.25f
    val colors = MaterialTheme.colorScheme
    val statusColor = when {
        box.paused || !(thinking || busy || decisions > 0 || pending > 0) -> colors.onSurfaceVariant
        LocalSunaroVisuals.current.isDark -> colors.primary
        else -> lerp(colors.primary, colors.onSurface, .42f)
    }
    Row(
        Modifier.weight(1f).heightIn(min = 48.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
            .clickable(role = Role.Button, onClickLabel = stringResource(R.string.nim_active)) {
                tap()
                open()
            }
            .padding(horizontal = if (compact) 4.dp else SunaroSpace.sm, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp)
    ) {
        Jelly(config.shape, Modifier.size(28.dp), busy || thinking, interactive = false)
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.nim_name), style = MaterialTheme.typography.titleSmall,
                color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(status, style = MaterialTheme.typography.labelSmall, color = statusColor,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (!compact) {
            SunaroIcon(SunaroIcons.ChevronDown, null, size = 14.dp,
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun BudgetDialog(access: LetterAccess, dismiss: () -> Unit, choose: (Int?) -> Unit) {
    var selected by remember { mutableStateOf(access.limit.takeUnless { access.uncapped }) }
    AlertDialog(onDismissRequest = dismiss, title = { Text(stringResource(R.string.task_budget)) },
        text = {
            Column {
                Text(stringResource(R.string.task_budget_info))
                listOf(3, 8, 16, null).forEach { limit ->
                    Row(Modifier.fillMaxWidth().clickable { selected = limit },
                        verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected == limit, { selected = limit })
                        Text(if (limit == null) stringResource(R.string.task_unlimited)
                            else stringResource(R.string.task_limit, limit))
                    }
                }
            }
        }, confirmButton = {
            TextButton({ choose(selected) }) { Text(stringResource(if (selected == null)
                R.string.task_confirm_unlimited else R.string.setup_confirm)) }
        }, dismissButton = { TextButton(dismiss) { Text(stringResource(R.string.setup_cancel)) } })
}
