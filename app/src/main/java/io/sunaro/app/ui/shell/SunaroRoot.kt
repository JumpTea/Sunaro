// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.shell

import androidx.compose.animation.*
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import io.sunaro.app.R
import io.sunaro.app.appearance.AppearanceSaveState
import io.sunaro.app.appearance.ThemePreset
import io.sunaro.app.core.brain.ChatLine
import io.sunaro.app.core.brain.ChatLineKind
import io.sunaro.app.core.brain.ChatRole
import io.sunaro.app.core.brain.ConversationEngine
import io.sunaro.app.core.evolution.ProposalStatus
import io.sunaro.app.core.surface.IslandCommand
import io.sunaro.app.ui.island.IslandCalls
import io.sunaro.app.ui.island.LocalIslandCalls
import io.sunaro.app.ui.digest.InfoCenterScreen
import io.sunaro.app.ui.gallery.GalleryScreen
import io.sunaro.app.ui.home.HomeDrawerContainer
import io.sunaro.app.ui.notebook.NotebookScreen
import io.sunaro.app.ui.onboarding.ThemeOnboardingScreen
import io.sunaro.app.ui.onboarding.WelcomeAction
import io.sunaro.app.ui.settings.SettingsScreen
import io.sunaro.app.ui.theme.SunaroTheme
import io.sunaro.app.ui.theme.hexColor
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

internal data class HomeActivity(val session: String, val reply: ChatLine?, val proposals: Set<String>) {
    fun hasUpdate(previous: HomeActivity): Boolean {
        if (proposals.any { it !in previous.proposals }) return true
        if (session != previous.session || reply == null || reply.text.isBlank()) return false
        val old = previous.reply ?: return true
        if (old.id != reply.id) return reply.createdAt >= old.createdAt
        return reply.text != old.text || (old.streaming || old.thinking) && !reply.streaming && !reply.thinking
    }
}

@Composable
private fun rememberHomeDot(vm: SunaroViewModel, onHome: Boolean): Boolean {
    var unseen by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(vm, onHome) {
        if (onHome) {
            unseen = false
            return@LaunchedEffect
        }
        // Observe only while away, outside the animated pages. Tab changes alone are not activity.
        var previous: HomeActivity? = null
        combine(vm.activeSessionId, vm.lines, vm.ruleBook) { session, lines, rules ->
            val reply = lines.lastOrNull { it.role == ChatRole.ASSISTANT && it.kind == ChatLineKind.TEXT &&
                !ConversationEngine.isDefaultGreeting(it.text) }
            HomeActivity(session, reply, rules.proposals.filter { it.status == ProposalStatus.PENDING }.map { it.id }.toSet())
        }.collect { next ->
            if (previous?.let(next::hasUpdate) == true) unseen = true
            previous = next
        }
    }
    return !onHome && unseen
}

@Composable
fun SunaroRoot(
    onSystemBars: (isDark: Boolean) -> Unit,
    launchTarget: String? = null,
    launcherStart: Boolean = false,
    openingHintPending: Boolean = false,
    onOpeningHintShown: () -> Unit = {},
    onLaunchTargetConsumed: () -> Unit = {},
    vm: SunaroViewModel = viewModel()
) {
    val photos by vm.portraits.selected.collectAsStateWithLifecycle()
    val cards by vm.core.cards.entries.collectAsStateWithLifecycle()
    val coreSettings by vm.settings.collectAsStateWithLifecycle()
    val activeCard = cards.find { it.id == coreSettings.cardId }
    val mainName by vm.core.aiName.name.collectAsStateWithLifecycle()
    val account by vm.core.deepSeekChat.signedIn.collectAsStateWithLifecycle()
    val book by vm.core.nativeProfiles.book.collectAsStateWithLifecycle()
    val mainAi = remember(coreSettings.brain, mainName, account, coreSettings.preferHomeApi) {
        io.sunaro.app.core.brain.ModelIdentity(
            io.sunaro.app.core.brain.ModelBrand.resolve(coreSettings.brain, account && !coreSettings.preferHomeApi), mainName
        )
    }
    val thumbnail by androidx.compose.runtime.key(coreSettings.cardId) {
        androidx.compose.runtime.produceState<android.graphics.Bitmap?>(null, activeCard?.thumbnail) {
            value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                io.sunaro.app.core.brain.Portraits.cardBitmap(activeCard?.thumbnail.orEmpty())
            }
        }
    }
    val config by vm.appearance.collectAsStateWithLifecycle()
    val savedPreset by vm.activePreset.collectAsStateWithLifecycle()
    var showToolGuide by rememberSaveable { mutableStateOf(false) }
    var welcomeLevel by rememberSaveable { androidx.compose.runtime.mutableIntStateOf(1) }
    val chooseInitiative = io.sunaro.app.ui.letters.rememberInitiativeChoice(vm.core.letters)
    var phase by rememberSaveable {
        val ongoing = vm.core.liveCalls.state.value
        mutableStateOf(when {
            !config.onboardingCompleted || ongoing == null -> initialPhase(launchTarget, config.onboardingCompleted)
            ongoing.role == io.sunaro.app.core.live.CallRole.NIM -> ShellPhase.LETTERS
            else -> ShellPhase.HOME
        })
    }
    var opening by remember {
        mutableStateOf(vm.core.liveCalls.state.value == null && shouldPlayOpening(launcherStart, launchTarget, config))
    }
    fun saveOpeningPreference(disable: Boolean) {
        vm.updateAppearance { it.copy(playMeetOnLaunch = it.playMeetOnLaunch && !disable, meetHintShown = true) }
        vm.viewModelScope.launch { vm.flushAppearance() }
    }
    // Keep the originating tab while a tool is open, including Info Center → Mail → Back.
    var navigationCollapsed by rememberSaveable { mutableStateOf(false) }
    var toolsPage by rememberSaveable { mutableStateOf(false) }
    var toolsOrigin by rememberSaveable { mutableStateOf(MainTab.HOME) }
    var sidebarOrigin by rememberSaveable { mutableStateOf(ShellPhase.HOME) }
    var reopenDrawer by rememberSaveable { mutableStateOf(false) }
    fun openFromSidebar(destination: ShellPhase, fromDrawer: Boolean = true) {
        sidebarOrigin = phase
        reopenDrawer = fromDrawer && !toolsPage
        phase = destination
    }
    fun returnFromSidebar() {
        if (reopenDrawer) {
            val role = if (sidebarOrigin == ShellPhase.LETTERS) MainTab.NIM else MainTab.HOME
            vm.homeDrafts.requests.open(role, vm.conversationScope(), ConversationAction.DRAWER)
        }
        reopenDrawer = false
        phase = sidebarOrigin
    }
    val homeDot = rememberHomeDot(vm, phase == ShellPhase.HOME && !toolsPage)
    val nimDot by remember(vm) {
        vm.core.letters.state.map { it.unread }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = false)
    var importText by remember { mutableStateOf<String?>(null) }
    var previous by rememberSaveable { mutableStateOf(ShellPhase.HOME) }
    fun showTool(target: ShellPhase, text: String? = null) {
        previous = when {
            phase == ShellPhase.INFO_CENTER -> phase
            phase == ShellPhase.LETTERS && target == ShellPhase.NOTEBOOK -> ShellPhase.LETTERS
            else -> ShellPhase.HOME
        }
        importText = text
        phase = target
    }
    fun closeTool() {
        phase = previous
    }
    LaunchedEffect(phase) {
        if (phase != ShellPhase.BRIEF && phase != ShellPhase.MAIL) importText = null
    }
    var tryReminder by remember { mutableStateOf(false) }
    var openMorning by rememberSaveable { mutableStateOf(false) }
    var openAgenda by rememberSaveable { mutableStateOf(false) }
    var openVoiceLive by rememberSaveable { mutableStateOf(false) }
    var openVideoCall by rememberSaveable { mutableStateOf(false) }
    var openNimCall by rememberSaveable { mutableStateOf(false) }
    var openNimVideoCall by rememberSaveable { mutableStateOf(false) }
    var nimQuery by remember { mutableStateOf<Pair<String, io.sunaro.app.core.brain.AgentIntent?>?>(null) }
    var tryLight by rememberSaveable { mutableStateOf(false) }
    var openWorld by rememberSaveable { mutableStateOf(false) }
    val settingsState = rememberSaveableStateHolder()
    var previewPreset by remember { mutableStateOf<ThemePreset?>(null) }

    var pendingDesk by rememberSaveable { mutableStateOf<ShellPhase?>(null) }
    fun resumeFromSetup() {
        val destination = pendingDesk
        if (destination != null) phase = destination else returnFromSidebar()
        pendingDesk = null
    }

    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        if (vm.appearanceSaveState.value == AppearanceSaveState.PENDING) {
            vm.viewModelScope.launch { vm.flushAppearance() }
        }
    }
    val saveState by vm.appearanceSaveState.collectAsStateWithLifecycle()
    val appearanceWarning = when (saveState) {
        AppearanceSaveState.FAILED -> stringResource(R.string.appearance_write_banner)
        AppearanceSaveState.UNREADABLE -> stringResource(R.string.appearance_read_failed)
        else -> null
    }
    var notified by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(phase, appearanceWarning) {
        if (appearanceWarning == null) notified = false
        else if (!notified && phase == ShellPhase.HOME && vm.statusBanner.value == null) {
            vm.showBanner(appearanceWarning)
            notified = true
        }
    }

    val island = vm.core.liveIsland
    val calls = remember(vm) { IslandCalls() }
    androidx.compose.runtime.SideEffect {
        if (!toolsPage && (phase == ShellPhase.HOME || phase == ShellPhase.LETTERS)) {
            vm.core.orbReturn.rememberNim(phase == ShellPhase.LETTERS)
        }
    }
    fun openTarget(target: String) {
        opening = false
        vm.homeDrafts.requests.cancel()
        sidebarOrigin = ShellPhase.HOME
        reopenDrawer = false
        val destination = deskDestination(target)
        openMorning = target == io.sunaro.app.core.desk.DeskLaunchContract.TARGET_MORNING
        openAgenda = target == io.sunaro.app.core.desk.DeskLaunchContract.TARGET_AGENDA
        openVoiceLive = target == io.sunaro.app.core.desk.DeskLaunchContract.TARGET_VOICE_LIVE
        openVideoCall = target == io.sunaro.app.core.desk.DeskLaunchContract.TARGET_VIDEO_CALL
        openNimCall = target == io.sunaro.app.core.desk.DeskLaunchContract.TARGET_NIM_CALL
        openNimVideoCall = target == io.sunaro.app.core.desk.DeskLaunchContract.TARGET_NIM_VIDEO_CALL
        if (destination != null) {
            previous = ShellPhase.HOME
            toolsPage = false
            if (config.onboardingCompleted) {
                pendingDesk = null
                phase = destination
                val current = island.state.value
                if (current.launchTarget == target) calls[current]?.expand?.invoke()
            } else {
                pendingDesk = destination
            }
        }
    }
    LaunchedEffect(launchTarget) {
        if (launchTarget == null) return@LaunchedEffect
        openTarget(launchTarget)
        onLaunchTargetConsumed()
    }
    val liveReturn by vm.core.liveCalls.returnTo.collectAsStateWithLifecycle()
    LaunchedEffect(liveReturn, config.onboardingCompleted) {
        val target = liveReturn ?: return@LaunchedEffect
        if (config.onboardingCompleted) {
            openTarget(if (target.role == io.sunaro.app.core.live.CallRole.NIM)
                io.sunaro.app.core.desk.DeskLaunchContract.TARGET_LETTERS
                else io.sunaro.app.core.desk.DeskLaunchContract.TARGET_HOME)
            vm.core.liveCalls.takeReturn()
        }
    }
    LaunchedEffect(island, config.onboardingCompleted) {
        island.commands.collect { command ->
            val current = island.state.value
            if (!current.active || !vm.settings.value.dynamicIslandEnabled) return@collect
            val call = calls[current]
            when (command) {
                IslandCommand.ExpandCall -> current.launchTarget?.let(::openTarget)
                IslandCommand.ToggleMute -> if (current.canToggleMute) call?.mute?.invoke()
                IslandCommand.ToggleCamera -> if (current.canToggleCamera) call?.camera?.invoke()
                IslandCommand.EndCall -> if (current.canEndCall) call?.end?.invoke()
                is IslandCommand.OpenTarget -> openTarget(command.target)
            }
        }
    }

    val effectivePreset = if (phase == ShellPhase.THEME_GALLERY) {
        previewPreset ?: savedPreset
    } else {
        savedPreset
    }

    val systemDark = isSystemInDarkTheme()
    val onboardingBgHex = if (effectivePreset.mode == io.sunaro.app.appearance.ThemeMode.SYSTEM && !systemDark && effectivePreset.light != null) {
        effectivePreset.light.palette.background
    } else {
        effectivePreset.palette.background
    }
    val onboardingDarkCanvas = (phase == ShellPhase.THEME_GALLERY) &&
        hexColor(onboardingBgHex).luminance() < 0.45f

    SunaroTheme(
        portraits = thumbnail?.let { photos + (io.sunaro.app.core.brain.HomePersona.CARD to it) } ?: photos,
        preset = effectivePreset,
        config = config,
        defaultAi = mainAi,
        chatLabel = when (coreSettings.persona) {
            io.sunaro.app.core.brain.HomePersona.DEFAULT -> mainAi.label
            io.sunaro.app.core.brain.HomePersona.NATIVE -> book?.selected?.name ?: mainAi.label
            else -> coreSettings.persona.signature(activeCard?.name.orEmpty())
        },
        persona = coreSettings.persona,
        hapticsEnabled = coreSettings.hapticsEnabled,
        onSystemBars = onSystemBars,
        forceDarkSystemBars = opening || onboardingDarkCanvas
    ) {
        if (opening) {
            io.sunaro.app.ui.splash.MeetSplash { opening = false }
            return@SunaroTheme
        }
        val inputs = rememberConversationInputs(vm)
        // Only the shell knows the destination while both sides of a transition are composed.
        val requests = vm.homeDrafts.requests
        LaunchedEffect(phase, toolsPage, inputs.scope, requests.pending) {
            val destination = when (phase) {
                ShellPhase.HOME -> if (toolsPage) MainTab.TOOLS else MainTab.HOME
                ShellPhase.LETTERS -> MainTab.NIM
                else -> null
            }
            requests.retainFor(destination, vm.conversationScope())
        }
        PageDeck(phase, toolsPage, islandVisible = false, homeNotice = {
            if (config.onboardingCompleted && launchTarget == null && !tryLight && appearanceWarning == null) {
                io.sunaro.app.ui.splash.OpeningHint(
                    pending = openingHintPending && config.playMeetOnLaunch && !config.meetHintShown,
                    onShown = {
                        onOpeningHintShown()
                        saveOpeningPreference(disable = false)
                    },
                    disable = { saveOpeningPreference(disable = true) }
                )
            }
        }) { target, showingTools ->
            val tab = when {
                target == ShellPhase.LETTERS -> MainTab.NIM
                showingTools -> MainTab.TOOLS
                else -> MainTab.HOME
            }
            val navigation = MainNavigation(tab, navigationCollapsed, {
                navigationCollapsed = !navigationCollapsed
            }, homeDot = homeDot, nimDot = nimDot, toolsOrigin = toolsOrigin) { next ->
                if (phase == target && (target != ShellPhase.HOME || toolsPage == showingTools)) {
                    if (next == MainTab.TOOLS && tab != MainTab.TOOLS) toolsOrigin = tab
                    if (vm.homeDrafts.requests.pending?.tab != next) vm.homeDrafts.requests.cancel()
                    nimQuery = null
                    tryReminder = false
                    showToolGuide = false
                    toolsPage = next == MainTab.TOOLS
                    phase = if (next == MainTab.NIM) ShellPhase.LETTERS else ShellPhase.HOME
                }
            }
            androidx.compose.runtime.CompositionLocalProvider(
                LocalConversationInputs provides inputs,
                LocalNavigation provides navigation, LocalIslandCalls provides calls
            ) {
            when (target) {
                ShellPhase.ONBOARDING -> io.sunaro.app.ui.onboarding.FirstRun(
                    vm,
                    level = welcomeLevel, chooseLevel = { welcomeLevel = it },
                    onTheme = {
                        previewPreset = savedPreset
                        phase = ShellPhase.THEME_GALLERY
                    },
                    finish = { action ->
                        chooseInitiative(welcomeLevel)
                        vm.completeOnboarding(vm.appearance.value.activePresetId)
                        tryReminder = action == WelcomeAction.REMINDER
                        tryLight = action == WelcomeAction.HOME
                        phase = afterWelcome(action, pendingDesk)
                        pendingDesk = null
                    }
                )
                ShellPhase.LETTERS -> io.sunaro.app.ui.letters.LettersScreen(vm, openReminder = tryReminder,
                    openMorning = openMorning, morningOpened = { openMorning = false },
                    openAgenda = openAgenda, agendaOpened = { openAgenda = false },
                    openNimCall = openNimCall, nimCallOpened = { openNimCall = false },
                    openNimVideoCall = openNimVideoCall, nimVideoCallOpened = { openNimVideoCall = false },
                    onOpenSettings = { openWorld = false; openFromSidebar(ShellPhase.SETTINGS) },
                    onOpenInfoCenter = { openFromSidebar(ShellPhase.INFO_CENTER) },
                    onOpenNotebook = { showTool(ShellPhase.NOTEBOOK) },
                    initialQuery = nimQuery?.first, initialIntent = nimQuery?.second, consumed = { nimQuery = null }) {
                    tryReminder = false
                    toolsPage = false
                    phase = ShellPhase.HOME
                }
                ShellPhase.HOME -> HomeDrawerContainer(
                    tryLight = tryLight,
                    lightOpened = { tryLight = false },
                    openVoiceLive = openVoiceLive,
                    openVideoCall = openVideoCall,
                    onVoiceLiveConsumed = { openVoiceLive = false },
                    onVideoCallConsumed = { openVideoCall = false },
                    onLetters = { toolsPage = false; nimQuery = null; phase = ShellPhase.LETTERS },
                    onNimQuery = { text, intent -> toolsPage = false; nimQuery = text to intent; phase = ShellPhase.LETTERS },
                    showToolGuide = showToolGuide,
                    onToolGuide = { showToolGuide = it },
                    vm = vm,
                    onOpenSettings = { openWorld = false; openFromSidebar(ShellPhase.SETTINGS) },
                    onOpenWorld = { openWorld = true; openFromSidebar(ShellPhase.SETTINGS, fromDrawer = false) },
                    onOpenNotebook = { showTool(ShellPhase.NOTEBOOK) },
                    onOpenGallery = { showTool(ShellPhase.GALLERY) },
                    onOpenInfoCenter = { openFromSidebar(ShellPhase.INFO_CENTER, fromDrawer = false) },
                    onOpenSummaryFromDrawer = { openFromSidebar(ShellPhase.INFO_CENTER) },
                    onBrief = { showTool(ShellPhase.BRIEF, it) },
                    onMail = { showTool(ShellPhase.MAIL) },
                )
                ShellPhase.BRIEF -> io.sunaro.app.ui.digest.BriefScreen(vm, importText, ::closeTool)
                ShellPhase.MAIL -> io.sunaro.app.ui.mail.MailAssistant(vm, importText, back = ::closeTool)
                ShellPhase.INFO_CENTER -> {
                    if (LocalPageActive.current) LaunchedEffect(vm) {
                        vm.homeDrafts.summary.viewed(vm.core.infoBuffer.itemsFlow.value, vm.tunerState.value.pkgImportance)
                    }
                    InfoCenterScreen(
                        onBrief = { showTool(ShellPhase.BRIEF) },
                        onMail = { showTool(ShellPhase.MAIL) },
                        vm = vm,
                        onBack = ::returnFromSidebar
                    )
                }
                ShellPhase.NOTEBOOK -> NotebookScreen(
                    vm = vm,
                    onBack = ::closeTool
                )
                ShellPhase.GALLERY -> GalleryScreen(
                    vm = vm,
                    onBack = ::closeTool
                )
                ShellPhase.SETTINGS -> settingsState.SaveableStateProvider("settings") {
                    SettingsScreen(
                        openWorld = openWorld,
                        vm = vm,
                        onBack = {
                            settingsState.removeState("settings")
                            resumeFromSetup()
                        },
                        onOpenThemeGallery = {
                            previewPreset = savedPreset
                            phase = ShellPhase.THEME_GALLERY
                        }
                    )
                }
                ShellPhase.THEME_GALLERY -> ThemeOnboardingScreen(
                    presets = vm.allPresets(),
                    initialPresetId = config.activePresetId,
                    isRevisit = true,
                    onPreviewPreset = { previewPreset = it },
                    onConfirm = { chosen ->
                        previewPreset = null
                        vm.selectPreset(chosen.id)
                        phase = if (config.onboardingCompleted) ShellPhase.SETTINGS else ShellPhase.ONBOARDING
                    },
                    onCancel = {
                        previewPreset = null
                        phase = if (config.onboardingCompleted) ShellPhase.SETTINGS else ShellPhase.ONBOARDING
                    }
                )
            }
            }
        }
        if (config.onboardingCompleted && phase != ShellPhase.ONBOARDING) {
            io.sunaro.app.ui.letters.IncomingShareSheet(
                vm,
                onBrief = { showTool(ShellPhase.BRIEF, it) },
                onMail = { showTool(ShellPhase.MAIL, it) }
            )
            io.sunaro.app.ui.live.LiveCallHost(vm, phase == ShellPhase.HOME && !toolsPage)
        }
    }
}
