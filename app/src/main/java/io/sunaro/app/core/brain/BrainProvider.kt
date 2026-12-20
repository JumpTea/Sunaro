// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.brain

import kotlinx.coroutines.flow.Flow

interface BrainProvider {
    val mode: BrainMode
    fun isReady(): Boolean
    fun servesDeepSeek(): Boolean = false
    fun visionTarget(): VisionTarget? = null
    fun stream(request: BrainRequest): Flow<BrainChunk>
}

suspend fun BrainProvider.complete(request: BrainRequest): Result<String> {
    val sb = StringBuilder()
    var errorMsg: String? = null
    stream(request).collect { chunk ->
        when (chunk) {
            is BrainChunk.Token -> sb.append(chunk.text)
            is BrainChunk.Error -> errorMsg = chunk.message
            is BrainChunk.MoodShift, is BrainChunk.Handoff, BrainChunk.Done -> Unit
        }
    }
    return if (errorMsg != null && sb.isEmpty()) {
        Result.failure(IllegalStateException(errorMsg))
    } else {
        Result.success(sb.toString())
    }
}
