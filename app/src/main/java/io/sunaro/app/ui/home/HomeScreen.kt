// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

import io.sunaro.app.ui.letters.swipeHome
import kotlinx.coroutines.launch
import io.sunaro.app.ui.shell.CompactNavigation
import io.sunaro.app.ui.shell.LocalNavigation
import io.sunaro.app.ui.shell.MainTab
import io.sunaro.app.core.brain.AgentTool
import io.sunaro.app.core.brain.AgentIntent
import io.sunaro.app.core.brain.BrainMode
import kotlinx.coroutines.Dispatchers
import androidx.compose.ui.semantics.clearAndSetSemantics
import io.sunaro.app.core.brain.isTemporaryChat
import io.sunaro.app.core.digest.MessageBrief
import io.sunaro.app.core.letters.NimErrand
import io.sunaro.app.core.letters.LocalInitiative
import io.sunaro.app.core.letters.NimAgenda
import io.sunaro.app.ui.letters.NimAgendaSheet
import io.sunaro.app.ui.letters.ErrandSheet
import io.sunaro.app.ui.vision.*

import io.sunaro.app.core.brain.ConversationEngine
import io.sunaro.app.core.brain.ChatRole
import io.sunaro.app.core.brain.ChatLine
import io.sunaro.app.core.brain.ChatLineKind
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.appearance.AmbientStyle
import io.sunaro.app.core.agent.HandoffResult
import io.sunaro.app.core.evolution.ProposalStatus
import io.sunaro.app.ui.components.glassSurface
import io.sunaro.app.ui.fx.ChromaticEdge
import io.sunaro.app.ui.fx.ComfortOverlay
import io.sunaro.app.ui.fx.scanlines
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.shell.setMemoryDeferral
import io.sunaro.app.ui.shell.approveProposalWithFeedback
import io.sunaro.app.ui.shell.rejectProposalWithFeedback
import io.sunaro.app.ui.theme.SunaroMotion
import io.sunaro.app.ui.theme.dawnLight
import io.sunaro.app.ui.theme.SunaroRadius
import io.sunaro.app.ui.theme.SunaroSpace
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import kotlinx.coroutines.delay

/** Explicit local mailbox commands; never sent to a model for intent inference. */
private val connectMailCommands = setOf("连接邮箱", "添加邮箱", "管理邮箱", "绑定邮箱", "连接我的邮箱")

@Composable
internal fun HomeScreen(
    vm: SunaroViewModel,
    covered: Boolean,
    showToolGuide: Boolean,
    voiceRequested: Boolean,
    onVoiceRequest: (Boolean) -> Unit,
    dismissGuide: () -> Unit,
    panel: HomePanel?,
    onPanel: (HomePanel?) -> Unit,
    onOpenWorld: () -> Unit,
    onNotebook: () -> Unit,
    onGallery: () -> Unit,
    onOpenDrawer: () -> Unit = {},
    onLetters: () -> Unit,
    onNimQuery: (String, io.sunaro.app.core.brain.AgentIntent?) -> Unit,
    onOpenInfoCenter: () -> Unit = {},
    onBrief: (String?) -> Unit = {},
    onMail: () -> Unit = {},
) {
    androidx.activity.compose.BackHandler(enabled = showToolGuide, onBack = dismissGuide)
    val visuals = LocalSunaroVisuals.current
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val config by vm.appearance.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    // Capture this composition's ID. An old IME event must never read the next session's ID.
    val session = vm.activeSessionId.collectAsStateWithLifecycle().value
    val temporary = session.isTemporaryChat
    var inlineMail by remember(session, settings.persona) { mutableStateOf<Pair<String, AgentIntent?>?>(null) }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_STOP) {
        inlineMail = null
    }
    val canViewAgenda = !temporary && settings.persona != io.sunaro.app.core.brain.HomePersona.WHALE
    var agenda by remember(session, canViewAgenda) { mutableStateOf(false) }
    if (agenda && canViewAgenda) NimAgendaSheet(vm) { agenda = false }
    val earlier by vm.core.conversation.earlier.collectAsStateWithLifecycle()
    val lines by vm.lines.collectAsStateWithLifecycle()
    val mood by vm.mood.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val comfort by vm.comfort.collectAsStateWithLifecycle()
    val infoCount by vm.infoCount.collectAsStateWithLifecycle()
    val banner by vm.statusBanner.collectAsStateWithLifecycle()
    val worldNodes by vm.worldNodes.collectAsStateWithLifecycle()
    val discovery by vm.discovery.collectAsStateWithLifecycle()
    val suggestion by vm.core.conversation.suggestion.collectAsStateWithLifecycle()
    val confirmScope = androidx.compose.runtime.rememberCoroutineScope()
    var interpreting by remember(session) { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    androidx.compose.runtime.DisposableEffect(session, settings.persona, settings.brain) {
        onDispose { interpreting?.cancel(); interpreting = null }
    }
    suggestion?.let { request ->
        fun resolve(accept: Boolean) {
            confirmScope.launch {
                vm.core.conversation.resolveSuggestion(request, accept)?.let(vm::showBanner)
            }
        }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { resolve(false) },
            title = { Text(stringResource(R.string.setup_suggestion)) },
            text = { Text(request.label) },
            confirmButton = { androidx.compose.material3.TextButton({ resolve(true) }) { Text(stringResource(R.string.setup_confirm)) } },
            dismissButton = { androidx.compose.material3.TextButton({ resolve(false) }) { Text(stringResource(R.string.setup_cancel)) } }
        )
    }
    val lightRequest by vm.lightConfirmation.collectAsStateWithLifecycle()
    val ruleBook by vm.ruleBook.collectAsStateWithLifecycle()
    val pendingProposal = ruleBook.proposals.lastOrNull { it.status == ProposalStatus.PENDING }

    var listening by remember(session, settings.persona) { mutableStateOf(false) }
    val hasDraft by remember(vm, session) { derivedStateOf { vm.homeDrafts[session].isNotEmpty() } }
    var writing by remember(session) { mutableStateOf(false) }
    var readingHistory by remember(session) { mutableStateOf(false) }
    val chatLines = remember(lines) { lines.withoutHomeGreeting() }
    var showSpirits by remember { mutableStateOf(false) }
    val openAvatarPicker = {
        showSpirits = true
        if (!config.avatarPickerDiscovered) vm.updateAppearance { it.copy(avatarPickerDiscovered = true) }
    }
    if (showSpirits) {
        io.sunaro.app.ui.panels.SunaroSheet(
            title = stringResource(R.string.spirit_title),
            onDismiss = { showSpirits = false }
        ) {
            if (!visuals.nativeMode) {
                Row(Modifier.align(Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(SunaroSpace.md)) {
                    CompanionAvatar(Modifier.size(76.dp), mood, active = busy)
                    Text("${visuals.formName} · ${mood.label}", style = MaterialTheme.typography.titleMedium)
                }
            }
            io.sunaro.app.ui.settings.AvatarPicker(vm)
        }
    }
    var showHistory by remember { mutableStateOf(false) }
    if (showHistory) LiveHistory(vm, close = { showHistory = false })
    val toggleTemporary: () -> Unit = {
        onPanel(null)
        confirmScope.launch(Dispatchers.IO) { vm.core.conversation.toggleTemporary() }
    }
    panel?.let { current ->
        HomeTools(current, settings.dreamingEnabled, settings.memoryDeferral, vm::setMemoryDeferral,
            vm.core.memorySchedule, worldNodes, discovery, onPanel = onPanel,
            connect = { onPanel(null); onOpenWorld() },
            brief = { onPanel(null); onBrief(null) },
            mail = { onPanel(null); onMail() },
            notebook = { onPanel(null); onNotebook() },
            gallery = { onPanel(null); onGallery() },
            temporary = temporary, toggleTemporary = if (busy) null else toggleTemporary,
            history = { onPanel(null); showHistory = true },
            run = { node, verb -> onPanel(null); vm.triggerWorldNode(node, verb) })
    }
    val navigation = LocalNavigation.current
    LaunchedEffect(navigation?.tab) {
        if (navigation?.tab == MainTab.TOOLS) inlineMail = null
    }
    if (navigation?.tab == MainTab.TOOLS) {
        androidx.activity.compose.BackHandler(enabled = panel == null && !showHistory) { navigation.select(MainTab.HOME) }
        androidx.compose.material3.Surface(Modifier.fillMaxSize().swipeHome(panel == null && !showHistory) { navigation.select(MainTab.HOME) }) {
            Column(Modifier.safeDrawingPadding().padding(horizontal = 18.dp)) {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    Text("全部功能", style = androidx.compose.material3.MaterialTheme.typography.headlineMedium)
                    FeatureList(worldNodes, { onPanel(it.takeUnless { mode -> mode == HomePanel.TOOLS }) },
                        { onBrief(null) }, onMail, onNotebook, onGallery, temporary,
                        if (busy) null else { -> toggleTemporary(); navigation.select(MainTab.HOME) },
                        { showHistory = true }, grouped = true)
                }
                CompactNavigation()
            }
        }
        return
    }
    val showVoiceLive = voiceRequested && (temporary || settings.saveLiveMedia != null ||
        settings.persona == io.sunaro.app.core.brain.HomePersona.WHALE)
    if (voiceRequested && !showVoiceLive) LiveDisclosure(vm) { onVoiceRequest(false) }
    lightRequest?.takeIf { panel == null && !showSpirits }?.let { request ->
        val title = if (request.demo) R.string.lamp_demo_title else R.string.landing_light_confirm
        io.sunaro.app.ui.panels.SunaroSheet(stringResource(title), onDismiss = { vm.resolveLight(request, null) }) {
            LightChoices(request, worldNodes, discovery.loading, connect = {
                if (vm.core.conversation.dismissLightRequest(request)) onOpenWorld()
            }) { lamp, makeDefault -> vm.resolveLight(request, lamp, makeDefault) }
        }
    }
    val obscured = agenda || covered || panel != null || voiceRequested || showToolGuide || showHistory || showSpirits ||
        suggestion != null || lightRequest != null
    LaunchedEffect(obscured) {
        if (obscured) focus.clearFocus()
    }
    val foreground = lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    val accessibility = LocalAccessibilityManager.current
    LaunchedEffect(banner, foreground, obscured) {
        val message = banner
        if (message != null && foreground && !obscured) {
            val readingTime = (message.length * 100L).coerceIn(3200L, 12000L)
            delay(accessibility?.calculateRecommendedTimeoutMillis(
                readingTime, containsText = true, containsControls = true
            ) ?: readingTime)
            vm.clearBanner()
        }
    }

    val keyboardVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0

    Box(
        modifier = Modifier
            .fillMaxSize()
            .scanlines(visuals.microFx.scanlines, visuals.microFx.intensity, visuals.telemetry)
    ) {
        // Layer 1: Gemini-inspired luminous breathing aurora or user background
        AmbientBackground(
            background = config.background,
            mood = mood,
            modifier = Modifier.fillMaxSize()
        )

        if (chatLines.isEmpty() && config.background.kind == io.sunaro.app.appearance.BackgroundKind.AMBIENT &&
            visuals.ambient == AmbientStyle.SOFT_ORB && !keyboardVisible
        ) {
            Box(Modifier.fillMaxSize().dawnLight())
        }

        // Layer 2: Borderless Blade Runner optical glass projection (reserved for Aurora / legacy themes)
        if (visuals.ambient != AmbientStyle.SOFT_ORB) {
            IntroPanelLayer(
                config = config.intro,
                modifier = Modifier.fillMaxSize()
            )
        }

        // Layer 3: Subtle chromatic edge micro-FX
        ChromaticEdge(modifier = Modifier.fillMaxSize())

        // Layer 4: Apple/Google-grade minimalist companion foreground
        Column(
            modifier = Modifier
                .fillMaxSize()
                .then(if (showVoiceLive) Modifier.clearAndSetSemantics { } else Modifier)
                // safeDrawing takes the per-edge max of system bars, displayCutout and IME.
                // Apply it once to the foreground so the ambient layers stay full-bleed.
                .safeDrawingPadding()
        ) {
            val native = settings.persona == io.sunaro.app.core.brain.HomePersona.NATIVE && !temporary
            val profiles = if (native) vm.core.nativeProfiles else null
            val book = profiles?.book?.collectAsStateWithLifecycle()?.value
            LaunchedEffect(profiles) { profiles?.load() }
            if (native && book == null) {
                CompactNavigation()
                androidx.compose.material3.TextButton(onClick = openAvatarPicker) { Text(stringResource(R.string.persona_native)) }
                return@Column
            } else if (native && book?.selected != null) {
                Column(Modifier.weight(1f)) { key(book.active) {
                    NativeChat(profiles, book, openAvatarPicker, onOpenDrawer, onLetters, onOpenWorld,
                        onNotebook, onGallery, onOpenInfoCenter)
                } }
                CompactNavigation()
                return@Column
            } else if (showToolGuide) {
                ToolGuide(Modifier.weight(1f), dismissGuide)
            } else androidx.compose.runtime.CompositionLocalProvider(
                LocalWindActivity provides windActivity(
                    readingHistory, writing, busy, chatLines.lastOrNull()?.let {
                        it.role == ChatRole.ASSISTANT && it.streaming && it.text.isNotEmpty()
                    } == true
                )
            ) {
                TelemetryHeader(
                    reading = readingHistory,
                    suggestSwitch = !config.avatarPickerDiscovered,
                    mood = mood,
                    infoCount = infoCount,
                    onOpenDigest = onOpenInfoCenter,
                    mail = {
                        val mail by vm.core.letters.state.collectAsStateWithLifecycle()
                        io.sunaro.app.ui.letters.MailButton(
                            settings.letters.shape, mail.unread, onLetters, mail.messages.lastOrNull()?.time
                        )
                    },
                    chatting = chatLines.isNotEmpty(),
                    busy = busy,
                    onOpenSpirits = openAvatarPicker,
                    onOpenDrawer = onOpenDrawer
                )

                if (temporary) TemporaryPill(toggleTemporary, enabled = !busy)
                if (!showVoiceLive) LiveStorageNotice(vm)

                AnimatedVisibility(
                    visible = banner != null,
                    enter = fadeIn(SunaroMotion.enter()) + slideInVertically(SunaroMotion.enter()) { -it / 3 },
                    exit = fadeOut(SunaroMotion.exit())
                ) {
                    banner?.let { msg ->
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = SunaroSpace.gutter, vertical = 4.dp)
                                .glassSurface(SunaroRadius.Lg, elevation = 10.dp)
                                .clickable(role = Role.Button, onClickLabel = stringResource(R.string.cd_dismiss)) {
                                    vm.clearBanner()
                                }
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = msg,
                                modifier = Modifier.heightIn(max = 88.dp)
                                    .verticalScroll(rememberScrollState())
                                    .semantics { liveRegion = LiveRegionMode.Polite },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }

                AnimatedVisibility(
                    visible = pendingProposal != null && !keyboardVisible && !readingHistory && !busy &&
                        !temporary && banner == null,
                    enter = fadeIn(SunaroMotion.enter()) + slideInVertically(SunaroMotion.enter()) { -it / 3 },
                    exit = fadeOut(SunaroMotion.exit()) + slideOutVertically(SunaroMotion.exit()) { -it / 3 }
                ) {
                    pendingProposal?.let { prop ->
                        val tuner by vm.tunerState.collectAsStateWithLifecycle()
                        HomeProposalCard(
                            proposal = prop,
                            rules = ruleBook.rules,
                            tuner = tuner,
                            onApprove = { vm.approveProposalWithFeedback(prop.id) },
                            onReject = { vm.rejectProposalWithFeedback(prop.id) }
                        )
                    }
                }

                key(session) {
                    val query = inlineMail
                    if (query != null && canViewAgenda) {
                        Box(Modifier.weight(1f).fillMaxWidth()) {
                            io.sunaro.app.ui.letters.LettersScreen(vm,
                                initialQuery = query.first, initialIntent = query.second,
                                embedded = true, back = { inlineMail = null })
                        }
                    } else ChatStream(
                        lines = chatLines,
                        onOlder = if (earlier && !busy) vm.core.conversation::loadEarlier else null,
                        windMood = mood.takeUnless { visuals.nativeMode },
                        windBusy = busy,
                        onReadingChanged = { readingHistory = it },
                        onFeedback = vm::feedback,
                        onNoticeFeedback = vm::feedbackOnNotice,
                        onRetry = { id, prompt -> vm.retryFailedTurn(session, id, prompt) },
                        onHandoff = { task ->
                            vm.handoff(task) { result ->
                                val msg = when (result) {
                                    is HandoffResult.Delivered -> context.getString(R.string.handoff_delivered)
                                    is HandoffResult.NotInstalled -> context.getString(R.string.handoff_not_installed)
                                    is HandoffResult.Failed -> result.reason
                                }
                                vm.showBanner(msg)
                            }
                        },
                        emptyContent = {
                            // Only a count on the home page. Task text stays inside the user's chosen sheet.
                            val inbox by vm.core.letters.state.collectAsStateWithLifecycle()
                            val outstanding = remember(inbox.tasks, canViewAgenda) {
                                if (canViewAgenda) NimAgenda.pending(inbox.tasks).size else 0
                            }
                            EmptyGreeting(
                                { onPanel(HomePanel.HOME) }, worldNodes.isNotEmpty(), infoCount, onOpenInfoCenter, mood = mood,
                                onOpenSpirits = openAvatarPicker,
                                agendaCount = outstanding, onAgenda = { agenda = true },
                                visits = vm.core.refoloVisits, temporary = temporary, keyboard = keyboardVisible,
                                idle = !temporary && !covered && !hasDraft && !writing && !keyboardVisible && !busy &&
                                    !showSpirits && !showVoiceLive && panel == null && lightRequest == null &&
                                    banner == null && pendingProposal == null
                            )
                        },
                        onCopied = { vm.showBanner(context.getString(R.string.chat_copied_banner)) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            // Reset the editor's cursor, composing span and pending IME actions on every switch.
            if (inlineMail == null) key(session) {
                var modelPrompt by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
                if (modelPrompt) io.sunaro.app.ui.onboarding.ModelPrompt(vm) { modelPrompt = false }
                var errand by remember { mutableStateOf<Pair<String, NimErrand>?>(null) }
                errand?.let { (original, request) ->
                    val box by vm.core.letters.state.collectAsStateWithLifecycle()
                    ErrandSheet(vm.core.letters.tasks, request, settings.letters.notify,
                        box.paused || box.tasks.size >= 24, dismiss = { errand = null }) {
                        errand = null
                        if (vm.activeSessionId.value == session) {
                            vm.homeDrafts.submit(session, original) { true }
                            onLetters()
                        }
                    }
                }
                val attachments = remember(session, settings.persona) { HomeAttachments(session, settings.persona) }
                AttachmentPanel(vm, attachments)
                InputBar(
                    session = session,
                    attachment = attachments.item != null,
                    canListen = !covered && !voiceRequested && !attachments.loading && panel == null,
                    onListening = { listening = it },
                    drafts = vm.homeDrafts,
                    modifier = Modifier.align(Alignment.CenterHorizontally).widthIn(max = 760.dp),
                    mood = mood,
                    busy = busy || interpreting != null,
                    onSend = { text ->
                        if (attachments.loading) return@InputBar false
                        if (attachments.item != null) return@InputBar attachments.submit(vm, text)
                        val localMail = io.sunaro.app.core.mail.HomeMailRequest.nim(text)
                        val connectMail = text.trim().takeIf { it in connectMailCommands }
                        val excerpt = MessageBrief.fromHome(text)
                        val personal = excerpt == null && canViewAgenda && !vm.core.conversation.whale
                        val online = vm.core.brain.usesAccountForChat() || vm.brainMode.value == BrainMode.CLOUD
                        val original = vm.homeDrafts[session]
                        val safe = if (online && !temporary && connectMail == null && excerpt.isNullOrEmpty())
                            AgentIntent.modelText(text, localMail) else null
                        if (interpreting != null || vm.activeSessionId.value != session || vm.busy.value) false
                        else if (safe != null) {
                            val account = vm.core.brain.usesAccountForChat()
                            val grant = vm.settings.value
                            val job = confirmScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                                try {
                                    val intent = vm.core.conversation.interpretHome(session, safe)
                                    if (vm.activeSessionId.value != session || vm.busy.value ||
                                        grant.persona != vm.settings.value.persona || grant.brain != vm.settings.value.brain ||
                                        account != vm.core.brain.usesAccountForChat() || vm.homeDrafts[session] != original ||
                                        !lifecycle.isAtLeast(Lifecycle.State.RESUMED)) return@launch
                                    if (intent == null) {
                                        vm.showBanner("这次没能判断你的意思，输入已保留。")
                                        return@launch
                                    }
                                    vm.homeDrafts.submit(session, original) { input ->
                                        val task = intent.errand(input)
                                        when {
                                            intent.tool == AgentTool.STATUS -> { onPanel(HomePanel.DEVICE); true }
                                            intent.tool == AgentTool.BRIEF -> { onOpenInfoCenter(); true }
                                            intent.plan(0, -1) != null || task != null -> {
                                                if (!canViewAgenda) {
                                                    vm.showBanner(context.getString(R.string.home_mail_personal))
                                                    false
                                                } else if (task != null) {
                                                    focus.clearFocus()
                                                    errand = original to task
                                                    false
                                                } else {
                                                    focus.clearFocus()
                                                    if (intent.plan(0, -1) is io.sunaro.app.core.mail.NimPlan.Mail ||
                                                        intent.tool == AgentTool.RESTORE) inlineMail = input to intent
                                                    else onNimQuery(input, intent)
                                                    true
                                                }
                                            }
                                            safe != input -> {
                                                vm.showBanner("地址留在本机。请说明要用这个地址做什么。")
                                                false
                                            }
                                            else -> vm.sendDraft(session, input, intent)
                                        }
                                    }
                                } finally {
                                    if (interpreting === coroutineContext[kotlinx.coroutines.Job]) interpreting = null
                                }
                            }
                            interpreting = job
                            job.start()
                            false
                        } else {
                            val request = if (!personal) null else
                                LocalInitiative.checklist(text, false) { context.getString(it) }
                                    ?: NimErrand.from(text, System.currentTimeMillis())
                            when {
                                vm.activeSessionId.value != session || vm.busy.value -> false
                                connectMail != null -> {
                                    // Local mailbox shortcut: never inferred by a model, and blocked for
                                    // temporary chats or Whale persona conversations.
                                    if (!personal) vm.showBanner(context.getString(R.string.home_mail_personal))
                                    else {
                                        focus.clearFocus()
                                        onNimQuery(connectMail, null)
                                    }
                                    true
                                }
                                localMail != null -> {
                                    when {
                                        !personal -> vm.showBanner(context.getString(R.string.home_mail_personal))
                                        localMail.invalidDraft -> vm.showBanner(context.getString(R.string.nim_write_hint))
                                        localMail.invalid -> vm.showBanner(context.getString(R.string.home_mail_invalid))
                                        else -> {
                                            focus.clearFocus()
                                            inlineMail = text to null
                                        }
                                    }
                                    true
                                }
                                io.sunaro.app.core.device.requestsDeviceStatus(text) -> { onPanel(HomePanel.DEVICE); true }
                                excerpt != null && excerpt.length > MessageBrief.INPUT_LIMIT -> {
                                    vm.showBanner(context.getString(R.string.brief_over))
                                    false
                                }
                                excerpt != null -> {
                                    if (excerpt.isBlank()) onOpenInfoCenter() else onBrief(excerpt)
                                    true
                                }
                                text in setOf("整理邮件", "打开邮箱") -> {
                                    onMail()
                                    true
                                }
                                personal && NimAgenda.requested(text) -> {
                                    focus.clearFocus()
                                    agenda = true
                                    true
                                }
                                request != null -> {
                                    focus.clearFocus()
                                    // The original stays in this editor until the local task has been saved.
                                    errand = vm.homeDrafts[session] to request
                                    false
                                }
                                online && !temporary && AgentIntent.privateTurn(text) -> {
                                    vm.showBanner("这段内容留在本机，输入已保留。")
                                    false
                                }
                                vm.needsModelHint(text) -> { modelPrompt = true; false }
                                else -> vm.sendDraft(session, text)
                            }
                        }
                    },
                    onStop = { interpreting?.cancel() ?: vm.stop() },
                    onOpenVoiceLive = { onVoiceRequest(true) },
                    guide = showToolGuide,
                    onWritingChange = { writing = it },
                    onLeadingAction = {
                        if (showToolGuide) dismissGuide()
                        focus.clearFocus()
                        attachments.menu = true
                    }
                )
            }
            if (inlineMail == null && !showVoiceLive && !showToolGuide && !listening) CompactNavigation()
        }

        // Layer 5: In-app eye-comfort dim/warm overlay
        ComfortOverlay(comfort = comfort, modifier = Modifier.fillMaxSize())

        // Layer 6: Gemini Live style Voice Companion overlay
        AnimatedVisibility(
            visible = showVoiceLive,
            enter = fadeIn(SunaroMotion.enter()),
            exit = fadeOut(SunaroMotion.exit())
        ) {
            androidx.compose.material3.Surface(Modifier.fillMaxSize()) {
                VoiceLiveOverlay(vm = vm, onDismiss = { onVoiceRequest(false) })
            }
        }
    }
}

// Earlier sessions persisted the same greeting with an evening prefix, even during daytime.
internal fun List<ChatLine>.withoutHomeGreeting(): List<ChatLine> {
    val first = firstOrNull() ?: return this
    if (first.role != ChatRole.ASSISTANT || first.kind != ChatLineKind.TEXT ||
        first.streaming || first.thinking || first.tags.isNotEmpty()) return this
    return if (ConversationEngine.isDefaultGreeting(first.text)) drop(1) else this
}
