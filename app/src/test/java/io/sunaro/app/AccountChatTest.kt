// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.brain.*
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test

class AccountChatTest {
    private class Provider(val name: String) : BrainProvider {
        override val mode = BrainMode.CLOUD
        var ready = true
        var calls = 0
        override fun isReady() = ready
        override fun stream(request: BrainRequest) = flowOf(BrainChunk.Token(name), BrainChunk.Done).also { calls++ }
    }
    private val chat = BrainRequest(listOf(ChatTurn(ChatRole.USER, "你好")), homeText = true)

    @Test fun textOnlyNoFallbackAfterLogout() = runBlocking {
        val primary = Provider("api")
        val account = Provider("account")
        val router = BrainRouter(primary, MimicBrain(), account)
        assertEquals("account",router.complete(chat).getOrThrow())
        assertEquals("api",router.complete(chat.copy(homeText=false)).getOrThrow())
        assertEquals("api",router.complete(chat.copy(homeText=false,purpose=BrainPurpose.MEMORY_DREAM)).getOrThrow())
        account.ready = false
        assertTrue(router.stream(chat).toList().single() is BrainChunk.Error)
        assertEquals(1,account.calls)
        assertEquals(2,primary.calls)
    }

    @Test fun accountMessagesExcludeImagesNonChatAndGreetings() {
        val turns = listOf(ChatTurn(ChatRole.SYSTEM,"test"),ChatTurn(ChatRole.ASSISTANT,"welcome")) + chat.turns
        val payload = DeepSeekChat.messages(chat.copy(turns=turns))
        assertFalse(payload.contains("welcome"))
        assertTrue(payload.contains("你好"))
        assertTrue(runCatching { DeepSeekChat.messages(chat.copy(purpose=BrainPurpose.DIGEST)) }.isFailure)
        assertTrue(runCatching { DeepSeekChat.messages(chat.copy(homeText=false)) }.isFailure)
        assertTrue(runCatching { DeepSeekChat.messages(chat.copy(turns=listOf(
            ChatTurn(ChatRole.USER,"image",listOf(ImageAttachment(base64Data="test")))))) }.isFailure)
    }

    @Test fun walletAmountsRemainSeparateAndRejectInvalidData() {
        val sample = """{"code":0,"data":{"biz_code":0,"biz_data":{"normal_wallets":[{"currency":"CNY","balance":"1.23"}],"bonus_wallets":[{"currency":"USD","balance":"0E-16"}]}}}"""
        val wallets = parseWallets(sample)
        assertEquals(listOf(Wallet("CNY","1.23",false),Wallet("USD","0",true)),wallets)
        listOf("nan", "4E99999").forEach { value ->
            assertTrue(runCatching { parseWallets(sample.replace("1.23", value)) }.isFailure)
        }
        assertTrue(runCatching { parseWallets(sample.replace("CNY","OTHER")) }.isFailure)
    }

    @Test fun cloudDreamRequiresExplicitRouteAndNeverFallsThrough() = runBlocking {
        val api = Provider("api")
        val account = Provider("account")
        val router = BrainRouter(api,MimicBrain(),account)
        val dream = chat.copy(purpose=BrainPurpose.MEMORY_DREAM,homeText=false,accountDream=true)
        assertEquals("account",router.complete(dream).getOrThrow())
        assertTrue(DeepSeekChat.messages(dream).contains("你好"))
        assertTrue(router.complete(dream.copy(purpose=BrainPurpose.DIGEST)).isFailure)
        account.ready = false
        assertTrue(router.complete(dream).isFailure)
        assertEquals(0,api.calls)
    }

    @Test fun strictCatalogAndTextEvents() {
        assertTrue(DeepSeekChat.supportsFlash("""{"data":[{"id":"deepseek-flash"}]}"""))
        assertFalse(DeepSeekChat.supportsFlash("""{"data":[{"id":"other"}]}"""))
        assertFalse(DeepSeekChat.supportsFlash("""{"data":[{"id":"deepseek-flash","client_requirements":{"deepseek-harness":{"min_version":"9"}}}]}"""))
        assertEquals(BrainChunk.Token("ok"),DeepSeekChat.parseEvent("""{"type":"content_block_delta","delta":{"type":"text_delta","text":"ok"}}"""))
        assertNull(DeepSeekChat.parseEvent("""{"type":"content_block_delta","delta":{"type":"thinking_delta","thinking":"private"}}"""))
        assertEquals(BrainChunk.Done,DeepSeekChat.parseEvent("""{"type":"message_stop"}"""))
    }

    @Test fun accountTrafficCannotReachCustomEndpoints() {
        for (url in listOf("http://api.deepseek.com/models","https://api.deepseek.com:8080/models",
            "https://api.deepseek.com.invalid/models","https://api.deepseek.com/chat/completions",
            "https://api.deepseek.com/models?next=other","https://platform.deepseek.com/dsh/authorize")) {
            assertTrue(runCatching { DeepSeekBrowser.request(url.toHttpUrl(),"test") }.isFailure)
        }
        assertFalse(DeepSeekBrowser.client.followRedirects)
        assertFalse(DeepSeekBrowser.client.retryOnConnectionFailure)
    }
}
