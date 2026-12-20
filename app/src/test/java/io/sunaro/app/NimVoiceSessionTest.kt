// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.CoreSettingsRepository
import io.sunaro.app.core.brain.*
import io.sunaro.app.core.letters.*
import io.sunaro.app.core.session.SessionRepository
import io.sunaro.app.core.store.HistoryCipher
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import javax.crypto.KeyGenerator

class NimVoiceSessionTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun captionsAreTransientAndCancellationReleasesTheNextRound() = runBlocking {
        val key = KeyGenerator.getInstance("AES").generateKey()
        val store = JsonStore(folder.root, HistoryCipher { key })
        val settings = CoreSettingsRepository(store)
        val config = BrainConfig("https://fixture.invalid", "test")
        val access = LetterAccess().allowModel(LetterTarget.api(config)!!.id, 1)
        check(settings.update { it.copy(brain = config) })
        check(settings.update { it.copy(letters = access) })
        val gate = CompletableDeferred<Unit>()
        val first = CompletableDeferred<String>()
        val released = CompletableDeferred<Unit>()
        val fake = object : BrainProvider {
            override val mode = BrainMode.CLOUD
            override fun isReady() = true
            override fun stream(request: BrainRequest) = flow {
                try {
                    emit(BrainChunk.Token("<think>private</think>你好，很高兴和你一起讨论。"))
                    gate.await()
                    emit(BrainChunk.Token("第二句"))
                    emit(BrainChunk.Done)
                } finally {
                    released.complete(Unit)
                }
            }
        }
        val delivery = object : MailDelivery {
            override fun schedule(time: Long) = Unit
            override fun dismiss() = Unit
            override fun notifyUser() = Unit
        }
        val service = LetterBox(delivery, { "" }, { arrayOf("Nim") }, settings, store,
            BrainRouter(fake, MimicBrain()), SessionRepository(store), this)
        val voice = launch { service.voiceAnswer("你好", access) { first.complete(it) } }
        val caption = withTimeout(5000) { first.await() }
        assertFalse("private" in caption)
        assertTrue(caption.startsWith("你好"))
        voice.cancelAndJoin()
        assertTrue(released.isCompleted)
        assertFalse(service.busy.value)
        assertTrue(service.state.value.messages.none { !it.mine })
        service.recordCall("本机通话摘要").join()
        assertEquals("本机通话摘要", service.state.value.calls.single().summary)
        assertTrue(service.state.value.messages.none { it.text.contains("本机通话摘要") })
        val recipient = requireNotNull(ProjectRecipient.from(access, service.target()))
        assertTrue(service.continueChat("请继续", recipient))
        val live = withTimeout(5000) {
            while (service.live.value?.text.isNullOrEmpty()) delay(5)
            requireNotNull(service.live.value)
        }
        assertEquals(service.state.value.messages.last().time, live.at)
        assertFalse(live.text.contains("private"))
        gate.complete(Unit)
        withTimeout(5000) { while (service.busy.value) delay(5) }
        assertNull(service.live.value)
        val result = service.voiceAnswer("继续", access)
        assertTrue(result?.endsWith("第二句") == true)
        service.clear().join()
        assertTrue(service.state.value.calls.isEmpty())
        assertFalse(service.busy.value)
    }
}
