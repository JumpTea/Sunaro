// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.session

import io.sunaro.app.core.brain.ChatLine
import io.sunaro.app.core.brain.contextText
import io.sunaro.app.core.brain.isRefoloVisit
import io.sunaro.app.core.brain.ChatLineKind
import io.sunaro.app.core.brain.ChatRole
import io.sunaro.app.core.brain.HomePersona
import io.sunaro.app.core.brain.MoodTagParser
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

/**
 * Sharded multi-scope session persistence backed by [JsonStore].
 * Stores compact metadata in `sessions_index.json` and each transcript in `session_<id>.json`.
 */
class SessionRepository(
    private val store: JsonStore,
    private val clearMedia: (String) -> Boolean = { true }
) {
    private val history = TranscriptPages(store)
    internal val thumbnails get() = store.thumbnails

    private val lock = Any()
    private val _index = MutableStateFlow(loadOrInitIndex())
    val index: StateFlow<SessionIndex> = _index.asStateFlow()

    private fun SessionIndex.active(scope: SessionScope, cardId: String) =
        if (scope == SessionScope.CARD) activeByCard[cardId] else activeByScope[scope]

    private fun SessionIndex.select(meta: SessionMeta): SessionIndex =
        if (meta.scope == SessionScope.CARD) copy(activeByCard = activeByCard + (meta.cardId to meta.id))
        else copy(activeByScope = activeByScope + (meta.scope to meta.id))

    fun sessionsFor(scope: SessionScope, cardId: String = ""): List<SessionMeta> =
        sortSessions(_index.value.sessions.filter { it.scope == scope && it.cardId == cardId })

    fun activeSessionId(scope: SessionScope, cardId: String = ""): String? = _index.value.active(scope, cardId)

    fun getMeta(sessionId: String): SessionMeta? = _index.value.sessions.firstOrNull { it.id == sessionId }

    fun ensureActiveSession(scope: SessionScope, defaultGreeting: String? = null, cardId: String = ""): SessionMeta =
        synchronized(lock) {
            val current = _index.value
            val active = current.active(scope, cardId)
            val owned = sessionsFor(scope, cardId)
            owned.firstOrNull { it.id == active }?.let { return it }
            owned.firstOrNull()?.let {
                commitIndexLocked(current.select(it))
                return it
            }
            createSessionLocked(scope, DEFAULT_TITLE, defaultGreeting, cardId)
        }

    fun createSession(
        scope: SessionScope,
        title: String = DEFAULT_TITLE,
        greeting: String? = null,
        cardId: String = ""
    ): SessionMeta = synchronized(lock) {
        createSessionLocked(scope, title, greeting, cardId)
    }

    fun selectSession(scope: SessionScope, sessionId: String, cardId: String = ""): SessionMeta? = synchronized(lock) {
        val current = _index.value
        val target = current.sessions.firstOrNull {
            it.id == sessionId && it.scope == scope && it.cardId == cardId
        } ?: return null
        target.takeIf { commitIndexLocked(current.select(it)) }
    }

    /** Retryable erasure, including archived pages. Never create a replacement conversation here. */
    internal fun eraseCard(cardId: String): Boolean = synchronized(lock) {
        require(cardId.isNotBlank())
        val current = _index.value
        val owned = current.sessions.filter { it.scope == SessionScope.CARD && it.cardId == cardId }
        if (owned.any { !history.delete(it.id) }) return false
        commitIndexLocked(current.copy(sessions = current.sessions - owned.toSet(),
            activeByCard = current.activeByCard - cardId))
    }

    fun loadLines(sessionId: String, recentOnly: Boolean = false): List<ChatLine> = synchronized(lock) {
        val scope = getMeta(sessionId)?.scope ?: return emptyList()
        history.load(sessionId, scope, recentOnly).map { line ->
            val base = if (line.streaming || line.thinking) line.copy(streaming = false, thinking = false) else line
            if (base.role == ChatRole.ASSISTANT && base.kind == ChatLineKind.TEXT) {
                val cleaned = MoodTagParser.stripAll(base.text).second
                // Old mixed conversations remain readable. Their whale prompts cannot be
                // offered for retry through the current general-purpose service.
                val mismatched = when (base.tags["persona"]) {
                    HomePersona.WHALE.name -> scope != SessionScope.WHALE
                    HomePersona.CARD.name -> scope != SessionScope.CARD || base.tags["cardId"] != getMeta(sessionId)?.cardId
                    else -> scope.isolated
                }
                when {
                    mismatched && "retryPrompt" in base.tags -> base.copy(text = cleaned, tags = base.tags - "retryPrompt")
                    cleaned != base.text -> base.copy(text = cleaned)
                    else -> base
                }
            } else {
                base
            }
        }
    }

    /** Resolve and recheck under one lock. Auto-titling can race the first lookup after a turn. */
    internal fun withMainSources(sources: List<SessionMeta>, verify: (List<SessionMeta>) -> Unit) = synchronized(lock) {
        val latest = sources.map { original ->
            val meta = getMeta(original.id) ?: return@synchronized
            if (original.scope != SessionScope.MAIN || meta.scope != SessionScope.MAIN ||
                original.cardId.isNotEmpty() || meta.cardId.isNotEmpty() ||
                original.createdAt != meta.createdAt) return@synchronized
            meta
        }
        verify(latest)
    }

    /** Callers without a content check must still match the exact version of each source. */
    internal fun ifCurrent(sources: List<SessionMeta>, submit: () -> Unit) = withMainSources(sources) { latest ->
        if (sources.indices.all { latest[it] === sources[it] }) submit()
    }

    /** Check under the write lock so a queued snapshot cannot overwrite a newer turn. */
    internal fun saveIfCurrent(
        sessionId: String,
        scope: SessionScope,
        lines: List<ChatLine>,
        current: () -> Boolean
    ) = synchronized(lock) {
        if (current()) saveLines(sessionId, scope, lines)
    }

    fun saveLines(sessionId: String, scope: SessionScope, lines: List<ChatLine>): Boolean = synchronized(lock) {
        // Temporary and deleted conversations never get a shard, even with a queued writer.
        if (getMeta(sessionId)?.scope != scope) return false
        // Profile responses are display-only, including partial tokens saved by stop or feedback.
        val cleanLines = lines.filterNot { "profileGen" in it.tags }.map {
            if (it.streaming || it.thinking) it.copy(streaming = false, thinking = false) else it
        }
        val count = history.save(sessionId, scope, cleanLines) ?: return false

        val rawPreview = cleanLines.lastOrNull {
            it.kind == ChatLineKind.TEXT && it.text.isNotBlank()
        }?.text.orEmpty()
        val previewText = sanitizeSingleLine(rawPreview, 64)
        val msgCount = count
        val now = System.currentTimeMillis()

        val current = _index.value
        val updatedList = current.sessions.map { meta ->
            if (meta.id == sessionId) meta.copy(preview = previewText, messageCount = msgCount, updatedAt = now)
            else meta
        }
        commitIndexLocked(current.copy(sessions = sortSessions(updatedList)))
    }

    fun togglePin(sessionId: String) = synchronized(lock) {
        val current = _index.value
        val updated = current.sessions.map { meta ->
            if (meta.id == sessionId) meta.copy(pinned = !meta.pinned) else meta
        }
        commitIndexLocked(current.copy(sessions = sortSessions(updated)))
    }

    fun renameSession(sessionId: String, newTitle: String, manual: Boolean): Boolean = synchronized(lock) {
        val clean = newTitle.trim().takeWellFormed(32).trim()
        if (clean.isEmpty()) return false
        val current = _index.value
        val target = current.sessions.firstOrNull { it.id == sessionId } ?: return false
        if (!manual && target.titleAutoGenerated) return false
        val updated = current.sessions.map { meta ->
            if (meta.id == sessionId) {
                meta.copy(
                    title = clean,
                    titleAutoGenerated = meta.titleAutoGenerated || !manual || clean != DEFAULT_TITLE
                )
            } else {
                meta
            }
        }
        commitIndexLocked(current.copy(sessions = updated))
        true
    }

    fun deleteSession(sessionId: String, fallbackGreeting: String? = null): SessionMeta? = synchronized(lock) {
        val current = _index.value
        val target = current.sessions.firstOrNull { it.id == sessionId } ?: return null
        if (target.scope == SessionScope.MAIN && !clearMedia(sessionId)) return null
        if (!history.delete(sessionId)) return null
        val remaining = current.sessions.filterNot { it.id == sessionId }
        val active = current.active(target.scope, target.cardId)
        val owned = remaining.filter { it.scope == target.scope && it.cardId == target.cardId }
        val updated = current.copy(sessions = remaining)
        if (active != sessionId) {
            commitIndexLocked(updated)
            return owned.firstOrNull { it.id == active }
        }
        sortSessions(owned).firstOrNull()?.let {
            commitIndexLocked(updated.select(it))
            return it
        }
        val interim = if (target.scope == SessionScope.CARD)
            updated.copy(activeByCard = current.activeByCard - target.cardId)
        else updated.copy(activeByScope = current.activeByScope - target.scope)
        _index.value = interim
        return createSessionLocked(target.scope, DEFAULT_TITLE, fallbackGreeting, target.cardId)
    }

    fun search(scope: SessionScope, query: String, cardId: String = ""): List<SessionMeta> {
        val q = query.trim()
        val scoped = sessionsFor(scope, cardId)
        if (q.isEmpty()) return scoped
        val directMatches = scoped.filter {
            it.title.contains(q, ignoreCase = true) || it.preview.contains(q, ignoreCase = true)
        }
        if (q.length < 2) return directMatches

        val directIds = directMatches.map { it.id }.toSet()
        val deepMatches = scoped.asSequence()
            .filterNot { it.id in directIds }
            .take(MAX_SEARCH_SHARDS)
            .filter { meta ->
                synchronized(lock) { history.contains(meta.id, scope, q) }
            }
            .toList()
        return sortSessions(directMatches + deepMatches)
    }

    fun recentSnippetsAcrossScopes(limitSessions: Int = 8, maxTurns: Int = 6, allowed: Set<String> = SessionScope.entries.map { it.name }.toSet(), after: Long = 0L): List<CrossScopeSnippet> {
        val safeLimit = limitSessions.coerceAtLeast(0)
        val safeTurns = maxTurns.coerceAtLeast(0)
        val candidates = _index.value.sessions
            .filter { !it.scope.isolated && it.messageCount > 0 && it.scope.name in allowed }
            .sortedByDescending { it.updatedAt }
            .take(safeLimit)

        // Preserve the existing per-session budget. Use message time, not session edits,
        // when resolving corrections across interleaved conversations.
        return candidates.flatMap { meta ->
            val lines = store.read(shardName(meta.id), SessionTranscript.serializer())
                ?.takeIf { it.id == meta.id && it.scope == meta.scope }?.lines.orEmpty().withoutWhaleTurns()
            lines.filter { !it.isRefoloVisit && "localOnly" !in it.tags && it.createdAt > after &&
                (meta.scope != SessionScope.GALLERY || it.tags["galleryShared"] == "true") &&
                it.kind == ChatLineKind.TEXT && it.text.isNotBlank() }
                .takeLast(safeTurns)
                .asReversed()
                .filter { it.role == ChatRole.USER }
                .filterNot { meta.scope == SessionScope.MAIN &&
                    io.sunaro.app.core.digest.MessageBrief.fromHome(it.text) != null }
                .map {
                    CrossScopeSnippet(
                        meta.scope,
                        it.contextText.replace('\n', ' ').replace('\r', ' ').takeWellFormed(160),
                        it.createdAt
                    )
                }
        }.sortedByDescending { it.createdAt }
    }

    private fun createSessionLocked(scope: SessionScope, title: String, greeting: String?, cardId: String): SessionMeta {
        require(if (scope == SessionScope.CARD) cardId.isNotBlank() else cardId.isEmpty())
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val initialLines = if (!greeting.isNullOrBlank()) {
            listOf(ChatLine(role = ChatRole.ASSISTANT, text = greeting, createdAt = now))
        } else {
            emptyList()
        }
        store.write(shardName(id), SessionTranscript.serializer(), SessionTranscript(id, scope, initialLines))
        val meta = SessionMeta(
            id = id,
            scope = scope,
            cardId = cardId,
            title = title.ifBlank { DEFAULT_TITLE },
            preview = sanitizeSingleLine(greeting.orEmpty(), 64),
            messageCount = initialLines.size,
            createdAt = now,
            updatedAt = now
        )
        val current = _index.value
        val next = current.select(meta).copy(
            sessions = sortSessions(listOf(meta) + current.sessions)
        )
        commitIndexLocked(next)
        return meta
    }

    private fun loadOrInitIndex(): SessionIndex {
        val loaded = store.read(INDEX_STORE, SessionIndex.serializer()) ?: SessionIndex()
        val seen = mutableSetOf<String>()
        val sanitized = loaded.sessions.mapNotNull { meta ->
            if (!seen.add(meta.id)) return@mapNotNull null
            val cleanPreview = sanitizeSingleLine(meta.preview, 64)
            val cleanCount = meta.messageCount.coerceAtLeast(0)
            if (cleanPreview != meta.preview || cleanCount != meta.messageCount) {
                meta.copy(preview = cleanPreview, messageCount = cleanCount)
            } else meta
        }
        return loaded.copy(sessions = sortSessions(sanitized))
    }

    private fun commitIndexLocked(next: SessionIndex): Boolean {
        val sorted = next.copy(sessions = sortSessions(next.sessions))
        if (!store.write(INDEX_STORE, SessionIndex.serializer(), sorted)) return false
        _index.value = sorted
        return true
    }

    private fun sortSessions(list: List<SessionMeta>): List<SessionMeta> {
        return list.sortedWith(compareByDescending<SessionMeta> { it.pinned }.thenByDescending { it.updatedAt })
    }

    private fun shardName(sessionId: String): String = "session_$sessionId"

    companion object {
        private const val INDEX_STORE = "sessions_index"
        private const val DEFAULT_TITLE = "新对话"
        private const val MAX_SEARCH_SHARDS = 60
    }
}
