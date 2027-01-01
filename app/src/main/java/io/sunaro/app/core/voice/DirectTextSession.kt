// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.voice

import io.sunaro.app.R
import io.sunaro.app.core.brain.ChatLine
import io.sunaro.app.core.brain.ChatRole
import io.sunaro.app.core.connectors.WorkspaceActionParser
import io.sunaro.app.core.connectors.providers.WorkspaceWriteAction
import io.sunaro.app.uiString
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** These exchanges belong only to the foreground composer, never a model prompt or persistent history. */
internal class DirectExchange(
    val id: String, val after: String?, val at: Long, val words: String, val answer: String? = null
) {
    fun answered(text: String) = DirectExchange(id, after, at, words, text)
}

internal fun List<DirectExchange>.inChat(lines: List<ChatLine>): List<ChatLine> {
    if (isEmpty()) return lines
    val after = groupBy { it.after }
    val tags = mapOf("localOnly" to "true", "tool" to "true")
    return buildList {
        fun replies(id: String?) {
            for (turn in after[id].orEmpty()) {
                add(ChatLine(turn.id, ChatRole.USER, turn.words, tags = tags, createdAt = turn.at))
                add(ChatLine("result-${turn.id}", ChatRole.ASSISTANT, turn.answer.orEmpty(),
                    thinking = turn.answer == null, tags = tags, createdAt = turn.at))
            }
        }
        replies(null)
        for (line in lines) {
            add(line)
            replies(line.id)
        }
    }
}

/** Single UI owner. Recheck the captured authority on IO at each handoff and on return to the UI. */
internal class DirectTextSession(
    private val scope: CoroutineScope,
    private val tools: LiveCallCapabilityRouter,
    private val surface: ToolSurface,
    private val unlocked: () -> Boolean,
    private val current: () -> Boolean
) {
    init { require(surface.modality == null) }

    private val cache = LiveCallSessionCache()
    private val turns = MutableStateFlow<List<DirectExchange>>(emptyList())
    val history = turns.asStateFlow()
    private var operation: Job? = null
    @Volatile private var closed = false
    @Volatile private var version = 0L
    val busy get() = operation != null

    fun handles(words: String): Boolean {
        if (words.isBlank() || words.trim() in setOf("整理邮件", "打开邮箱")) return false
        if (!tools.handlesDirectText(words)) return false
        // Calendar and task edits keep their existing review UI. Direct mail/message intents
        // and wording requests are consumed here, with no automatic editor or model fallback.
        return when (WorkspaceActionParser.parse(words)?.action) {
            null, is WorkspaceWriteAction.GoogleGmailDraft, is WorkspaceWriteAction.GoogleGmailSend,
            is WorkspaceWriteAction.FeishuMessage -> true
            else -> false
        }
    }

    fun submit(words: String, after: String? = null): Boolean {
        if (busy || closed || !unlocked() || !current() || !handles(words)) return false
        val turn = DirectExchange(UUID.randomUUID().toString(), after, System.currentTimeMillis(), words)
        val token = ++version
        fun valid() = !closed && version == token && current()
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                if (!valid() || !unlocked()) return@launch close()
                val card = tools.routeDirectText(words, cache, surface, turn.id, unlocked, ::valid)
                if (!valid() || !unlocked()) {
                    if (token == version) close()
                    return@launch
                }
                finish(turn, card.resultText)
            } catch (cancelled: CancellationException) {
                if (token == version) close()
                throw cancelled
            } catch (_: Exception) {
                if (valid() && unlocked()) finish(turn, uiString(R.string.tool_unknown))
                else if (token == version) close()
            } finally {
                if (token == version) operation = null
            }
        }
        if (job.isCancelled) return false
        turns.value = turns.value.takeLast(11) + turn
        operation = job
        job.start()
        return true
    }

    private fun finish(turn: DirectExchange, text: String) {
        turns.value = turns.value.dropLast(1) + turn.answered(text)
    }

    fun stop() {
        if (!busy) return
        invalidate()
        // The provider may already have received a write. Never automatically repeat it.
        turns.value.lastOrNull()?.let { finish(it, uiString(R.string.tool_unknown)) }
    }

    fun close() {
        closed = true
        invalidate()
        turns.value = emptyList()
    }

    private fun invalidate() {
        version++
        cache.clear()
        operation?.cancel()
        operation = null
    }
}
