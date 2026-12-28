// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import io.sunaro.app.core.connectors.NimConnectorCommands
import io.sunaro.app.core.mail.CaptureCommand
import io.sunaro.app.core.mail.HomeMailRequest
import io.sunaro.app.core.mail.MeetingCommand
import io.sunaro.app.core.mail.NimConnectors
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
    private val fillers = Regex("""(?:[嗯呃啊哦唉喂诶唔额]|那个|就是)++""")
    private val incompleteTail = Regex(
        """(?:第[0-9一二三四五六七八九十两]{0,3}|[把给将]第[0-9一二三四五六七八九十两]{1,3}(?:封(?:邮件|信)?|项)|""" +
            """封(?:电子)?(?:邮件|信)?(?:里|中)?的?(?:整理|提取|列出|保存|转|存)|""" +
            """改到|改为|改成|换成|发给|存成|存为|整理成|提醒我|帮我|^(?:把|给|将|请你?))$"""
    )
    // "不对，重说" is one explicit restart. Two ordinary markers require speech in between.
    private const val CORRECTION = "(?:不对|不是|说错了|错了|算了)"
    private val correctionMarker = Regex("""(?:$CORRECTION[，,。.\s]*)?(重说|重来)|$CORRECTION""")
    private val mailTarget = Regex("""^.*?封(?:电子)?(?:邮件|信)?""")
    private val mailCorrection = Regex("""^(?:是|改成|改为|换|换成)?(第[0-9一二三四五六七八九十两]{1,3}封)(?:邮件|信)?$""")
    private val mailOrdinalInBefore = Regex("""第[0-9一二三四五六七八九十两]{1,3}封""")
    private val itemCorrection = Regex("""^(?:是|改成|改为|换|换成)?(第[0-9一二三四五六七八九十两]{1,2}(?:项|条|件|个))$""")
    private val itemOrdinalInBefore = Regex("""第[0-9一二三四五六七八九十两]{1,2}(?:项|条|件|个)""")
    private val timePrefix = Regex("""^(?:改到|改为|换成|改成|换|是)""")
    private const val DAY = """(?:今天|明天|后天|(?:[下这本]个?)?(?:周|星期|礼拜)[一二三四五六日天]|[0-9]{1,2}月[0-9]{1,2}[日号])"""
    private const val PART = """(?:上午|早上|清晨|中午|下午|晚上|傍晚)"""
    private const val DURATION = """(?:半个?小时|一刻钟|[一1]个半小时|1\.5小时|[0-9一二两三四五六七八九十]{1,3}(?:个?小时|分钟))"""
    private val timeExpression = Regex("""(?=$DAY|$PART|$DURATION)($DAY)?($PART)?($DURATION)?""")

    private fun isStandaloneCommand(text: String, restart: Boolean): Boolean {
        CaptureCommand.parse(text)?.let { return !it.unclear }
        MeetingCommand.parse(text)?.let { return !it.unclear }
        HomeMailRequest.nim(text)?.let { return !it.invalid && !it.invalidDraft }
        // A restart may introduce free speech, but cannot override a parser's ambiguity flag.
        return restart || NimRegistry.direct(text) != null || NimConnectorCommands.isTaskQuery(text)
    }

    private fun isClearBase(clean: String): Boolean {
        if (clean.isBlank() || clean.length > 600) return false
        if ('\uFFFD' in clean) return false
        if (clean.any { it.isISOControl() && it !in "\t\n\r" }) return false
        if (runCatching { clean.encodeToByteArray(throwOnInvalidSequence = true) }.isFailure) return false
        val core = clean.filter { it.isLetterOrDigit() }
        if (core.isEmpty()) return false
        if (fillers.matches(core) || incompleteTail.containsMatchIn(core)) return false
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
        fun unclear() = VoiceCommandOutcome(
            clean, corrected = false, TranscriptQuality.UNCLEAR,
            "听到了纠正，但未能确定修改后的完整指令，未执行。请在文字中核对。"
        )

        var command = clean.substring(0, markers.first().range.first).trimBoundary()
        for ((index, marker) in markers.withIndex()) {
            val end = markers.getOrNull(index + 1)?.range?.first ?: clean.length
            val after = clean.substring(marker.range.last + 1, end).trimBoundary()
            if (!isClearBase(after)) return unclear()
            val restart = marker.groups[1] != null
            command = when {
                isStandaloneCommand(after, restart) -> after
                restart -> return unclear()
                // A chain can itself be an item selection, without a preceding action.
                command.isEmpty() && markers.size > 1 -> itemCorrection.matchEntire(after)?.validOrdinal()
                    ?: return unclear()
                !isClearBase(command) -> return unclear()
                else -> correct(command, after) ?: return unclear()
            }
        }
        return VoiceCommandOutcome(command, corrected = true, TranscriptQuality.CLEAR)
    }

    private fun String.trimBoundary() = trim { it.isWhitespace() || it in "，,。.！!" }

    private fun MatchResult.validOrdinal(): String? = groupValues[1].takeIf {
        NimConnectors.follow(it.dropLast(1) + "封") != null
    }

    // Apply each fragment to the already corrected command, never to discarded speech.
    private fun correct(before: String, after: String): String? {
        val mail = mailCorrection.matchEntire(after)
        val ordinal = mail ?: itemCorrection.matchEntire(after)
        if (ordinal != null) {
            val replacement = ordinal.validOrdinal() ?: return null
            val pattern = if (mail != null) mailOrdinalInBefore else itemOrdinalInBefore
            val previous = pattern.findAll(before).singleOrNull() ?: return null
            return before.replaceRange(previous.range, replacement)
        }

        val time = after.replace(timePrefix, "").trim()
        timeExpression.matchEntire(time)?.let { correction ->
            val previous = timeExpression.findAll(before).singleOrNull() ?: return null
            // A changed duration alone must not move tomorrow's appointment back to today.
            val merged = (1..3).joinToString("") { correction.groups[it]?.value ?: previous.groupValues[it] }
            if (SlotParser.parseExplicit(time) == null || SlotParser.parseExplicit(merged) == null) return null
            return before.replaceRange(previous.range, merged)
        }

        // Keep the selected message only when both actions are complete, single mail captures.
        val original = CaptureCommand.parse(before) ?: return null
        if (!original.fromMail || original.unclear || original.followUpSlot != null) return null
        val target = mailTarget.find(before)?.value ?: return null
        val updated = target + after
        val revised = CaptureCommand.parse(updated) ?: return null
        return updated.takeIf {
            revised.fromMail && !revised.unclear && revised.followUpSlot == null && revised.ordinal == original.ordinal
        }
    }
}
