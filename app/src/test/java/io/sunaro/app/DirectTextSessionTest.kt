// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.brain.ChatLine
import io.sunaro.app.core.brain.ChatRole
import io.sunaro.app.core.voice.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class DirectTextSessionTest {
    private val text = listOf(ToolSurface.CHAT_TEXT, ToolSurface.NIM_TEXT)

    private suspend fun DirectTextSession.awaitResult() {
        history.first { it.isEmpty() || it.last().answer != null }
    }

    @Test fun bothTextComposersConsumeTheOriginalOnceAndOnlyProjectLocalResults() = runBlocking {
        for (surface in text) {
            val inbox = ToolInbox()
            val direct = DirectTextSession(this, inbox.router(), surface, { true }, { true })
            val ordinary = ChatLine(role = ChatRole.USER, text = "你好")
            assertFalse(direct.handles("我想做一个网站"))
            assertTrue(direct.handles("查看林然的邮件"))
            assertTrue(direct.submit("查看林然的邮件", ordinary.id))
            assertTrue(direct.busy)
            assertFalse(direct.submit("查看林然的邮件"))
            direct.awaitResult()
            assertFalse(direct.busy)
            assertTrue(direct.history.value.single().answer.orEmpty().contains("Invitation"))
            val reply = "回复林然，说我三点到"
            assertTrue(direct.submit(reply, ordinary.id))
            assertFalse(direct.submit(reply, ordinary.id))
            direct.awaitResult()
            assertEquals(1, inbox.sent.size)
            val after = ChatLine(role = ChatRole.USER, text = "好的")
            val original = listOf(ordinary, after)
            val view = direct.history.value.inChat(original)
            assertEquals(6, view.size)
            assertSame(ordinary, view.first())
            assertSame(after, view.last())
            assertTrue(view.subList(1,5).all { "localOnly" in it.tags && "tool" in it.tags })
            assertEquals(reply, view[3].text)
            assertEquals(2, original.size)
            direct.close()
            assertTrue(direct.history.value.isEmpty())
            assertFalse(direct.submit(reply))
        }
    }

    @Test fun cancellationLockAndOwnerLossRejectEvenQueuedWritesAndForgetRows() = runBlocking {
        for (surface in text) for (loss in 0..2) {
            val inbox = ToolInbox()
            var current = true
            var unlocked = true
            val direct = DirectTextSession(this, inbox.router(), surface, { unlocked }, { current })
            assertTrue(direct.submit("查看林然的邮件"))
            direct.awaitResult()
            assertTrue(direct.submit("回复林然，说我三点到"))
            when (loss) {
                0 -> current = false
                1 -> unlocked = false
                else -> direct.close()
            }
            direct.awaitResult()
            assertTrue(inbox.sent.isEmpty())
            assertTrue(direct.history.value.isEmpty())
            assertFalse(direct.busy)
        }
    }

    @Test fun originalUnsafeSpacingAndInlineEditorsCannotBeReinterpretedAsSends() = runBlocking {
        val inbox = ToolInbox()
        val direct = DirectTextSession(this, inbox.router(), ToolSurface.CHAT_TEXT, { true }, { true })
        assertFalse(direct.handles("打开邮箱"))
        assertTrue(direct.handles("打开微信"))
        assertTrue(direct.submit("查看林然的邮件"))
        direct.awaitResult()
        assertTrue(direct.submit("\n回复林然，说我三点到"))
        direct.awaitResult()
        assertTrue(inbox.sent.isEmpty())
        assertFalse(direct.submit("随便聊聊"))
        assertFalse(direct.busy)
    }
}
