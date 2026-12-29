// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.brain

import io.sunaro.app.R
import io.sunaro.app.uiString
import io.sunaro.app.core.voice.VoiceDetailHeuristics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.async

/** Both streams inherit the same session job, redaction gateway and destination. Only
 * the spoken stream may emit mood, handoff, control, or speech events. */
internal suspend fun BrainRouter.homeVoiceReply(
    request: BrainRequest,
    online: Boolean,
    publish: (String) -> Unit,
    oral: suspend (BrainRequest) -> Boolean
) = coroutineScope {
    val expanded = online && VoiceDetailHeuristics.needsExpandedText(request.turns.last().content)
    fun instructed(instruction: String): BrainRequest {
        val system = request.turns.first()
        return request.copy(turns = listOf(system.copy(content = system.content + "\n" + instruction)) + request.turns.drop(1))
    }
    suspend fun writtenAttempt(): Boolean {
        val written = instructed("用用户的语言给出完整、详细、独立可读的 Markdown 答复。只输出正文，不执行操作，不生成控制指令。")
        val body = StringBuilder()
        var writtenProduced = false
        var failed = false
        var completed = false
        try {
            stream(written, onOfflineReply = { error("offline") }).collect { part ->
                when (part) {
                    is BrainChunk.Token -> {
                        body.append(part.text)
                        val visible = ActionTagMask.maskForDisplay(body.toString())
                        if (visible.isNotBlank()) {
                            writtenProduced = true
                            publish(visible)
                        }
                    }
                    is BrainChunk.Error -> failed = true
                    BrainChunk.Done -> completed = true
                    else -> Unit
                }
            }
            return writtenProduced && completed && !failed
        } catch (cancelled: CancellationException) {
            currentCoroutineContext().ensureActive()
        } catch (_: Exception) {
            // A provider error in the written track must not cancel speech.
        }
        return false
    }
    val concurrent = if (expanded) async(Dispatchers.IO) { writtenAttempt() } else null
    val spoken = oral(instructed("这是语音对话。用用户的语言直接、自然地口头回答，控制在一到三句话，用纯口语自然段落，不使用星号、标题、列表符号、Markdown、链接或代码。" +
        if (expanded) "抓住最重要的结论，细节另有文字展示。" else "简短但要答完整。"))
    if (!spoken) concurrent?.cancel()
    else if (concurrent != null && !concurrent.await()) {
        currentCoroutineContext().ensureActive()
        // Start over with a fresh body so a partial failed stream is replaced, never appended twice.
        if (!writtenAttempt()) {
            currentCoroutineContext().ensureActive()
            publish(uiString(R.string.ui_voice_detail_unavailable))
        }
    }
}
