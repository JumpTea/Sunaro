// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.voice

/** Keep short facts conversational, and show a written answer for substantive questions. */
internal object VoiceDetailHeuristics {
    private val brief = Regex(
        """一句话|简短|只需一句|不要详细|不用展开|别展开|只说重点|只说结论|只要结论|只需口述|不要展开|简单说|\b(?:in one sentence|just the answer|briefly|keep it short|voice only)\b""",
        RegexOption.IGNORE_CASE
    )
    private val fact = Regex(
        """(?:你好|在吗|早安|晚安|谢谢|好的|再见|hi|hello|ok|thanks|几点了|今天几号|天气怎么样|""" +
            """你?(?:今天|最近)?(?:过得|感觉|心情)(?:如何|怎么样)|(?:今天|明天)?天气如何|""" +
            """how (?:are you|is it going|was your day)(?: today)?)[?？!！。.]*|""" +
            """(?:什么是(?:代码|新闻|清单|计划)|what(?: is|’s|'s) (?:a |an )?(?:code|list|table|plan|script)|""" +
            """what(?: is|’s|'s) (?:the )?(?:country|postal|zip|area) code (?:for|of) .{1,45})[?？]?""",
        RegexOption.IGNORE_CASE
    )
    private val detail = Regex(
        """头条|热点|要闻|讲解|讲讲|说说|分析|解释|为什么|怎么回事|原理|介绍|推荐|评价|写|起草|润色|翻译|安排|展开|""" +
            """如何|怎么办|有哪些|有什么办法|怎样才能|给出建议|设计|创作|整理|还有什么|以及\s*[\p{L}\p{N}一-鿿]{2,}|新闻|简报|早报|晚报|日报|周报|摘要|总结|汇总|梳理|盘点|逐步|一步步|步骤|教程|指南|攻略|流程|食谱|菜谱|""" +
            """行程|规划|计划|日程|方案|对比|比较|区别|优缺点|清单|列表|列出|列举|""" +
            """代码|编程|脚本|表格|详细|分点|详解|怎么(?:做|安装|搭建|配置|制作|使用)|""" +
            """(?:给我|推荐|列)(?:[两二三四五六七八九十几]+|[2-9]|[1-9]\d+)[个种条份项本]|""" +
            """\b(?:explain|why|analy[sz]e|analysis|tell me about|recommend(?:ations?)?|draft|write|translate|rewrite|polish|edit|create|suggest|develop|""" +
            """evaluate|review|describe|introduce|outline|how (?:do|does|can|could|should|would)|news|headlines?|briefing|digest|summar(?:y|ize|ise)|roundup|step[ -]by[ -]step|steps|""" +
            """tutorial|guide|recipe|walk me through|how to|""" +
            """itinerar(?:y|ies)|plan(?:s|ning)?|schedule|roadmap|compare|comparisons?|""" +
            """differences?|pros and cons|vs|checklists?|lists?|code|script|table|detailed|in detail|(?:give me|top) (?:[2-9]|[1-9]\d+))\b""",
        RegexOption.IGNORE_CASE
    )

    private val multipart = Regex(
        """[?？]\s*[^\s?？][^?？]*[?？]|[，,；;]\s*(?:还有|再|以及|然后|并|and |then )\s*[\p{L}\p{N}一-鿿]{2,}""",
        RegexOption.IGNORE_CASE
    )
    private val question = Regex(
        """[?？]|什么|哪些|怎样|怎么|为何|哪里|哪种|是否|能否|吗|呢|\b(?:what|how|which|where|when|who|can|could|would|should)\b""",
        RegexOption.IGNORE_CASE
    )
    private val word = Regex("[A-Za-z0-9]+(?:['’-][A-Za-z0-9]+)*")

    fun needsExpandedText(userInput: String): Boolean {
        val text = userInput.trim()
        if (text.isEmpty() || brief.containsMatchIn(text) || fact.matches(text)) return false
        if (detail.containsMatchIn(text) || multipart.containsMatchIn(text)) return true
        return question.containsMatchIn(text) &&
            (text.count { it in '一'..'鿿' } >= 18 || word.findAll(text).take(10).count() == 10)
    }
}
