// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

import io.sunaro.app.R
import io.sunaro.app.uiString
import io.sunaro.app.core.letters.DayBriefRanker
import io.sunaro.app.core.letters.NimAgenda
import io.sunaro.app.core.letters.Mailbox
import io.sunaro.app.core.letters.isDirectRequest
import java.time.LocalDate
import java.time.ZoneId

/** Only direct user input reaches this registry. Tools return plans, never dispatch side effects. */
internal sealed interface NimPlan {
    class Mail(val request: HomeMailRequest) : NimPlan
    class Read(val follow: MailFollow?, val window: CalendarWindow?) : NimPlan
    class Edit(val field: String, val value: String) : NimPlan
    class Search(val query: String) : NimPlan
    data object Brief : NimPlan
    data object ConnectMail : NimPlan
    data object Document : NimPlan
    data object Capture : NimPlan
    data object Meeting : NimPlan
    class External(val action: PhoneAction) : NimPlan
    data object Agenda : NimPlan
    data object Photo : NimPlan
    data object Devices : NimPlan
    data object Restore : NimPlan
    data object Clarify : NimPlan
    data object Confirm : NimPlan
    class Preference(val brief: Boolean) : NimPlan
    class Rewrite(val instruction: String) : NimPlan
}

/** Only a local, user-initiated read may run during pause. An inbox request can also carry a reply. */
internal fun NimPlan.readOnlyDuringPause(): Boolean = when (this) {
    is NimPlan.Mail -> request.compose == null && request.replyText == null && !request.invalid
    is NimPlan.Read -> follow?.reply != true
    NimPlan.Agenda, NimPlan.Brief, NimPlan.Devices, NimPlan.Clarify, NimPlan.Document, NimPlan.Photo,
    is NimPlan.Search -> true // localResult still denies access to message history while paused.
    NimPlan.Capture, NimPlan.Meeting, NimPlan.Restore, NimPlan.Confirm, NimPlan.ConnectMail,
    is NimPlan.External, is NimPlan.Edit, is NimPlan.Preference, is NimPlan.Rewrite -> false
}

internal data class NimInput(val text: String, val request: HomeMailRequest?, val selected: Int,
    val count: Int, val editing: Boolean, val zone: ZoneId = ZoneId.systemDefault(),
    val original: String = text) {
    val window by lazy { NimConnectors.window(original, LocalDate.now(zone), zone) }
}

internal class NimConnectorTool(val id: String, val name: String, val sample: String, val plan: (NimInput) -> NimPlan?)

internal class NimRegistry(val tools: List<NimConnectorTool>) {
    init { require(tools.all { it.id.isNotBlank() } && tools.distinctBy { it.id }.size == tools.size) }
    fun resolve(input: NimInput) = tools.firstNotNullOfOrNull { it.plan(input) }

    companion object {
        private val relative = Regex("""^(?:请)?(?:帮我)?(?:给)?(回复|回|打开|看看|查看|读)?(刚才那封|这封|那封|上一封|下一封|最后一封|它)(?:邮件)?(.*)$""", RegexOption.DOT_MATCHES_ALL)
        private val edit = Regex("""^(主题|标题|收件人|正文)?(?:改成|改为|换成|回复说|就说|(?<=主题|标题|正文)写|(?<=收件人|主题|标题|正文)是)[：:，, ]*(.+)$""", RegexOption.DOT_MATCHES_ALL)
        private fun reference(i: NimInput): NimPlan? {
            if (i.original.isDirectRequest()) {
                DirectToolIntent.ordinal(i.text.trimEnd('？', '?', '。'))?.let { index ->
                    return if (i.count > 0 && index !in 0 until i.count) NimPlan.Clarify
                    else NimPlan.Read(MailFollow(index, false, ""), null)
                }
                if (!i.editing && DirectToolIntent.executable(i.original)) {
                    val reply = DirectToolIntent.mail(i.text)
                    if (reply != null && reply.reply && reply.person == null && i.window == null &&
                        DirectToolIntent.literal(reply.body)) {
                        val index = reply.index ?: i.selected
                        if (index in 0 until i.count) return NimPlan.Read(MailFollow(index, true, reply.body), null)
                    }
                }
            }
            Regex("""^(?:请)?(?:帮我)?(委婉拒绝|婉拒|谢绝)(第[0-9一二三四五六七八九十两]+封|这封)(?:邮件)?$""")
                .matchEntire(i.text)?.let { match ->
                    return reference(i.copy(text = "回复" + match.groupValues[2] + "，" + match.groupValues[1]))
                }
            if (i.count > 0) {
                val query = i.text.trimEnd('？', '?', '。')
                if (query in setOf("原信", "查看原信", "读原信", "打开原信", "看看原文", "看看正文", "查看正文", "邮件内容", "具体内容")) {
                    val index = if (i.count == 1) 0 else i.selected
                    return if (index < 0) NimPlan.Clarify else NimPlan.Read(MailFollow(index, false, ""), null)
                }
                Regex("""^(?:请)?(?:帮我)?(?:打开|看看|查看|读|看一下|读一下|看)?(?:第)?([一二三四五六七八九十两]|[0-9]{1,3})(?:封|条|个)?(?:邮件)?(?:的)?(?:原信|正文|内容|原文)?$""")
                    .matchEntire(query)?.let {
                        val item = NimConnectors.follow("第" + it.groupValues[1] + "封")
                        return if (item == null || item.index !in 0 until i.count) NimPlan.Clarify
                        else NimPlan.Read(item, null)
                    }
            }
            NimConnectors.follow(i.text)?.let {
                if (i.count > 0 && it.index !in 0 until i.count) return NimPlan.Clarify
                return NimPlan.Read(it, i.window)
            }
            if (i.selected >= 0) {
                val reply = Regex("""^(?:帮我)?回复(?:他|她|发件人)?(?:[，,：: ]+(.*))?$""").matchEntire(i.text)
                if (reply != null) return NimPlan.Read(MailFollow(i.selected, true,
                    if (i.window != null) "" else reply.groupValues[1].removePrefix("说")), i.window)
            }
            val match = relative.matchEntire(i.text) ?: return null
            val (verb, ref, rest) = match.destructured
            if (ref == "它" && (i.count == 0 || verb.isEmpty() && !rest.startsWith("帮我回"))) return null
            val index = when {
                ref == "最后一封" -> i.count - 1
                i.selected < 0 -> if (i.count == 1 && ref !in listOf("上一封", "下一封")) 0 else -1
                ref == "上一封" -> i.selected - 1
                ref == "下一封" -> i.selected + 1
                else -> i.selected
            }
            if (index !in 0 until i.count) return NimPlan.Clarify
            return NimPlan.Read(NimConnectors.follow("${verb}第${index + 1}封$rest"), i.window)
        }

        fun direct(input: String, zone: ZoneId = ZoneId.systemDefault()): NimPlan? = when {
            CaptureCommand.parse(input) != null -> NimPlan.Capture
            input.isDirectRequest() && DayBrief.requested(input) ->
                NimConnectors.directWindow(input, LocalDate.now(zone), zone)?.let { NimPlan.Read(null, it) } ?: NimPlan.Brief
            input.trim() in setOf("连接邮箱", "添加邮箱", "管理邮箱", "绑定邮箱", "连接我的邮箱") -> NimPlan.ConnectMail
            input.trim() in setOf("选择文件", "打开文件", "读取文件", "导入文档", "选择文档", "打开文档") -> NimPlan.Document
            MeetingCommand.parse(input) != null -> NimPlan.Meeting
            else -> PhoneAction.parse(input, System.currentTimeMillis(), zone)?.let(NimPlan::External)
        }

        val default = NimRegistry(listOf(
            // A search term is literal, even when it looks like directions or a calendar question.
            NimConnectorTool("local.search", "搜索", "本地搜索 会议") {
                when {
                    it.text.startsWith("本地搜索") -> NimPlan.Search(it.text.removePrefix("本地搜索").trim())
                    it.text.startsWith("本机搜索") -> NimPlan.Search(it.text.removePrefix("本机搜索").trim())
                    else -> null
                }
            },
            // Never treat a location question inside a mail body as an app handoff.
            NimConnectorTool("phone", "手机应用", "") { i ->
                if (i.request != null) null else direct(i.original, i.zone)
            },
            NimConnectorTool("mail.style", "回复偏好", "") { i ->
                when (i.text) {
                    "以后邮件简短些", "以后回复简短些", "以后邮件简短一点" -> NimPlan.Preference(true)
                    "恢复默认回复风格", "以后邮件正常长度" -> NimPlan.Preference(false)
                    else -> null
                }
            },
            NimConnectorTool("mail.rewrite", "拟回复", "") { i ->
                val command = i.text.trimEnd('。', '！', '!')
                if (!ReplyWriter.intent(command)) null
                else if (i.editing || i.selected >= 0) NimPlan.Rewrite(command)
                else if (i.count == 1) NimPlan.Read(MailFollow(0, true, command), null)
                else if (i.count > 1) NimPlan.Clarify else null
            },
            NimConnectorTool("mail.edit", "修改草稿", "") { i ->
                if (i.text in setOf("发送", "确认发送", "确认发送这封邮件", "发吧", "发出去")) NimPlan.Confirm
                else if (i.editing || i.selected >= 0) edit.matchEntire(i.text)?.let {
                    NimPlan.Edit(it.groupValues[1], it.groupValues[2].trim())
                } else null
            },
            NimConnectorTool("mail.restore", "草稿", "继续写邮件") { if (it.text == "继续写邮件") NimPlan.Restore else null },
            NimConnectorTool("mail.compose", "写信", "写邮件") { i -> i.request?.takeIf { it.compose != null }?.let(NimPlan::Mail) },
            NimConnectorTool("mail.inbox", "邮箱", "今天有哪些邮件？") { i -> i.request?.let(NimPlan::Mail) },
            NimConnectorTool("mail.open", "选信", "", ::reference),
            NimConnectorTool("calendar.gaps", "日历空档", "明天下午有哪些空档？") { i ->
                i.window?.takeIf { it.gapMinutes > 0 }?.let { NimPlan.Read(null, it) }
            },
            NimConnectorTool("calendar.free", "日历", "明天下午三点有空吗？") { i -> i.window?.let { NimPlan.Read(null, it) } },
            NimConnectorTool("tasks.pending", "待办", "还剩什么") {
                if (it.original.isDirectRequest() && (NimAgenda.requested(it.text) || it.text.trimEnd('?', '？') in
                        setOf("还剩什么", "今天有哪些待办")))
                    NimPlan.Agenda else null
            },
            NimConnectorTool("photos.pick", "相册", "选择照片") {
                if (it.text in setOf("选择照片", "从相册选照片", "打开相册")) NimPlan.Photo else null
            },
            NimConnectorTool("home.list", "家居", "查看家居设备") {
                if (it.text in setOf("查看家居设备", "我的家居设备", "查看智能家居")) NimPlan.Devices else null
            }
        ))
    }
}


/** Truncate without splitting a UTF-16 surrogate pair. */
private fun String.safeTake(limit: Int): String {
    if (length <= limit) return this
    if (limit <= 0) return ""
    val cut = if (this[limit - 1].isHighSurrogate() && this[limit].isLowSurrogate()) limit - 1 else limit
    return substring(0, cut)
}

/** Read only the requested surface. No model access, discovery scan or device command. */
internal fun NimPlan.localResult(box: Mailbox, deviceNames: () -> List<String>): String = when (val action = this) {
    NimPlan.Agenda -> DayBriefRanker.formatTasksSummary(box, System.currentTimeMillis())
    NimPlan.Photo -> uiString(R.string.ui_result_previewing_selected_photo_only)
    NimPlan.Devices -> deviceNames().let { nodes ->
        if (nodes.isEmpty()) uiString(R.string.ui_result_no_devices_found_connect_refresh)
        else uiString(R.string.ui_result_last_discovery_status_may_have) + nodes.take(12).joinToString("\n") { "• " + it }
    }
    is NimPlan.Search -> if (action.query.isBlank()) uiString(R.string.ui_result_enter_local_search_term)
    else if (box.paused) uiString(R.string.ui_result_local_records_unavailable)
    else (box.messages.asReversed().asSequence().map { it.text } + box.tasks.asSequence().map { it.goal })
        .filter { it.contains(action.query, true) }.distinct().take(8)
        .joinToString("\n") { "• " + it.safeTake(120) }.ifEmpty { uiString(R.string.ui_result_no_matching_nim_messages_tasks) }
    else -> uiString(R.string.ui_result_action_unavailable)
}
