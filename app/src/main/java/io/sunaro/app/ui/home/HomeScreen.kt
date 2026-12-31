// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

import io.sunaro.app.uiString
import kotlinx.coroutines.launch
import io.sunaro.app.ui.shell.MainPage
import io.sunaro.app.ui.shell.LocalHomeNotice
import io.sunaro.app.ui.shell.LocalNavigation
import io.sunaro.app.ui.shell.MainTab
import io.sunaro.app.core.brain.AgentTool
import io.sunaro.app.core.brain.AgentIntent
import io.sunaro.app.core.brain.BrainMode
import io.sunaro.app.core.connectors.NimHome
import kotlinx.coroutines.Dispatchers
import androidx.compose.ui.semantics.clearAndSetSemantics
import io.sunaro.app.core.brain.isTemporaryChat
import io.sunaro.app.core.digest.MessageBrief
import io.sunaro.app.core.letters.NimErrand
import io.sunaro.app.core.letters.NimLocalSkill
import io.sunaro.app.core.letters.NimAgenda
import io.sunaro.app.core.mail.CaptureCommand
import io.sunaro.app.core.mail.HomeMailRequest
import io.sunaro.app.core.mail.NimInput
import io.sunaro.app.core.mail.NimPlan
import io.sunaro.app.core.mail.NimRegistry
import io.sunaro.app.core.mail.PhoneAction
import io.sunaro.app.ui.letters.open
import io.sunaro.app.ui.letters.NimAgendaSheet
import io.sunaro.app.ui.letters.ErrandSheet
import io.sunaro.app.ui.letters.OnDemandEnableCard
import io.sunaro.app.ui.letters.chatCapability
import io.sunaro.app.core.connectors.Capability
import io.sunaro.app.core.connectors.WorkspaceActionParser
import io.sunaro.app.ui.letters.rememberWorkspaceWrite
import io.sunaro.app.ui.vision.*

import io.sunaro.app.core.brain.ConversationEngine
import io.sunaro.app.core.brain.ChatRole
import io.sunaro.app.core.brain.ChatLine
import io.sunaro.app.core.brain.ChatLineKind
import io.sunaro.app.core.voice.HomeVoiceMode
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import io.sunaro.app.ui.shell.selectPersona
import io.sunaro.app.ui.shell.approveProposalWithFeedback
import io.sunaro.app.ui.shell.rejectProposalWithFeedback
import io.sunaro.app.ui.theme.SunaroMotion
import io.sunaro.app.ui.theme.dawnLight
import io.sunaro.app.ui.theme.SunaroRadius
import io.sunaro.app.ui.theme.SunaroSpace
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import kotlinx.coroutines.delay

internal val io.sunaro.app.core.CoreSettings.homeRoute
    get() = Triple(brain.endpoint, brain.model, preferHomeApi)

@Composable
internal fun HomeScreen(
    vm: SunaroViewModel,
    covered: Boolean,
    showToolGuide: Boolean,
    voiceRequested: Boolean,
    onVoiceRequest: (Boolean) -> Unit,
    openVideoCall: Boolean = false,
    onVideoCallConsumed: () -> Unit = {},
    dismissGuide: () -> Unit,
    panel: HomePanel?,
    onPanel: (HomePanel?) -> Unit,
    onOpenSettings: () -> Unit,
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
    // Changing the reasoning level does not redirect an in-flight intent or change its consent.
    val route = settings.homeRoute
    var inlineMail by remember(session, settings.persona, route) { mutableStateOf<Pair<String, AgentIntent?>?>(null) }
    var capability by remember(session, settings.persona, route) { mutableStateOf<Pair<ChatLine, Capability>?>(null) }
    var mapNotice by remember { mutableStateOf<String?>(null) }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_STOP) {
        inlineMail = null
        // Keep the picker registration alive while the system app owns the foreground.
        capability = capability?.let { (line, item) -> line.copy(text = uiString(item.title)) to item }
        if (mapNotice != null && vm.statusBanner.value == mapNotice) vm.showBanner(uiString(R.string.ui_home_screen_sent_maps_lookup))
        mapNotice = null
    }
    val canViewAgenda = !temporary && !settings.persona.isolated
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
    var interpreting by remember(session, settings.persona, route) { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    // Classification can route to a local tool. Its preview must never enter saved/model history.
    var preview by remember(session, settings.persona, route) { mutableStateOf(emptyList<ChatLine>()) }
    androidx.compose.runtime.DisposableEffect(session, settings.persona, route) {
        onDispose { interpreting?.cancel() }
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
    var readingHistory by remember(session) { mutableStateOf(false) }
    val chatLines = remember(lines, preview) { lines.withoutHomeGreeting() + preview }
    var showSpirits by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    val openAvatarPicker = {
        showSpirits = true
    }
    if (showSpirits) {
        io.sunaro.app.ui.panels.SunaroSheet(
            title = stringResource(R.string.spirit_title),
            onDismiss = { showSpirits = false }
        ) {
            io.sunaro.app.ui.settings.AvatarPicker(vm)
        }
    }
    var showHistory by remember(session) { mutableStateOf(false) }
    var featureVideoRequested by remember { mutableStateOf(false) }
    if (showHistory) LiveHistory(vm, close = { showHistory = false })
    val toggleTemporary: () -> Unit = {
        onPanel(null)
        confirmScope.launch(Dispatchers.IO) { vm.core.conversation.toggleTemporary() }
    }
    val navigation = LocalNavigation.current
    val native = settings.persona == io.sunaro.app.core.brain.HomePersona.NATIVE
    val attachments = rememberAttachments(vm, session, settings.persona)
    var browseVault by remember(attachments) { mutableStateOf(false) }
    if (browseVault) io.sunaro.app.ui.vault.DataVaultScreen(attachments.vault,
        dismiss = { browseVault = false }, reuse = if (native) null else ({ entry ->
            vm.homeDrafts.reference(session, settings.persona, entry).also { added ->
                if (added) {
                    browseVault = false
                    onPanel(null)
                    navigation?.select(MainTab.HOME)
                }
            }
        }))
    val plansEnabled = !temporary && settings.persona == io.sunaro.app.core.brain.HomePersona.DEFAULT
    var showPlans by remember(session, plansEnabled) { mutableStateOf(false) }
    val openPlans: (() -> Unit)? = if (!plansEnabled) null else ({ focus.clearFocus(); onPanel(null); showPlans = true })
    if (showPlans && plansEnabled) PlanCollection(vm, session, dismiss = { showPlans = false }) { toNim ->
        showPlans = false
        inlineMail = null
        if (toNim) onLetters() else navigation?.select(MainTab.HOME)
    }
    val sending = busy || interpreting != null
    val offer = remember(plansEnabled, session, chatLines, sending) {
        if (plansEnabled && !sending) io.sunaro.app.core.plans.PlanDiscussion.offer(session, chatLines) else null
    }
    panel?.takeUnless { it == HomePanel.TOOLS }?.let { current ->
        HomeTools(current, worldNodes, discovery, onPanel = { next ->
            if (next == HomePanel.TOOLS && navigation != null) {
                onPanel(null)
                navigation.select(MainTab.TOOLS)
            } else onPanel(next)
        },
            connect = { onPanel(null); onOpenWorld() },
            run = { node, verb -> onPanel(null); vm.triggerWorldNode(node, verb) })
    }
    LaunchedEffect(navigation?.tab) {
        if (navigation?.tab == MainTab.TOOLS) inlineMail = null
    }
    if (navigation?.tab == MainTab.TOOLS || panel == HomePanel.TOOLS) {
        val toolsActive = (panel == null || panel == HomePanel.TOOLS) && !showHistory && !showPlans && !browseVault
        androidx.activity.compose.BackHandler(enabled = io.sunaro.app.ui.shell.LocalPageActive.current && toolsActive) {
            onPanel(null)
            navigation?.select(MainTab.HOME)
        }
        AllFeatures(vm.core.store, worldNodes.size, temporary = temporary, plansEnabled = plansEnabled,
            native = native, busy = sending, showBar = toolsActive) { feature ->
            when (feature) {
                Feature.BRIEF -> onBrief(null)
                Feature.MAIL -> onMail()
                Feature.HOME -> onPanel(HomePanel.HOME)
                Feature.PLANS -> openPlans?.invoke()
                Feature.NOTES -> onNotebook()
                Feature.GALLERY -> onGallery()
                Feature.VAULT -> browseVault = true
                Feature.HISTORY -> showHistory = true
                Feature.TEMPORARY -> confirmScope.launch {
                    kotlinx.coroutines.withContext(Dispatchers.IO) { vm.core.conversation.toggleTemporary() }
                    onPanel(null)
                    navigation?.select(MainTab.HOME)
                }
                Feature.MARKET -> onPanel(HomePanel.MARKET)
                Feature.INFO -> onOpenInfoCenter()
                Feature.SETTINGS -> onOpenSettings()
                Feature.VIDEO_CALL -> {
                    onPanel(null)
                    navigation?.select(MainTab.HOME)
                    featureVideoRequested = true
                    onVoiceRequest(true)
                }
            }
        }
        return
    }
    val showVoiceLive = voiceRequested
    val active = io.sunaro.app.ui.shell.LocalPageActive.current
    LaunchedEffect(attachments, active) {
        if (active) vm.homeDrafts.takeReference(session, settings.persona)?.let(attachments::reuse)
    }
    val homeVoice = if (showVoiceLive && active && !native && inlineMail == null) {
        rememberHomeVoice(vm, session, covered || showSpirits || showPlans || panel != null || agenda) {
            onVoiceRequest(false)
        }
    } else null
    LaunchedEffect(openVideoCall, featureVideoRequested, homeVoice, active) {
        if ((openVideoCall || featureVideoRequested) && active && homeVoice != null) {
            homeVoice.requestVideo()
            if (openVideoCall) onVideoCallConsumed()
            featureVideoRequested = false
        }
    }
    LaunchedEffect(inlineMail, active, native) {
        if (voiceRequested && (inlineMail != null || !active || native)) onVoiceRequest(false)
        if (openVideoCall && (inlineMail != null || !active || native)) onVideoCallConsumed()
        if (featureVideoRequested && (inlineMail != null || !active || native)) featureVideoRequested = false
    }
    val video = homeVoice?.mode?.page == HomeVoiceMode.Page.FULL_SCREEN_VIDEO
    lightRequest?.takeIf { panel == null && !showSpirits }?.let { request ->
        val title = if (request.demo) R.string.lamp_demo_title else R.string.landing_light_confirm
        io.sunaro.app.ui.panels.SunaroSheet(stringResource(title), onDismiss = { vm.resolveLight(request, null) }) {
            LightChoices(request, worldNodes, discovery.loading, connect = {
                if (vm.core.conversation.dismissLightRequest(request)) onOpenWorld()
            }) { lamp, makeDefault -> vm.resolveLight(request, lamp, makeDefault) }
        }
    }
    val obscured = agenda || covered || panel != null || video || showToolGuide || showHistory || showPlans || showSpirits ||
        suggestion != null || lightRequest != null
    LaunchedEffect(obscured) {
        if (obscured) focus.clearFocus()
    }
    val keyboardVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0

    Box(
        modifier = Modifier
            .fillMaxSize()
            .scanlines(visuals.microFx.scanlines, visuals.microFx.intensity, visuals.telemetry)
    ) {
        // Keep the same background and scroll position when the voice dock opens.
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

        // Layer 3: Subtle chromatic edge micro-FX
        ChromaticEdge(modifier = Modifier.fillMaxSize())

        MainPage(
            showBar = inlineMail == null && !voiceRequested && !listening && !obscured &&
                !attachments.menu && !attachments.vaultOpen,
            modifier = if (video) Modifier.clearAndSetSemantics { } else Modifier
        ) { composer ->
            if (showToolGuide) {
                ToolGuide(Modifier.weight(1f), dismissGuide)
                if (native) return@MainPage
            } else {
                TelemetryHeader(
                    infoCount = infoCount,
                    onOpenPlans = if (homeVoice == null) openPlans else null,
                    voiceControls = homeVoice?.let { voice -> { HomeVoiceControls(voice) } },
                    onOpenDigest = onOpenInfoCenter,
                    vm = vm,
                    onOpenDrawer = onOpenDrawer
                )

                val notice = if (!voiceRequested && !obscured && !keyboardVisible && banner == null && inlineMail == null &&
                    !readingHistory && !listening && !sending && pendingProposal == null
                ) LocalHomeNotice.current else null
                StatusBanner(vm, obscured)
                if (native) {
                    val service = vm.core.nativeProfiles
                    val book by service.book.collectAsStateWithLifecycle()
                    val snapshot = book
                    val selected = snapshot?.selected
                    if (selected == null) {
                        LaunchedEffect(snapshot) {
                            if (snapshot != null) vm.selectPersona(io.sunaro.app.core.brain.HomePersona.DEFAULT)
                        }
                        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            androidx.compose.material3.TextButton(onClick = openAvatarPicker) { Text(stringResource(R.string.spirit_title)) }
                        }
                    } else {
                        key(snapshot.active) {
                            if (selected.history.isNotEmpty()) notice?.invoke()
                            NativeChat(vm, snapshot, onCopied = { vm.showBanner(context.getString(R.string.chat_copied_banner)) },
                                modifier = composer) {
                                EmptyGreeting(
                                    { onPanel(HomePanel.HOME) }, worldNodes.isNotEmpty(), infoCount, onOpenInfoCenter,
                                    onOpenSpirits = openAvatarPicker, agendaCount = 0, onAgenda = {},
                                    temporary = false, keyboard = keyboardVisible, cardGreeting = "", notice = notice
                                )
                            }
                        }
                    }
                    return@MainPage
                }
                // A transcript needs a dedicated row. EmptyGreeting can use the free space above its title.
                if (chatLines.isNotEmpty()) notice?.invoke()
                if (temporary) TemporaryPill(toggleTemporary, enabled = !sending && !voiceRequested)
                if (!video) LiveStorageNotice(vm)

                AnimatedVisibility(
                    visible = !voiceRequested && pendingProposal != null && !keyboardVisible && !readingHistory && !sending &&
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
                    val local = capability
                    val write = rememberWorkspaceWrite(local?.first?.text.orEmpty(), local?.first?.id)
                    if (query != null && canViewAgenda) {
                        Box(Modifier.weight(1f).fillMaxWidth()) {
                            io.sunaro.app.ui.letters.LettersScreen(vm,
                                initialQuery = query.first, initialIntent = query.second,
                                embedded = true, onOpenNotebook = onNotebook, back = { inlineMail = null })
                        }
                    } else ChatStream(
                        lines = if (local != null) chatLines + local.first else chatLines,
                        afterReply = when {
                            local != null -> ({
                                OnDemandEnableCard(vm, local.second, prompt = local.first.text, write = write) { capability = null }
                            })
                            offer != null -> ({ PlanPrompt(vm, offer) { openPlans?.invoke() } })
                            else -> null
                        },
                        onOlder = if (earlier && !sending) vm.core.conversation::loadEarlier else null,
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
                                { onPanel(HomePanel.HOME) }, worldNodes.isNotEmpty(), infoCount, onOpenInfoCenter,
                                onOpenSpirits = openAvatarPicker,
                                agendaCount = outstanding, onAgenda = { agenda = true },
                                temporary = temporary, keyboard = keyboardVisible,
                                cardGreeting = vm.core.cards.find(settings.cardId)?.greeting.orEmpty(),
                                notice = notice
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
                var errand by remember(session, settings.persona, route) { mutableStateOf<Pair<String, NimErrand>?>(null) }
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
                io.sunaro.app.ui.components.attachmentPicker(attachments, homeVoice)
                InputBar(
                    session = session,
                    voice = homeVoice,
                    attachments = attachments,
                    canListen = !covered && !voiceRequested && !attachments.loading && panel == null,
                    onListening = { listening = it },
                    drafts = vm.homeDrafts,
                    modifier = composer.align(Alignment.CenterHorizontally).widthIn(max = 760.dp),
                    mood = mood,
                    busy = sending,
                    onSend = { text ->
                        fun reject(reason: String): Boolean {
                            vm.showBanner(reason)
                            return false
                        }
                        if (interpreting != null || vm.activeSessionId.value != session || vm.busy.value ||
                            settings.persona != vm.settings.value.persona || route != vm.settings.value.homeRoute ||
                            !lifecycle.isAtLeast(Lifecycle.State.RESUMED)
                        ) return@InputBar reject(uiString(R.string.ui_home_screen_chat_changed_try_sending_again))
                        if (attachments.loading) return@InputBar reject(uiString(R.string.ui_home_screen_reading_attachment_text_saved))
                        capability = null
                        if (attachments.attached) {
                            if (text.isNotBlank() && AgentIntent.privateTurn(text))
                                return@InputBar reject(uiString(R.string.ui_home_screen_kept_device_text_saved))
                            return@InputBar attachments.submit(text)
                        }

                        val original = vm.homeDrafts[session]
                        val personal = canViewAgenda && !vm.core.conversation.isolated
                        val imported = settings.persona == io.sunaro.app.core.brain.HomePersona.CARD
                        val online = vm.core.brain.usesAccountForHome() || vm.brainMode.value == BrainMode.CLOUD
                        // Pasted excerpts and note bodies are data. Do not interpret their contents as commands.
                        if (!imported) MessageBrief.fromHome(text)?.let { excerpt ->
                            if (excerpt.length > MessageBrief.INPUT_LIMIT) return@InputBar reject(context.getString(R.string.brief_over))
                            if (excerpt.isBlank()) onOpenInfoCenter() else onBrief(excerpt)
                            return@InputBar true
                        }
                        val capture = CaptureCommand.parse(text)
                        val localMail = HomeMailRequest.nim(text)
                        // Editor.submit trims leading/trailing control characters. Consent uses the original input.
                        if (WorkspaceActionParser.parse(text) != null) {
                            if (!personal || vm.core.letters.state.value.paused) return@InputBar reject(uiString(R.string.ui_workspace_local_only))
                            if (WorkspaceActionParser.parse(original) == null) return@InputBar reject(uiString(R.string.ui_workspace_unsafe))
                        }
                        if (personal && capture == null && localMail == null && !vm.core.letters.state.value.paused) {
                            vm.chatCapability(original)
                                ?.takeUnless { it == io.sunaro.app.core.connectors.DeviceCapability.HOME &&
                                    vm.core.controlDispatcher.hasLocalPlan(text) }
                                ?.let { item ->
                                focus.clearFocus()
                                capability = ChatLine(role = ChatRole.USER, text = original) to item
                                return@InputBar true
                            }
                        }
                        val raw = original.ifEmpty { text } // Temporary editors only expose their submitted text.
                        if (personal && capture == null && localMail == null &&
                            PhoneAction.unsafeAfterTrimming(raw, System.currentTimeMillis(), java.time.ZoneId.systemDefault())
                        ) return@InputBar reject(uiString(R.string.ui_home_screen_command_too_long_contains_control))
                        val skill = if (capture == null && localMail == null)
                            NimLocalSkill.parse(raw, vm.worldNodes.value, vm.discovery.value) else null
                        val plan = if (skill == null) NimRegistry.default.resolve(
                            NimInput(text, localMail, -1, 0, false, original = raw)) else null
                        val openInbox = text in setOf("整理邮件", "打开邮箱")
                        // Preserve the Home lamp picker/demo and the existing confirmation for an exact switch.
                        if (personal && localMail == null && plan == null && (skill == null ||
                                skill is NimLocalSkill.Home && (skill.command == NimHome.Missing || skill.command is NimHome.Device)) &&
                            vm.core.controlDispatcher.hasLocalPlan(text) && !AgentIntent.privateTurn(text)
                        ) return@InputBar vm.sendDraft(session, text, AgentIntent(AgentTool.CONTROL)).also {
                            if (!it) vm.showBanner(uiString(R.string.ui_home_screen_could_not_process_yet_text))
                        }
                        if (capture != null || localMail != null || skill != null || plan != null || openInbox) {
                            if (!personal) return@InputBar reject(uiString(R.string.ui_home_screen_use_regular_home_chat_text))
                            if (localMail?.invalid == true) return@InputBar reject(context.getString(
                                if (localMail.invalidDraft) R.string.nim_write_hint else R.string.home_mail_invalid))
                            if (capture != null) {
                                if (vm.core.letters.state.value.paused) return@InputBar reject(uiString(R.string.ui_home_screen_nim_paused_text_saved))
                                capture.inputProblem?.let { return@InputBar reject(it) }
                            }
                            if (plan is NimPlan.External) {
                                val mailbox = vm.core.letters.state.value
                                if (mailbox.paused) return@InputBar reject(uiString(R.string.ui_home_screen_nim_paused_app_stayed_closed))
                                if (!vm.core.letters.canAct(mailbox.pauseRevision))
                                    return@InputBar reject(uiString(R.string.ui_home_screen_nim_unavailable_text_saved))
                                val action = plan.action
                                val outcome = action.open(context::startActivity)
                                if (outcome.started && action is PhoneAction.Map) mapNotice = outcome.message
                                vm.showBanner(outcome.message)
                                if (outcome.started) focus.clearFocus()
                                return@InputBar outcome.started
                            }
                            focus.clearFocus()
                            when {
                                openInbox -> onMail()
                                plan == NimPlan.Agenda -> agenda = true
                                plan is NimPlan.Mail || plan == NimPlan.Restore -> inlineMail = text to null
                                else -> onNimQuery(text, null)
                            }
                            return@InputBar true
                        }

                        if (personal) NimLocalSkill.errand(raw, false) { context.getString(it) }?.let { request ->
                            focus.clearFocus()
                            // Keep the editor until the user has saved the local task.
                            errand = original to request
                            return@InputBar false
                        }
                        val safe = if (online && !temporary && !imported) AgentIntent.modelText(text, localMail) else null
                        if (safe != null) {
                            val account = vm.core.brain.usesAccountForHome()
                            val grant = vm.settings.value
                            fun current() = vm.activeSessionId.value == session && !vm.busy.value &&
                                grant.persona == vm.settings.value.persona && grant.homeRoute == vm.settings.value.homeRoute &&
                                account == vm.core.brain.usesAccountForHome() && lifecycle.isAtLeast(Lifecycle.State.RESUMED)
                            val job = confirmScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                                var accepted = false
                                try {
                                    // Let Editor.submit finish clearing the accepted draft first.
                                    androidx.compose.runtime.withFrameNanos { }
                                    if (!current()) {
                                        vm.showBanner(uiString(R.string.ui_home_screen_chat_model_changed_message_unsent))
                                        return@launch
                                    }
                                    val inferred = vm.core.conversation.interpretHome(session, safe)
                                    if (!current()) {
                                        vm.showBanner(uiString(R.string.ui_home_screen_chat_model_changed_message_unsent))
                                        return@launch
                                    }
                                    val intent = inferred ?: AgentIntent.chatFallback(original, safe, localMail)
                                    if (intent == null) {
                                        vm.showBanner(uiString(R.string.ui_home_screen_kept_device_text_saved))
                                        return@launch
                                    }
                                    val task = intent.errand(text)
                                    val plan = intent.plan(0, -1)
                                    accepted = when {
                                        intent.tool == AgentTool.BRIEF -> { onOpenInfoCenter(); true }
                                        (plan != null || task != null) && !canViewAgenda -> {
                                            vm.showBanner(context.getString(R.string.home_mail_personal))
                                            false
                                        }
                                        task != null -> {
                                            focus.clearFocus()
                                            errand = original to task
                                            false
                                        }
                                        plan != null -> {
                                            focus.clearFocus()
                                            if (plan is NimPlan.Mail || intent.tool == AgentTool.RESTORE) inlineMail = text to intent
                                            else onNimQuery(text, intent)
                                            true
                                        }
                                        safe != text -> {
                                            vm.showBanner(uiString(R.string.ui_home_screen_address_kept_device_what_would))
                                            false
                                        }
                                        else -> vm.sendDraft(session, text, intent).also {
                                            if (!it) vm.showBanner(uiString(R.string.ui_home_screen_could_not_send_text_saved))
                                        }
                                    }
                                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    vm.showBanner(uiString(R.string.ui_home_screen_could_not_send_text_saved))
                                } finally {
                                    if (interpreting === coroutineContext[kotlinx.coroutines.Job]) {
                                        if (!accepted && vm.settings.value.persona == grant.persona &&
                                            vm.homeDrafts[session].isEmpty()) vm.homeDrafts.edit(session, original)
                                        preview = emptyList()
                                        interpreting = null
                                    }
                                }
                            }
                            preview = listOf(
                                ChatLine(role = ChatRole.USER, text = text),
                                ChatLine(role = ChatRole.ASSISTANT, text = "", thinking = true,
                                    tags = mapOf("companion" to grant.persona.signature()))
                            )
                            interpreting = job
                            job.start()
                            true
                        } else when {
                            AgentIntent.privateTurn(text) -> reject(uiString(R.string.ui_home_screen_kept_device_text_saved))
                            !imported && vm.needsModelHint(text) -> { modelPrompt = true; false }
                            else -> vm.sendDraft(session, text).also {
                                if (!it) vm.showBanner(uiString(R.string.ui_home_screen_could_not_send_text_saved))
                            }
                        }
                    },
                    onStop = { interpreting?.cancel() ?: vm.stop() },
                    onOpenVoiceLive = { focus.clearFocus(); onVoiceRequest(true) },
                    guide = showToolGuide,
                    onLeadingAction = {
                        if (showToolGuide) dismissGuide()
                        focus.clearFocus()
                        attachments.menu = true
                    }
                )
            }
        }

        // Layer 5: In-app eye-comfort dim/warm overlay
        ComfortOverlay(comfort = comfort, modifier = Modifier.fillMaxSize())

        if (homeVoice != null) HomeVideoLayer(homeVoice)
    }
}

// Earlier sessions persisted the same greeting with an evening prefix, even during daytime.
internal fun List<ChatLine>.withoutHomeGreeting(): List<ChatLine> {
    val first = firstOrNull() ?: return this
    if (first.role != ChatRole.ASSISTANT || first.kind != ChatLineKind.TEXT ||
        first.streaming || first.thinking || first.tags.isNotEmpty()) return this
    return if (ConversationEngine.isDefaultGreeting(first.text)) drop(1) else this
}

@Composable
internal fun StatusBanner(vm: SunaroViewModel, obscured: Boolean = false) {
    val banner by vm.statusBanner.collectAsStateWithLifecycle()
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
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
}
