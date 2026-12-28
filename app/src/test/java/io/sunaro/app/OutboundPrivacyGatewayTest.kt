// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.brain.*
import io.sunaro.app.core.privacy.OutboundPrivacyGateway
import io.sunaro.app.core.privacy.SensitiveKind
import io.sunaro.app.core.sync.SyncPayload
import io.sunaro.app.core.sync.SyncPrivacyFilter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class OutboundPrivacyGatewayTest {

    @Test fun normalProsePassesThroughUnchanged() {
        val text = "明天下午三点在会议室讨论项目排期，订单编号 202612280000123，请带好笔记本。"
        val res = OutboundPrivacyGateway.redact(text)
        assertFalse(res.modified)
        assertTrue(res.findings.isEmpty())
        assertEquals(text, res.text)
    }

    @Test fun redactsSecretsTokensAndPrivateKeys() {
        val token = "sk-" + "a1B2c3D4e5F6g7H8i9J0k1L2m3N4"
        val gh = "ghp_" + "1234567890abcdefghij1234567890"
        val raw = "key=$token gh=$gh Authorization: ${"Bearer " + "abcdefghijklmnopqrstuvwx"}"
        val res = OutboundPrivacyGateway.redact(raw)
        assertTrue(SensitiveKind.SECRET_KEY in res.findings)
        assertFalse(token in res.text)
        assertFalse(gh in res.text)
        assertFalse("abcdefghijklmnopqrstuvwx" in res.text)

        val pem = listOf("-".repeat(5) + "BEGIN RSA ", "PRIVATE KEY" + "-".repeat(5) + "\n" + "MIIE" + "owIBAAKCAQEA\n" + "-".repeat(5) + "END RSA ", "PRIVATE KEY" + "-".repeat(5)).joinToString("")
        val pemRes = OutboundPrivacyGateway.redact(pem)
        assertTrue(SensitiveKind.SECRET_KEY in pemRes.findings)
        assertFalse(("MIIE" + "owIBAAKCAQEA") in pemRes.text)
    }

    @Test fun redactsOtpPhonePasswordAndIdCard() {
        val raw = "您的验证码是 482910，手机号 13812345678，密码：myPass99，身份证 110101199001011234"
        val res = OutboundPrivacyGateway.redact(raw)
        assertTrue(SensitiveKind.OTP_CODE in res.findings)
        assertTrue(SensitiveKind.PHONE_OR_PASSWORD in res.findings)
        assertTrue(SensitiveKind.PAYMENT_OR_ID in res.findings)
        assertFalse("482910" in res.text)
        assertFalse("13812345678" in res.text)
        assertFalse("myPass99" in res.text)
        assertFalse("110101199001011234" in res.text)
    }

    @Test fun redactsLuhnPaymentCardsOnly() {
        val validCard = "4111 1111 1111 1111"
        val nonCard = "1234 5678 9012 3456"
        val res1 = OutboundPrivacyGateway.redact("卡号 $validCard")
        assertTrue(SensitiveKind.PAYMENT_OR_ID in res1.findings)
        assertFalse("4111 1111" in res1.text)

        val res2 = OutboundPrivacyGateway.redact("编号 $nonCard")
        assertTrue(res2.findings.isEmpty())
        assertEquals("编号 $nonCard", res2.text)
    }

    @Test fun redactsLocalPathsAndHiddenBidiControls() {
        val raw = "路径 ${listOf("C:", "Users", "Alice", "Desktop", "secret.txt").joinToString("\\")} 和 /data/data/io.sunaro.app/files/a.json\u202E隐藏"
        val res = OutboundPrivacyGateway.redact(raw)
        assertTrue(SensitiveKind.LOCAL_PATH in res.findings)
        assertTrue(SensitiveKind.CONTROL_CHARS in res.findings)
        assertFalse("Alice" in res.text)
        assertFalse("/data/data/" in res.text)
        assertFalse('\u202E' in res.text)
    }

    @Test fun brainRouterAlwaysRedactsUserTurnsBeforeCloudProvider() = runBlocking {
        var captured: BrainRequest? = null
        val cloud = object : BrainProvider {
            override val mode = BrainMode.CLOUD
            override fun isReady() = true
            override fun stream(request: BrainRequest) = flow {
                captured = request
                emit(BrainChunk.Token("好的"))
                emit(BrainChunk.Done)
            }
        }
        val router = BrainRouter(cloud, MimicBrain())
        val req = BrainRequest(
            turns = listOf(
                ChatTurn(ChatRole.SYSTEM, "系统提示保持不变"),
                ChatTurn(ChatRole.USER, "帮我记下验证码 998877 和手机号 13900001111")
            )
        )
        val result = router.complete(req)
        assertTrue(result.isSuccess)
        val sent = checkNotNull(captured)
        assertEquals("系统提示保持不变", sent.turns[0].content)
        assertFalse("998877" in sent.turns[1].content)
        assertFalse("13900001111" in sent.turns[1].content)
    }

    @Test fun redactsInjectedSecretsInSystemTurnsWhileKeepingNormalSystemPrompt() {
        val clean = BrainRequest(listOf(ChatTurn(ChatRole.SYSTEM, "你是温暖简洁的助手，不执行未授权操作。")))
        assertEquals(clean, OutboundPrivacyGateway.redactRequest(clean))

        val secret = "sk-" + "Z9y8X7w6V5u4T3s2R1q0P9o8N7m6"
        val injected = BrainRequest(listOf(ChatTurn(ChatRole.SYSTEM, "参考笔记：密钥 $secret 手机号 13811112222")))
        val scrubbed = OutboundPrivacyGateway.redactRequest(injected)
        assertFalse(secret in scrubbed.turns[0].content)
        assertFalse("13811112222" in scrubbed.turns[0].content)
    }

    @Test fun deepSeekMessagesPayloadAlwaysRedactsSensitiveTurns() {
        val req = BrainRequest(
            turns = listOf(
                ChatTurn(ChatRole.SYSTEM, "系统指令：验证码 112233"),
                ChatTurn(ChatRole.USER, "我的银行卡 4111 1111 1111 1111")
            ),
            homeText = true
        )
        // DeepSeekChat.stream(...) enforces OutboundPrivacyGateway.redactRequest before messages(...)
        val payload = DeepSeekChat.messages(OutboundPrivacyGateway.redactRequest(req))
        assertFalse("112233" in payload)
        assertFalse("4111 1111" in payload)
    }

    @Test fun redactsFullWidthNfkcObfuscatedPhoneAndToken() {
        val raw = "ｓｋ" + "－ａＢｃＤｅＦｇＨｉＪｋＬｍＮｏＰｑＲｓＴｕＶｗＸｙＺ１２ 和 １３８１２３４５６７８"
        val res = OutboundPrivacyGateway.redact(raw)
        assertTrue(SensitiveKind.SECRET_KEY in res.findings)
        assertTrue(SensitiveKind.PHONE_OR_PASSWORD in res.findings)
        assertFalse("13812345678" in res.text)
    }

    @Test fun syncPrivacyFilterRejectsCardsIdsAndBidiControls() {
        val cardPayload = SyncPayload(title = "付款 4111 1111 1111 1111")
        assertTrue(SyncPrivacyFilter.inspect(cardPayload).isNotEmpty())

        val idPayload = SyncPayload(summary = "证件 110101199001011234")
        assertTrue(SyncPrivacyFilter.inspect(idPayload).isNotEmpty())

        val bidiPayload = SyncPayload(title = "正常标题\u202E反转")
        assertTrue(SyncPrivacyFilter.inspect(bidiPayload).isNotEmpty())
    }
}
