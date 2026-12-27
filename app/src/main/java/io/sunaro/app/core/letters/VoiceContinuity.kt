// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import io.sunaro.app.core.connectors.NimConnectorCommands
import io.sunaro.app.core.mail.CaptureCommand
import io.sunaro.app.core.mail.HomeMailRequest
import io.sunaro.app.core.mail.MeetingCommand
import io.sunaro.app.core.mail.NimRegistry

internal enum class TranscriptQuality { CLEAR, UNCLEAR }

internal data class VoiceCommandOutcome(
    val text: String,
    val corrected: Boolean,
    val quality: TranscriptQuality,
    val reason: String = ""
)

/**
 * Resolves simple mid-utterance self-corrections (target ordinal, item ordinal, time/slot,
 * or full restart) and fails closed on garbled, filler-only, truncated, or aborted speech so
 * unclear transcripts never execute actions.
 */
internal object VoiceContinuity {
    private val fillers = setOf("嗯", "呃", "啊", "哦", "唉", "那个", "就是", "喂", "嗯嗯", "啊啊", "诶", "唔")
    private val incompleteTail = Regex("""^(?:把第|给第|改到|改为|发给|存成|存为|提醒我|帮我|请你?)$""")
    private val correctionMarker = Regex("""(?:[，,。.\s]+)?(?:不对|不是|说错了|错了|算了|重说|重来)(?:[，,。.\s]+)?""")
    private val restartPrefix = Regex("""^(?:重说|重来)[，,。.\s]*""")
    private val mailCorrection = Regex("""^(?:是|改成|改为|换|换成)?(第[0-9一二三四五六七八九十两]{1,3}封)(?:邮件|信)?$""")
    private val mailOrdinalInBefore = Regex("""第[0-9一二三四五六七八九十两]{1,3}封""")
    private val itemCorrection = Regex("""^(?:是|改成|改为|换|换成)?(第[0-9一二三四五六七八九十两]{1,2}(?:项|条|件|个))$""")
    private val itemOrdinalInBefore = Regex("""第[0-9一二三四五六七八九十两]{1,2}(?:项|条|件|个)""")
    private val timePrefix = Regex("""^(?:改到|改为|换成|改成|换|是)""")
    private val timeExprInBefore = Regex(
        """(?:今天|明天|后天|下?周[一二三四五六日天]|[0-9]{1,2}月[0-9]{1,2}[日号])""" +
            """(?:上午|早上|中午|下午|晚上|傍晚)?""" +
            """(?:半个?小时|一刻钟|[0-9一二两三四五六七八九十]{1,3}(?:个?小时|分钟))?"""
    )

    private fun isStandaloneCommand(text: String): Boolean =
        CaptureCommand.parse(text) != null ||
            MeetingCommand.parse(text) != null ||
            HomeMailRequest.nim(text) != null ||
            NimRegistry.direct(text) != null ||
            NimConnectorCommands.isTaskQuery(text)

    private fun isClearBase(clean: String): Boolean {
        if (clean.isBlank() || clean.length > 600) return false
        if ('\uFFFD' in clean) return false
        if (clean.any { it.isISOControl() && it !in "\t\n\r" }) return false
        if (runCatching { clean.encodeToByteArray(throwOnInvalidSequence = true) }.isFailure) return false
        val core = clean.filter { it.isLetterOrDigit() }
        if (core.isEmpty()) return false
        if (core in fillers || incompleteTail.matches(core)) return false
        return true
    }

    fun assess(raw: String): VoiceCommandOutcome {
        val clean = raw.trim()
        if (!isClearBase(clean)) {
            return VoiceCommandOutcome(clean, corrected = false, TranscriptQuality.UNCLEAR, "转写不够清晰，未执行。请在文字中核对。")
        }
        val markers = correctionMarker.findAll(clean).toList()
        if (markers.isEmpty()) {
            return VoiceCommandOutcome(clean, corrected = false, TranscriptQuality.CLEAR)
        }
        val last = markers.last()
        val before = clean.substring(0, last.range.first).trim().trimEnd('，', ',', '。', '.')
        val afterRaw = clean.substring(last.range.last + 1).trim().trimEnd('。', '！', '!')
        val after = afterRaw.replace(restartPrefix, "").trim()

        if (after.isEmpty()) {
            return VoiceCommandOutcome(
                clean,
                corrected = false,
                TranscriptQuality.UNCLEAR,
                "刚才似乎中断或取消了指令，未执行。请在文字中核对。"
            )
        }
        if (!isClearBase(after)) {
            return VoiceCommandOutcome(
                clean,
                corrected = false,
                TranscriptQuality.UNCLEAR,
                "听到了纠正，但后续内容不够清晰，未执行。请在文字中核对。"
            )
        }

        // Case 1: Full restart or standalone command.
        if (restartPrefix.containsMatchIn(last.value) || restartPrefix.containsMatchIn(afterRaw) || isStandaloneCommand(after)) {
            return VoiceCommandOutcome(after, corrected = true, TranscriptQuality.CLEAR)
        }

        // Case 2: Mail ordinal self-correction (e.g. "把第一封邮件存成笔记，不对，第二封").
        mailCorrection.matchEntire(after)?.let { m ->
            val replacement = m.groupValues[1]
            val prev = mailOrdinalInBefore.findAll(before).lastOrNull()
            if (prev != null) {
                val updated = before.replaceRange(prev.range, replacement)
                return VoiceCommandOutcome(updated, corrected = true, TranscriptQuality.CLEAR)
            }
        }

        // Case 3: Item ordinal self-correction (e.g. "...给第一项找明天下午半小时，不对，第二项").
        itemCorrection.matchEntire(after)?.let { m ->
            val replacement = m.groupValues[1]
            val prev = itemOrdinalInBefore.findAll(before).lastOrNull()
            if (prev != null) {
                val updated = before.replaceRange(prev.range, replacement)
                return VoiceCommandOutcome(updated, corrected = true, TranscriptQuality.CLEAR)
            }
        }

        // Case 4: Time/slot self-correction (e.g. "给待办找今天下午一小时的空档，不对，明天下午半小时").
        val cleanTime = after.replace(timePrefix, "").trim()
        if (SlotParser.parseExplicit(cleanTime) != null) {
            val prev = timeExprInBefore.findAll(before).lastOrNull()
            if (prev != null) {
                val updated = before.replaceRange(prev.range, cleanTime)
                return VoiceCommandOutcome(updated, corrected = true, TranscriptQuality.CLEAR)
            }
        }

        // Case 5: Unresolved correction — fail closed.
        return VoiceCommandOutcome(
            clean,
            corrected = false,
            TranscriptQuality.UNCLEAR,
            "听到了纠正，但未能确定修改后的完整指令，未执行。请在文字中核对。"
        )
    }
}
