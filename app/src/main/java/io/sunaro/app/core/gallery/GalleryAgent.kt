// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.gallery

import io.sunaro.app.core.brain.BrainRouter
import io.sunaro.app.core.session.ReviewedVision
import io.sunaro.app.core.session.ScopedConversationEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Selection, one-use review and foreground work belong to the current gallery session. */
class GalleryAgent(
    private val engine: ScopedConversationEngine,
    private val mediaStore: GalleryMedia,
    private val indexStore: GalleryIndexStore,
    private val skills: GallerySkillRegistry,
    private val router: BrainRouter,
    private val scope: CoroutineScope,
    private val localReply: (GallerySummary) -> String,
    private val onSaveToNotebook: (title: String, content: String) -> Boolean = { _, _ -> false }
) {
    private val vision = GalleryVision(mediaStore, router, indexStore)
    private val _selectedIds = MutableStateFlow<List<Long>>(emptyList())
    val selectedIds = _selectedIds.asStateFlow()
    private val _filter = MutableStateFlow(GalleryFilterState())
    val filter = _filter.asStateFlow()
    private val _indexing = MutableStateFlow(IndexingProgress())
    val indexing = _indexing.asStateFlow()
    private val _pendingStory = MutableStateFlow<GalleryStoryDraft?>(null)
    val pendingStory = _pendingStory.asStateFlow()
    private val _review = MutableStateFlow<GalleryReview?>(null)
    val review = _review.asStateFlow()
    private val _notice = MutableStateFlow<GalleryNotice?>(null)
    val notice = _notice.asStateFlow()
    private val _working = MutableStateFlow(false)
    val working = _working.asStateFlow()

    private var job: Job? = null
    @Volatile private var version = 0L

    @Synchronized
    fun toggleSelect(mediaId: Long) {
        if (_working.value || mediaStore.items.value.none { it.id == mediaId }) return
        _review.value = null
        _notice.value = null
        val ids = _selectedIds.value
        when {
            mediaId in ids -> _selectedIds.value = ids - mediaId
            ids.size >= MAX_SELECTED -> _notice.value = GalleryNotice.LIMIT_SELECTED
            else -> _selectedIds.value = ids + mediaId
        }
    }

    @Synchronized
    fun clearSelection() {
        if (_working.value) return
        _review.value = null
        _selectedIds.value = emptyList()
        _notice.value = null
    }

    fun setKindFilter(kind: MediaKind?) = _filter.update { it.copy(kind = kind) }
    fun setBucketFilter(bucket: String?) = _filter.update { it.copy(bucket = bucket) }
    fun clearAiFilter() = _filter.update { it.copy(aiMatchedIds = null, aiSummary = null, duplicates = false, clusters = emptyList()) }
    fun clearNotice() { _notice.value = null }
    fun dismissStoryDraft(id: String) {
        _pendingStory.update { if (it?.id == id) null else it }
    }

    @Synchronized
    fun saveStoryToNotebook(id: String): Boolean {
        val draft = _pendingStory.value?.takeIf { it.id == id } ?: return false
        val saved = try {
            onSaveToNotebook(draft.title, draft.content)
        } catch (_: Exception) {
            false
        }
        if (!saved) {
            _notice.value = GalleryNotice.SAVE_FAILED
            return false
        }
        _pendingStory.compareAndSet(draft, null)
        return true
    }

    fun ask(rawPrompt: String, only: MediaItem? = null) {
        val prompt = rawPrompt.trim()
        if (prompt.isNotEmpty()) plan(prompt, only, indexing = false)
    }

    fun requestIndex() = plan("", null, indexing = true)

    @Synchronized
    private fun plan(prompt: String, only: MediaItem?, indexing: Boolean) {
        if (_working.value || engine.busy.value) return
        _review.value = null
        _notice.value = null
        val all = mediaStore.items.value
        val session = engine.activeSessionId.value
        val ids = only?.let { listOf(it.id) } ?: _selectedIds.value
        val selected = ids.mapNotNull { id -> all.singleOrNull { it.id == id } }
        if (ids.size != selected.size || (only != null && only != selected.singleOrNull())) {
            _notice.value = GalleryNotice.STALE
            return
        }
        runTask { ticket ->
            val index = indexStore.index.value
            val entries = all.mapNotNull { item -> index.current(item)?.let { item.id to it } }.toMap()
            val ctx = GallerySkillContext(prompt, selected, all, entries, mediaStore::signature)
            val task = if (indexing) GallerySkillResult(GalleryAction.INDEX) else skills.resolve(ctx).prepare(ctx)
            val local = task.localMatchedIds != null || task.action == GalleryAction.HELP
            val candidates = if (indexing) selected.filter { index.current(it) == null } else selected
            val target = if (!local && candidates.isNotEmpty()) router.visionTarget() else null
            synchronized(this@GalleryAgent) {
                if (ticket != version || engine.activeSessionId.value != session) return@synchronized
                when {
                    local -> {
                        val result = localReply(GallerySummary(task))
                        if (task.localMatchedIds != null) {
                            _filter.value = GalleryFilterState(
                                aiMatchedIds = task.localMatchedIds, aiSummary = result,
                                duplicates = task.action == GalleryAction.DUPLICATES, clusters = task.clusters
                            )
                        }
                        engine.appendLocal(session, prompt, result, showResults = task.localMatchedIds != null)
                    }
                    selected.isEmpty() -> _notice.value = GalleryNotice.PICK_MEDIA
                    candidates.isEmpty() -> _notice.value = GalleryNotice.INDEX_CURRENT
                    !indexing && selected.size > MAX_CHAT -> _notice.value = GalleryNotice.LIMIT_CHAT
                    target == null -> _notice.value = GalleryNotice.MODEL_NEEDED
                    else -> _review.value = GalleryReview(
                        session, prompt, candidates, target, task,
                        preferences = if (indexing) null else engine.galleryPreferences(prompt)
                    )
                }
            }
        }
    }

    fun dismissReview(review: GalleryReview) { _review.compareAndSet(review, null) }

    @Synchronized
    fun confirm(review: GalleryReview, share: Boolean = false) {
        if (_working.value || engine.busy.value || !_review.compareAndSet(review, null)) return
        val preferences = if (share) review.preferences else null
        if (engine.activeSessionId.value != review.sessionId ||
            (share && (preferences == null || preferences != engine.galleryPreferences(review.prompt)))
        ) {
            _notice.value = GalleryNotice.STALE
            return
        }
        runTask { ticket ->
            if (review.task.action == GalleryAction.INDEX) {
                indexSelection(ticket, review)
                return@runTask
            }
            if (!vision.ready(review, review.items)) return@runTask report(ticket, GalleryNotice.STALE)
            val attachments = vision.encode(review) ?: return@runTask report(ticket, GalleryNotice.READ_FAILED)
            if (!vision.ready(review, review.items)) return@runTask report(ticket, GalleryNotice.STALE)
            synchronized(this@GalleryAgent) {
                if (version != ticket) return@synchronized
                val sent = engine.send(
                    rawInput = review.prompt,
                    extraSystemContext = review.task.extraSystemContext,
                    attachments = attachments,
                    vision = ReviewedVision(review.sessionId, review.target, preferences)
                ) { _, raw ->
                    galleryReply(review.task.action, raw) { if (ticket == version) _pendingStory.value = it }
                }
                if (!sent) _notice.value = GalleryNotice.STALE
            }
        }
    }

    private suspend fun indexSelection(ticket: Long, review: GalleryReview) {
        if (!vision.ready(review, review.items)) return report(ticket, GalleryNotice.STALE)
        synchronized(this) {
            if (ticket != version) return
            _indexing.value = IndexingProgress(running = true, total = review.items.size)
        }
        for ((idx, item) in review.items.withIndex()) {
            currentCoroutineContext().ensureActive()
            if (engine.activeSessionId.value != review.sessionId) return report(ticket, GalleryNotice.STALE)
            val failure = vision.indexOne(review, item)
            if (failure != null) return report(ticket, failure)
            synchronized(this) {
                if (ticket != version) return
                _indexing.value = _indexing.value.copy(completed = idx + 1)
            }
        }
        report(ticket, GalleryNotice.INDEX_COMPLETE)
    }

    @Synchronized
    private fun report(ticket: Long, message: GalleryNotice) {
        if (ticket == version) _notice.value = message
    }

    private fun runTask(block: suspend (Long) -> Unit) {
        val ticket = ++version
        _working.value = true
        job = scope.launch {
            try {
                block(ticket)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                report(ticket, if (_indexing.value.running) GalleryNotice.INDEX_FAILED else GalleryNotice.READ_FAILED)
            } finally {
                synchronized(this@GalleryAgent) {
                    if (version == ticket) {
                        _indexing.value = _indexing.value.copy(running = false)
                        _working.value = false
                    }
                }
            }
        }
    }

    @Synchronized
    fun stop() {
        version++
        job?.cancel()
        job = null
        _review.value = null
        _working.value = false
        if (_indexing.value.running) {
            _indexing.value = _indexing.value.copy(running = false)
            _notice.value = GalleryNotice.INDEX_STOPPED
        }
        engine.stop()
    }

    @Synchronized
    fun reset(changeSession: Boolean = false) {
        stop()
        _selectedIds.value = emptyList()
        _filter.value = GalleryFilterState()
        _notice.value = null
        if (changeSession) _pendingStory.value = null
    }

    companion object {
        const val MAX_SELECTED = 12
        const val MAX_CHAT = 4
    }
}
