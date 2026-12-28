// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.AccessOptions
import io.sunaro.app.core.brain.*
import io.sunaro.app.core.brief.humanizeCalendarName
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.digest.Digest
import io.sunaro.app.core.digest.LocalDigestComposer
import io.sunaro.app.core.evolution.MemoryStore
import io.sunaro.app.core.session.SessionRepository
import io.sunaro.app.core.session.SessionTitleGenerator
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class RealDeviceUxRegressionTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun homePublishesBeforeFirstTokenAndTagsTextAndVoiceReplies() = runBlocking {
        val release = CompletableDeferred<Unit>()
        val provider = object : BrainProvider {
            override val mode = BrainMode.CLOUD
            override fun isReady() = true
            override fun stream(request: BrainRequest) = flow {
                release.await()
                emit(BrainChunk.Token("收到"))
                emit(BrainChunk.Done)
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = JsonStore(temp.root)
            val sessions = SessionRepository(store)
            val router = BrainRouter(provider, MimicBrain())
            val chat = ConversationEngine(router, SignalBus(), MemoryStore(store) { AccessOptions() },
                sessions, SessionTitleGenerator(router, sessions), scope, isStreamingEnabled = { true },
                identity = { _, _ -> ModelIdentity(customName = "测试助手") })
            assertTrue(chat.sendDraft(chat.activeSessionId.value, "第一条"))
            assertTrue(chat.busy.value)
            val (question, waiting) = chat.lines.value.takeLast(2)
            assertEquals("第一条", question.text)
            assertTrue(waiting.streaming && waiting.text.isEmpty())
            assertEquals("测试助手", waiting.tags["companion"])
            chat.stop()
            assertFalse(chat.lines.value.any { it.id == waiting.id })
            release.complete(Unit)
            chat.sendAndAwaitReply("文字")
            assertEquals("测试助手", chat.lines.value.last().tags["companion"])
            chat.sendAndAwaitReply("语音") { }
            val voice = chat.lines.value.last()
            assertEquals("voice", voice.tags["source"])
            assertEquals("测试助手", voice.tags["companion"])
        } finally {
            scope.cancel()
        }
    }

    @Test fun calendarResourceKeysAreReadable() {
        val aliases = mapOf(
            "小米日历" to listOf("calendar_displayname_xiaomi", "xiaomi_calendar"),
            "华为日历" to listOf("calendar_displayname_huawei", "huawei_calendar"),
            "三星日历" to listOf("calendar_displayname_samsung", "My calendar"),
            "本机日历" to listOf("calendar_displayname_local", "local_calendar", "phone", "pc_sync",
                "calendar_displayname_oppo", "coloros_calendar", "calendar_displayname_vivo",
                "calendar_displayname_unknown")
        )
        aliases.forEach { (label, keys) ->
            keys.forEach { key -> assertEquals(key, label, humanizeCalendarName(key, "工作账号")) }
        }
    }

    @Test fun calendarNamesPreserveCustomLabelsAndHandleMissingData() {
        assertEquals("家庭 · 旅行", humanizeCalendarName(" 家庭 · 旅行 ", "phone"))
        assertEquals("小米日历", humanizeCalendarName("  ", " XIAOMI_CALENDAR "))
        assertEquals("本机日历", humanizeCalendarName(null, null))
    }

    @Test fun emptyWindowSeparatesOlderUnreadItemsFromSetupGuidance() {
        val digest = LocalDigestComposer.compose(emptyList())
        val inbox = LocalDigestComposer.forInbox(digest, 7)
        assertEquals(0, inbox.itemCount)
        assertTrue(inbox.bullets.isEmpty())
        assertEquals("最近 12 小时暂无新动态，下方有 7 条更早待处理", inbox.headline)
        assertFalse(LocalDigestComposer.forInbox(digest, 0).headline.contains("更早"))
        assertEquals(1, digest.bullets.size)
    }

    @Test fun actualDigestPointsSurviveButBlankRowsDoNotCreateAToggle() {
        val recent = Digest("近期动态", listOf(" ", "今天开会"), itemCount = 2, mode = "CLOUD")
        assertEquals(recent.copy(bullets = listOf("今天开会")), LocalDigestComposer.forInbox(recent, 8))
        assertTrue(LocalDigestComposer.forInbox(recent.copy(bullets = listOf(" ")), 2).bullets.isEmpty())
    }
}
