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

    private val lock = Any()
    private val _index = MutableStateFlow(loadOrInitIndex())
    val index: StateFlow<SessionIndex> = _index.asStateFlow()

    fun sessionsFor(scope: SessionScope): List<SessionMeta> {
        return sortSessions(_index.value.sessions.filter { it.scope == scope })
    }

    fun activeSessionId(scope: SessionScope): String? = _index.value.activeByScope[scope]

    fun getMeta(sessionId: String): SessionMeta? = _index.value.sessions.firstOrNull { it.id == sessionId }

    fun ensureActiveSession(scope: SessionScope, defaultGreeting: String? = null): SessionMeta {
        synchronized(lock) {
            val current = _index.value
            val existingActiveId = current.activeByScope[scope]
            val existingMeta = existingActiveId?.let { id -> current.sessions.firstOrNull { it.id == id && it.scope == scope } }
            if (existingMeta != null) return existingMeta

            val fallback = sortSessions(current.sessions.filter { it.scope == scope }).firstOrNull()
            if (fallback != null) {
                val next = current.copy(activeByScope = current.activeByScope + (scope to fallback.id))
                commitIndexLocked(next)
                return fallback
            }
            return createSessionLocked(scope, DEFAULT_TITLE, defaultGreeting)
        }
    }

    fun createSession(
        scope: SessionScope,
        title: String = DEFAULT_TITLE,
        greeting: String? = null
    ): SessionMeta = synchronized(lock) {
        createSessionLocked(scope, title, greeting)
    }

    fun selectSession(scope: SessionScope, sessionId: String): SessionMeta? = synchronized(lock) {
        val current = _index.value
        val target = current.sessions.firstOrNull { it.id == sessionId && it.scope == scope } ?: return null
        commitIndexLocked(current.copy(activeByScope = current.activeByScope + (scope to target.id)))
        target
    }

    fun loadLines(sessionId: String, recentOnly: Boolean = false): List<ChatLine> = synchronized(lock) {
        val scope = getMeta(sessionId)?.scope ?: return emptyList()
        history.load(sessionId, scope, recentOnly).map { line ->
            val base = if (line.streaming || line.thinking) line.copy(streaming = false, thinking = false) else line
            if (base.role == ChatRole.ASSISTANT && base.kind == ChatLineKind.TEXT) {
                val cleaned = MoodTagParser.stripAll(base.text).second
                // Old mixed conversations remain readable. Their whale prompts cannot be
                // offered for retry through the current general-purpose service.
                val mismatched = (base.tags["persona"] == HomePersona.WHALE.name) != (scope == SessionScope.WHALE)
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
        val cleanLines = lines.map {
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
        val wasActive = current.activeByScope[target.scope] == sessionId

        if (!wasActive) {
            commitIndexLocked(current.copy(sessions = remaining))
            return current.activeByScope[target.scope]?.let { id ->
                remaining.firstOrNull { it.id == id && it.scope == target.scope }
            }
        }

        val nextInScope = sortSessions(remaining.filter { it.scope == target.scope }).firstOrNull()
        if (nextInScope != null) {
            commitIndexLocked(
                current.copy(
                    sessions = remaining,
                    activeByScope = current.activeByScope + (target.scope to nextInScope.id)
                )
            )
            return nextInScope
        }

        val interim = current.copy(
            sessions = remaining,
            activeByScope = current.activeByScope - target.scope
        )
        _index.value = interim
        return createSessionLocked(target.scope, DEFAULT_TITLE, fallbackGreeting)
    }

    fun search(scope: SessionScope, query: String): List<SessionMeta> {
        val q = query.trim()
        val scoped = sessionsFor(scope)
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
            .filter { it.scope != SessionScope.WHALE && it.messageCount > 0 && it.scope.name in allowed }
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

    private fun createSessionLocked(scope: SessionScope, title: String, greeting: String?): SessionMeta {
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
            title = title.ifBlank { DEFAULT_TITLE },
            preview = sanitizeSingleLine(greeting.orEmpty(), 64),
            messageCount = initialLines.size,
            createdAt = now,
            updatedAt = now
        )
        val current = _index.value
        val next = current.copy(
            activeByScope = current.activeByScope + (scope to id),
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
