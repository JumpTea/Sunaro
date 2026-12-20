// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.voice

import kotlinx.serialization.Serializable

@Serializable
enum class VoiceVendor(val label: String) {
    DEEPSEEK("DeepSeek 工具接口"),
    OPENAI_COMPAT("OpenAI 兼容接口"),
    SYSTEM_NATIVE("Android 系统原生")
}

@Serializable
data class VoiceConfig(
    val asrVendor: VoiceVendor = VoiceVendor.DEEPSEEK,
    val asrEndpoint: String = DEFAULT_DEEPSEEK_ASR,
    val asrModel: String = "whisper-1",
    val ttsVendor: VoiceVendor = VoiceVendor.DEEPSEEK,
    val ttsEndpoint: String = DEFAULT_DEEPSEEK_TTS,
    val ttsVoice: String = "stella",
    val ttsModel: String = "tts-1",
    /** 官方 OpenAI TTS 迁移后的 Realtime 模型；第三方兼容端点忽略此字段。 */
    val ttsRealtimeModel: String = VoiceEndpoints.DEFAULT_OPENAI_REALTIME_MODEL,
    val fullDuplex: Boolean = false,
    // Existing serialized voice settings lack this field. Preserve their manual mode.
    val smartDuplex: Boolean = false,
    val vadSilenceMs: Int = 680,
    val autoFallbackSystem: Boolean = true,
    val accountVoice: Boolean = false,
    val quickReply: Boolean = false,
    // Older releases saved a bare key. After the first explicit service edit, only
    // encrypted values carrying their own HTTPS origin may be used.
    val boundVoiceKeys: Boolean = false,
    val preferAccount: Boolean = true
) {
    val endPauseMs: Int get() = if (quickReply) 500 else vadSilenceMs.coerceIn(500, 3000)
    val usesOfficialOpenAiTts: Boolean
        get() = VoiceEndpoints.ttsTransport(this) == VoiceTransport.OPENAI_REALTIME

    /** A named service or explicit local vendor wins over automatic account routing. */
    internal fun routed(accountReady: Boolean, officialOpenAi: Boolean = false): VoiceConfig {
        if (accountVoice || boundVoiceKeys || asrVendor != VoiceVendor.DEEPSEEK ||
            ttsVendor != VoiceVendor.DEEPSEEK || asrEndpoint != DEFAULT_DEEPSEEK_ASR ||
            ttsEndpoint != DEFAULT_DEEPSEEK_TTS) return this
        if (accountReady && preferAccount) return copy(accountVoice = true)
        if (officialOpenAi) return copy(
            asrVendor = VoiceVendor.OPENAI_COMPAT,
            ttsVendor = VoiceVendor.OPENAI_COMPAT,
            asrEndpoint = VoiceEndpoints.OPENAI_V1,
            ttsEndpoint = VoiceEndpoints.OPENAI_V1,
            asrModel = VoiceEndpoints.DEFAULT_OPENAI_ASR_MODEL,
            ttsModel = "gpt-4o-mini-tts", // 保留旧字段兼容，仅作显示/历史兼容
            ttsRealtimeModel = VoiceEndpoints.DEFAULT_OPENAI_REALTIME_MODEL,
            ttsVoice = VoiceEndpoints.DEFAULT_OPENAI_VOICE,
            boundVoiceKeys = true
        )
        return this
    }

    companion object {
        const val DEFAULT_DEEPSEEK_ASR = "https://api.deepseek.com/v1/tools/asr"
        const val DEFAULT_DEEPSEEK_TTS = "https://api.deepseek.com/v1/tools/tts"
    }
}
