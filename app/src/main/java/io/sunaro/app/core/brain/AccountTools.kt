// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.brain

import io.sunaro.app.core.store.CoreJson
import io.sunaro.app.core.voice.NoSpeechDetected
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.ByteString

internal enum class AccountTool(val url: String) {
    ASR("https://api.deepseek.com/v1/tools/asr"),
    TTS("https://api.deepseek.com/v1/tools/tts"),
    BALANCE("https://platform.deepseek.com/api/v0/users/get_user_summary")
}

internal data class Wallet(val currency: String, val amount: String, val bonus: Boolean)

internal fun parseWallets(raw: String): List<Wallet> {
    val root = CoreJson.parseToJsonElement(raw).jsonObject
    if (root["code"]?.jsonPrimitive?.intOrNull == 40003) throw BrowserSignIn.Denied()
    check(root["code"]?.jsonPrimitive?.intOrNull == 0)
    val data = requireNotNull(root["data"]) { "missing data" }.jsonObject
    check(data["biz_code"]?.jsonPrimitive?.intOrNull == 0)
    val summary = requireNotNull(data["biz_data"]) { "missing biz_data" }.jsonObject
    return listOf("normal_wallets", "bonus_wallets").flatMap { name ->
        requireNotNull(summary[name]) { "missing $name" }.jsonArray.map { entry ->
            val row = entry.jsonObject
            val currency = requireNotNull(row["currency"]) { "missing currency" }.jsonPrimitive.content
            require(currency in setOf("CNY", "USD"))
            val amount = requireNotNull(row["balance"]) { "missing balance" }.jsonPrimitive.content
            require(amount.length <= 48)
            val value = amount.toBigDecimal()
            require(value.scale() in -32..32)
            Wallet(currency, value.stripTrailingZeros().toPlainString(), name == "bonus_wallets")
        }
    }
}

internal suspend fun DeepSeekChat.wallets() = tool(AccountTool.BALANCE) {
    parseWallets(it.peekBody(131072).string())
}

internal suspend fun DeepSeekChat.recognize(wav: ByteArray): String {
    require(wav.size in 44..8_388_608)
    val body = MultipartBody.Builder().setType(MultipartBody.FORM)
        .addFormDataPart("file","speech.wav",wav.toRequestBody("audio/wav".toMediaType())).build()
    return tool(AccountTool.ASR, body) {
        val result = CoreJson.parseToJsonElement(it.peekBody(65536).string()).jsonObject
        result["text"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf(String::isNotBlank)
            ?: throw NoSpeechDetected("未听清，请再说一次")
    }
}

internal suspend fun DeepSeekChat.speech(text: String, voice: String, receive: suspend (ByteString) -> Unit) {
    require(text.isNotBlank() && text.length <= 1500)
    val payload = buildJsonObject {
        put("voice_id", if (voice == "tide") voice else "stella")
        put("text", text)
        put("format", "pcm")
        put("filter_markdown", true)
    }.toString().toRequestBody("application/json".toMediaType())
    tool(AccountTool.TTS, payload) { response ->
        val body = checkNotNull(response.body)
        val type = body.contentType()?.toString()?.substringBefore(';')?.trim()?.lowercase()
        check(type in setOf("audio/pcm", "application/octet-stream", "audio/x-pcm"))
        val source = body.source()
        val buf = okio.Buffer()
        var bytes = 0L
        while (source.read(buf, 3840L) != -1L) {
            val aligned = buf.size - buf.size % 2
            bytes += aligned
            if (aligned > 0L) receive(buf.readByteString(aligned))
        }
        check(bytes > 0L && buf.exhausted())
    }
}
