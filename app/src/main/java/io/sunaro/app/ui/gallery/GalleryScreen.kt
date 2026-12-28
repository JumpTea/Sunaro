// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.gallery

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.brain.ChatRole
import io.sunaro.app.core.gallery.GalleryAction
import io.sunaro.app.core.gallery.GallerySemanticRecall
import io.sunaro.app.core.gallery.GallerySkillContext
import io.sunaro.app.core.gallery.MediaItem
import io.sunaro.app.core.gallery.SearchGallerySkill
import io.sunaro.app.core.session.SessionMeta
import io.sunaro.app.core.session.SessionScope
import io.sunaro.app.ui.components.ChromeIconButton
import io.sunaro.app.ui.components.PullCordSessionHost
import io.sunaro.app.ui.components.ScopedInputBar
import io.sunaro.app.ui.drawer.DeleteSessionDialog
import io.sunaro.app.ui.drawer.RenameSessionDialog
import io.sunaro.app.ui.home.ChatStream
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.panels.VisionBrainSettingsSection
import io.sunaro.app.ui.share.SessionShareSheet
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.shell.clearGalleryAiFilter
import io.sunaro.app.ui.shell.confirmGalleryReview
import io.sunaro.app.ui.shell.deleteGallerySession
import io.sunaro.app.ui.shell.dismissGalleryReview
import io.sunaro.app.ui.shell.dismissGalleryStory
import io.sunaro.app.ui.shell.galleryAccess
import io.sunaro.app.ui.shell.galleryActiveSessionId
import io.sunaro.app.ui.shell.galleryBusy
import io.sunaro.app.ui.shell.galleryItems
import io.sunaro.app.ui.shell.galleryLines
import io.sunaro.app.ui.shell.galleryLoading
import io.sunaro.app.ui.shell.galleryReview
import io.sunaro.app.ui.shell.gallerySelectedIds
import io.sunaro.app.ui.shell.galleryStoryDraft
import io.sunaro.app.ui.shell.galleryVisionIndex
import io.sunaro.app.ui.shell.galleryWorking
import io.sunaro.app.ui.shell.leaveGallery
import io.sunaro.app.ui.shell.loadSessionLines
import io.sunaro.app.ui.shell.newGallerySession
import io.sunaro.app.ui.shell.refreshGalleryMedia
import io.sunaro.app.ui.shell.renameGallerySession
import io.sunaro.app.ui.shell.saveGalleryStoryToNotebook
import io.sunaro.app.ui.shell.sendGalleryPrompt
import io.sunaro.app.ui.shell.sessionIndexFlow
import io.sunaro.app.ui.shell.stopGalleryPrompt
import io.sunaro.app.ui.shell.switchGallerySession
import io.sunaro.app.ui.shell.toggleGallerySelect
import io.sunaro.app.ui.shell.togglePinGallerySession
import io.sunaro.app.ui.theme.SunaroIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val galleryWindowSaver = Saver<GalleryWindow, Boolean>(
    save = { it.requesting },
    restore = { GalleryWindow(requesting = it) }
)

@Composable
fun GalleryScreen(vm: SunaroViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val activeId by vm.galleryActiveSessionId.collectAsStateWithLifecycle()
    val lines by vm.galleryLines.collectAsStateWithLifecycle()
    val responding by vm.galleryBusy.collectAsStateWithLifecycle()
    val working by vm.galleryWorking.collectAsStateWithLifecycle()
    val loading by vm.galleryLoading.collectAsStateWithLifecycle()
    val review by vm.galleryReview.collectAsStateWithLifecycle()
    val draft by vm.galleryStoryDraft.collectAsStateWithLifecycle()
    val busy = working || responding || loading
    var input by rememberSaveable(activeId) { mutableStateOf("") }
    var showVisionSheet by remember { mutableStateOf(false) }
    var chat by rememberSaveable(activeId) { mutableStateOf(false) }
    var preview by remember { mutableStateOf<MediaItem?>(null) }
    var cordOpen by remember { mutableStateOf(false) }
    var access by remember { mutableStateOf(vm.galleryAccess()) }
    var denied by rememberSaveable { mutableStateOf(false) }
    var refreshJob by remember { mutableStateOf<Job?>(null) }
    var window by rememberSaveable(stateSaver = galleryWindowSaver) { mutableStateOf(GalleryWindow()) }
    var search by remember(activeId) { mutableStateOf("") }
    var recordSearch by remember(activeId) { mutableStateOf(false) }

    fun reload() {
        if (!window.visible) return
        refreshJob?.cancel()
        val latest = vm.galleryAccess()
        if (access.any && !latest.any) {
            denied = true
            preview = null
            chat = false
            vm.leaveGallery()
        }
        access = latest
        if (access.any) refreshJob = scope.launch { vm.refreshGalleryMedia() }
    }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        window = window.returned()
        denied = !vm.galleryAccess().any
        reload()
    }
    val request: () -> Unit = {
        if (window.visible && !busy) {
            window = window.request()
            preview = null
            vm.leaveGallery()
            try {
                launcher.launch(requiredMediaPermissions())
            } catch (_: RuntimeException) {
                window = window.returned()
                denied = true
                reload()
                vm.showBanner(context.getString(R.string.gallery_scope_settings_error))
            }
        }
    }
    LifecycleResumeEffect(vm) {
        window = window.resume()
        reload()
        onPauseOrDispose {
            window = window.pause()
            recordSearch = false
            search = ""
            refreshJob?.cancel()
            preview = null
            vm.leaveGallery()
        }
    }
    val lastUser = lines.lastOrNull { it.role == ChatRole.USER }
    var previousUserId by remember(activeId) { mutableStateOf(lastUser?.id) }
    LaunchedEffect(lastUser?.id) {
        if (previousUserId != lastUser?.id && lastUser != null) {
            if (input.trim() == lastUser.text) input = ""
            lastUser.tags["galleryView"]?.let { chat = it == "chat" }
        }
        previousUserId = lastUser?.id
    }

    // Use the gallery's own routing so duplicate scans and selected-photo questions still
    // follow their existing paths. Typing and tapping memories never submit a prompt.
    val selection by vm.gallerySelectedIds.collectAsStateWithLifecycle()
    val media by vm.galleryItems.collectAsStateWithLifecycle()
    val index by vm.galleryVisionIndex.collectAsStateWithLifecycle()
    val accessible = remember(media, access) { media.filter { access.allows(it.kind) } }
    val selected = remember(accessible, selection) { accessible.filter { it.id in selection } }
    fun isSearch(prompt: String) = prompt.isNotBlank() && vm.core.gallerySkills.resolve(
        GallerySkillContext(prompt, selected, accessible, emptyMap())
    ) is SearchGallerySkill
    // Selecting a result should keep the query that produced it until the text changes.
    val typing = remember(input, activeId) { input.trim().takeIf(::isSearch).orEmpty() }
    val query = typing.ifEmpty { search }
    val matches = if (window.visible && access.any && query.isNotEmpty()) key(accessible, index, query) {
        val snapshot = index
        produceState<List<MediaItem>?>(null) {
            value = withContext(Dispatchers.Default) { GallerySemanticRecall.search(accessible, snapshot, query) }
        }.value
    } else null
    // Only a deliberate submission gets the usual local transcript, using the same ranked result as the grid.
    LaunchedEffect(recordSearch, query, matches) {
        if (recordSearch && matches != null && query == search) {
            recordSearch = false
            if (window.visible && access == vm.galleryAccess() && media == vm.galleryItems.value &&
                activeId == vm.galleryActiveSessionId.value) {
                vm.core.galleryConversation.appendLocal(activeId, query,
                    context.getString(R.string.gallery_search_result, accessible.size, matches.size), showResults = true)
            }
        }
    }
    fun clearSearch() {
        recordSearch = false
        search = ""
        if (typing.isNotEmpty()) input = ""
    }
    fun ask(prompt: String, only: MediaItem? = null) {
        focus.clearFocus()
        recordSearch = false
        if (only != null || (prompt != typing && !isSearch(prompt))) {
            search = ""
            vm.sendGalleryPrompt(prompt, only)
            return
        }
        if (!window.visible || !access.any || access != vm.galleryAccess()) return
        vm.clearGalleryAiFilter()
        chat = false
        search = prompt
        input = ""
        recordSearch = true
    }
    fun back() {
        when {
            preview != null -> preview = null
            cordOpen -> cordOpen = false
            chat -> chat = false
            query.isNotEmpty() -> clearSearch()
            else -> onBack()
        }
    }
    BackHandler { back() }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout)).imePadding()) {
            Row(
                Modifier.fillMaxWidth().padding(start = 12.dp, end = 56.dp, top = 8.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ChromeIconButton(SunaroIcons.Back, stringResource(R.string.cd_dismiss), ::back)
                Text(
                    stringResource(if (chat) R.string.gallery_sessions_title else R.string.hub_feature_gallery),
                    style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                if (access.any) ChromeIconButton(
                    if (chat) SunaroIcons.Photo else SunaroIcons.Chat,
                    if (chat) stringResource(R.string.gallery_view_grid) else stringResource(R.string.gallery_chat_toggle, lines.size),
                    { chat = !chat }, badge = !chat && responding
                )
                ChromeIconButton(
                    SunaroIcons.Settings, stringResource(R.string.gallery_vision_model_btn), { showVisionSheet = true }
                )
            }
            if (!window.visible) {
                // Dispose the grid's private thumbnail cache while its grant may change.
                Box(Modifier.weight(1f))
            } else if (!access.any) {
                GalleryAccessCard(
                    denied, request, openSettings = {
                        try {
                            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri()))
                        } catch (_: RuntimeException) {
                            vm.showBanner(context.getString(R.string.gallery_scope_settings_error))
                        }
                    }, onBack = onBack
                )
            } else {
                Box(Modifier.fillMaxWidth().weight(1f)) {
                    if (chat) ChatStream(lines, vm::feedback, {}, modifier = Modifier.fillMaxSize())
                    else GalleryLibrary(vm, access, request, ::reload, busy, query, matches, ::clearSearch) { preview = it }
                }
                GalleryNoticeCard(vm) { showVisionSheet = true }
                draft?.let { story ->
                    GalleryStoryCard(story, busy, onSave = {
                        scope.launch {
                            if (vm.saveGalleryStoryToNotebook(story.id)) {
                                vm.showBanner(context.getString(R.string.gallery_story_saved_msg))
                            }
                        }
                    }, onDismiss = { vm.dismissGalleryStory(story.id) })
                }
                GalleryCommands(vm, busy) { ask(it) }
                ScopedInputBar(
                    placeholder = stringResource(R.string.gallery_input_placeholder),
                    busy = busy, onSend = { ask(it) }, onStop = {
                        if (loading) refreshJob?.cancel()
                        vm.stopGalleryPrompt()
                    },
                    input = input, onInputChange = { input = it }
                )
            }
        }
        if (window.visible) GallerySessions(vm, activeId, cordOpen) { cordOpen = it }
    }

    if (access.any && window.visible) preview?.let { item ->
        if (item in accessible) GalleryMediaViewer(
            item, index.current(item), item.id in selection, enabled = !busy,
            onToggleSelect = { vm.toggleGallerySelect(item.id) },
            onAskAbout = {
                preview = null
                ask(context.getString(R.string.gallery_tip_one), item)
            }, onDismiss = { preview = null }
        )
    }
    if (access.any && window.visible) review?.let { plan ->
        if (!reviewIsVisible(plan.sessionId, activeId, plan.items, media, access)) {
            LaunchedEffect(plan) { vm.dismissGalleryReview(plan) }
            return@let
        }
        GalleryReviewSheet(
            plan, onDismiss = { vm.dismissGalleryReview(plan) },
            onConfirm = { share ->
                if (window.visible && reviewIsVisible(plan.sessionId, vm.galleryActiveSessionId.value,
                        plan.items, vm.galleryItems.value, vm.galleryAccess())) {
                    chat = plan.task.action != GalleryAction.INDEX
                    vm.confirmGalleryReview(plan, share)
                } else {
                    vm.dismissGalleryReview(plan)
                    vm.showBanner(context.getString(R.string.gallery_stale))
                }
            }
        )
    }
    if (showVisionSheet) {
        SunaroSheet(stringResource(R.string.section_vision_brain), { showVisionSheet = false }) {
            VisionBrainSettingsSection(vm = vm, standalone = true)
        }
    }
}

@Composable
private fun GallerySessions(vm: SunaroViewModel, activeId: String, expanded: Boolean, setExpanded: (Boolean) -> Unit) {
    val index by vm.sessionIndexFlow.collectAsStateWithLifecycle()
    var renaming by remember { mutableStateOf<SessionMeta?>(null) }
    var deleting by remember { mutableStateOf<SessionMeta?>(null) }
    var sharing by remember { mutableStateOf<SessionMeta?>(null) }
    PullCordSessionHost(
        scopeTitle = stringResource(R.string.gallery_sessions_title),
        sessions = remember(index) { index.sessions.filter { it.scope == SessionScope.GALLERY } },
        activeSessionId = activeId, expanded = expanded, onExpandedChange = setExpanded,
        onSelectSession = { vm.switchGallerySession(it.id) },
        onNewSession = vm::newGallerySession,
        onTogglePin = { vm.togglePinGallerySession(it.id) },
        onRenameSession = { renaming = it },
        onShareSession = { sharing = it },
        onDeleteSession = { deleting = it }
    )
    renaming?.let { meta ->
        RenameSessionDialog(meta, onConfirm = { vm.renameGallerySession(meta.id, it) }, onDismiss = { renaming = null })
    }
    deleting?.let { meta ->
        DeleteSessionDialog(meta, onConfirm = { vm.deleteGallerySession(meta.id) }, onDismiss = { deleting = null })
    }
    sharing?.let { meta ->
        val lines = remember(meta.id) { vm.loadSessionLines(meta.id) }
        SessionShareSheet(meta, lines, onResultMessage = vm::showBanner, onDismiss = { sharing = null })
    }
}
