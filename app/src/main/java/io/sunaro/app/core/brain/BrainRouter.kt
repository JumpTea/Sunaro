// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.brain

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow

/**
 * Dual-mode cloud/mimic brain router:
 * - Uses [OpenAiSseProvider] when configured and surfaces explicit errors instead of silently masking failures.
 * - Strips `<think>...</think>` reasoning blocks and leading `<mood:key>` tags from cloud streams.
 */
class BrainRouter(
    private val cloud: BrainProvider,
    private val mimic: BrainProvider,
    private val account: BrainProvider? = null,
    private val useAccountVision: () -> Boolean = { false }
) {
    private val _mode = MutableStateFlow(resolveMode())
    val mode: StateFlow<BrainMode> = _mode.asStateFlow()

    internal fun hasCloudModel() = cloud.mode == BrainMode.CLOUD && cloud.isReady()

    internal fun usesAccountForChat() = account?.isReady() == true

    internal fun whaleReady() = if (usesAccountForChat()) account?.servesDeepSeek() == true
        else cloud.servesDeepSeek() && cloud.isReady()

    fun refreshMode() {
        _mode.value = resolveMode()
    }

    fun visionTarget(): VisionTarget? = if (useAccountVision()) {
        account?.takeIf { it.isReady() }?.visionTarget()?.takeIf { it.isAccount }
    } else cloud.visionTarget()?.takeUnless { it.isAccount }

    fun isVisionCloudReady(): Boolean = visionTarget() != null

    private fun resolveMode(): BrainMode = if (cloud.isReady()) BrainMode.CLOUD else BrainMode.MIMIC

    suspend fun testCloudConnection(forVision: Boolean = false): BrainTestResult {
        val sse = cloud as? OpenAiSseProvider
            ?: return BrainTestResult(ok = false, latencyMs = 0L, message = "当前云端通道不支持连接测试")
        return sse.testConnection(forVision = forVision)
    }

    fun stream(request: BrainRequest, onOfflineReply: () -> Unit = {}): Flow<BrainChunk> = flow {
        if ((request.isVision || request.approvedVision != null || request.turns.any { it.images.isNotEmpty() }) &&
            (!request.validVisionTurn() || request.approvedVision?.matches(visionTarget()) != true)
        ) {
            emit(BrainChunk.Error("画面或视觉模型已变更，请重新确认"))
            return@flow
        }
        val accountRoute = account?.takeIf {
            request.eligibleForAccount() && it.isReady()
        }
        if (request.wantsAccount && accountRoute == null) {
            emit(BrainChunk.Error("账号连接已变更，请重新发送"))
            return@flow
        }
        val currentMode = resolveMode()
        if (request.deepSeekOnly && (request.purpose != BrainPurpose.CHAT ||
                request.letterDestination.isNotBlank() || request.turns.any { it.images.isNotEmpty() } ||
                (accountRoute ?: cloud).servesDeepSeek().not() ||
                (accountRoute == null && currentMode != BrainMode.CLOUD))) {
            emit(BrainChunk.Error("请先登录 DeepSeek，或选择官方 DeepSeek 模型。"))
            return@flow
        }
        if (request.letterDestination.isNotEmpty() && accountRoute == null && currentMode != BrainMode.CLOUD) {
            emit(BrainChunk.Error("来信服务不可用"))
            return@flow
        }
        _mode.value = currentMode

        if (accountRoute != null || currentMode == BrainMode.CLOUD || request.isVision) {
            val thinkStripper = ThinkBlockStripper()
            val moodParser = MoodTagParser()

            (accountRoute ?: cloud).stream(request).collect { chunk ->
                when (chunk) {
                    is BrainChunk.Token -> {
                        val visible = thinkStripper.feed(chunk.text)
                        if (visible.isNotEmpty()) {
                            val parsed = moodParser.feed(visible)
                            parsed.mood?.let { emit(BrainChunk.MoodShift(it)) }
                            if (parsed.text.isNotEmpty()) emit(BrainChunk.Token(parsed.text))
                        }
                    }
                    is BrainChunk.MoodShift -> emit(chunk)
                    is BrainChunk.Handoff -> emit(chunk)
                    is BrainChunk.Error -> emit(chunk)
                    BrainChunk.Done -> {
                        val thinkTail = thinkStripper.flush()
                        if (thinkTail.isNotEmpty()) {
                            val parsed = moodParser.feed(thinkTail)
                            parsed.mood?.let { emit(BrainChunk.MoodShift(it)) }
                            if (parsed.text.isNotEmpty()) emit(BrainChunk.Token(parsed.text))
                        }
                        val tail = moodParser.flush()
                        tail.mood?.let { emit(BrainChunk.MoodShift(it)) }
                        if (tail.text.isNotEmpty()) emit(BrainChunk.Token(tail.text))
                        emit(BrainChunk.Done)
                    }
                }
            }
        } else {
            onOfflineReply()
            mimic.stream(request).collect { emit(it) }
        }
    }

    suspend fun complete(request: BrainRequest): Result<String> {
        val sb = StringBuilder()
        var err: String? = null
        var done = false
        stream(request).collect { chunk ->
            when (chunk) {
                is BrainChunk.Token -> sb.append(chunk.text)
                is BrainChunk.Error -> err = chunk.message
                BrainChunk.Done -> done = true
                is BrainChunk.MoodShift, is BrainChunk.Handoff -> Unit
            }
        }
        if (request.isVision && (!done || err != null || sb.isBlank())) {
            return Result.failure(IllegalStateException("视觉回复不完整"))
        }
        return if (err != null && (sb.isEmpty() || request.purpose == BrainPurpose.MEMORY_DREAM)) {
            Result.failure(IllegalStateException(err))
        } else {
            Result.success(sb.toString())
        }
    }
}

internal data class ParsedChunk(
    val mood: Mood? = null,
    val text: String = ""
)

/**
 * Streaming filter that strips `<think>...</think>` reasoning blocks across arbitrary token boundaries.
 */
internal class ThinkBlockStripper {
    private val buf = StringBuilder()
    private var inThink = false

    fun feed(token: String): String {
        buf.append(token)
        val out = StringBuilder()
        while (buf.isNotEmpty()) {
            if (inThink) {
                val closeIdx = buf.indexOf(CLOSE_TAG, ignoreCase = true)
                if (closeIdx >= 0) {
                    buf.delete(0, closeIdx + CLOSE_TAG.length)
                    inThink = false
                } else {
                    if (buf.length > CLOSE_TAG.length) {
                        buf.delete(0, buf.length - CLOSE_TAG.length)
                    }
                    break
                }
            } else {
                val openIdx = buf.indexOf(OPEN_TAG, ignoreCase = true)
                if (openIdx >= 0) {
                    out.append(buf.substring(0, openIdx))
                    buf.delete(0, openIdx + OPEN_TAG.length)
                    inThink = true
                } else {
                    val safeEnd = (buf.length - (OPEN_TAG.length - 1)).coerceAtLeast(0)
                    if (safeEnd > 0) {
                        out.append(buf.substring(0, safeEnd))
                        buf.delete(0, safeEnd)
                    }
                    break
                }
            }
        }
        return out.toString()
    }

    fun flush(): String {
        if (inThink) {
            buf.clear()
            return ""
        }
        val rest = buf.toString()
        buf.clear()
        return rest
    }

    companion object {
        private const val OPEN_TAG = "<think>"
        private const val CLOSE_TAG = "</think>"
    }
}

/**
 * Full-stream scanner that strips `<mood:xxx>` tags anywhere in a stream (leading, middle, or trailing)
 * across arbitrary token boundaries, while passing through unrelated `<...>` sequences untouched.
 */
internal class MoodTagParser {
    private val buf = StringBuilder()
    private var hasEmittedText = false

    fun feed(token: String): ParsedChunk {
        buf.append(token)
        val out = StringBuilder()
        var latestMood: Mood? = null

        while (buf.isNotEmpty()) {
            val openIdx = buf.indexOf('<')
            if (openIdx < 0) {
                val chunk = buf.toString()
                buf.clear()
                if (chunk.isNotEmpty()) {
                    out.append(chunk)
                    if (chunk.any { !it.isWhitespace() }) hasEmittedText = true
                }
                break
            }

            if (openIdx > 0) {
                val prefix = buf.substring(0, openIdx)
                buf.delete(0, openIdx)
                if (!hasEmittedText && prefix.isBlank()) {
                    // Hold leading whitespace until we know if a leading <mood:...> follows
                    if (buf.length == 1) break
                } else {
                    out.append(prefix)
                    if (prefix.any { !it.isWhitespace() }) hasEmittedText = true
                }
            }

            // Now buf[0] == '<'
            val closeIdx = buf.indexOf('>')
            if (closeIdx < 0) {
                // Check if what we have so far could still be "<mood:..."
                val partial = buf.toString()
                val couldBeMood = partial.length <= MAX_TAG_LEN &&
                    ("<mood:".startsWith(partial, ignoreCase = true) ||
                        partial.startsWith("<mood:", ignoreCase = true))
                if (couldBeMood) {
                    break
                } else {
                    out.append(buf[0])
                    buf.deleteCharAt(0)
                    hasEmittedText = true
                    continue
                }
            }

            val tag = buf.substring(0, closeIdx + 1)
            val match = MOOD_TAG_REGEX.matchEntire(tag)
            val mood = match?.groupValues?.getOrNull(1)?.let { Mood.fromKey(it) }
            if (mood != null) {
                latestMood = mood
                buf.delete(0, closeIdx + 1)
                if (!hasEmittedText) {
                    while (buf.isNotEmpty() && (buf[0] == ' ' || buf[0] == '\n' || buf[0] == '\r')) {
                        buf.deleteCharAt(0)
                    }
                }
            } else {
                out.append(tag)
                buf.delete(0, closeIdx + 1)
                hasEmittedText = true
            }
        }

        return ParsedChunk(mood = latestMood, text = out.toString())
    }

    fun flush(): ParsedChunk {
        if (buf.isEmpty()) return ParsedChunk()
        val rest = buf.toString()
        buf.clear()
        return ParsedChunk(text = rest)
    }

    companion object {
        private const val MAX_TAG_LEN = 28
        private val MOOD_TAG_REGEX = Regex("^<mood:\\s*([a-zA-Z_]+)\\s*>$", RegexOption.IGNORE_CASE)
        private val MOOD_TAG_GLOBAL = Regex("<mood:\\s*([a-zA-Z_]+)\\s*>", RegexOption.IGNORE_CASE)

        fun stripAll(text: String): Pair<Mood?, String> {
            var lastMood: Mood? = null
            val cleaned = MOOD_TAG_GLOBAL.replace(text) { match ->
                val candidate = Mood.fromKey(match.groupValues[1])
                if (candidate != null) {
                    lastMood = candidate
                    ""
                } else {
                    match.value
                }
            }.trim()
            return lastMood to cleaned
        }
    }
}

internal object ActionTagMask {
    private val COMPLETED_ACTION_REGEX = Regex(
        "<world_action>[\\s\\S]*?</world_action>" +
            "|<note_draft>[\\s\\S]*?</note_draft>" +
            "|<gallery_filter>[\\s\\S]*?</gallery_filter>" +
            "|<memory_story(?:\\s+[^>]*)?>[\\s\\S]*?</memory_story>"
    )
    private val PARTIAL_OPEN_PREFIXES = listOf(
        "<world_action",
        "<note_draft",
        "<gallery_filter",
        "<memory_story"
    )

    fun maskForDisplay(text: String): String {
        val withoutCompleted = COMPLETED_ACTION_REGEX.replace(text, "")
        val lastLt = withoutCompleted.lastIndexOf('<')
        if (lastLt >= 0) {
            val tail = withoutCompleted.substring(lastLt)
            val isPartialAction = PARTIAL_OPEN_PREFIXES.any { prefix ->
                prefix.startsWith(tail, ignoreCase = true) || tail.startsWith(prefix, ignoreCase = true)
            }
            if (isPartialAction) {
                return withoutCompleted.substring(0, lastLt).trimEnd()
            }
        }
        return withoutCompleted.trimEnd()
    }
}
