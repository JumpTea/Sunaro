// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.brain

import io.sunaro.app.core.store.JsonStore
import java.text.Normalizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Display hints only. Never infer a model's capabilities, trust or authorization from a logo. */
enum class ModelBrand(val label: String) {
    OPENAI("OpenAI"),
    DEEPSEEK("DeepSeek"),
    CLAUDE("Claude"),
    GEMINI("Gemini"),
    GEMMA("Gemma"),
    GROK("Grok"),
    QWEN("通义千问"),
    KIMI("Kimi"),
    DOUBAO("豆包"),
    ZHIPU("智谱 GLM"),
    META("Llama"),
    HUNYUAN("腾讯混元"),
    MINIMAX("MiniMax"),
    MISTRAL("Mistral"),
    PERPLEXITY("Perplexity"),
    SPARK("讯飞星火"),
    STEPFUN("阶跃星辰"),
    WENXIN("文心一言"),
    COHERE("Cohere"),
    OLLAMA("Ollama"),
    OPENROUTER("OpenRouter"),
    SILICONCLOUD("硅基流动"),
    UNKNOWN("AI");

    companion object {
        fun resolve(config: BrainConfig, deepSeekAccount: Boolean = false): ModelBrand {
            if (deepSeekAccount) return DEEPSEEK
            // Prefer the model over its gateway. Do not expose raw endpoints or user-defined IDs.
            val model = config.model.trim().lowercase().substringAfterLast('/').removePrefix("ft:")
            fun prefix(vararg ids: String) = ids.any { id ->
                model.startsWith(id) && (model.length == id.length || !model[id.length].isLetter())
            }
            return when {
                prefix("deepseek", "deepseekchat") -> DEEPSEEK
                prefix("gpt", "chatgpt", "o1", "o3", "o4", "openai") -> OPENAI
                prefix("claude") -> CLAUDE
                prefix("gemini") -> GEMINI
                prefix("gemma") -> GEMMA
                prefix("grok") -> GROK
                prefix("qwen", "qwq", "qvq") -> QWEN
                prefix("kimi", "moonshot") -> KIMI
                prefix("doubao") -> DOUBAO
                prefix("glm", "chatglm") -> ZHIPU
                prefix("llama", "meta-llama") -> META
                prefix("hunyuan") -> HUNYUAN
                prefix("minimax", "abab") -> MINIMAX
                prefix("mistral", "codestral", "pixtral", "ministral", "mixtral", "devstral") -> MISTRAL
                prefix("sonar") -> PERPLEXITY
                prefix("spark") -> SPARK
                prefix("step", "stepfun") -> STEPFUN
                prefix("ernie") -> WENXIN
                prefix("command-r", "command-a") -> COHERE
                else -> when (config.endpoint.toHttpUrlOrNull()?.host) {
                    "api.deepseek.com" -> DEEPSEEK
                    "api.openai.com" -> OPENAI
                    "api.anthropic.com" -> CLAUDE
                    "generativelanguage.googleapis.com" -> GEMINI
                    "api.x.ai" -> GROK
                    "dashscope.aliyuncs.com", "dashscope-intl.aliyuncs.com" -> QWEN
                    "api.moonshot.cn", "api.moonshot.ai" -> KIMI
                    "open.bigmodel.cn", "api.z.ai" -> ZHIPU
                    "api.hunyuan.cloud.tencent.com" -> HUNYUAN
                    "api.minimax.chat", "api.minimax.io", "api.minimaxi.com" -> MINIMAX
                    "api.mistral.ai" -> MISTRAL
                    "api.perplexity.ai" -> PERPLEXITY
                    "spark-api-open.xf-yun.com" -> SPARK
                    "api.stepfun.com" -> STEPFUN
                    "api.cohere.com", "api.cohere.ai" -> COHERE
                    "ollama.com" -> OLLAMA
                    "openrouter.ai" -> OPENROUTER
                    "api.siliconflow.cn", "api.siliconflow.com" -> SILICONCLOUD
                    else -> UNKNOWN
                }
            }
        }
    }
}

data class ModelIdentity(val brand: ModelBrand = ModelBrand.UNKNOWN, val customName: String = "") {
    val label get() = customName.ifBlank { brand.label }
}

/** User-facing names are labels, never instructions or authorizations. */
internal fun normalizedLabel(name: String): String =
    Normalizer.normalize(name, Normalizer.Form.NFKC).trim().lowercase().filterNot(Char::isWhitespace)

internal fun validLabel(name: String): Boolean {
    if (name.isBlank() || name.length > 32 || name != name.trim() ||
        name.toByteArray().toString(Charsets.UTF_8) != name) return false
    var visible = false
    var i = 0
    while (i < name.length) {
        val cp = name.codePointAt(i)
        if (cp == '<'.code || cp == '>'.code || cp == 0x2800 || cp == 0x3164 || cp == 0xFFA0 ||
            cp in 0x115F..0x1160) return false
        when (Character.getType(cp)) {
            Character.CONTROL.toInt(), Character.FORMAT.toInt(), Character.LINE_SEPARATOR.toInt(),
            Character.PARAGRAPH_SEPARATOR.toInt(), Character.UNASSIGNED.toInt() -> return false
            Character.NON_SPACING_MARK.toInt(), Character.COMBINING_SPACING_MARK.toInt(),
            Character.ENCLOSING_MARK.toInt(), Character.SPACE_SEPARATOR.toInt() -> Unit
            else -> visible = true
        }
        i += Character.charCount(cp)
    }
    return visible
}

@Serializable
private data class AiLabel(val name: String)

/** A local display preference, separate from exported themes and model prompts. */
internal class AiDisplayName(private val store: JsonStore) {
    private val lock = Mutex()
    private val state = MutableStateFlow(load())
    val name = state.asStateFlow()

    private fun load(): String {
        val current = store.read(KEY, AiLabel.serializer())
        if (current != null) {
            if (store.exists(LEGACY)) store.delete(LEGACY)
            return current.name.takeIf(::validLabel).orEmpty()
        }
        if (store.exists(KEY)) return ""
        val old = store.read(LEGACY, String.serializer())?.trim() ?: return ""
        val display = old.takeIf(::validLabel).orEmpty()
        if (store.write(KEY, AiLabel.serializer(), AiLabel(display))) store.delete(LEGACY)
        return display
    }

    suspend fun save(input: String): Boolean = withContext(Dispatchers.IO) {
        val next = input.trim()
        if (next.isNotEmpty() && !validLabel(next)) return@withContext false
        lock.withLock {
            if (!store.write(KEY, AiLabel.serializer(), AiLabel(next))) return@withLock false
            if (store.exists(LEGACY)) store.delete(LEGACY)
            state.value = next
            true
        }
    }

    private companion object {
        const val KEY = "ai_display"
        const val LEGACY = "companion_name"
    }
}
