// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.shell

import io.sunaro.app.core.brain.BrainConfig
import io.sunaro.app.core.brain.ChatLine
import io.sunaro.app.core.gallery.GalleryFilterState
import io.sunaro.app.core.gallery.GalleryStoryDraft
import io.sunaro.app.core.gallery.GalleryReview
import io.sunaro.app.core.gallery.IndexingProgress
import io.sunaro.app.core.gallery.MediaItem
import io.sunaro.app.core.gallery.MediaKind
import io.sunaro.app.core.gallery.MediaVisionIndex
import io.sunaro.app.core.store.SecretStore
import kotlinx.coroutines.flow.StateFlow

// ---- Custom Multimodal Vision Model Config ----
fun SunaroViewModel.hasSavedVisionApiKey(): Boolean = core.secrets.has(SecretStore.KEY_VISION_API)

fun SunaroViewModel.saveVisionBrain(endpoint: String, model: String, apiKeyInput: String): Boolean {
    val current = core.settings.current()
    val effective = endpoint.trim().ifBlank { current.brain.endpoint }
    val previous = current.visionBrain.endpoint.ifBlank { current.brain.endpoint }
    val resolved = BrainConfig(effective, model.trim().ifBlank { current.brain.model })
    if ((endpoint.isNotBlank() || model.isNotBlank() || apiKeyInput.isNotBlank()) &&
        io.sunaro.app.core.brain.VisionTarget.from(resolved) == null
    ) return false
    // An existing dedicated key must never follow edits to another origin.
    if (hasSavedVisionApiKey() && !io.sunaro.app.core.store.CoreHttp.sameSecureOrigin(previous, effective)) return false
    if (!core.settings.update { current ->
        current.copy(visionBrain = BrainConfig(endpoint = endpoint.trim(), model = model.trim()))
    }) return false
    if (apiKeyInput.isNotBlank() && !core.secrets.saveAccount(SecretStore.KEY_VISION_API, apiKeyInput.trim())) {
        core.settings.update { it.copy(visionBrain = current.visionBrain) }
        return false
    }
    core.brain.refreshMode()
    return true
}

fun SunaroViewModel.clearVisionApiKey() {
    core.secrets.remove(SecretStore.KEY_VISION_API)
    core.brain.refreshMode()
}

// ---- Smart Gallery State & Actions ----
val SunaroViewModel.galleryItems: StateFlow<List<MediaItem>> get() = core.mediaStore.items
val SunaroViewModel.galleryFailed get() = core.mediaStore.failed
val SunaroViewModel.galleryReview get() = core.galleryAgent.review
val SunaroViewModel.galleryNotice get() = core.galleryAgent.notice
val SunaroViewModel.galleryWorking get() = core.galleryAgent.working
val SunaroViewModel.galleryLoading: StateFlow<Boolean> get() = core.mediaStore.loading
val SunaroViewModel.galleryVisionIndex: StateFlow<MediaVisionIndex> get() = core.galleryIndex.index
val SunaroViewModel.gallerySelectedIds: StateFlow<List<Long>> get() = core.galleryAgent.selectedIds
val SunaroViewModel.galleryFilter: StateFlow<GalleryFilterState> get() = core.galleryAgent.filter
val SunaroViewModel.galleryIndexing: StateFlow<IndexingProgress> get() = core.galleryAgent.indexing
val SunaroViewModel.galleryStoryDraft: StateFlow<GalleryStoryDraft?> get() = core.galleryAgent.pendingStory

val SunaroViewModel.galleryLines: StateFlow<List<ChatLine>> get() = core.galleryConversation.lines
val SunaroViewModel.galleryBusy: StateFlow<Boolean> get() = core.galleryConversation.busy
val SunaroViewModel.galleryActiveSessionId: StateFlow<String> get() = core.galleryConversation.activeSessionId

fun SunaroViewModel.galleryAccess() = core.mediaStore.access()
suspend fun SunaroViewModel.refreshGalleryMedia() = core.mediaStore.refresh()
fun SunaroViewModel.leaveGallery() {
    core.galleryAgent.reset()
    core.mediaStore.invalidate()
}
fun SunaroViewModel.dismissGalleryReview(review: GalleryReview) = core.galleryAgent.dismissReview(review)
fun SunaroViewModel.confirmGalleryReview(review: GalleryReview, share: Boolean) = core.galleryAgent.confirm(review, share)
fun SunaroViewModel.clearGalleryNotice() = core.galleryAgent.clearNotice()

fun SunaroViewModel.toggleGallerySelect(mediaId: Long) = core.galleryAgent.toggleSelect(mediaId)
fun SunaroViewModel.clearGallerySelection() = core.galleryAgent.clearSelection()
fun SunaroViewModel.setGalleryKindFilter(kind: MediaKind?) = core.galleryAgent.setKindFilter(kind)
fun SunaroViewModel.setGalleryBucketFilter(bucket: String?) = core.galleryAgent.setBucketFilter(bucket)
fun SunaroViewModel.clearGalleryAiFilter() = core.galleryAgent.clearAiFilter()

fun SunaroViewModel.sendGalleryPrompt(text: String, only: MediaItem? = null) = core.galleryAgent.ask(text, only)
fun SunaroViewModel.stopGalleryPrompt() = core.galleryAgent.stop()
fun SunaroViewModel.batchIndexGallery() = core.galleryAgent.requestIndex()
suspend fun SunaroViewModel.saveGalleryStoryToNotebook(id: String): Boolean =
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { core.galleryAgent.saveStoryToNotebook(id) }
fun SunaroViewModel.dismissGalleryStory(id: String) = core.galleryAgent.dismissStoryDraft(id)

fun SunaroViewModel.newGallerySession() {
    core.galleryAgent.reset(changeSession = true)
    core.galleryConversation.newSession()
}
fun SunaroViewModel.switchGallerySession(id: String) {
    if (id == galleryActiveSessionId.value) return
    val target = core.sessions.getMeta(id)
    if (target == null || target.scope != io.sunaro.app.core.session.SessionScope.GALLERY) return
    core.galleryAgent.reset(changeSession = true)
    core.galleryConversation.switchSession(id)
}
fun SunaroViewModel.deleteGallerySession(id: String) {
    if (id == galleryActiveSessionId.value) core.galleryAgent.reset(changeSession = true)
    core.galleryConversation.deleteSession(id)
}
fun SunaroViewModel.renameGallerySession(id: String, title: String) = core.galleryConversation.renameSession(id, title)
fun SunaroViewModel.togglePinGallerySession(id: String) = core.galleryConversation.togglePinSession(id)
