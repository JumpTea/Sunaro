// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.brain

import io.sunaro.app.core.agent.HandoffClassifier
import io.sunaro.app.R
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.util.Locale

/**
 * Offline responses. Only the independent local dispatcher can report a completed action.
 */
class MimicBrain(private val label: (Int) -> String = { "" }) : BrainProvider {

    override val mode: BrainMode = BrainMode.MIMIC

    override fun isReady(): Boolean = true

    override fun stream(request: BrainRequest): Flow<BrainChunk> = flow {
        when (request.purpose) {
            BrainPurpose.RULE_SYNTHESIS, BrainPurpose.DIGEST, BrainPurpose.MEMORY_DREAM,
            BrainPurpose.GALLERY_INDEX, BrainPurpose.NOTEBOOK_ASSIST -> {
                // No generated rule, memory, caption or note text when the configured provider is absent.
                emit(BrainChunk.Error(label(R.string.local_requires_model)))
                return@flow
            }
            BrainPurpose.SESSION_TITLE -> {
                val userLine = request.turns.lastOrNull { it.role == ChatRole.USER }?.content.orEmpty()
                val firstLine = userLine.lineSequence()
                    .map { cleanTitleLine(it) }
                    .firstOrNull { it.isNotBlank() }
                    .orEmpty()
                val title = takeSafely(firstLine, 14).trim().ifBlank { "新的对话" }
                emit(BrainChunk.Token(title))
                emit(BrainChunk.Done)
                return@flow
            }
            BrainPurpose.WORLD_CONTROL -> {
                val text = request.turns.lastOrNull { it.role == ChatRole.USER }?.content.orEmpty()
                emit(BrainChunk.Token(candidate(text) ?: label(R.string.local_world)))
                emit(BrainChunk.Done)
                return@flow
            }
            BrainPurpose.GALLERY_AGENT -> {
                emit(BrainChunk.Token(label(R.string.local_gallery)))
                emit(BrainChunk.Done)
                return@flow
            }
            BrainPurpose.LIVE_VISION -> {
                emit(BrainChunk.Error("请先连接视觉模型"))
                return@flow
            }
            BrainPurpose.CHAT -> Unit
        }

        val userText = request.turns.lastOrNull { it.role == ChatRole.USER }?.content.orEmpty()
        val handoff = HandoffClassifier.classify(userText)
        if (handoff != null) {
            emit(BrainChunk.Handoff(handoff))
        }

        val mood = inferMood(userText, handoff != null)
        emit(BrainChunk.MoodShift(mood))

        val greeting = OfflineGreeting.message(userText)
        val reply = if (greeting != null) {
            label(greeting).ifEmpty { "我是%1\$s，现在用的是「%2\$s」形态。" }
                .replace("%1\$s", CompanionName.TOKEN).replace("%2\$s", request.avatar.displayName)
        } else composeReply(userText, mood, handoff != null)
        emit(BrainChunk.Token(reply))
        emit(BrainChunk.Done)
    }

    private fun inferMood(input: String, isHandoff: Boolean): Mood {
        val lower = input.lowercase(Locale.ROOT)
        return when {
            isHandoff -> Mood.FOCUSED
            lower.anyContains("not happy", "exhausted", "sad", "anxious", "不开心", "不高兴", "伤心", "紧张", "疲惫", "累", "烦", "难过", "孤单", "焦虑", "压力", "烫", "没电") -> Mood.CONCERNED
            lower.anyContains("happy", "excited", "haha", "哈哈", "开心", "好玩", "猜", "惊喜", "换个颜色") -> Mood.PLAYFUL
            lower.anyContains("thanks", "thank you", "晚安", "谢谢", "喜欢", "陪我", "暖") -> Mood.WARM
            lower.anyContains("focus", "专注", "工作", "计划", "步骤") -> Mood.FOCUSED
            lower.anyContains("why ", "how ", "为什么", "怎么", "是什么", "看看", "汇总", "状态") -> Mood.CURIOUS
            else -> Mood.CALM
        }
    }

    /** Only return a proposal for an exact request. Never invent a completion or parse quoted prose. */
    private fun candidate(input: String): String? {
        val command = input.trim().trimEnd('。', '!', '！').removePrefix("请").trim().removePrefix("帮我").trim()
        val spec = when (command) {
            "开启护眼柔光", "开启护眼", "打开护眼" ->
                """{"kind":"comfort","verb":"on","warmth":0.36,"dim":0.22}"""
            "关闭护眼", "关闭护眼模式" -> """{"kind":"comfort","verb":"off"}"""
            "打开勿扰", "开启勿扰", "开启勿扰模式" -> """{"kind":"dnd","verb":"on"}"""
            "关闭勿扰", "关闭勿扰模式" -> """{"kind":"dnd","verb":"off"}"""
            else -> return null
        }
        return label(R.string.local_proposal) + "\n<world_action>$spec</world_action>"
    }

    private fun composeReply(input: String, mood: Mood, isHandoff: Boolean): String {
        candidate(input)?.let { return it }
        val plain = input.trim().trimEnd('。', '？', '?', '！', '!')
        return label(when {
            isHandoff -> R.string.local_handoff
            plain.anyContains("护眼", "调暗", "屏幕亮度", "勿扰") ->
                if (plain.anyContains("别", "不", "取消")) R.string.local_controls_safe else R.string.local_controls
            plain.anyContains("通知", "消息摘要", "未接来电") -> R.string.local_info
            plain.anyContains("要去机场", "去赶飞机", "要出差", "要出发", "去火车站") &&
                !plain.anyContains("不", "取消") -> R.string.local_trip
            plain.anyContains("去面试", "要面试") && !plain.anyContains("不", "取消") -> R.string.local_interview
            mood == Mood.CONCERNED -> R.string.local_kind
            mood == Mood.FOCUSED -> R.string.local_focus
            else -> R.string.local_offline
        })
    }

    private fun cleanTitleLine(raw: String): String {
        val out = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            when {
                c.isHighSurrogate() -> {
                    if (i + 1 < raw.length && raw[i + 1].isLowSurrogate()) {
                        out.append(c).append(raw[i + 1])
                        i += 2
                    } else {
                        i++
                    }
                }
                c.isLowSurrogate() -> i++
                c.isISOControl() -> {
                    out.append(' ')
                    i++
                }
                else -> {
                    out.append(c)
                    i++
                }
            }
        }
        return out.toString().trim()
    }

    private fun takeSafely(text: String, maxChars: Int): String {
        val out = StringBuilder(minOf(text.length, maxChars))
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()) {
                if (out.length + 2 > maxChars) break
                out.append(c).append(text[i + 1])
                i += 2
            } else {
                if (out.length + 1 > maxChars) break
                out.append(c)
                i++
            }
        }
        return out.toString()
    }

    private fun String.anyContains(vararg words: String): Boolean = words.any { contains(it) }
}
