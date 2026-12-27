// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.agent.AgentTaskKind
import io.sunaro.app.core.agent.HandoffClassifier
import io.sunaro.app.core.brain.ActionTagMask
import io.sunaro.app.core.brain.BrainChunk
import io.sunaro.app.core.brain.BrainPurpose
import io.sunaro.app.core.brain.BrainRequest
import io.sunaro.app.core.brain.ChatRole
import io.sunaro.app.core.brain.ChatTurn
import io.sunaro.app.core.brain.MimicBrain
import io.sunaro.app.core.brain.Mood
import io.sunaro.app.core.brain.MoodTagParser
import io.sunaro.app.core.brain.Persona
import io.sunaro.app.core.brain.ThinkBlockStripper
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrainRouterTest {

    @Test
    fun promptAndRendererUseTheSameActionTag() {
        assertTrue(Persona.CHAT_SYSTEM_PROMPT.contains("<world_action>"))
        assertEquals("OK", ActionTagMask.maskForDisplay("OK<world_action>{}</world_action>"))
    }

    @Test
    fun thinkBlockStripper_handlesSplitAndCaseInsensitiveTags() {
        val stripper = ThinkBlockStripper()
        val chunks = listOf("前", "<THI", "NK>内部推理", "过程</thi", "nk>正式回复")
        val out = StringBuilder()
        for (c in chunks) out.append(stripper.feed(c))
        out.append(stripper.flush())
        assertEquals("前正式回复", out.toString())
    }

    @Test
    fun moodTagParser_parsesLeadingMoodAndStripsWhitespace() {
        val parser = MoodTagParser()
        val first = parser.feed("  <MOOD:")
        assertEquals("", first.text)
        assertNull(first.mood)

        val second = parser.feed("warm>\n你好呀")
        assertEquals(Mood.WARM, second.mood)
        assertEquals("你好呀", second.text)
    }

    @Test
    fun moodTagParser_passesThroughUnknownTag() {
        val parser = MoodTagParser()
        val res = parser.feed("<custom>hello")
        assertNull(res.mood)
        assertEquals("<custom>hello", res.text)
    }

    @Test
    fun handoffClassifier_avoidsFalsePositivesAndMatchesRealTechTasks() {
        assertNull(HandoffClassifier.classify("I love digital art and shellfish"))
        assertNull(HandoffClassifier.classify("Is this a legit question?"))
        assertEquals(AgentTaskKind.TERMINAL, HandoffClassifier.classify("帮我用 ssh 连上服务器"))
        assertEquals(AgentTaskKind.CODE, HandoffClassifier.classify("用 git rebase 整理一下提交"))
        assertEquals(AgentTaskKind.DEVOPS, HandoffClassifier.classify("检查一下 docker 容器状态"))
    }

    @Test
    fun offlineGreetingHasNoInventedNameOrCharacter() = runBlocking {
        val request = BrainRequest(
            turns = listOf(ChatTurn(ChatRole.USER, "你叫什么？")),
            purpose = BrainPurpose.CHAT
        )
        val reply = MimicBrain().stream(request).toList()
            .filterIsInstance<BrainChunk.Token>().joinToString("") { it.text }
        assertTrue(reply.isNotBlank())
        assertFalse(listOf("【伙伴名】", "Solano", "形态", "日冕").any { it in reply })
    }

    @Test
    fun mimicBrain_handlesStarterComfortAndAvoidsStaleCapsuleText() = runBlocking {
        val mimic = MimicBrain()
        val comfortReq = BrainRequest(
            turns = listOf(ChatTurn(ChatRole.USER, "开启护眼柔光")),
            purpose = BrainPurpose.CHAT
        )
        val comfortReply = mimic.stream(comfortReq).toList()
            .filterIsInstance<BrainChunk.Token>()
            .joinToString("") { it.text }
        assertTrue(comfortReply.contains("<world_action>"))
        assertTrue(comfortReply.contains("comfort"))

        val calmReq = BrainRequest(
            turns = listOf(ChatTurn(ChatRole.USER, "聊聊今天")),
            purpose = BrainPurpose.CHAT
        )
        val calmReply = mimic.stream(calmReq).toList()
            .filterIsInstance<BrainChunk.Token>()
            .joinToString("") { it.text }
        assertFalse(calmReply.contains("上方胶囊"))
    }

    @Test
    fun moodTagParser_stripsTrailingAndMidTextMoodTagsAcrossChunks() {
        val parser = MoodTagParser()
        val tokens = listOf("收下了，", "这句我记着。", "<moo", "d:warm>\n")
        val out = StringBuilder()
        var latestMood: Mood? = null
        for (t in tokens) {
            val res = parser.feed(t)
            if (res.mood != null) latestMood = res.mood
            out.append(res.text)
        }
        val flushed = parser.flush()
        if (flushed.mood != null) latestMood = flushed.mood
        out.append(flushed.text)

        assertEquals(Mood.WARM, latestMood)
        assertEquals("收下了，这句我记着。", out.toString().trim())
    }

    @Test
    fun moodTagParser_stripAllCleansAnywhere() {
        val (mood, cleaned) = MoodTagParser.stripAll("好的，我在这儿。\n\n<mood:calm>")
        assertEquals(Mood.CALM, mood)
        assertEquals("好的，我在这儿。", cleaned)
    }

    @Test
    fun actionTagMask_hidesPartialAndCompletedActionTags() {
        assertEquals("已开启护眼", ActionTagMask.maskForDisplay("已开启护眼\n<world_action>{\"kind\":\"comfort\"}</world_action>"))
        assertEquals("正在处理", ActionTagMask.maskForDisplay("正在处理\n<world_act"))
        assertEquals("已润色", ActionTagMask.maskForDisplay("已润色\n<note_draft># 标题\n正文</note_draft>"))
        assertEquals("筛选中", ActionTagMask.maskForDisplay("筛选中\n<gallery_fil"))
        assertEquals("回忆故事", ActionTagMask.maskForDisplay("回忆故事\n<memory_story title=\"晚霞\">内容</memory_story>"))
    }

    @Test
    fun mimicBrain_handlesDisableDndCorrectly() = runBlocking {
        val mimic = io.sunaro.app.core.brain.MimicBrain()
        val sb = StringBuilder()
        mimic.stream(
            BrainRequest(
                turns = listOf(ChatTurn(ChatRole.USER, "帮我关闭勿扰")),
                purpose = BrainPurpose.WORLD_CONTROL
            )
        ).collect { chunk ->
            if (chunk is BrainChunk.Token) sb.append(chunk.text)
        }
        val reply = sb.toString()
        assertTrue(reply.contains("\"verb\":\"off\""))
    }
}
