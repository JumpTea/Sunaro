// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import io.sunaro.app.ui.shell.DragProgress
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.core.session.SessionMeta
import io.sunaro.app.core.session.historyScope
import io.sunaro.app.ui.drawer.DeleteSessionDialog
import io.sunaro.app.ui.drawer.FullScreenHubDrawer
import io.sunaro.app.ui.drawer.RenameSessionDialog
import io.sunaro.app.ui.panels.DshGoDetailDialog
import io.sunaro.app.ui.share.SessionShareSheet
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.shell.deleteSession
import io.sunaro.app.ui.shell.loadSessionLines
import io.sunaro.app.ui.shell.newSession
import io.sunaro.app.ui.shell.renameSession
import io.sunaro.app.ui.shell.searchMainSessions
import io.sunaro.app.ui.shell.switchSession
import io.sunaro.app.ui.shell.togglePinSession

@Composable
internal fun HomeDrawerContainer(
    tryLight: Boolean = false,
    lightOpened: () -> Unit = {},
    openVoiceLive: Boolean = false,
    openVideoCall: Boolean = false,
    onVoiceLiveConsumed: () -> Unit = {},
    onVideoCallConsumed: () -> Unit = {},
    showToolGuide: Boolean,
    onToolGuide: (Boolean) -> Unit,
    vm: SunaroViewModel,
    onOpenSettings: () -> Unit,
    onOpenWorld: () -> Unit,
    onOpenNotebook: () -> Unit = {},
    onOpenGallery: () -> Unit = {},
    onLetters: () -> Unit,
    onNimQuery: (String, io.sunaro.app.core.brain.AgentIntent?) -> Unit,
    onOpenInfoCenter: () -> Unit = {},
    onBrief: (String?) -> Unit = {},
    onMail: () -> Unit = {},
) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val allSessions by vm.sessions.collectAsStateWithLifecycle()
    val activeSessionId by vm.activeSessionId.collectAsStateWithLifecycle()
    val dshGoInstalled = remember(settings.dshGoPackage) { vm.isDshGoInstalled() }
    var models by remember { mutableStateOf(false) }
    if (models) io.sunaro.app.ui.panels.SunaroSheet(
        androidx.compose.ui.res.stringResource(io.sunaro.app.R.string.spirit_title), { models = false }
    ) { io.sunaro.app.ui.settings.AvatarPicker(vm) }
    var showDshGoDetail by remember { mutableStateOf(false) }
    var voice by remember(activeSessionId, settings.persona, settings.cardId) { mutableStateOf(false) }
    LaunchedEffect(openVoiceLive, openVideoCall) {
        if (openVoiceLive || openVideoCall) voice = true
        if (openVoiceLive) onVoiceLiveConsumed()
    }

    val independent = settings.persona == io.sunaro.app.core.brain.HomePersona.NATIVE
    val historyScope = settings.persona.historyScope
    var searchQuery by remember(settings.persona, settings.cardId) { mutableStateOf("") }
    var panel by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<HomePanel?>(null) }
    androidx.compose.runtime.LaunchedEffect(tryLight) {
        if (tryLight) {
            panel = HomePanel.HOME
            lightOpened()
        }
    }
    val filteredSessions by androidx.compose.runtime.produceState(allSessions, allSessions, searchQuery, independent, settings.cardId) {
        if (independent) {
            value = emptyList()
            return@produceState
        }
        val query = searchQuery.trim()
        if (query.isEmpty()) {
            value = allSessions
        } else {
            // Match titles immediately. Searching transcript files should never block a keypress.
            value = allSessions.filter { it.title.contains(query, true) || it.preview.contains(query, true) }
            if (query.length >= 2) {
                kotlinx.coroutines.delay(170)
                value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    vm.searchMainSessions(query)
                }
            }
        }
    }

    var renamingMeta by remember(settings.persona, settings.cardId) { mutableStateOf<SessionMeta?>(null) }
    var deletingMeta by remember(settings.persona, settings.cardId) { mutableStateOf<SessionMeta?>(null) }
    var sharingMeta by remember(settings.persona, settings.cardId) { mutableStateOf<SessionMeta?>(null) }

    val scope = rememberCoroutineScope()
    val progress = remember { DragProgress(scope) }
    val inTools = io.sunaro.app.ui.shell.LocalNavigation.current?.tab == io.sunaro.app.ui.shell.MainTab.TOOLS
    val showDrawer by remember { derivedStateOf { progress.value > 0.002f } }
    val backEnabled by remember { derivedStateOf { progress.value > 0.05f } }

    fun openDrawer() = progress.settle(1f)
    fun closeDrawer() = progress.settle(0f)

    androidx.compose.runtime.LaunchedEffect(showDrawer) {
        if (!showDrawer) searchQuery = ""
    }

    BackHandler(enabled = backEnabled) {
        closeDrawer()
    }

    BoxWithConstraints(
        modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
    ) {
        val density = LocalDensity.current
        val widthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
        val gestureModifier = Modifier.pointerInput(widthPx) {
            val speed = VelocityTracker()
            var base = 0f
            var dragAccumulated = 0f
            detectHorizontalDragGestures(
                onDragStart = {
                    speed.resetTracking()
                    progress.grab()
                    base = progress.value
                    dragAccumulated = 0f
                },
                onDragCancel = {
                    val target = if (progress.value >= 0.45f) 1f else 0f
                    progress.settle(target)
                },
                onDragEnd = {
                    val velocity = speed.calculateVelocity().x / this@pointerInput.density
                    val target = when {
                        InboxSwipe.opens(dragAccumulated / widthPx, velocity) -> 1f
                        velocity < -850f && dragAccumulated < 0 && progress.value < .94f -> 0f
                        dragAccumulated > widthPx * .16f -> 1f
                        dragAccumulated < -widthPx * .16f -> 0f
                        progress.value >= 0.45f -> 1f
                        else -> 0f
                    }
                    progress.settle(target, velocity * this@pointerInput.density / widthPx)
                },
                onHorizontalDrag = { change, dragAmount ->
                    change.consume()
                    dragAccumulated += dragAmount
                    speed.addPosition(change.uptimeMillis, change.position)
                    val next = (base + dragAccumulated / widthPx).coerceIn(0f, 1f)
                    progress.move(next)
                }
            )
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(if (inTools || showToolGuide || voice || panel != null) Modifier else gestureModifier)
        ) {
            // Base layer: HomeScreen with subtle parallax shift as drawer slides over
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (showDrawer) Modifier.clearAndSetSemantics { } else Modifier)
                    .graphicsLayer {
                        translationX = progress.value * widthPx * .10f
                    }
            ) {
                HomeScreen(
                    vm = vm,
                    covered = showDrawer || models || showDshGoDetail || renamingMeta != null ||
                        sharingMeta != null || deletingMeta != null,
                    showToolGuide = showToolGuide,
                    dismissGuide = { onToolGuide(false) },
                    panel = panel,
                    voiceRequested = voice, onVoiceRequest = { voice = it },
                    openVideoCall = openVideoCall,
                    onVideoCallConsumed = onVideoCallConsumed,
                    onPanel = { panel = if (inTools && it == HomePanel.TOOLS) null else it },
                    onOpenSettings = onOpenSettings,
                    onOpenWorld = onOpenWorld,
                    onNotebook = onOpenNotebook,
                    onGallery = onOpenGallery,
                    onOpenDrawer = ::openDrawer,
                    onLetters = onLetters,
                    onNimQuery = onNimQuery,
                    onOpenInfoCenter = onOpenInfoCenter,
                    onMail = onMail,
                    onBrief = onBrief,
                )
            }

            if (showDrawer) {
                val shade = MaterialTheme.colorScheme.scrim
                androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
                    val open = progress.value.coerceIn(0f, 1f)
                    drawRect(shade.copy(alpha = open * (2f - open) * .22f))
                }
            }

            // Keep the panel opaque; only the moving edge casts a shadow.
            if (showDrawer) {
                FullScreenHubDrawer(
                    brandLabel = "Sunaro",
                    profileOnly = independent,
                    sessions = if (independent) emptyList() else filteredSessions.filter { it.scope == historyScope && it.cardId == settings.cardId },
                    activeSessionId = activeSessionId,
                    searchQuery = searchQuery,
                    onSearchQueryChange = { searchQuery = it },
                    onClose = ::closeDrawer,
                    dshGoInstalled = dshGoInstalled,
                    onShowDshGoDetail = {
                        showDshGoDetail = true
                    },
                    onOpenGuide = { voice = false; closeDrawer(); onToolGuide(true) },
                    onOpenModels = { closeDrawer(); models = true },
                    onOpenHome = { closeDrawer(); panel = HomePanel.HOME },
                    onOpenMarket = { closeDrawer(); panel = HomePanel.MARKET },
                    onOpenNotebook = {
                        closeDrawer()
                        onOpenNotebook()
                    },
                    onOpenGallery = {
                        closeDrawer()
                        onOpenGallery()
                    },
                    onSelectSession = { meta ->
                        vm.switchSession(meta.id)
                        closeDrawer()
                    },
                    onTogglePin = { meta -> vm.togglePinSession(meta.id) },
                    onRenameSession = { meta -> renamingMeta = meta },
                    onShareSession = { meta -> sharingMeta = meta },
                    onDeleteSession = { meta -> deletingMeta = meta },
                    onOpenSettings = {
                        closeDrawer()
                        onOpenSettings()
                    },
                    onNewSession = {
                        vm.newSession()
                        closeDrawer()
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val open = progress.value.coerceIn(0f, 1f)
                            translationX = (open - 1f) * widthPx
                            shadowElevation = 12.dp.toPx() * (4f * open * (1f - open))
                        }
                )
            }

        }
    }

    renamingMeta?.let { meta ->
        RenameSessionDialog(
            meta = meta,
            onConfirm = { newTitle -> vm.renameSession(meta.id, newTitle) },
            onDismiss = { renamingMeta = null }
        )
    }

    deletingMeta?.let { meta ->
        DeleteSessionDialog(
            meta = meta,
            onConfirm = { vm.deleteSession(meta.id) },
            onDismiss = { deletingMeta = null }
        )
    }

    sharingMeta?.let { meta ->
        val shareLines = remember(meta.id) { vm.loadSessionLines(meta.id) }
        SessionShareSheet(
            meta = meta,
            lines = shareLines,
            onResultMessage = vm::showBanner,
            onDismiss = { sharingMeta = null }
        )
    }

    if (showDshGoDetail) {
        DshGoDetailDialog(
            installed = dshGoInstalled,
            onOpenApp = {
                showDshGoDetail = false
                closeDrawer()
                vm.openDshGo()
            },
            onOpenGitHub = {
                showDshGoDetail = false
                vm.openDshGoGitHub()
            },
            onDismiss = { showDshGoDetail = false }
        )
    }
}
