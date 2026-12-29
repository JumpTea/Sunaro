// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.brain

import io.sunaro.app.core.voice.VoiceDetailHeuristics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** Both streams inherit the same session job, redaction gateway and destination. Only
 * the spoken stream may emit mood, handoff, control, or speech events. */
internal suspend fun BrainRouter.homeVoiceReply(
    request: BrainRequest,
    online: Boolean,
    publish: (String) -> Unit,
    oral: suspend (BrainRequest) -> Unit
) = coroutineScope {
    val expanded = online && VoiceDetailHeuristics.needsExpandedText(request.turns.last().content)
    fun instructed(instruction: String): BrainRequest {
        val system = request.turns.first()
        return request.copy(turns = listOf(system.copy(content = system.content + "\n" + instruction)) + request.turns.drop(1))
    }
    if (expanded) launch(Dispatchers.IO) {
        val written = instructed("用用户的语言给出完整、详细、独立可读的 Markdown 答复。只输出正文，不执行操作，不生成控制指令。")
        val body = StringBuilder()
        try {
            stream(written, onOfflineReply = { error("offline") }).collect { part ->
                if (part is BrainChunk.Token) {
                    body.append(part.text)
                    publish(ActionTagMask.maskForDisplay(body.toString()))
                }
            }
        } catch (cancelled: CancellationException) {
            currentCoroutineContext().ensureActive()
        } catch (_: Exception) {
            // Optional detail cannot turn a successful spoken answer into an error.
        }
    }
    oral(instructed("这是语音对话。用用户的语言直接、自然地口头回答，控制在一到三句话，不朗读 Markdown、链接或代码。" +
        if (expanded) "抓住最重要的结论，细节另有文字展示。" else "简短但要答完整。"))
}
