// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.live

import org.junit.Assert.*
import org.junit.Test
import io.sunaro.app.core.brain.ChatLine
import io.sunaro.app.core.brain.ChatRole
import io.sunaro.app.core.profile.*

class CallContextTest {
    private val user = UserProfileBase(preferredName = "小林", expressionStyle = ProfileStyle.CONCISE,
        language = ProfileLanguage.ZH_CN, roleHint = "背景文字", routineNote = "作息文字", expressionNote = "语气补充")
    private fun ask(s: String) = ChatLine(role = ChatRole.USER, text = s)
    private fun answer(s: String) = ChatLine(role = ChatRole.ASSISTANT, text = s)

    @Test fun bothSurfacesUseTheSharedNameLocallyAndOnlyExposeTheSelectedPresets() {
        for (role in CallRole.entries) {
            val ctx = CallContext.open(role, false, user, emptyList(), true)
            assertEquals("小林", ctx.name)
            assertTrue(ctx.style.contains("简体中文"))
            assertTrue(ctx.style.contains("优先给结论"))
            assertFalse(listOf("小林", "背景文字", "作息文字", "语气补充").any { it in ctx.style })
            assertFalse("小林" in ctx.toString())
            assertTrue(ctx.asksForName("你应该怎么称呼我？"))
            assertTrue(ctx.asksForName("What is my name?"))
            assertFalse(ctx.asksForName("翻译「我叫什么」"))
        }
        val one = user.copy(sharePolicy = ProfileSharePolicy(nim = false))
        assertEquals("", CallContext.open(CallRole.NIM, false, one, emptyList(), true).name)
        assertEquals("小林", CallContext.open(CallRole.CHAT, false, one, emptyList(), true).name)
        assertTrue(CallContext.open(CallRole.CHAT, true, user, emptyList(), true).name.isEmpty())
    }

    @Test fun onlyTheCurrentOrdinaryChatCanProvideARecentCompletePair() {
        val lines = listOf(
            ask("展览网站首页"), answer("先定展示范围"),
            ask("我的密码"), answer("机密答案"),
            ask("本地个人邮件").copy(tags = mapOf("localOnly" to "true")), answer("正文"),
            ask("临时引用"), answer("记忆片段").copy(tags = mapOf("profileGen" to "42")),
            ask("图中文字").copy(tags = mapOf("source" to "attachment")), answer("镜头"),
            ask("工具查询"), answer("工具回复").copy(tags = mapOf("tool" to "true")),
            ask("不完整"), answer("还在写").copy(streaming = true))
        fun open(role: CallRole, temporary: Boolean, include: Boolean) =
            CallContext.open(role, temporary, user, lines, include)
        val recent = open(CallRole.CHAT, false, true).recent
        assertTrue("展览网站首页" in recent && "先定展示范围" in recent)
        for (line in lines.drop(2)) assertFalse(line.text in recent)
        assertEquals("", open(CallRole.NIM, false, true).recent)
        assertEquals("", open(CallRole.CHAT, true, true).recent)
        assertEquals("", open(CallRole.CHAT, false, false).recent)
        assertEquals("", open(CallRole.CHAT, false, false).style)
    }

    @Test fun theTwoMostRecentPairsRetainTheirOwnOrderAndCannotMixDifferentUsers() {
        val messages = (1..5).flatMap { listOf(ask("问题$it"), answer("回答$it")) }
        val recent = CallContext.open(CallRole.CHAT, false, null, messages +
            listOf(ask("错配"), answer("错误").copy(tags = mapOf("inReplyTo" to "stranger"))), true).recent
        assertTrue(recent.indexOf("问题4") in 0 until recent.indexOf("回答5"))
        assertFalse("问题3" in recent || "错配" in recent)
    }

    @Test fun olderAudioOnlyGrantCannotSilentlyGrowToIncludeHistory() {
        val profile = LiveAccount.Profile(LiveEndpoint("fixture", LiveRegion.BEIJING), "Tina", LiveMode.FULL)
        val binding = LiveAccount.encode(profile, "example")
        val approved = requireNotNull(LiveAccount.decode(binding))
        assertTrue(approved.includeContext)
        val legacy = "Tina FULL\n" + profile.endpoint.bound("example")
        assertFalse(requireNotNull(LiveAccount.decode(legacy)).includeContext)
        assertNull(LiveAccount.decode("v3 " + legacy))
    }
}
