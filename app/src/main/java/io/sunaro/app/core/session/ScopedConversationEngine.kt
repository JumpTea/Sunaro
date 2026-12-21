// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.session

import io.sunaro.app.core.brain.ActionTagMask
import io.sunaro.app.core.brain.BrainChunk
import io.sunaro.app.core.brain.BrainPurpose
import io.sunaro.app.core.brain.BrainRequest
import io.sunaro.app.core.brain.BrainRouter
import io.sunaro.app.core.brain.ChatLine
import io.sunaro.app.core.brain.ChatLineKind
import io.sunaro.app.core.brain.ChatRole
import io.sunaro.app.core.brain.ChatTurn
import io.sunaro.app.core.brain.ImageAttachment
import io.sunaro.app.core.brain.MoodTagParser
import io.sunaro.app.core.brain.VisionTarget
import io.sunaro.app.core.evolution.MemoryStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class ReviewedVision internal constructor(
    val sessionId: String,
    val target: VisionTarget,
    val preferences: List<String>?
)

data class PostReplyOutcome(
    val cleanedText: String,
    val noticeLine: ChatLine? = null
)

/**
 * Reusable scoped conversation engine for feature worlds (WORLD, NOTEBOOK, GALLERY).
 * Isolates session lists & transcripts per [SessionScope] while sharing global [MemoryStore] and Dreaming.
 */
class ScopedConversationEngine(
    val scope: SessionScope,
    private val defaultGreeting: String,
    private val systemPrompt: String,
    private val purpose: BrainPurpose,
    private val router: BrainRouter,
    private val memory: MemoryStore,
    private val sessions: SessionRepository,
    private val titleGenerator: SessionTitleGenerator,
    private val coroutineScope: CoroutineScope,
    private val isStreamingEnabled: () -> Boolean = { false }
) {
    private val initialMeta = sessions.ensureActiveSession(scope, defaultGreeting)

    private val _activeSessionId = MutableStateFlow(initialMeta.id)
    val activeSessionId: StateFlow<String> = _activeSessionId.asStateFlow()

    private val _lines = MutableStateFlow(
        sessions.loadLines(initialMeta.id).ifEmpty {
            listOf(ChatLine(role = ChatRole.ASSISTANT, text = defaultGreeting)).also {
                sessions.saveLines(initialMeta.id, scope, it)
            }
        }
    )
    val lines: StateFlow<List<ChatLine>> = _lines.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private var activeJob: Job? = null
    @Volatile private var version = 0L

    @Synchronized
    fun newSession() {
        stop()
        val created = sessions.createSession(scope, greeting = defaultGreeting)
        _activeSessionId.value = created.id
        _lines.value = sessions.loadLines(created.id)
    }

    @Synchronized
    fun switchSession(sessionId: String) {
        if (sessionId == _activeSessionId.value) return
        if (sessions.getMeta(sessionId)?.scope != scope) return
        stop()
        val target = sessions.selectSession(scope, sessionId) ?: return
        _activeSessionId.value = target.id
        _lines.value = sessions.loadLines(target.id)
    }

    @Synchronized
    fun deleteSession(sessionId: String) {
        if (sessions.getMeta(sessionId)?.scope != scope) return
        if (sessionId == _activeSessionId.value) stop()
        val nextActive = sessions.deleteSession(sessionId, fallbackGreeting = defaultGreeting)
        if (nextActive != null && nextActive.scope == scope && nextActive.id != _activeSessionId.value) {
            _activeSessionId.value = nextActive.id
            _lines.value = sessions.loadLines(nextActive.id)
        }
    }

    fun renameSession(sessionId: String, title: String) {
        if (sessions.getMeta(sessionId)?.scope != scope) return
        sessions.renameSession(sessionId, title, manual = true)
    }

    fun togglePinSession(sessionId: String) {
        if (sessions.getMeta(sessionId)?.scope != scope) return
        sessions.togglePin(sessionId)
    }

    internal fun galleryPreferences(prompt: String) = memory.galleryPreferences(prompt)

    @Synchronized
    internal fun appendLocal(sessionId: String, user: String, response: String, showResults: Boolean) {
        if (sessionId != _activeSessionId.value || _busy.value) return
        val tags = LOCAL + ("galleryView" to if (showResults) "grid" else "chat")
        val turn = listOf(
            ChatLine(role = ChatRole.USER, text = user, tags = tags),
            ChatLine(role = ChatRole.ASSISTANT, text = response, tags = LOCAL)
        )
        _lines.update { (it + turn).takeLast(MAX_LINES) }
        sessions.saveLines(sessionId, scope, _lines.value)
        coroutineScope.launch { titleGenerator.generateIfEligible(sessionId, user, response, localOnly = true) }
    }

    @Synchronized
    fun send(
        rawInput: String,
        extraSystemContext: String = "",
        attachments: List<ImageAttachment> = emptyList(),
        vision: ReviewedVision? = null,
        onReplyFinished: ((userText: String, rawReply: String) -> PostReplyOutcome?)? = null
    ): Boolean {
        val text = rawInput.trim()
        if (text.isEmpty() || _busy.value) return false

        val sessionId = _activeSessionId.value
        if (purpose == BrainPurpose.GALLERY_AGENT && (vision == null || attachments.isEmpty())) return false
        if (vision != null && (sessionId != vision.sessionId || purpose != BrainPurpose.GALLERY_AGENT ||
                (vision.preferences != null && vision.preferences != galleryPreferences(text)))
        ) return false
        val streamMode = isStreamingEnabled()
        val ticket = ++version
        val tags = if (vision == null) emptyMap() else LOCAL
        val user = ChatLine(role = ChatRole.USER, text = text, tags = tags)
        val reply = ChatLine(
            role = ChatRole.ASSISTANT, text = "", streaming = streamMode, thinking = !streamMode, tags = tags
        )

        val turns = if (vision == null) buildPromptTurns(text, extraSystemContext, attachments) else {
            val sys = buildString {
                append(systemPrompt).append("\n").append(extraSystemContext)
                if (!vision.preferences.isNullOrEmpty()) {
                    append("\n用户选择沿用的偏好\n").append(vision.preferences.joinToString("\n"))
                }
            }
            listOf(ChatTurn(ChatRole.SYSTEM, sys), ChatTurn(ChatRole.USER, text, images = attachments))
        }
        _lines.update { (it + user + reply).takeLast(MAX_LINES) }
        sessions.saveLines(sessionId, scope, _lines.value.filterNot { it.id == reply.id })
        _busy.value = true

        activeJob = coroutineScope.launch {
            val acc = StringBuilder()
            var done = false
            var failure: String? = null
            try {
                val request = BrainRequest(turns, purpose, approvedVision = vision?.target)
                if (vision?.preferences != null && vision.preferences != galleryPreferences(text)) {
                    failure = "共享偏好已变更，请重新确认"
                } else router.stream(request).collect { chunk ->
                    if (version != ticket) throw CancellationException()
                    when (chunk) {
                        is BrainChunk.Token -> {
                            acc.append(chunk.text)
                            if (streamMode) updateLine(reply.id) {
                                it.copy(text = ActionTagMask.maskForDisplay(acc.toString()), thinking = false)
                            }
                        }
                        is BrainChunk.Error -> failure = chunk.message
                        BrainChunk.Done -> done = true
                        is BrainChunk.MoodShift, is BrainChunk.Handoff -> Unit
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failure = "模型请求中断，未自动重试"
            } finally {
                synchronized(this@ScopedConversationEngine) {
                    if (version != ticket || sessionId != _activeSessionId.value) return@synchronized
                    if (!isActive) {
                        stop()
                        return@synchronized
                    }
                    try {
                        if (failure != null || !done || acc.isBlank()) {
                            updateLine(reply.id) {
                                it.copy(
                                    text = failure ?: "未收到完整回复，请检查连接",
                                    streaming = false, thinking = false, tags = it.tags + ("error" to "1")
                                )
                            }
                            sessions.saveLines(sessionId, scope, _lines.value)
                            return@synchronized
                        }
                        val rawFinal = acc.toString()
                        val outcome = onReplyFinished?.invoke(text, rawFinal)
                        val display = MoodTagParser.stripAll(
                            outcome?.cleanedText?.ifBlank { rawFinal } ?: rawFinal
                        ).second
                        val share = vision == null ||
                            (vision.preferences != null && vision.preferences == galleryPreferences(text))
                        if (share && vision != null) updateLine(user.id) {
                            it.copy(tags = mapOf("galleryShared" to "true"))
                        }
                        updateLine(reply.id) {
                            it.copy(text = display, streaming = false, thinking = false,
                                tags = if (share) emptyMap() else LOCAL)
                        }
                        outcome?.noticeLine?.let { line -> _lines.update { (it + line).takeLast(MAX_LINES) } }
                        sessions.saveLines(sessionId, scope, _lines.value)
                        if (share) memory.observe(text, display, "calm", scope = scope.name)
                        launch { titleGenerator.generateIfEligible(sessionId, text, display, localOnly = vision != null) }
                    } finally {
                        _busy.value = false
                    }
                }
            }
        }
        return true
    }

    @Synchronized
    fun stop() {
        version++
        activeJob?.cancel()
        activeJob = null
        if (!_busy.value) return
        _busy.value = false
        _lines.update { list ->
            list.mapNotNull { line ->
                when {
                    (line.thinking || line.streaming) && line.text.isBlank() -> null
                    line.streaming || line.thinking -> line.copy(streaming = false, thinking = false)
                    else -> line
                }
            }
        }
        sessions.saveLines(_activeSessionId.value, scope, _lines.value)
    }

    private fun buildPromptTurns(
        latestUser: String,
        extraContext: String,
        attachments: List<ImageAttachment>
    ): List<ChatTurn> {
        val sys = buildString {
            append(systemPrompt)
            val memCtx = memory.promptContext(scope.name, query = latestUser)
            if (memCtx.isNotBlank()) append("\n\n").append(memCtx)
            if (extraContext.isNotBlank()) append("\n\n").append(extraContext)
        }
        val history = _lines.value
            .filter {
                it.kind == ChatLineKind.TEXT &&
                    !it.streaming &&
                    !it.thinking &&
                    it.text.isNotBlank() &&
                    "localOnly" !in it.tags && "error" !in it.tags
            }
            .takeLast(8)
            .map { ChatTurn(it.role, it.text) }
        return listOf(ChatTurn(ChatRole.SYSTEM, sys)) + history + ChatTurn(ChatRole.USER, latestUser, images = attachments)
    }

    private fun updateLine(id: String, transform: (ChatLine) -> ChatLine) {
        _lines.update { list -> list.map { if (it.id == id) transform(it) else it } }
    }

    companion object {
        private const val MAX_LINES = 80
        private val LOCAL = mapOf("localOnly" to "true")
    }
}
