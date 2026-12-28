// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.brain

import io.sunaro.app.core.letters.NimErrand
import io.sunaro.app.core.letters.TaskKind
import io.sunaro.app.core.mail.*
import io.sunaro.app.core.privacy.OutboundPrivacyGateway
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withTimeoutOrNull

/** Only a closed set of non-sending proposals can cross from the model to the UI. */
internal enum class AgentTool {
    CHAT, WRITE, AUTHOR, CONTENT, SUBJECT, RECENT, TODAY, YESTERDAY, WEEK, READ, REPLY, RESTORE, AGENDA, CALENDAR,
    PHOTO, DEVICES, SEARCH, DAY, DOCUMENT, REMINDER, CHECKLIST, BRIEF, CONTROL, CODE, TERMINAL, DEVOPS
}

internal data class AgentIntent(val tool: AgentTool, val argument: String = "", val question: String = "") {
    fun plan(count: Int, selected: Int): NimPlan? = when (tool) {
        AgentTool.WRITE -> NimPlan.Mail(HomeMailRequest.newLetter())
        AgentTool.RECENT -> NimPlan.Mail(HomeMailRequest.inbox())
        AgentTool.TODAY -> NimPlan.Mail(HomeMailRequest.inbox(MailPeriod.TODAY))
        AgentTool.YESTERDAY -> NimPlan.Mail(HomeMailRequest.inbox(MailPeriod.YESTERDAY))
        AgentTool.WEEK -> NimPlan.Mail(HomeMailRequest.inbox(MailPeriod.WEEK))
        AgentTool.RESTORE -> NimPlan.Restore
        AgentTool.READ, AgentTool.REPLY -> {
            val index = if (argument.isEmpty()) selected else (argument.toIntOrNull() ?: 0) - 1
            if (index !in 0 until count) NimPlan.Clarify
            else NimPlan.Read(MailFollow(index, tool == AgentTool.REPLY, ""), null)
        }
        AgentTool.AGENDA -> NimPlan.Agenda
        AgentTool.DAY -> NimPlan.Brief
        AgentTool.DOCUMENT -> NimPlan.Document
        AgentTool.PHOTO -> NimPlan.Photo
        AgentTool.DEVICES -> NimPlan.Devices
        AgentTool.SEARCH -> NimPlan.Search(argument)
        AgentTool.CALENDAR -> NimInput(argument, null, -1, 0, false).window?.let { NimPlan.Read(null, it) }
        else -> null
    }

    fun errand(text: String): NimErrand? {
        val kind = when (tool) {
            AgentTool.CHECKLIST -> TaskKind.CHECKLIST
            AgentTool.REMINDER -> TaskKind.REMINDER
            else -> return null
        }
        return NimErrand.from(text, System.currentTimeMillis())?.takeIf { it.kind == kind }
            ?: NimErrand(kind, text)
    }

    companion object {
        private val localOnly = Regex("仅留在本地|不要上传|别发给模型|仅限本机")
        private val privateValue = Regex("""[@＠]|授权码|验证码|口令|密码|支付码|付款码|取款码|(?:\p{Nd}[ -]?){13,19}""")
        fun privateTurn(text: String) = MailIntake.blocked(text) != null || privateValue.containsMatchIn(text) ||
            localOnly.containsMatchIn(text) || CaptureCommand.parse(text) != null || !OutboundPrivacyGateway.isSafe(text)

        /** A redacted classification request is never permission to send the original as chat. */
        fun chatFallback(input: String, safe: String?, request: HomeMailRequest?): AgentIntent? =
            if (request == null && safe != null && safe == input.trim() && shareable(safe)) AgentIntent(AgentTool.CHAT)
            else null

        // Only permission flags and local selection numbers. No mailbox data or device inventory.
        fun prompt(context: String, home: Boolean) = buildString {
            append("按本轮意图选一项，仅回代号和所需参数。闲聊、咨询、否定或不确定选CHAT。")
            append("新邮件WRITE（可另起一行自然询问收件邮箱）；查信RECENT/TODAY/YESTERDAY/WEEK；")
            append("读信READ、回信REPLY后空格加列表序号；草稿RESTORE；待办AGENDA；")
            append("CALENDAR 后接如明天下午有哪些空档？或今天三点有空吗？；PHOTO选图；DEVICES家居列表；")
            append("SEARCH 加本地搜索原词；REMINDER提醒；CHECKLIST清单。")
            if (home) append("BRIEF消息摘要；CONTROL控制设备；需电脑协助CODE/TERMINAL/DEVOPS。")
            if (!home) append("DAY 汇总今天的日历忙闲、待办和来信；DOCUMENT 让用户从本机选择一个文件预览。")
            if (!home && context.contains("正在写信")) append("代拟或改写AUTHOR；提供正文CONTENT或主题SUBJECT。")
            if (!home) append("普通聊天若适合回应用户情绪，可在CHAT后空格加一个表情（👍、❤️、😄、🎉、🤔），默认不加。")
            append(context)
        }

        private val singleToken = Regex("""[A-Za-z]+[.。]?""")
        private val ordinal = Regex("""[1-9][0-9]?|100""")

        fun parse(output: String, input: String, home: Boolean): AgentIntent? {
            if (output.length !in 1..160 || output.any { it.isISOControl() && it !in "\r\n" }) return null
            val original = output.trim()
            if ('\uFFFD' in original || MailIntake.blocked(original) != null) return null
            // Only a complete, argument-free token may be decorated. Never repair arguments or extra lines.
            val token = if (original.startsWith("```")) original.removeSurrounding("```").trim(' ', '\r', '\n')
                else original.removeSurrounding("`")
            val raw = if (singleToken.matches(token)) token.trimEnd('.', '。').uppercase() else original
            val line = raw.substringBefore('\n').trim()
            val tool = AgentTool.entries.singleOrNull { it.name == line.substringBefore(' ') } ?: return null
            if (home && tool in setOf(AgentTool.DAY, AgentTool.DOCUMENT, AgentTool.AUTHOR, AgentTool.CONTENT, AgentTool.SUBJECT)) return null
            if (!home && tool in setOf(AgentTool.BRIEF, AgentTool.CONTROL,
                    AgentTool.CODE, AgentTool.TERMINAL, AgentTool.DEVOPS)) return null
            val arg = line.substringAfter(' ', "").trim()
            val question = raw.substringAfter('\n', "").trim()
            if (arg.any { it.isISOControl() } || question.any { it.isISOControl() }) return null
            if (question.isNotEmpty() && (tool != AgentTool.WRITE || question.length > 70 ||
                    question.last() !in "？?" || !Regex("邮箱|地址|发给谁").containsMatchIn(question) ||
                    Regex("""[@:/\n<>]|密码|授权|验证码|已发|确认|发送成功|https?|[A-Za-z]{5}""").containsMatchIn(question))) return null
            when (tool) {
                AgentTool.CHAT -> if (arg.isNotEmpty() && (home || arg !in setOf("👍", "❤️", "😄", "🎉", "🤔"))) return null
                AgentTool.READ, AgentTool.REPLY -> if (arg.isNotEmpty() && !ordinal.matches(arg)) return null
                AgentTool.CALENDAR -> if (arg.length !in 2..48 || NimInput(arg, null, -1, 0, false).window == null) return null
                AgentTool.SEARCH -> if (arg.length !in 1..80 || arg !in input) return null
                else -> if (arg.isNotEmpty()) return null
            }
            return AgentIntent(tool, arg, question)
        }

        private val address = Regex("""[a-zA-Z0-9._+'-]{1,64}@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,63}""")
        fun addressIn(text: String): String? {
            if (text.count { it == '@' } != 1) return null
            val match = address.find(text) ?: return null
            val left = text.getOrNull(match.range.first - 1)
            val right = text.getOrNull(match.range.last + 1)
            if (left != null && left.code < 128 && !left.isWhitespace() && left !in ":,<(" ||
                right != null && right.code < 128 && !right.isWhitespace() && right !in ",>)!?") return null
            return match.value.takeIf(MailDraft::validAddress)
        }

        /** Redact an address before inference. Only the local input may populate a draft. */
        fun modelText(input: String, request: HomeMailRequest?): String? {
            val text = input.trim()
            if (request?.invalid == true || !request?.filter.isNullOrEmpty() ||
                !request?.compose?.body.isNullOrEmpty() || !request?.person.isNullOrEmpty() ||
                !request?.replyText.isNullOrEmpty() || text.startsWith("本地搜索") ||
                text.startsWith("本机搜索") || localOnly.containsMatchIn(text)) return null
            val email = addressIn(text)
            val safe = if (email != null && text != email) text.replace(email, "［邮箱地址］") else text
            return safe.takeIf(::shareable)
        }

        fun shareable(text: String) = text.length in 1..600 && !privateTurn(text) &&
            !Regex("""授权码|验证码|口令|密码|[0-9]{7,}|(?i)https?://""").containsMatchIn(text)
    }
}

/** Bind classification to the very same provider as chat. Ignore partial and errored streams. */
internal suspend fun BrainRouter.inferIntent(
    text: String, context: String, destination: String = "", account: Boolean = usesAccountForChat(),
    deepSeekOnly: Boolean = false, recent: List<ChatTurn> = emptyList()
): AgentIntent? {
    if (!AgentIntent.shareable(text) || !account && !hasCloudModel()) return null
    val home = destination.isEmpty()
    val turns = listOf(ChatTurn(ChatRole.SYSTEM, AgentIntent.prompt(context, home))) +
        recent.takeLast(4) + ChatTurn(ChatRole.USER, text)
    val request = BrainRequest(turns, homeText = account, letterDestination = destination, deepSeekOnly = deepSeekOnly)
    return try {
        withTimeoutOrNull(9000) {
            val raw = StringBuilder()
            var done = false
            stream(request).collect {
                when (it) {
                    is BrainChunk.Token -> { raw.append(it.text); check(raw.length <= 256) }
                    is BrainChunk.Error -> error("intent")
                    BrainChunk.Done -> done = true
                    else -> Unit
                }
            }
            if (done) AgentIntent.parse(raw.toString(), text, home) else null
        }
    } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
}
