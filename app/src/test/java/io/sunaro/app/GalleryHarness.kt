// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.AccessOptions
import io.sunaro.app.core.vision.VisualSignature
import io.sunaro.app.core.brain.*
import io.sunaro.app.core.evolution.MemoryStore
import io.sunaro.app.core.gallery.*
import io.sunaro.app.core.session.*
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

internal class GalleryHarness(dir: File) : GalleryMedia, BrainProvider, AutoCloseable {
    val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
    val store = JsonStore(dir)
    val clock = Clock.fixed(Instant.parse("2026-03-09T15:00:00Z"), ZoneId.of("America/New_York"))
    val now = clock.instant().epochSecond
    fun item(id: Long, name: String = "hidden_${id}.jpg", date: Long = now - id,
             kind: MediaKind = MediaKind.IMAGE) =
        MediaItem(id, "content://fixtures/$id", name, "secretBucket", "image/jpeg", kind, date, sizeBytes = 4)

    override val items = MutableStateFlow((1L..15L).map { item(it) })
    val encoded = mutableListOf<Pair<Long, Boolean>>()
    val hashed = mutableListOf<Long>()
    val revoked = mutableSetOf<Long>()
    var unreadable: Long? = null
    var afterDecode: (Long) -> Unit = {}
    var decodeGate: CompletableDeferred<Unit>? = null
    override suspend fun isCurrent(item: MediaItem) = item in items.value && item.id !in revoked

    override suspend fun encodeForVision(item: MediaItem, indexing: Boolean): ImageAttachment? {
        encoded += item.id to indexing
        decodeGate?.await()
        afterDecode(item.id)
        if (unreadable == item.id) return null
        return ImageAttachment(base64Data = "fixture-${item.id}")
    }

    override suspend fun signature(item: MediaItem): VisualSignature? {
        hashed += item.id
        return if (item.id == unreadable) null else VisualSignature.sample { _, _ -> if (item.id == 1L) 0 else 0xFFFFFF }
    }

    var destination = VisionTarget.from(BrainConfig("https://vision.invalid/v1", "photo"))
    val requests = mutableListOf<BrainRequest>()
    var response = "这是一个测试色块"
    var fail = false
    var done = true
    var replyGate: CompletableDeferred<Unit>? = null
    override val mode = BrainMode.CLOUD
    override fun isReady() = destination != null
    override fun visionTarget() = destination
    override fun stream(request: BrainRequest) = flow {
        requests += request
        emit(BrainChunk.Token(response))
        replyGate?.await()
        if (fail) emit(BrainChunk.Error("interrupted"))
        if (done) emit(BrainChunk.Done)
    }

    var access = AccessOptions()
    val memory = MemoryStore(store) { access }
    val sessions = SessionRepository(store)
    val index = GalleryIndexStore(store)
    val router = BrainRouter(this, MimicBrain())
    val engine = ScopedConversationEngine(
        SessionScope.GALLERY, "hello", "sys", BrainPurpose.GALLERY_AGENT, router,
        memory, sessions, SessionTitleGenerator(router, sessions), scope
    )
    val skills = GallerySkillRegistry(listOf(
        DuplicateGallerySkill(), SearchGallerySkill(clock), MemoryStoryGallerySkill(),
        RetouchAdviceGallerySkill(), CritiqueGallerySkill(), GeneralVisionSkill()
    ))
    val summaries = mutableListOf<GallerySummary>()
    val saved = mutableListOf<Pair<String, String>>()
    var saveOk = false
    val agent = GalleryAgent(engine, this, index, skills, router, scope, {
        summaries += it
        "checked ${it.count}"
    }) { title, text ->
        if (saveOk) saved += title to text
        saveOk
    }

    fun review(prompt: String = "点评照片") = run {
        agent.ask(prompt)
        checkNotNull(agent.review.value) { agent.notice.value.toString() }
    }

    fun select(vararg ids: Long) = ids.forEach(agent::toggleSelect)
    fun snippets() = sessions.recentSnippetsAcrossScopes().map { it.text }
    override fun close() = scope.cancel()
}
