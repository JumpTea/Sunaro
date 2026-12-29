// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.brain

import io.sunaro.app.core.privacy.OutboundPrivacyGateway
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
    private val preferHomeApi: () -> Boolean = { false },
    private val useAccountVision: () -> Boolean = { false }
) {
    private val _mode = MutableStateFlow(resolveMode())
    val mode: StateFlow<BrainMode> = _mode.asStateFlow()

    internal fun hasCloudModel() = cloud.mode == BrainMode.CLOUD && cloud.isReady()

    internal fun usesAccountForChat() = account?.isReady() == true

    internal fun usesAccountForHome() = !preferHomeApi() && usesAccountForChat()

    internal suspend fun availableModels() = (cloud as? OpenAiSseProvider)?.availableModels().orEmpty()

    internal fun whaleReady() = if (usesAccountForHome()) account?.servesDeepSeek() == true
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
            val outbound = OutboundPrivacyGateway.redactRequest(request)
            val thinkStripper = ThinkBlockStripper()
            val moodParser = MoodTagParser()
            var finished = false

            (accountRoute ?: cloud).stream(outbound).collect { chunk ->
                if (finished && chunk !is BrainChunk.Error) return@collect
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
                        if (finished) return@collect
                        val thinkTail = thinkStripper.flush()
                        if (thinkTail.isNotEmpty()) {
                            val parsed = moodParser.feed(thinkTail)
                            parsed.mood?.let { emit(BrainChunk.MoodShift(it)) }
                            if (parsed.text.isNotEmpty()) emit(BrainChunk.Token(parsed.text))
                        }
                        val tail = moodParser.flush()
                        tail.mood?.let { emit(BrainChunk.MoodShift(it)) }
                        if (tail.text.isNotEmpty()) emit(BrainChunk.Token(tail.text))
                        finished = true
                        emit(BrainChunk.Done)
                    }
                }
            }
            if (!finished) {
                val thinkTail = thinkStripper.flush()
                if (thinkTail.isNotEmpty()) {
                    val parsed = moodParser.feed(thinkTail)
                    parsed.mood?.let { emit(BrainChunk.MoodShift(it)) }
                    if (parsed.text.isNotEmpty()) emit(BrainChunk.Token(parsed.text))
                }
                val tail = moodParser.flush()
                tail.mood?.let { emit(BrainChunk.MoodShift(it)) }
                if (tail.text.isNotEmpty()) emit(BrainChunk.Token(tail.text))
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
                    val keep = suffixPrefixLength(CLOSE_TAG)
                    if (buf.length > keep) buf.delete(0, buf.length - keep)
                    break
                }
            } else {
                val openIdx = buf.indexOf(OPEN_TAG, ignoreCase = true)
                if (openIdx >= 0) {
                    out.append(buf.substring(0, openIdx))
                    buf.delete(0, openIdx + OPEN_TAG.length)
                    inThink = true
                } else {
                    val keep = suffixPrefixLength(OPEN_TAG)
                    val safeEnd = buf.length - keep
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

    private fun suffixPrefixLength(tag: String): Int {
        val max = minOf(buf.length, tag.length - 1)
        for (len in max downTo 1) {
            if (tag.startsWith(buf.substring(buf.length - len), ignoreCase = true)) return len
        }
        return 0
    }

    fun flush(): String {
        if (inThink) {
            buf.clear()
            inThink = false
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
    private var leadingMoodSeen = false

    private sealed interface TagProbe {
        data object Partial : TagProbe
        data class MoodTag(val mood: Mood, val end: Int) : TagProbe
        data object Text : TagProbe
    }

    fun feed(token: String): ParsedChunk {
        buf.append(token)
        val out = StringBuilder()
        var latestMood: Mood? = null

        while (buf.isNotEmpty()) {
            val openIdx = buf.indexOf('<')
            if (openIdx < 0) {
                val chunk = buf.toString()
                if (!hasEmittedText && !leadingMoodSeen && chunk.all { it.isWhitespace() }) break
                buf.clear()
                appendVisible(out, chunk)
                break
            }

            if (openIdx > 0) {
                val prefix = buf.substring(0, openIdx)
                if (!hasEmittedText && prefix.all { it.isWhitespace() }) {
                    when (val probe = probeTag(openIdx)) {
                        TagProbe.Partial -> {
                            if (leadingMoodSeen) {
                                buf.delete(0, openIdx)
                                continue
                            }
                            break
                        }
                        is TagProbe.MoodTag -> {
                            buf.delete(0, openIdx)
                            continue
                        }
                        TagProbe.Text -> {
                            buf.delete(0, openIdx)
                            if (!leadingMoodSeen) appendVisible(out, prefix)
                            continue
                        }
                    }
                }
                buf.delete(0, openIdx)
                appendVisible(out, prefix)
                continue
            }

            when (val probe = probeTag(0)) {
                TagProbe.Partial -> break
                is TagProbe.MoodTag -> {
                    latestMood = probe.mood
                    buf.delete(0, probe.end)
                    if (!hasEmittedText) {
                        leadingMoodSeen = true
                        while (buf.isNotEmpty() && buf[0].isWhitespace()) buf.deleteCharAt(0)
                    }
                }
                TagProbe.Text -> {
                    out.append('<')
                    buf.deleteCharAt(0)
                    hasEmittedText = true
                }
            }
        }

        return ParsedChunk(mood = latestMood, text = out.toString())
    }

    private fun appendVisible(out: StringBuilder, text: String) {
        val value = if (!hasEmittedText && leadingMoodSeen) text.trimStart() else text
        if (value.isEmpty()) return
        out.append(value)
        if (value.any { !it.isWhitespace() }) hasEmittedText = true
    }

    private fun probeTag(start: Int): TagProbe {
        val closeIdx = buf.indexOf('>', start)
        if (closeIdx >= 0) {
            val end = closeIdx + 1
            val tag = buf.substring(start, end)
            val mood = MOOD_TAG_REGEX.matchEntire(tag)?.groupValues?.getOrNull(1)?.let { Mood.fromKey(it) }
            return if (mood != null) TagProbe.MoodTag(mood, end) else TagProbe.Text
        }
        val partial = buf.substring(start)
        if (MOOD_OPEN.startsWith(partial, ignoreCase = true)) return TagProbe.Partial
        if (!partial.startsWith(MOOD_OPEN, ignoreCase = true)) return TagProbe.Text
        var phase = 0
        for (index in MOOD_OPEN.length until partial.length) {
            val c = partial[index]
            when (phase) {
                0 -> when {
                    c.isWhitespace() -> Unit
                    isTagLetter(c) -> phase = 1
                    else -> return TagProbe.Text
                }
                1 -> when {
                    isTagLetter(c) -> Unit
                    c.isWhitespace() -> phase = 2
                    else -> return TagProbe.Text
                }
                else -> if (!c.isWhitespace()) return TagProbe.Text
            }
        }
        return TagProbe.Partial
    }

    private fun isTagLetter(c: Char) = c in 'a'..'z' || c in 'A'..'Z' || c == '_'

    fun flush(): ParsedChunk {
        if (buf.isEmpty()) return ParsedChunk()
        val rest = buf.toString()
        buf.clear()
        return ParsedChunk(text = rest)
    }

    companion object {
        private const val MOOD_OPEN = "<mood:"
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
            "|<memory_story(?:\\s+[^>]*)?>[\\s\\S]*?</memory_story>",
        RegexOption.IGNORE_CASE
    )
    private val PARTIAL_OPEN_PREFIXES = listOf(
        "<world_action",
        "<note_draft",
        "<gallery_filter",
        "<memory_story"
    )

    fun maskForDisplay(text: String): String {
        var current = text
        while (true) {
            val next = maskOnce(current)
            if (next == current) return current
            current = next
        }
    }

    private fun maskOnce(text: String): String {
        val withoutCompleted = COMPLETED_ACTION_REGEX.replace(text, "")
        var from = 0
        while (true) {
            val lt = withoutCompleted.indexOf('<', from)
            if (lt < 0) break
            if (isPartialActionTag(withoutCompleted.substring(lt))) {
                return withoutCompleted.substring(0, lt).trimEnd()
            }
            from = lt + 1
        }
        return withoutCompleted.trimEnd()
    }

    private fun isPartialActionTag(tail: String): Boolean = PARTIAL_OPEN_PREFIXES.any { prefix ->
        if (prefix.startsWith(tail, ignoreCase = true)) return@any true
        if (!tail.startsWith(prefix, ignoreCase = true)) return@any false
        val next = tail.getOrNull(prefix.length) ?: return@any true
        next == '>' || next.isWhitespace()
    }
}
