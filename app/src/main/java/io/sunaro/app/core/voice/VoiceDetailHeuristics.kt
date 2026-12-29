// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.voice

/** Only an explicit request for detail warrants a second, written answer. */
internal object VoiceDetailHeuristics {
    private val brief = Regex(
        """一句话|简短回答|只说结论|只要结论|只需口述|不要展开|简单说|\b(?:in one sentence|just the answer|briefly|voice only)\b""",
        RegexOption.IGNORE_CASE
    )
    private val fact = Regex(
        """(?:什么是(?:代码|新闻|清单|计划)|what(?: is|’s|'s) (?:a |an )?(?:code|list|table|plan|script)|""" +
            """what(?: is|’s|'s) (?:the )?(?:country|postal|zip|area) code (?:for|of) .{1,45})[?？]?""",
        RegexOption.IGNORE_CASE
    )
    private val detail = Regex(
        """新闻|简报|早报|晚报|日报|周报|摘要|总结|汇总|梳理|盘点|逐步|一步步|步骤|教程|指南|攻略|流程|食谱|菜谱|""" +
            """行程|路线规划|规划|计划|安排一下|日程|方案|对比|比较|区别|优缺点|清单|列表|列出|列举|""" +
            """代码|编程|脚本|写.{0,16}(?:函数|程序|算法)|表格|详细|展开讲|分点|详解|深入分析|(?:如何|怎么)(?:做|安装|搭建|配置|制作|使用)|""" +
            """(?:给我|推荐|列)(?:[两二三四五六七八九十几]+|[2-9]|[1-9]\d+)[个种条份项本]|""" +
            """\b(?:news|headlines|briefing|digest|summar(?:y|ize|ise)|roundup|step[ -]by[ -]step|steps|""" +
            """tutorial|guide|recipe|walk me through|how to|how (?:do|can) I (?:make|install|set up|build)|""" +
            """write (?:a |an )?(?:\w+ )?(?:function|program|algorithm)|itinerar(?:y|ies)|plan(?:s|ning)?|schedule|roadmap|compare|comparisons?|""" +
            """differences?|pros and cons|vs|checklists?|lists?|code|script|table|detailed|in detail|explain how|(?:give me|top) (?:[2-9]|[1-9]\d+))\b""",
        RegexOption.IGNORE_CASE
    )

    fun needsExpandedText(userInput: String): Boolean =
        !brief.containsMatchIn(userInput) && !fact.matches(userInput.trim()) && detail.containsMatchIn(userInput)
}
