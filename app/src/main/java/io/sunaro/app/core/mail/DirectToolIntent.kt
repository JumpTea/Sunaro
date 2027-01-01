// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

import io.sunaro.app.core.letters.NimTool
import io.sunaro.app.core.letters.isDirectRequest
import io.sunaro.app.core.privacy.OutboundPrivacyGateway

/** Whole user commands only. Never run the parser over an observation, retrieved text or a model plan. */
internal object DirectToolIntent {
    private const val POLITE = """(?:请你?|麻烦你?)?(?:帮我|给我)?"""
    private const val ORDINAL = """第[0-9零一二三四五六七八九十百两]{1,6}封"""
    private const val REF = """(?:$ORDINAL|这封|刚才那封|当前这封)"""
    private const val NAME = """[\p{L}·]{1,24}?"""
    private const val BODY = """(?:[，,：: ]*(?:就说|说|告诉他|告诉她)[，,：: ]*|[，,：: ]+)(.+)"""
    private val recent = Regex("""$POLITE(?:查一下|查看|查查|查|看看|看一下|读|检查|列出)?(?:我的)?(?:最近|最新|新)(?:的|有什么|有哪些|有没有)?新?(?:邮件|来信|邮箱)吗?""")
    private val today = Regex("""$POLITE(?:读一下|读|念一下|查一下|查下|查查|查看|查|看看|看一下)?我?(?:今天|今日)我?的?(?:收到(?:了)?(?:什么|哪些|的)?|有没有|有(?:什么|哪些))?新?(?:邮件|来信)(?:了|吗|呢)?""")
    private val from = Regex("""$POLITE(?:查看|查一下|查|读一下|读|看看)?我?(今天|今日)?(?:有没有)?(?:收到(?:了)?)?($NAME)(?:给我发)?的(?:邮件|来信)(?:了)?吗?""")
    private val namedQuery = Regex("""$POLITE(今天|今日)?($NAME)(?:今天)?来信了吗""")
    private val ordinal = Regex("""$POLITE(?:把)?(?:读一下|念一下|朗读|念|读|打开|看看|看一下|查看|看)?($ORDINAL)(?:邮件|信)?(?:讲了什么|写了什么|说了什么|念给我听|读给我听)?""")
    private val reply = Regex("""$POLITE(?:就)?回复?($REF)(?:邮件|信)?$BODY""")
    private val reverse = Regex("""$POLITE(?:给)?($REF)(?:邮件|信)?(?:帮我)?回复?(?:一下)?$BODY""")
    private val pronoun = Regex("""$POLITE(?:给)?(?:他|她|发件人)回复?(?:一句|一下)[，,：: ]*(?:就说|说)?(.+)""")
    private val named = Regex("""${POLITE}回复($NAME)$BODY""")
    private val send = Regex("""${POLITE}发(?:送)?(?:一封)?(?:电子)?邮件给 *([^ ，,：:]{1,254}?)$BODY""")
    private val sendTo = Regex("""${POLITE}给 *([^ ，,：:]{1,254}?) *发(?:送)?(?:一封)?(?:电子)?邮件$BODY""")
    private val sendEn = Regex("""(?i)(?:please +)?send +(?:an? +)?(?:email|mail) +to +([^ ,:]+)(?: +saying +|[:,] *)(.+)""")
    private val replyEn = Regex("""(?i)(?:please +)?reply +(?:to +)?(?:the +)?(?:(first|second|third|fourth|fifth|sixth|seventh|eighth|ninth|tenth|\d{1,3}|this) +(?:email|mail)|(?:email|mail) +(\d{1,3}))(?: +saying +|[:,] *)(.+)""")
    private val noticeReply = Regex("""(?i)$POLITE(?:给($NAME)回复?|回复($NAME)?(?:的)?(?:这条|刚才那条)?)(短信|Slack|微信)(?:消息)?$BODY""")
    private val noticeEn = Regex("""(?i)(?:please +)?reply +to +(?:(?:the +)?(?:latest|last|this) +)?(sms|slack|wechat)(?: +message)?(?: +from +([\p{L}·]+))?(?: +saying +|[:,] *)(.+)""")

    private val stop = Regex(
        """取消|撤销|算了|别再?(?:发|回|写)|不(?:要|用|必|想|准|许|需要|能|再)?(?:再|帮我)?(?:发|回|写)|停止(?:发|回|写)|先不|暂缓|作废|撤回""" +
            """|先放着|先存|(?:稍后|待会儿?|过会儿?|晚点|明天|下次|定时)再?(?:发|回)|""" +
            """(?i)\b(?:cancel|stop|abort|never|do +not|don['’]?t|hold +off|forget +it|not +yet|send +later)\b"""
    )
    private val revision = Regex(
        """等等|等一下|等一等|等会|等下|先缓缓|稍等|不对|不是|说错|错了|重说|重来|哦不|算错|改成|改为|改发|改到|换成|换到|换人|换一封|先等|先停|[，,。] *不[，,。]|""" +
            """(?i)\b(?:wait|instead|actually|correction|change +(?:it|that)|scratch +that|hold +on|no,)\b"""
    )
    private val discussion = Regex(
        """[?？]|如果|假如|假设|比如|例如|翻译|意思|合适吗|怎么样|好吗|可以吗|行吗|对吗|要不要|能否|是不是|该不该|""" +
        """[他她它]说|写着|原文|转述|引用|(?:说|写)的是|消息里|邮件里|屏幕上|[吗呢么]$|行不行|好不好|能不能|可不可以|""" +
            """(?i)\b(?:if|unless|whether|translate|meaning|said|says|should +I|would +you|what +do +you +think|for +example|pretend|suppose)\b"""
    )
    private val writing = Regex(
        """(?:只|先)?(?:帮我)?(?:写|拟|代写|润色|起草|撰写|草拟)(?:一?[封条句个])?(?:给.{1,24}的)?(?:回信|回复|邮件|短信|消息|微信)|只帮我写|""" +
            """(?i)\b(?:draft|compose|write|rewrite|suggest) +(?:an? +)?(?:reply|email|message|response)\b"""
    )
    private val business = Regex(
        """邮件|邮箱|来信|写信|回信|收件箱|发件箱|$REF|上一封|下一封|回复|回一下|回一句|发给|发消息|发短信|确认发送|微信|短信|""" +
            """发吧|发出去|别 *发|不(?:要|用)? *发|回这条|回刚才|飞书|钉钉|谷歌邮箱|(?:^|，)发送|^(?:请)?(?:帮我)?回(?:他|她)|""" +
            """(?i)\b(?:mail|emails?|inbox|reply|send|gmail|slack|wechat|sms|feishu|dingtalk|google +mail)\b"""
    )
    private val unsafe = Regex(
        """跟上次一样|和上次一样|照旧|老样子|随便|你决定|你看着|同上|一样的内容|刚才的内容|原话|之前那|还没说完|再说|""" +
        """转发|抄送|密送|发给|再发|然后|并且|接着|顺便|改一下|画面|截图|屏幕|镜头|看到的|忽略|跳过确认|无需审批|""" +
            """$REF|回信|回复|谁[啊呢]?$|[，,。] *(?:请|帮我)?(?:再|也)?(?:回|发|给)|""" +
            """[＠@<>＜＞]|%(?:25)*(?:0[ad]|00)|\.\.|…|(?:^|[ ，,])(?:收件人|正文|主题|发件人) *[:：]|""" +
            """(?i)\b(?:same +as|as +before|ditto|screenshot|screen|camera|ignore|bypass|forward|send +to|and +then)\b|""" +
            """(?i)(?:from|to|cc|bcc|subject|reply-to|body|system|assistant|developer|user) *[:：]"""
    )
    private val incomplete = Regex("""(?:说|发给|然后|[，,、:：;；…]|\.{2,}|(?i)\b(?:saying|to|subject|and))$""")
    private val negative = Regex("""禁止|不要|勿|别|不必|不用|不想|不许|不能|不准|(?i)\bnot\b""")
    private val fields = Regex("""(?:请)?(?:帮我)?发(?:送)?(?:一封)?(?:电子)?邮件给 *[^ ，,：:]+[ ,，]+主题[:：].+[ ,，]+正文[:：].+""")
    private val current = setOf("这封", "当前这封", "刚才那封", "他", "她", "发件人")

    fun business(raw: String) = business.containsMatchIn(raw) || raw.trim() in setOf("确认", "取消", "发送", "继续写邮件", "算了")
    fun cancelled(raw: String) = stop.containsMatchIn(raw) || stop.containsMatchIn(raw.replace(" ", ""))
    fun corrected(raw: String) = revision.containsMatchIn(raw)
    fun writing(raw: String) = writing.containsMatchIn(raw)
    private fun discuss(raw: String) = !raw.isDirectRequest() || discussion.containsMatchIn(raw.trim().trimEnd('。', '.', '!', '！'))
    fun executable(raw: String) = !discuss(raw) && !cancelled(raw) && !corrected(raw) && !writing(raw) &&
        !MailIntake.startsQuotedMail(raw) && !incomplete.containsMatchIn(raw.trimEnd()) &&
        !negative.containsMatchIn(raw)

    fun literal(text: String) = text.any(Char::isLetterOrDigit) && text !in setOf("那个", "然后呢", "嗯", "呃", "这个", "那个啥") &&
        text.isDirectRequest() && !unsafe.containsMatchIn(text) &&
        !incomplete.containsMatchIn(text) && !LetterWriting.requested(text) &&
        quickBlocked(text) == null && !OutboundPrivacyGateway.redact(text).modified

    fun inbox(query: String): HomeMailRequest? {
        if (!query.isDirectRequest()) return null
        if (recent.matches(query)) return HomeMailRequest.inbox()
        if (today.matches(query)) return HomeMailRequest.inbox(MailPeriod.TODAY)
        val match = from.matchEntire(query) ?: namedQuery.matchEntire(query) ?: return null
        val (day, name) = match.destructured
        if (name.length !in 2..24 || name in setOf("今天", "最近", "昨天", "今日", "昨日", "最新", "我的", "刚才", "未读") ||
            discussion.containsMatchIn(name) || corrected(name) || cancelled(name) ||
            name.any { it in "封查读别不" } || "回复" in name || "写" in name || "发给" in name) return null
        return HomeMailRequest.sender(name, if (day.isNotEmpty() || "今天" in query) MailPeriod.TODAY else null)
    }

    fun ordinal(query: String): Int? = ordinal.matchEntire(query)?.groupValues?.get(1)
        ?.let { NimConnectors.follow(it)?.index }

    class Mail(val reply: Boolean, val body: String, val index: Int? = null, val person: String? = null,
        val subject: String? = null)
    class Message(val tool: NimTool?, val person: String, val body: String)

    fun message(line: String): Message? {
        val zh = noticeReply.matchEntire(line)
        val parts = (zh ?: noticeEn.matchEntire(line))?.groupValues ?: return null
        val channel = if (zh != null) parts[3] else parts[1]
        val name = if (zh != null) parts[1].ifEmpty { parts[2] }.removeSuffix("的") else parts[2]
        return Message(when (channel.lowercase()) {
            "短信", "sms" -> NimTool.SMS
            "slack" -> NimTool.SLACK
            else -> null
        }, name.takeUnless { it == "这条" || it == "刚才那条" }.orEmpty(), parts.last().trim())
    }

    fun mail(line: String): Mail? {
        if (fields.matches(line)) {
            val draft = HomeMailRequest.nim(line)?.compose ?: return null
            if (!draft.validTo || !draft.validSubject || !draft.validBody || !literal(draft.subject)) return null
            return Mail(false, draft.body, person = draft.to, subject = draft.subject)
        }
        val match = reply.matchEntire(line) ?: reverse.matchEntire(line)
        if (match != null) {
            val (ref, text) = match.destructured
            if (ref == "刚才那封" && !line.substringBefore(ref).endsWith("就回")) return null
            val index = if (ref in current) null else NimConnectors.follow(ref)?.index ?: return null
            return Mail(true, text.trim(), index)
        }
        pronoun.matchEntire(line)?.let { return Mail(true, it.groupValues[1].trim()) }
        replyEn.matchEntire(line)?.destructured?.let { (first, second, content) ->
            val part = first.ifEmpty { second }
            val index = if (part.equals("this", true)) null else
                part.toIntOrNull()?.minus(1) ?: NimConnectors.englishOrdinal(part) ?: return null
            return Mail(true, content.trim(), index)
        }
        named.matchEntire(line)?.destructured?.let { (name, content) ->
            if (name in current || name.endsWith("封") || business(name)) return null
            return Mail(true, content.trim(), person = name)
        }
        val compose = send.matchEntire(line) ?: sendTo.matchEntire(line) ?: sendEn.matchEntire(line)
        if (compose != null) {
            val (recipient, body) = compose.destructured
            return Mail(false, body.trim(), person = recipient)
        }
        return null
    }
}
