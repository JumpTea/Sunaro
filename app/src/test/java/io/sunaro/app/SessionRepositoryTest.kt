// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.brain.BrainRouter
import io.sunaro.app.core.brain.ChatLine
import io.sunaro.app.core.brain.ChatRole
import io.sunaro.app.core.brain.MimicBrain
import io.sunaro.app.core.session.SessionRepository
import io.sunaro.app.core.session.SessionScope
import io.sunaro.app.core.session.SessionTitleGenerator
import io.sunaro.app.core.store.JsonStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class SessionRepositoryTest {

    @Test
    fun sessionRepository_isolatesScopesAndClearsStaleStreamingFlags() {
        val dir = Files.createTempDirectory("sunaro_session_test").toFile()
        try {
            val repo = SessionRepository(JsonStore(dir))
            val mainMeta = repo.ensureActiveSession(SessionScope.MAIN, "Hello")
            val noteMeta = repo.ensureActiveSession(SessionScope.NOTEBOOK, "Note")

            assertEquals(1, repo.sessionsFor(SessionScope.MAIN).size)
            assertEquals(1, repo.sessionsFor(SessionScope.NOTEBOOK).size)

            repo.saveLines(
                mainMeta.id,
                SessionScope.MAIN,
                listOf(ChatLine(role = ChatRole.USER, text = "测试消息", streaming = true, thinking = true))
            )
            val loaded = repo.loadLines(mainMeta.id)
            assertEquals(1, loaded.size)
            assertEquals("测试消息", loaded.first().text)
            assertFalse(loaded.first().streaming)
            assertFalse(loaded.first().thinking)

            assertTrue(repo.renameSession(mainMeta.id, "新标题", manual = true))
            assertEquals("新标题", repo.getMeta(mainMeta.id)?.title)

            repo.togglePin(noteMeta.id)
            assertTrue(repo.getMeta(noteMeta.id)?.pinned == true)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun sessionRepository_sanitizesLegacyMoodTagsOnLoadAndPreview() {
        val dir = Files.createTempDirectory("sunaro_session_mood_test").toFile()
        try {
            val repo = SessionRepository(JsonStore(dir))
            val meta = repo.ensureActiveSession(SessionScope.MAIN, "Hi")
            repo.saveLines(
                meta.id,
                SessionScope.MAIN,
                listOf(ChatLine(role = ChatRole.ASSISTANT, text = "先去考试，回来再聊。<mood:warm>"))
            )
            assertEquals("先去考试，回来再聊。", repo.loadLines(meta.id).first().text)
            assertEquals("先去考试，回来再聊。", repo.getMeta(meta.id)?.preview)

            val reloaded = SessionRepository(JsonStore(dir))
            assertEquals("先去考试，回来再聊。", reloaded.loadLines(meta.id).first().text)
            assertEquals("先去考试，回来再聊。", reloaded.getMeta(meta.id)?.preview)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun sessionTitleGenerator_stripsMoodTagsMarkdownAndPrefix() {
        val dir = Files.createTempDirectory("sunaro_title_test").toFile()
        try {
            val repo = SessionRepository(JsonStore(dir))
            val gen = SessionTitleGenerator(BrainRouter(MimicBrain(), MimicBrain()), repo)
            assertEquals("周末旅行计划", gen.sanitizeTitle("标题：**周末旅行计划**<mood:warm>"))
            assertEquals("关于睡眠", gen.sanitizeTitle("Title: 「关于睡眠」"))
        } finally {
            dir.deleteRecursively()
        }
    }
}
