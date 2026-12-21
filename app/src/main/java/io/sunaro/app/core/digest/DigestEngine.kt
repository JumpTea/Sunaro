// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.digest

import io.sunaro.app.core.brain.BrainMode
import io.sunaro.app.core.brain.BrainPurpose
import io.sunaro.app.core.brain.BrainRequest
import io.sunaro.app.core.brain.BrainRouter
import io.sunaro.app.core.brain.ChatRole
import io.sunaro.app.core.brain.ChatTurn
import io.sunaro.app.core.brain.Persona
import io.sunaro.app.core.evolution.AdaptiveTuner
import io.sunaro.app.core.store.CoreJson
import io.sunaro.app.core.store.JsonExtractor
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable

@Serializable
private data class CloudDigestPayload(
    val headline: String = "",
    val bullets: List<String> = emptyList()
)

class DigestEngine(
    private val buffer: InfoBuffer,
    private val sources: InfoSourceRegistry,
    private val tuner: AdaptiveTuner,
    private val router: BrainRouter,
    private val store: JsonStore,
    private val include: (InfoItem) -> Boolean = { true },
    private val label: (Int) -> String = { "" },
    private val allowCloud: () -> Boolean = { false }
) {
    // An old digest has no source identifiers. Never expose it before rechecking today's access.
    private val _digest = MutableStateFlow(LocalDigestComposer.compose(emptyList()))
    val digest: StateFlow<Digest> = _digest.asStateFlow()

    private val _refreshing = MutableStateFlow(false)
    val refreshing: StateFlow<Boolean> = _refreshing.asStateFlow()
    private val refreshMutex = Mutex()

    private val publication = Any()
    private var summarized: List<InfoItem>? = null

    private fun ordered(since: Long): List<InfoItem> =
        buffer.since(since).filter(include).inPriorityOrder(tuner.state.value.pkgImportance)

    private fun publish(result: Digest, items: List<InfoItem>): Digest {
        summarized = items
        _digest.value = result
        store.write(STORE_NAME, Digest.serializer(), result)
        return result
    }

    /** User corrections must never pull sources, transcribe recordings or invoke a model. */
    suspend fun rebuildLocal(): Digest = reconcile(forceLocal = true)

    internal fun observeInbox(scope: CoroutineScope) = scope.launch(Dispatchers.IO) {
        buffer.itemsFlow.collect {
            try {
                reconcile()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // A transient read/persist failure must not kill passive inbox observation.
            }
        }
    }

    internal suspend fun reconcile(forceLocal: Boolean = false): Digest = withContext(Dispatchers.IO) {
        synchronized(publication) {
            buffer.recheckAccess()
            val latest = ordered(System.currentTimeMillis() - DEFAULT_WINDOW_MS)
            val previous = _digest.value
            if (latest == summarized && (previous.mode == "LOCAL" || !forceLocal && allowCloud())) previous
            else publish(LocalDigestComposer.compose(latest, label, tuner.state.value.pkgImportance), latest)
        }
    }

    suspend fun refresh(windowMs: Long = DEFAULT_WINDOW_MS): Digest = withContext(Dispatchers.IO) {
        refreshMutex.withLock {
            _refreshing.value = true
            try {
                reconcile()
                val since = System.currentTimeMillis() - windowMs
                val pulled = coroutineScope {
                    sources.all().map { source ->
                        async {
                            try {
                                source.pull(since)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                emptyList()
                            }
                        }
                    }.awaitAll().flatten()
                }
                buffer.recheckAccess()
                if (pulled.isNotEmpty()) buffer.upsertAll(pulled)
                val initial = ordered(since)
                val pending = initial.filterNot { it.handled }
                val remote = if (pending.isNotEmpty() && initial.all { it.kind == InfoSourceKind.NOTIFICATION } &&
                    router.mode.value == BrainMode.CLOUD && allowCloud()) {
                    distillWithCloud(pending)?.copy(itemCount = initial.size)
                } else null
                currentCoroutineContext().ensureActive()
                synchronized(publication) {
                    // Do not let a slow request overwrite an edit, deletion or permission change.
                    buffer.recheckAccess()
                    val latest = ordered(since)
                    publish(if (remote != null && latest == initial && allowCloud()) remote
                        else LocalDigestComposer.compose(latest, label, tuner.state.value.pkgImportance), latest)
                }
            } finally {
                _refreshing.value = false
            }
        }
    }

    private suspend fun distillWithCloud(items: List<InfoItem>): Digest? {
        val candidates = selectCloudCandidates(items)
        val summaryInput = candidates.joinToString("\n") { item ->
            val label = item.sourceLabel.safeTake(40)
            val title = item.displayTitle().safeTake(120)
            val body = item.body.safeTake(80)
            "[${item.kind.name}] $label: $title - $body"
        }
        val req = BrainRequest(
            turns = listOf(
                ChatTurn(ChatRole.SYSTEM, Persona.DIGEST_SYSTEM_PROMPT),
                ChatTurn(ChatRole.USER, summaryInput)
            ),
            purpose = BrainPurpose.DIGEST
        )
        val raw = router.complete(req).getOrNull() ?: return null
        val jsonText = JsonExtractor.extractFirstObject(raw) ?: return null
        val parsed = runCatching {
            CoreJson.decodeFromString(CloudDigestPayload.serializer(), jsonText)
        }.getOrNull() ?: return null
        if (parsed.headline.isBlank()) return null
        val headline = parsed.headline.trim().safeTake(200).trim()
        if (headline.isBlank()) return null
        val bullets = parsed.bullets.asSequence()
            .map { it.trim().safeTake(300).trim() }
            .filter { it.isNotEmpty() }
            .take(3)
            .toList()
        return Digest(
            headline = headline,
            bullets = bullets,
            itemCount = items.size,
            mode = "CLOUD"
        )
    }

    private fun String.safeTake(max: Int): String =
        if (length <= max) this else substring(0, max).dropLastWhile(Char::isHighSurrogate)

    companion object {
        private const val STORE_NAME = "digest"
        private const val DEFAULT_WINDOW_MS = 12 * 60 * 60 * 1000L

        internal fun selectCloudCandidates(
            items: List<InfoItem>,
            maxItems: Int = 25,
            maxPerThread: Int = 3
        ): List<InfoItem> {
            val pool = items.filterNot { it.handled }
            val limit = maxItems.coerceAtLeast(0)
            val counts = HashMap<String, Int>()
            val selected = ArrayList<InfoItem>(minOf(limit, pool.size))
            for (item in pool) {
                if (selected.size >= limit) break
                val key = item.normalizedThreadKey()
                val used = counts[key] ?: 0
                if (used < maxPerThread) {
                    counts[key] = used + 1
                    selected.add(item)
                }
            }
            return selected
        }
    }
}
