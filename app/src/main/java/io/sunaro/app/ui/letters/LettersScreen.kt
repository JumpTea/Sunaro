// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import io.sunaro.app.uiString
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.graphics.Brush
import io.sunaro.app.ui.shell.ChatHeader
import androidx.compose.ui.text.style.TextOverflow
import io.sunaro.app.core.connectors.NimHome
import io.sunaro.app.core.mail.HomeMailRequest
import io.sunaro.app.core.mail.CaptureCommand
import io.sunaro.app.core.mail.NimPlan
import io.sunaro.app.core.brain.AgentIntent
import io.sunaro.app.core.brain.AgentTool
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import androidx.activity.compose.*
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.slideInHorizontally
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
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
import io.sunaro.app.core.plans.PlanDiscussion
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import io.sunaro.app.ui.home.ConversationHeader
import io.sunaro.app.ui.shell.ConversationAction
import io.sunaro.app.ui.shell.ConversationScope
import io.sunaro.app.ui.shell.rememberDirectTools
import io.sunaro.app.core.voice.ToolSurface
import io.sunaro.app.ui.shell.LocalConversationInputs
import io.sunaro.app.ui.shell.LocalPageActive
import io.sunaro.app.ui.shell.MainTab
import io.sunaro.app.ui.shell.canOfferLiveCalls
import io.sunaro.app.ui.shell.conversationScope
import io.sunaro.app.ui.shell.rememberReduceMotion
import io.sunaro.app.ui.home.PlanCollection
import io.sunaro.app.ui.home.PlanPrompt
import io.sunaro.app.ui.shell.MainPage
import io.sunaro.app.ui.panels.*
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.theme.*

@Composable
internal fun LettersScreen(vm: SunaroViewModel, openReminder: Boolean = false,
    openMorning: Boolean = false, morningOpened: () -> Unit = {},
    openAgenda: Boolean = false, agendaOpened: () -> Unit = {},
    openNimCall: Boolean = false, nimCallOpened: () -> Unit = {},
    openNimVideoCall: Boolean = false, nimVideoCallOpened: () -> Unit = {},
    initialQuery: String? = null, initialIntent: AgentIntent? = null,
    modelIntent: (suspend (String, String) -> AgentIntent?)? = null, consumed: () -> Unit = {},
    embedded: Boolean = false, onOpenNotebook: () -> Unit = {},
    connector: ConnectorChat = LocalMailConversation.current ?: rememberConnectorChat(vm.core.mailAccounts),
    modelWriter: (suspend (String, io.sunaro.app.core.mail.MailDraft?) -> String?)? = null,
    onOpenSettings: () -> Unit = {}, onOpenInfoCenter: () -> Unit = {}, back: () -> Unit) {
    val active = LocalPageActive.current
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val inputs = if (embedded) null else LocalConversationInputs.current
    val composer = inputs?.nimDraft ?: remember { NimDraft() }
    val panels = remember(composer) { LettersPanels(composer) }
    val editorActive = remember(panels) { mutableStateOf(false) }
    val canEdit = active && !panels.coversTimeline && !panels.discover
    DisposableEffect(panels, canEdit) {
        editorActive.value = canEdit
        onDispose { editorActive.value = false }
    }
    DisposableEffect(composer, connector) {
        onDispose { composer.clearProtected() }
    }
    BackHandler(enabled = active, onBack = back)
    val tap = rememberActionHaptic()
    val service = vm.core.letters
    val boxState = service.state.collectAsStateWithLifecycle()
    val box by boxState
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
    val chatProblem by service.chatProblem.collectAsStateWithLifecycle()
    val unreadable by service.unreadable.collectAsStateWithLifecycle()
    val profileBaseState = vm.core.profileBase.state.collectAsStateWithLifecycle()
    val profileBase by profileBaseState
    val settingsState = vm.settings.collectAsStateWithLifecycle()
    val settings by settingsState
    val config = settings.letters
    val account = vm.core.deepSeekChat.signedIn.collectAsStateWithLifecycle().value
    val mode = vm.brainMode.collectAsStateWithLifecycle().value
    val target = remember(settings.brain, account, mode) { service.target() }
    val briefs = service.briefings
    val morning = briefs?.state?.collectAsStateWithLifecycle()?.value
    val morningProblem = briefs?.problem?.collectAsStateWithLifecycle()?.value == true
    var jumpTo by remember(composer) { mutableStateOf<Letter?>(null) }
    LaunchedEffect(openMorning, ready, embedded) {
        if (!embedded && openMorning && ready) { panels.showMorning = true; morningOpened() }
    }
    panels.ProfileAndProjectPanels(vm, box, config, target, settings, profileBase)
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
    var sendToken by remember { mutableLongStateOf(0L) }
    var pending by remember(panels, config.destination, config.cloudSince) { mutableStateOf<PendingChat?>(null) }
    var unsent by remember(panels, config.destination, config.cloudSince) { mutableStateOf<PendingChat?>(null) }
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
    var interpreting by remember(panels) { mutableStateOf<Job?>(null) }
    fun restore(turn: PendingChat) {
        if (vm.core.profileBase.current.generation != profileBase.generation ||
            !config.sameSources(vm.settings.value.letters)) return
        if (panels.draft.isEmpty()) {
            panels.composeDraft(turn.text, turn.skill)
            panels.protectedInput = turn.privateInput
        } else {
            // Never replace a newer draft, even if it happens to have identical text.
            unsent = turn
        }
    }
    // continueChat accepts work before its IO coroutine has saved the user's letter.
    // Keep the preview until that write wins, including when busy toggles within one frame.
    LaunchedEffect(pending, interpreting, box.messages) {
        val turn = pending ?: return@LaunchedEffect
        if (interpreting != null) return@LaunchedEffect
        if (!turn.recorded(box.messages)) {
            service.busy.first { !it }
            if (pending !== turn) return@LaunchedEffect
            if (!turn.recorded(service.state.value.messages)) {
                restore(turn)
                vm.showBanner(uiString(R.string.ui_letters_screen_message_unsaved_try_again))
            }
        }
        pending = null
    }
    val feedbackState = remember(profileBase.generation, config.destination, config.cloudSince, target, box.paused) {
        mutableStateOf<ConnectorChat.Turn?>(null)
    }
    var feedback by feedbackState
    val write = rememberWorkspaceWrite(feedback?.takeIf { it.capability != null }?.ask.orEmpty(), feedback?.at)
    panels.RoutineAndNoteDialogs(vm, connector, box, feedbackState, onOpenNotebook)
    val devicesState = vm.worldNodes.collectAsStateWithLifecycle()
    val discoveryState = vm.discovery.collectAsStateWithLifecycle()
    val homeRequestState = remember(revision) { mutableStateOf<Pair<String, NimHome>?>(null) }
    var homeRequest by homeRequestState
    val manageHomeState = rememberSaveable { mutableStateOf(false) }
    val manageHome by manageHomeState
    DisposableEffect(revision, panels, config.destination, config.cloudSince) {
        onDispose {
            // A cancelled inference must not restore a private reply into a later connector.
            if (pending?.privateInput == true) pending = null
            panels.homeWorking?.cancel()
            interpreting?.cancel()
        }
    }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_STOP) {
        if (interpreting != null) vm.showBanner(uiString(R.string.ui_letters_screen_app_moved_background_message_unsent))
        if (connector.active || panels.protectedInput || interpreting != null) panels.draft = ""
        panels.voiceMenu = false
        panels.dismissDictation()
        voices.clear()
        actions.clear()
        reaction = null
        pending = null
        unsent = null
        homeRequest = null
        panels.homeWorking?.cancel()
        panels.homeWorking = null
        interpreting?.cancel()
        interpreting = null
        feedback = feedback?.let { turn -> turn.capability?.let { turn.copy(ask = uiString(it.title)) } }
        panels.protectedInput = false
        connector.stopForBackground()
    }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
        connector.resumeFromBackground()
    }
    connector.handoffReceipt?.let { receipt ->
        LaunchedEffect(receipt) { connector.expireReceipt(receipt) }
    }
    val photoPicker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia(), connector::picked)
    LaunchedEffect(openAgenda, ready, embedded) {
        if (!embedded && openAgenda && ready) { panels.agenda = true; agendaOpened() }
    }
    if (panels.agenda) NimAgendaSheet(vm) { panels.agenda = false }
    val resources = LocalContext.current.resources
    val errandState = remember(openReminder, ready) {
        mutableStateOf(if (openReminder && ready && !box.paused) NimErrand(TaskKind.REMINDER) else null)
    }
    var errand by errandState
    DisposableEffect(revision) { onDispose { errand = null } }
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
    val focus = LocalFocusManager.current
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val typing = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val connectorHub = vm.core.connectorHub
    val previews = rememberMailPreviews(connector)
    val commands = LettersCommands(
        panels, vm, connector, turnScope, boxState, settingsState, profileBaseState, config, connected,
        morning, devicesState, discoveryState, feedbackState, homeRequestState, manageHomeState,
        previews
    )
    panels.ErrandDialog(service, box, config, errandState)
    commands.HomeDialogs()

    LaunchedEffect(initialQuery, ready) {
        if (ready && initialQuery != null) {
            val request = HomeMailRequest.nim(initialQuery)
            val skill = if (initialIntent == null && !connector.editing && request == null &&
                CaptureCommand.parse(initialQuery) == null
            ) NimLocalSkill.parse(initialQuery, vm.worldNodes.value, vm.discovery.value) else null
            if (request == null && initialIntent == null && commands.handleCapability(initialQuery)) Unit
            else if (skill != null) commands.handleSkill(initialQuery, skill)
            else if (!commands.acceptConnector(initialQuery, request, initialIntent)) {
                if (panels.draft.isEmpty()) {
                    panels.draft = initialQuery
                    panels.protectedInput = true
                }
                vm.showBanner(uiString(R.string.ui_letters_screen_action_still_progress_check_text))
            }
            consumed()
        }
    }
    val session by vm.activeSessionId.collectAsStateWithLifecycle()
    val owner = ConversationScope(session, settings.persona, settings.cardId)
    val direct = rememberDirectTools(vm, owner, ToolSurface.NIM_TEXT, active && !embedded && !panels.conversation)
    val exchanges by direct.history.collectAsStateWithLifecycle()
    val runningTool = exchanges.lastOrNull()?.let { it.answer == null } == true
    val attachments = inputs?.takeIf { it.scope == owner && it.recipient == recipient }?.nim
        ?: io.sunaro.app.ui.home.rememberAttachments(vm, session, recipient = recipient)
    val attach = if (embedded) null else io.sunaro.app.ui.components.attachmentPicker(attachments)
    val canRead = !runningTool && !attachments.attached && panels.draft.isBlank() && !connector.busy && !connector.editing && !busy &&
        interpreting == null && !listening && panels.homeWorking == null && homeRequest == null
    val canStart = canRead && !box.paused
    val sheets = panels.lettersSheetsHost(vm, connector, commands, boxState, config, target, connected,
        errandState, feedbackState, manageHomeState, devicesState, discoveryState, canRead, canStart,
        tap, voices, actions, attachments.temporary, attach) {
        photoPicker.launch(androidx.activity.result.PickVisualMediaRequest(
            androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly))
    }
    val calendarHandoff = sheets.calendarHandoff
    val gutter = ChatHeader.current().nimGutter
    var showPlans by remember(session) { mutableStateOf(false) }
    fun openPlans() {
        focus.clearFocus()
        keyboard?.hide()
        voices.stop()
        showPlans = true
    }
    if (!embedded && showPlans) {
        PlanCollection(vm, session, dismiss = { showPlans = false }) { toNim ->
            showPlans = false
            if (!toNim) back()
        }
    }
    val requests = vm.homeDrafts.requests
    val destination = requests.destination(MainTab.NIM, owner, active && !embedded)
    fun preparePanel() {
        focus.clearFocus()
        keyboard?.hide()
        voices.stop()
    }
    fun openDestination(action: ConversationAction) {
        if (action == ConversationAction.VIDEO || action == ConversationAction.VOICE) {
            val live = vm.core.liveCalls
            live.enqueue(live.currentRequest(io.sunaro.app.core.live.CallRole.NIM, action == ConversationAction.VIDEO))
        } else panels.openDestination(action)
    }
    LaunchedEffect(openNimCall, openNimVideoCall, ready, active, embedded, lifecycle) {
        if (!embedded && ready && active && lifecycle.isAtLeast(Lifecycle.State.RESUMED) &&
            (openNimCall || openNimVideoCall)) {
            preparePanel()
            openDestination(if (openNimVideoCall) ConversationAction.VIDEO else ConversationAction.VOICE)
            if (openNimVideoCall) nimVideoCallOpened() else nimCallOpened()
        }
    }
    LaunchedEffect(destination, ready, active, lifecycle) {
        if (destination != null && ready && active && lifecycle.isAtLeast(Lifecycle.State.RESUMED)) {
            requests.accept(destination, vm.conversationScope()) {
                preparePanel()
                openDestination(it)
            }
        }
    }
    val composerBusy = runningTool || panels.conversation || busy || connector.busy || pending != null ||
        interpreting != null || panels.homeWorking != null
    fun startCall(action: ConversationAction) {
        if (!embedded && editorActive.value && owner == vm.conversationScope() &&
            lifecycle.isAtLeast(Lifecycle.State.RESUMED) && !listening &&
            canOfferLiveCalls(panels.draft, attachments.attached, composerBusy)) {
            requests.open(MainTab.NIM, owner, action)
        }
    }
    val plan = if (embedded || busy || unreadable || live != null || pending != null ||
        interpreting != null || panels.conversation || listening || connector.busy) null
    else remember(box.messages, box.pending, box.paused, revision) { PlanDiscussion.nimOffer(box) }
    val planEntry = plan?.let { offer ->
        val shelf by vm.core.planCards.shelf.collectAsStateWithLifecycle()
        if (offer.id in shelf.skipped) return@let null
        InlineTurn("plan-" + offer.reply, box.messages.last().time) {
            PlanPrompt(vm, offer, resolve = { service.resolvePlan(vm.core.planCards, offer, it) }, open = ::openPlans)
        }
    }
    Box(Modifier.fillMaxSize()) {
        val hidden = panels.drawer || panels.conversation && !panels.collapsed
        Surface(Modifier.fillMaxSize().then(if (hidden) Modifier.clearAndSetSemantics { } else Modifier),
            color = if (embedded) androidx.compose.ui.graphics.Color.Transparent else MaterialTheme.colorScheme.background) {
            val visual = LocalSunaroVisuals.current
            val appearance by vm.appearance.collectAsStateWithLifecycle()
            if (!embedded && visual.warmInk && appearance.background.kind == io.sunaro.app.appearance.BackgroundKind.AMBIENT) {
                io.sunaro.app.ui.home.SoftOrbGlow(io.sunaro.app.core.brain.Mood.CALM)
            }
            val page = if (embedded || visual.warmInk) Modifier
            else Modifier.background(Brush.verticalGradient(listOf(
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = .27f),
                MaterialTheme.colorScheme.surface,
                MaterialTheme.colorScheme.secondaryContainer.copy(alpha = .18f)
            )))
            MainPage(modifier = page, gutter = gutter, embedded = embedded) {
                if (embedded) Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.ui_letters_screen_nim_mail), Modifier.weight(1f).padding(start = 4.dp).semantics { heading() },
                        style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    TextButton(back, enabled = !connector.sending, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.ui_letters_screen_collapse_mail)) }
                } else {
                    ConversationHeader(vm, MainTab.NIM, onOpenDrawer = {
                        preparePanel()
                        panels.drawer = true
                    }, selectedAction = {
                        preparePanel()
                        panels.activity = ""
                    }, modifier = Modifier.padding(vertical = 6.dp))
                    if (panels.conversation && panels.collapsed && settings.dynamicIslandEnabled) {
                        TextButton({ panels.collapsed = false }, Modifier.heightIn(min = 48.dp)) {
                            SunaroIcon(SunaroIcons.Handset, null, size = 20.dp)
                            Text(stringResource(R.string.ui_letters_screen_return_call))
                        }
                    }
                }
                if (!manageHome && !panels.conversation) {
                    io.sunaro.app.ui.home.StatusBanner(vm, obscured = !active || panels.coversTimeline || homeRequest != null)
                }
                if (config.checksMail && initialQuery == null)
                    MailArrivalHint(connector, active && !panels.drawer && canRead && pending == null && feedback == null && connector.handoffReceipt == null &&
                        !connector.active && !typing && !panels.options && !panels.manageMail)
                if (!embedded && box.monitors.any { it.change.isNotEmpty() } && !typing) TextButton({ panels.center = true }) {
                    Text(stringResource(R.string.nt_changed))
                }
                if (box.paused && !typing) Text(stringResource(R.string.task_pause_hint), style = MaterialTheme.typography.bodySmall)
                val meetingWorkflow = vm.core.meetingWorkflow
                val activeWorkflows by connectorHub.workflows.snapshots.collectAsStateWithLifecycle()
                val extractedCards = commands.extractedCards()
                val meeting = box.meeting?.takeIf { !box.paused && calendarHandoff.inFlight != it.id && (!embedded ||
                    connector.tool == io.sunaro.app.core.mail.NimPlan.Meeting) }
                val meetingReview = meeting?.let { ticket ->
                    val shown = activeWorkflows[ticket.workflowId]
                    ReviewOnReturn(ticket, meetingWorkflow)
                    InlineTurn(ticket.workflowId, ticket.at) {
                        MeetingReturn(ticket, meetingWorkflow, shown, service.tasks, config.shape, config.notify)
                    }
                }
                val followup = automaticFollowup(service, box, config, canStart && active && !panels.drawer && !embedded && !typing &&
                    !connector.active && connector.handoffReceipt == null && feedback == null && !panels.conversation && !panels.options && !panels.agenda && !panels.discover &&
                    !panels.manageMail && panels.project == null && panels.activity == null && !panels.voiceMenu && !panels.dictate && pending == null,
                    open = { panels.agenda = true })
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
                    InlineTurn("morning", state.checked) { MorningCard(state) { panels.showMorning = true } }
                }
                val entries = connectorItems(connector, service, calendarHandoff, config.shape, { panels.agenda = true }, {
                    photoPicker.launch(androidx.activity.result.PickVisualMediaRequest(
                        androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly))
                }, manage = { connector.armAccountHandoff(); panels.manageMail = true }, openNote = { receipt ->
                    connector.openCapturedNote(receipt, { id ->
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            vm.core.notes.selectNote(id) != null
                        }
                    }, onOpenNotebook)
                }) + extractedCards + listOfNotNull(planEntry, morningCard, meetingReview, followup, feedback?.let { turn ->
                    InlineTurn("feedback", turn.at) {
                        NimBubble(turn.ask, true, config.shape)
                        if (turn.capability != null) OnDemandEnableCard(vm, turn.capability, commands::runSyncReconcile,
                            prompt = turn.ask, write = write) { feedback = null }
                        else if (turn.followup) FollowupAnswer(turn, connector, connectorHub.proactive,
                            service, box, config, open = { panels.agenda = true })
                        else NimBubble(turn.answer, false, config.shape)
                    }
                }) + exchanges.map { turn ->
                    InlineTurn(turn.id, turn.at) {
                        NimBubble(turn.words, true, config.shape)
                        if (turn.answer == null) NimWaiting(config.shape)
                        else NimBubble(turn.answer, false, config.shape)
                    }
                } + records + replies + voices.clips.map { clip ->
                        InlineTurn("audio-" + clip.at, clip.at) { VoiceMessageRow(voices, clip, !panels.conversation) }
                    } + listOfNotNull(
                        pending?.takeUnless { it.recorded(box.messages) }?.let { (at, text) -> InlineTurn("pending", at) {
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
                    EmptyLetters(config.shape, connected, typing, edit = { if (panels.draft.isBlank()) panels.draft = it },
                        brief = if (canStart && !panels.conversation) ({ sheets.startApp(uiString(R.string.ui_composer_projects_what_needs_my_attention_today)) }) else null)
                } else {
                    val covered = !active || destination != null || panels.coversTimeline || panels.discover ||
                        attachments.vaultOpen || showPlans || errand != null || manageHome || homeRequest != null
                    CompositionLocalProvider(LocalMessageActions provides actions) {
                        LetterStream(timeline, config.shape, if (embedded || covered) null else service::read, { panels.activity = it }, { panels.project = it },
                            { ProjectReply(vm, service, it, config, target, box.paused) },
                            { panels.offer = it; panels.seed = it.goal; panels.project = "new" }, { service.dismissOffer(it) },
                            follow = { panels.seed = it; panels.project = "new" }, board = service.tasks,
                            remind = { letter ->
                                if (letter.suggestedList.isNotEmpty()) sheets.quick(NimErrand(TaskKind.CHECKLIST, letter.suggestedList))
                                else sheets.quick(NimErrand(TaskKind.REMINDER, box.messages.filter {
                                    it.dispatch.isNotEmpty() && it.dispatch == letter.dispatch
                                }.joinToString("\n") { it.text }.ifBlank { letter.text }.take(600).dropLastWhile(Char::isHighSurrogate)))
                            }, stop = { service.stopRemaining(it) }, inline = entries,
                            jumpTo = jumpTo, jumped = { jumpTo = null },
                            reveal = when {
                                feedback != null -> "feedback"
                                connector.handoffReceipt != null -> "handoff"
                                connector.tool is NimPlan.External && connector.message.isNotEmpty() -> "question"
                                else -> null
                            },
                            anchor = when {
                                pending != null -> "pending"
                                exchanges.lastOrNull()?.let {
                                    it.at >= maxOf(connector.at, feedback?.at ?: 0L, box.messages.lastOrNull()?.time ?: 0L,
                                        callRecords.lastOrNull()?.time ?: 0L, voices.clips.lastOrNull()?.at ?: 0L)
                                } == true -> exchanges.last().id
                                !embedded && (live != null || planEntry != null && box.messages.last().time >= connector.at) -> null
                                followup != null -> followup.key
                                meeting != null && meeting.at >= maxOf(connector.at, feedback?.at ?: 0L,
                                    callRecords.lastOrNull()?.time ?: 0L, voices.clips.lastOrNull()?.at ?: 0L) -> meeting.workflowId
                                !connector.active && connector.handoffReceipt?.at?.let {
                                    it >= maxOf(callRecords.lastOrNull()?.time ?: 0L, voices.clips.lastOrNull()?.at ?: 0L,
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
                    }) { Text(stringResource(R.string.ui_letters_screen_allow_nim_use) + target.label + uiString(R.string.ui_letters_screen_understand_chat)) }
                }
                if (unreadable || failed || chatProblem != null) Text(if (unreadable) uiString(R.string.ui_letters_screen_cannot_read_local_inbox_original)
                    else chatProblem ?: stringResource(R.string.mail_failed),
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                activeWorkflows.values.firstOrNull {
                    it.workflowId != meeting?.workflowId && (it.state == io.sunaro.app.core.connectors.workflow.WorkflowState.RUNNING ||
                        it.state == io.sunaro.app.core.connectors.workflow.WorkflowState.WAITING_APPROVAL)
                }?.let { wf ->
                    WorkflowProgressCapsule(wf, onClick = { panels.discover = true },
                        modifier = Modifier.padding(vertical = 4.dp))
                }
                unsent?.let { turn ->
                    OutlinedButton({
                        if (panels.draft.isEmpty()) {
                            restore(turn)
                            unsent = null
                        }
                    }, enabled = panels.draft.isEmpty()) { Text(stringResource(R.string.ui_letters_screen_restore_unsent_message)) }
                }
                if (!embedded) io.sunaro.app.ui.components.AttachmentTray(attachments)
                if (!embedded && canStart && !connector.active && !typing) SkillShortcuts(vm) {
                    panels.composeDraft(it, true)
                }
                LetterComposer(panels.draft, {
                    if (!editorActive.value) return@LetterComposer
                    panels.composeDraft(it)
                    panels.protectedInput = it.isNotBlank() && (connector.active || panels.protectedInput)
                }, composerBusy, send = {
                    if (!editorActive.value || !lifecycle.isAtLeast(Lifecycle.State.RESUMED) ||
                        profileBase.generation != vm.core.profileBase.current.generation) return@LetterComposer
                    val text = panels.draft
                    val blocked = when {
                        homeRequest != null -> uiString(R.string.ui_letters_screen_confirm_cancel_home_action_first)
                        panels.homeWorking != null -> uiString(R.string.ui_letters_screen_processing_home_action_text_kept)
                        panels.conversation -> uiString(R.string.ui_letters_screen_end_call_first_text_kept)
                        !ready -> uiString(R.string.ui_letters_screen_nim_getting_ready_text_kept)
                        (box.paused || connector.editing || connector.writing) && io.sunaro.app.core.connectors.WorkspaceActionParser.parse(text) != null ->
                            uiString(if (box.paused) R.string.ui_letters_screen_nim_paused_text_saved else R.string.ui_letters_screen_finish_current_action_first_text)
                        connector.busy || connector.appLaunch != null || connector.capture != null -> uiString(R.string.ui_letters_screen_finish_current_action_first_text)
                        direct.busy || pending != null || interpreting != null || service.busy.value -> uiString(R.string.ui_letters_screen_previous_message_still_processing_text)
                        panels.skillDraft && attachments.attached -> uiString(R.string.ui_cap_skill_text_only)
                        text.isBlank() && !attachments.attached -> uiString(R.string.ui_letters_screen_enter_message)
                        else -> null
                    }
                    if (blocked != null) {
                        vm.showBanner(blocked)
                        return@LetterComposer
                    }
                    tap()
                    keyboard?.hide()
                    feedback = null
                    val turn = PendingChat(System.currentTimeMillis(), text, box.messages.lastOrNull { it.mine },
                        panels.protectedInput || connector.active, ++sendToken, panels.skillDraft)
                    var accepted = false
                    var recording = false
                    fun clearInput() {
                        focus.clearFocus()
                        panels.draft = ""
                        panels.protectedInput = false
                    }
                    fun consume() {
                        accepted = true
                        if (pending !== turn) clearInput()
                    }
                    fun respondHere(answer: String) {
                        feedback = ConnectorChat.Turn(text, answer, System.currentTimeMillis())
                        consume()
                    }
                    if (attachments.attached) {
                        when {
                            embedded || panels.protectedInput || connector.active || connector.editing ||
                                text.isNotBlank() && (AgentIntent.privateTurn(text) ||
                                    connector.modelInput(text, HomeMailRequest.nim(text)) != text.trim()) ->
                                vm.showBanner(uiString(R.string.ui_vault_private))
                            box.paused -> vm.showBanner(uiString(R.string.ui_letters_screen_nim_paused_text_saved))
                            attachments.submit(text, profileBase.generation) -> {
                                consume()
                                pending = turn.copy(text = attachments.question(text))
                            }
                        }
                        return@LetterComposer
                    }
                    if (turn.skill) {
                        if (commands.sendSkill(text, recipient)) {
                            consume()
                            pending = turn
                        }
                        return@LetterComposer
                    }
                    if (connector.pendingSlot != null && !connector.editing && connector.capture == null &&
                        io.sunaro.app.core.letters.SlotParser.parseSwitchCommand(text) != null
                    ) {
                        if (connector.accept(text, null)) consume()
                        else vm.showBanner(uiString(R.string.ui_letters_screen_slot_changed_text_kept))
                        return@LetterComposer
                    }
                    if (!embedded && !turn.privateInput && !connector.editing && !connector.writing &&
                        connector.choices.isEmpty() && connector.pendingSlot == null &&
                        FollowCommand.parse(text) == null && !CrossEntityLookup.requestsHome(text) &&
                        direct.handles(text)) {
                        if (direct.submit(text)) consume() else vm.showBanner(uiString(R.string.tool_stale))
                        return@LetterComposer
                    }
                    CaptureCommand.parse(text)?.let { command ->
                        val problem = command.inputProblem
                        if (connector.editing || connector.writing || connector.choices.isNotEmpty()) {
                            connector.ordinaryTurn()
                            vm.showBanner(uiString(R.string.ui_letters_screen_finish_current_email_first_text))
                        } else if (box.paused) vm.showBanner(uiString(R.string.ui_letters_screen_nim_paused_text_saved))
                        else if (problem != null) vm.showBanner(problem)
                        else if (connector.accept(text, null)) consume()
                        else vm.showBanner(uiString(R.string.ui_letters_screen_finish_current_action_first_note))
                        return@LetterComposer
                    }
                    val local = HomeMailRequest.nim(text)
                    if (connector.blockedByPause(text, local)) {
                        connector.ordinaryTurn()
                        vm.showBanner(uiString(R.string.ui_letters_screen_nim_paused_text_saved))
                        return@LetterComposer
                    }
                    if (local?.invalid == true) {
                        vm.showBanner(resources.getString(if (local.invalidDraft) R.string.nim_write_hint else R.string.home_mail_invalid))
                        return@LetterComposer
                    }
                    if (local == null) {
                        if (commands.handleCapability(text)) {
                            consume()
                            return@LetterComposer
                        }
                        NimLocalSkill.parse(text, vm.worldNodes.value, vm.discovery.value)?.let {
                            if (connector.editing) {
                                connector.ordinaryTurn()
                                vm.showBanner(uiString(R.string.ui_letters_screen_save_close_email_draft_first))
                            } else {
                                consume()
                                commands.handleSkill(text, it)
                            }
                            return@LetterComposer
                        }
                    }
                    // Includes mail selection, draft edits and confirmations that have no standalone plan.
                    if (commands.acceptConnector(text, local)) {
                        consume()
                        return@LetterComposer
                    }
                    if (local != null || connector.editing && connector.localPlan(text, local) != null) {
                        vm.showBanner(if (connector.editing) uiString(R.string.ui_letters_screen_save_close_email_draft_first) else uiString(R.string.ui_letters_screen_action_incomplete_text_kept))
                        return@LetterComposer
                    }
                    NimLocalSkill.errand(text, true) { resources.getString(it) }?.let {
                        if (connector.editing || embedded) {
                            connector.ordinaryTurn()
                            vm.showBanner(uiString(R.string.ui_letters_screen_collapse_mail_before_adding_reminders))
                        } else sheets.quick(it, true)
                        return@LetterComposer
                    }
                    val safe = connector.modelInput(text, local)
                    val context = connector.turnContext()
                    val draftRevision = connector.reply
                    val stamp = connector.at
                    fun handle(intent: AgentIntent?, capabilities: String) {
                        val proposal = intent?.errand(text)
                        if (proposal != null) {
                            sheets.quick(proposal, true)
                            panels.sourceDraft = text
                            return
                        }
                        if (intent != null && intent.tool != AgentTool.CHAT && commands.acceptConnector(text, local, intent)) {
                            consume()
                            return
                        }
                        connector.ordinaryTurn()
                        if (safe == null || safe != text.trim() || connector.privateFollowUp(text) ||
                            intent == null && connector.editing ||
                            intent != null && intent.tool != AgentTool.CHAT) {
                            respondHere(if (connector.editing) uiString(R.string.ui_letters_screen_draft_here_what_would_you)
                                else uiString(R.string.ui_letters_screen_kept_device_try_read_first))
                            return
                        }
                        if (embedded) {
                            respondHere(uiString(R.string.ui_letters_screen_kept_out_regular_chat_collapse))
                            return
                        }
                        if (intent == null && recipient == null) {
                            respondHere(uiString(R.string.ui_letters_screen_no_chat_model_connected_mail))
                        } else if (recipient != null && service.continueChat(text, recipient, capabilities,
                                profileGeneration = profileBase.generation)) {
                            consume()
                            recording = true
                            pending = turn
                            reaction = intent?.argument?.takeIf { intent.tool == AgentTool.CHAT && it.isNotBlank() }
                                ?.let { PendingReaction(text.trim(), it, turn.before) }
                        }
                        else vm.showBanner(uiString(R.string.ui_letters_screen_model_busy_access_changed_text))
                    }
                    if (safe == null || recipient == null && modelIntent == null || !connector.captureAllowed()) {
                        handle(null, "")
                    } else {
                        connector.ordinaryTurn()
                        val profileAtSend = profileBase.generation
                        val allowed = connector.captureAllowed
                        // The editor is already clear when the coroutine starts. Bind to this send and grant only.
                        fun current() = pending?.token == turn.token && allowed() &&
                            vm.core.profileBase.current.generation == profileAtSend &&
                            recipient == ProjectRecipient.from(vm.settings.value.letters, service.target())
                        val task = turnScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                            try {
                                withFrameNanos { }
                                var permissions = ""
                                val inferred = try {
                                    permissions = connector.capabilities()
                                    when {
                                        !current() -> null
                                        modelIntent != null -> modelIntent(safe, permissions + context)
                                        else -> service.interpret(safe, requireNotNull(recipient), permissions + context)
                                    }
                                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) { null }
                                if (!current()) {
                                    vm.showBanner(uiString(R.string.ui_letters_screen_model_access_changed_message_unsent))
                                    return@launch
                                }
                                val intent = connector.afterInference(turn.text, safe, local, inferred,
                                    recipient != null, stamp, draftRevision)
                                if (intent != null) handle(intent, permissions)
                                else vm.showBanner(uiString(R.string.ui_letters_screen_cannot_process_safely_text_kept))
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                if (pending === turn && !allowed()) vm.showBanner(uiString(R.string.ui_letters_screen_authorization_changed_message_unsent))
                                throw e
                            } catch (_: Exception) {
                                vm.showBanner(uiString(R.string.ui_letters_screen_cannot_send_yet_try_again))
                            } finally {
                                if (interpreting === coroutineContext[Job]) {
                                    interpreting = null
                                    if (!recording && pending === turn) {
                                        pending = null
                                        if (!accepted) restore(turn)
                                    }
                                }
                            }
                        }
                        pending = turn
                        clearInput()
                        interpreting = task
                        task.start()
                    }
                }, tools = {
                    if (panels.conversation) return@LetterComposer
                    voices.stop()
                    tap()
                    focus.clearFocus()
                    panels.tools = true
                }, online = connected, attachment = attachments.attached, voice = {
                    preparePanel()
                    panels.beginDictation()
                }, liveVoice = if (embedded) null else ({ startCall(ConversationAction.VOICE) }),
                    liveVideo = if (embedded) null else ({ tap(); startCall(ConversationAction.VIDEO) }),
                    canListen = canEdit && !showPlans && !attachments.vaultOpen && !manageHome && homeRequest == null,
                    dictate = panels.inlineDictation, dictated = { panels.inlineDictation = false },
                    beforeListen = ::preparePanel, listening = { listening = it })
            }
        }
        if (!embedded) {
            val reduced = rememberReduceMotion()
            AnimatedVisibility(
                visible = active && panels.drawer, modifier = Modifier.fillMaxSize(),
                enter = if (reduced) EnterTransition.None else slideInHorizontally(SunaroMotion.enter()) { -it },
                exit = ExitTransition.None
            ) {
                panels.NimDrawer(vm, config, box, busy, ::openPlans, onOpenInfoCenter, onOpenSettings) { jumpTo = it }
            }
        }
        NimCallHost(
            vm = vm,
            connector = connector,
            panels = panels,
            videoRequested = panels.requestedNimVideo,
            videoRequestConsumed = { panels.requestedNimVideo = false }
        ) { summary ->
            if (summary.isNotBlank()) {
                val last = maxOf(service.state.value.calls.lastOrNull()?.time ?: 0L, pendingCall?.at ?: 0L)
                pendingCall = PendingCall(
                    maxOf(System.currentTimeMillis(), last + 1L, connector.at + 1L, (feedback?.at ?: 0L) + 1L),
                    summary.take(600).dropLastWhile(Char::isHighSurrogate)
                )
            }
            service.recordCall(summary)
        }
    }
}
