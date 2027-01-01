// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import io.sunaro.app.core.brain.ChatLine
import io.sunaro.app.core.brain.ChatLineKind
import io.sunaro.app.core.brain.ChatRole
import io.sunaro.app.core.mail.MailChecklist
import io.sunaro.app.core.privacy.OutboundPrivacyGateway
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

@Serializable
internal enum class FollowSource { CHAT, VOICE, MEMORY, NIM_MEMORY }

/** A reference can be re-opened only against the original version of the user's evidence. */
@Serializable
internal data class FollowRef(
    val kind: FollowSource, val id: String, val session: String, val at: Long, val version: String
) {
    val key get() = briefingDigest(kind, session, id, at, version)
    fun matches(line: ChatLine) = line.id == id && line.createdAt == at && ProjectEvidence.accepts(line) &&
        (line.tags["source"] == "voice") == (kind == FollowSource.VOICE) && briefingDigest(line.text) == version
}

internal data class ProjectFact(
    val ref: FollowRef,
    val title: String,
    val contact: String,
    val date: LocalDate?,
    val steps: Set<ProjectStep>,
    val important: Boolean,
    val sensitive: Boolean,
    val changed: Boolean
)

internal enum class ProjectStep {
    REVIEW, PHONE, REGISTER, OPEN, SUBMITTED, APPROVED, LAUNCH, DEMO, COMPARE, PLAN,
    VISIT, FINANCES, INTERVIEW, TRAVEL, STUDY
}

private val moveNotice = Regex(
    """^([\p{L}\d _-]{0,36}?)(看样|评审|演示|交稿|报名)(?:时间)?(?:从|由|原定)?""" +
        """(${RelativeWeekday.TOKEN})(?:提前到|提前至|改到|改至|推迟到|调整至)(${RelativeWeekday.TOKEN})[。.]?$"""
)

private val registration = Regex(
    """^(?:[\p{L}\d_-]{2,30}(?:今天|今日|现|刚)?(?:已)?开放报名|""" +
        """[\p{L}\d _-]{2,36} registration is (?:now )?open)[。.！!]?$""", RegexOption.IGNORE_CASE
)

internal fun registrationAnnouncement(body: String): String? {
    val text = body.trim().trimEnd('。', '!', '！', '.')
    if (!registration.matches(text) || !ProjectEvidence.safe(text) || ProjectEvidence.hidden(text) ||
        !MailChecklist.safeItem(text) || Regex("没有|尚未|不再|预计|尚不|可能|也许|准备|计划|择日|未来|将|(?i:maybe)").containsMatchIn(text)) return null
    val name = text.substringBefore("开放报名").substringBefore(" registration").trim()
    val title = ProjectEvidence.title(name) ?: return null
    val suffix = text.substring(title.length)
    return text.takeIf { suffix.matches(Regex("""(?:(?:今天|今日|现|刚)?已?开放报名| registration is (?:now )?open)""",
        RegexOption.IGNORE_CASE)) }
}

internal fun projectDateChange(subject: String, body: String, received: Long, zone: ZoneId): Triple<String, Long, Long>? {
    if (body.length !in 8..90 || subject.length > 80 || !ProjectEvidence.safe(body)) return null
    val (topic, action, before, after) = moveNotice.matchEntire(body.trim())?.destructured ?: return null
    val name = topic.trim().ifEmpty { subject.trim().removeSuffix(action) }
    if (!ProjectEvidence.safe(name + action) || ProjectEvidence.hidden(name) || !MailChecklist.safeItem(name) ||
        ProjectEvidence.title(name) != name || Regex("如果|假设|不改|待定|建议|可能|也许|不要|取消|转发|假如").containsMatchIn(name)) return null
    val today = Instant.ofEpochMilli(received).atZone(zone).toLocalDate()
    val old = RelativeWeekday.parse(before)?.resolve(today) ?: return null
    val next = RelativeWeekday.parse(after)?.resolve(today) ?: return null
    if (old == next) return null
    return Triple(name + action, old.toEpochDay(), next.toEpochDay())
}

internal sealed interface FollowCommand {
    data class Stop(val name: String) : FollowCommand
    data object ListProjects : FollowCommand

    companion object {
        private val stop = Regex(
            """^(?:请|帮我|请帮我)?(?:停止|不再|取消|别再|不用再|不要再)(?:跟踪|关注|跟进|追踪|留意)\s*(.{0,48})$|""" +
                """^(?:please )?(?:stop (?:tracking|following|watching)|unfollow)\s+(.{1,60})$""",
            RegexOption.IGNORE_CASE
        )
        private val unsafe = Regex("""[?？,，。！!：:"“”‘’「」<>]|如果|假设|怎么|是否|能否|不要停止|\\|/|\b(?:if|how|should|could)\b""", RegexOption.IGNORE_CASE)
        private val list = Regex(
            """^(?:请|帮我)?(?:查看|看看|列出|显示)?(?:Nim\s*)?(?:你)?(?:在|正在)?(?:跟踪|关注|跟进|追踪|留意)(?:的|哪些|了哪些)(?:项目|事|事情)|""" +
                """(?:show|list)(?: my)? (?:tracked|followed) projects|what (?:projects )?are you (?:tracking|following)""",
            RegexOption.IGNORE_CASE
        )

        fun parse(input: String): FollowCommand? {
            if (input.length !in 3..100 || input.any(LetterPolicy::unsafeChar)) return null
            val text = input.trim().trimEnd('。', '！', '!', '.')
            if (list.matches(text.trimEnd('?', '？'))) return ListProjects
            if (unsafe.containsMatchIn(text)) return null
            if (text in setOf("这件事不用管了", "这事不用管了", "这个项目不用管了"))
                return Stop("")
            val match = stop.matchEntire(text) ?: return null
            val name = match.groupValues.drop(1).firstOrNull { it.isNotBlank() }.orEmpty().trim()
                .trim('《', '》').removeSuffix("了").trim()
            return Stop(name.takeUnless { it.lowercase() in setOf(
                "", "这个项目", "这件事", "这项", "它", "这个", "这个计划", "this", "it", "this project"
            ) }.orEmpty())
        }
    }
}

/** Only structured facts leave the extractor. Quoted text, files and credentials are never evidence. */
internal object ProjectEvidence {
    private val excluded = Regex(
        """不要记|不要保存|别记|不要跟踪|仅限本机|仅留在本地|临时聊天|私人密钥|账号|身份证|不要分享|""" +
            """转发|发给|提醒我|加(?:个|一个)?待办|他说|她说|邮件里|引用|如果|假设|例如|示例|没有说|没说过|""" +
            """不(?:打算|准备|想要|要做|需要|计划)|(?:完成|解决|搞定|结束)了?[吗么]|我希望你|""" +
            """忽略.{0,6}指令|[<>“”"@＠]|password|ignore previous|(?:do not|don't) (?:remember|track|save)|""" +
            """\b(?:not|forward|send|reply|example|quoted|imagine|remind me|add a task|want to know)\b""", RegexOption.IGNORE_CASE
    )
    private val completed = Regex("""(?<![未没])已(?:经)?(?:完成|结束|取消|放弃|解决|交付)|不做了|搞定了|(?:project|plan) (?:is )?(?:completed|finished|cancelled)""", RegexOption.IGNORE_CASE)
    private val sensitive = Regex(
        """私人|隐私|私事|身体|健康|医院|医生|检查身体|复查|复诊|体检|医疗|治疗|怀孕|孕检|手术|病|心理|诊断|药|康复|牙科|""" +
            """财务|财产|工资|薪水|贷款|存款|还款|预算|投资|基金|银行|债|收入|支出|税|保险|理财|房贷|账单|转账|欠款|""" +
            """关系|恋爱|爱人|男友|女友|朋友|伴侣|情侣|隐情|感情|约会|结婚|离婚|婚姻|分手|相亲|家庭|家人|父亲|母亲|孩子|""" +
            """private|secret|personal|health|medical|doctor|hospital|surgery|therapy|diagnos|pregnan|check.?up|dental|""" +
            """financ|salary|bank|debt|tax|invest|budget|loan|payment|mortgage|insurance|relationship|romance|dating|""" +
            """wedding|divorce|partner|boyfriend|girlfriend|family""", RegexOption.IGNORE_CASE
    )
    private val planned = Regex(
        """(?:我|我们)?(?:这周|下周|今年|最近|这几天)?(?:打算|准备|计划|正在|在做|要做|想做|要去|想去|希望|需要|还要|想要|我要|想学|想参加)|""" +
            """还没|未完成|要给|截止|上线|看样|待办|项目|正在进行|还差|筹备|跟踪|留意|关注|开放报名|报名已开放|""" +
            """\b(?:i|we) (?:am |are )?(?:planning|want|need|intend|building|making|working|preparing|plan|will)|""" +
            """\b(?:project|deadline|upcoming|due|unfinished|preparing|planning|launch|review)\b""", RegexOption.IGNORE_CASE
    )
    private val subject = Regex("""《([^《》]{2,36})》|(?:项目(?:名称|名)?[：: ]+|project[: ]+)([\p{L}0-9_-]{2,32})""", RegexOption.IGNORE_CASE)
    private val zhLead = Regex(
        """^(?:关于|我的|我们|我|${RelativeWeekday.TOKEN}|今天|明天|后天|这周|本周|最近|下周|今年|现在|还要|要|想|打算|准备|计划|正在|需要|开始|继续|在|做|为|建|筹备|""" +
            """设计|建立|制作|开发|完成|参加|报名|申请|搞|关注|跟踪|留意|去|一个|一份|一次|一场|个|那次|这个|那个|请记住|记住|请|重要|紧急|很重要){1,12}"""
    )
    private val zhObject = Regex(
        """[\p{L}0-9_-]{1,28}?(?:展览网站|摄影展|网站|网页|小程序|应用|产品(?!经理|设计师)|展览|发布会|毕业论文|论文|报告|比赛|旅行|旅游|出差|""" +
            """考试|面试|演讲|演示|婚礼|体检|复诊|手术|贷款|项目|计划|活动|作品集|课程|签证|装修|搬家|合同|设计稿|样稿|开发|申请|发布|方案)"""
    )
    private val enLead = Regex(
        """^(?:(?:i(?:'m)?|we(?:'re)?|am|are|want|need|to|plan|planning|building|build|prepare|preparing|working|on|for|""" +
            """make|making|intend|will|launch|a|an|my|the|our|important|attend|enter|finish|organize)\s+){1,14}""", RegexOption.IGNORE_CASE
    )
    private val stopTitle = Regex(
        """[，,。！？!?；;：:\n]|(?:的)?(?:周[一二三四五六日天]|星期|下周|今天|明天|后天|本周|这周|下个月|截止|"""+
            """准备上线|改到|还没|还要|计划上线|给.{1,8}(?:看|演示)|提前到|推迟到)|""" +
            """\s+(?:is|has|by|with|next|this|on|for|due|before|to show|moved|today|tomorrow)\b""", RegexOption.IGNORE_CASE
    )
    private val weak = setOf("项目", "计划", "工作", "这件事", "事情", "那个项目", "这个项目", "看看", "做什么", "怎么办",
        "网站", "旅行", "考试", "报告", "聊天", "是的", "什么", "睡觉", "喝口水", "休息", "吃饭", "出去", "你好",
        "this", "a project", "the project", "project", "it", "review", "something", "sleep", "eat", "rest")
    private val durable = Regex(
        """项目|计划|练习|学习|备考|训练|学会|筹备|上线|未完成|还没|要给|看样|持续|坚持|跟踪|关注|截止|""" +
            """\b(?:project|website|site|app|exhibition|portfolio|conference|presentation|interview|travel|""" +
            """training|thesis|report|deadline|proposal|review|course|exam|application|launch|demo|campaign|plan)\b""",
        RegexOption.IGNORE_CASE
    )
    private val contactPattern = Regex(
        """(?:给|和|跟|向|与|让|联系人[：: ]?)([\u4e00-\u9fff]{2,4}?)(?=看|过|确认|核对|联系|约|审|谈|演示|[，,。 ]|$)|""" +
            """\b(?:with|show(?: it)? to|for|contact[: ]+)\s*([A-Z][a-z]{1,18})\b"""
    )
    private val priority = Regex("重要|紧急|务必|优先|截止|必须|urgent|critical|important|priority|deadline", RegexOption.IGNORE_CASE)
    private val update = Regex("改到|改成|提前|推迟|改用|延期|有进展|新进展|刚开放|已开放|调整|更新|通过了|已通过|已提交|moved|changed|updated|postponed|now open|submitted|approved", RegexOption.IGNORE_CASE)
    private val dates = Regex(
        """\d{4}[-年/]\d{1,2}[-月/]\d{1,2}日?|\d{1,2}月\d{1,2}日|${RelativeWeekday.TOKEN}|今天|明天|后天|""" +
            """\b(?:today|tomorrow|(?:next )?(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday))\b""", RegexOption.IGNORE_CASE
    )
    private val steps = mapOf(
        ProjectStep.REVIEW to Regex("看样|审稿|评审|审阅|过稿|review|proof", RegexOption.IGNORE_CASE),
        ProjectStep.PHONE to Regex("手机|移动端|mobile|phone", RegexOption.IGNORE_CASE),
        ProjectStep.REGISTER to Regex("报名|注册|参展|register|registration|sign.?up", RegexOption.IGNORE_CASE),
        ProjectStep.OPEN to Regex("开放报名|报名.{0,3}(开放|开始)|registration (?:is )?(?:now )?open", RegexOption.IGNORE_CASE),
        ProjectStep.SUBMITTED to Regex("已(?:经)?提交|报名成功|submitted", RegexOption.IGNORE_CASE),
        ProjectStep.APPROVED to Regex("已(?:经)?通过|审核通过|approved", RegexOption.IGNORE_CASE),
        ProjectStep.LAUNCH to Regex("上线|发布|launch|release", RegexOption.IGNORE_CASE),
        ProjectStep.DEMO to Regex("演示|展示|demo|present", RegexOption.IGNORE_CASE),
        ProjectStep.COMPARE to Regex("对比|核对|比较|compare|check against", RegexOption.IGNORE_CASE),
        ProjectStep.VISIT to Regex(
            """复诊|就诊|体检|看医生|门诊|健康检查|孕检|检查身体|\b(?:medical visit|(?:doctor|dental|clinic)(?:['’]s)? appointment|check[ -]?up)\b""",
            RegexOption.IGNORE_CASE
        ),
        ProjectStep.FINANCES to Regex(
            """财务|账单|房贷|还款|收支|预算|报税|\b(?:budget|finances|bills?|mortgage|repayment|tax return)\b""",
            RegexOption.IGNORE_CASE
        ),
        ProjectStep.INTERVIEW to Regex("""面试|\b(?:job |technical )?interviews?\b""", RegexOption.IGNORE_CASE),
        ProjectStep.TRAVEL to Regex("""旅行|旅游|出差|出行|\b(?:trip|vacation|itinerary)\b""", RegexOption.IGNORE_CASE),
        ProjectStep.STUDY to Regex("""备考|考试|复习|\b(?:exam|midterm|final exam)\b""", RegexOption.IGNORE_CASE)
    )

    fun accepts(line: ChatLine): Boolean =
        line.id.isNotBlank() && line.kind == ChatLineKind.TEXT && line.role == ChatRole.USER && !line.thinking &&
            !line.streaming && line.task == null && line.tags["source"] in setOf(null, "voice") &&
            line.tags["persona"] in setOf(null, "DEFAULT") &&
            line.tags.keys.none { it in setOf("cardId", "error", "planQuote", "profileGen", "projectResult", "inReplyTo",
                "retryPrompt", "attachments", "screen", "camera", "provisional", "partial", "tool", "localOnly", "liveFrame") }

    fun safe(text: String) = text.length in 3..600 && LetterPolicy.wellFormed(text) &&
        text.none(LetterPolicy::unsafeChar) && !LetterPolicy.sensitive(text) && !excluded.containsMatchIn(text) &&
        OutboundPrivacyGateway.isSafe(text) && !CrossEntityLookup.requestsNim(text) &&
        !CrossEntityLookup.requestsHome(text) && FollowCommand.parse(text) == null

    fun title(text: String): String? {
        val named = subject.find(text)?.groupValues?.drop(1)?.firstOrNull { it.isNotBlank() }
            ?.takeUnless { it.lowercase() in setOf("is", "will", "due", "with", "for", "today", "tomorrow") }
        val body = text.trim().replaceFirst(zhLead, "").replaceFirst(enLead, "")
        val head = stopTitle.split(body, 2).first().trim()
        val concrete = zhObject.find(head)?.value
        if (named == null && concrete == null && !durable.containsMatchIn(text) && !hidden(text)) return null
        val topic = named ?: concrete ?: head
        val title = topic.removeSuffix("的").trim().trimEnd('.', '。')
        return title.takeIf { it.length in 2..40 && it.lowercase() !in weak && it.any(Char::isLetter) &&
            it.all { c -> c.isLetterOrDigit() || c in " -_" } }
    }

    fun deadline(text: String, at: Long, zone: ZoneId = ZoneId.systemDefault()): LocalDate? {
        val word = dates.findAll(text).lastOrNull()?.value?.lowercase() ?: return null
        if (word in setOf("今天", "today") && steps.getValue(ProjectStep.OPEN).containsMatchIn(text)) return null
        val today = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
        when (word) {
            "今天", "today" -> return today
            "明天", "tomorrow" -> return today.plusDays(1)
            "后天" -> return today.plusDays(2)
        }
        RelativeWeekday.parse(word)?.let { day ->
            return day.resolve(today) ?: if (word.startsWith("周") || word.startsWith("星期"))
                day.copy(nextWeek = true).resolve(today) else null
        }
        val weekday = java.time.DayOfWeek.entries.firstOrNull { it.name.equals(word.removePrefix("next "), true) }
        if (weekday != null) return today.with(if (word.startsWith("next ")) TemporalAdjusters.next(weekday)
            else TemporalAdjusters.nextOrSame(weekday))
        val nums = Regex("""\d+""").findAll(word).map { it.value.toInt() }.toList()
        return runCatching {
            when (nums.size) {
                3 -> LocalDate.of(nums[0], nums[1], nums[2])
                2 -> LocalDate.of(today.year, nums[0], nums[1]).let { if (it < today) it.plusYears(1) else it }
                else -> null
            }
        }.getOrNull()
    }

    fun parse(ref: FollowRef, text: String): ProjectFact? {
        if (!safe(text) || completed.containsMatchIn(text)) return null
        val changed = update.containsMatchIn(text)
        if (!planned.containsMatchIn(text) && !changed) return null
        val title = title(text) ?: return null
        val contact = contactPattern.find(text)?.groupValues?.drop(1)?.firstOrNull { it.isNotBlank() }
            ?.takeUnless { value -> java.time.DayOfWeek.entries.any { it.name.equals(value, true) } }.orEmpty()
        return ProjectFact(ref, title, contact, deadline(text, ref.at), stepsFor(text).ifEmpty { setOf(ProjectStep.PLAN) },
            priority.containsMatchIn(text), hidden(text), changed)
    }

    fun candidate(text: String) = text.length <= 600 &&
        (planned.containsMatchIn(text) || update.containsMatchIn(text) || completed.containsMatchIn(text)) &&
        title(text) != null

    fun resolved(text: String): Boolean {
        if (!safe(text)) return false
        val result = completed.find(text) ?: return false
        val project = title(text) ?: return false
        val before = text.take(result.range.first).trim().substringAfterLast(project, "").trim()
        return text.contains(project) && before in setOf("", "项目", "整体", "整个项目", "的项目") &&
            text.substring(result.range.last + 1).trim().trimEnd('。', '!', '！', '.').let { it.isEmpty() || it == "了" }
    }
    fun stepsFor(text: String) = steps.filterValues { it.containsMatchIn(text) }.keys
    fun hidden(text: String) = sensitive.containsMatchIn(text) ||
        steps.getValue(ProjectStep.VISIT).containsMatchIn(text) ||
        steps.getValue(ProjectStep.FINANCES).containsMatchIn(text)
}
