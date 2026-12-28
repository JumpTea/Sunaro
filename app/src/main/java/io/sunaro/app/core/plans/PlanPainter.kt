// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.plans

import android.graphics.BitmapFactory
import io.sunaro.app.core.privacy.OutboundPrivacyGateway
import io.sunaro.app.core.store.CoreHttp
import io.sunaro.app.core.store.CoreJson
import io.sunaro.app.core.store.SecretStore
import io.sunaro.app.core.store.awaitResponse
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.Base64
import java.util.concurrent.TimeUnit

/** A finite vocabulary keeps names, addresses, times and user instructions out of image requests. */
internal enum class PlanScene(val motif: String, val terms: Regex) {
    COAST("海湾、白帆与潮水", Regex("海边|海岛|海滩|海岸|帆船|厦门|三亚|潜水|洱海|沙滩|beach|coast", RegexOption.IGNORE_CASE)),
    BOOKS("摊开的书、铅笔和窗前的树影", Regex("阅读|学习|英语|备考|考试|复习|读书|课程|论文|写作|study|reading", RegexOption.IGNORE_CASE)),
    TRAIL("蜿蜒的跑道与远山", Regex("锻炼|健身|跑步|跑马|骑行|马拉松|训练|运动|workout|running", RegexOption.IGNORE_CASE)),
    CITY("层叠的楼宇与一扇亮灯的窗", Regex("上海|北京|城市|东京|工作|开发|项目|产品|上线|部署|编程|项目|会议|project|release", RegexOption.IGNORE_CASE)),
    GARDEN("嫩叶、花朵与陶盆", Regex("花园|种植|健康|饮食|做饭|食谱|烹饪|生活|收纳|家务|家居|garden|meal", RegexOption.IGNORE_CASE)),
    PEAKS("山峦、松林与一条蜿蜒的河流", Regex("旅行|出游|旅游|山|云南|徒步|露营|自驾|出行|行程|trip|hike", RegexOption.IGNORE_CASE)),
    HORIZON("湖畔、远山与一只纸飞机", Regex("(?!)"))
}

internal data class PlanArt(val scene: PlanScene, val evening: Boolean, val seed: Int, val accent: String) {
    val prompt get() = "横幅无字纸本插画，温暖的水彩和剪纸层次，${if (evening) "暮色微光" else "清晨柔光"}，${scene.motif}，$accent。画面留白，无人物、文字或标志。"
    companion object {
        fun from(text: String): PlanArt {
            val matched = PlanScene.entries.filter { it.terms.containsMatchIn(text) }
            val accent = when {
                "雪" in text || "冬" in text -> "山顶积雪"
                "樱花" in text || "春" in text -> "春日花瓣"
                "秋" in text -> "金色秋叶"
                matched.size > 1 -> "远景点缀${matched[1].motif}"
                else -> "柔和云层"
            }
            return PlanArt(matched.firstOrNull() ?: PlanScene.HORIZON,
                Regex("夜晚|日落|黄昏|傍晚|晚间|夜景|星空").containsMatchIn(text), text.hashCode(), accent)
        }
    }
}

@Serializable
private class PainterConfig(val endpoint: String, val model: String, val key: String)

internal class PlanPainter(private val secrets: SecretStore) {
    private val slot = "plan-illustration-provider"
    @Volatile var generation = 0L
        private set
    private fun read() = secrets.readFresh(slot)?.let { runCatching { CoreJson.decodeFromString(PainterConfig.serializer(), it) }.getOrNull() }
    val model get() = read()?.model.orEmpty()
    private val client by lazy { CoreHttp.client(12, 100).newBuilder().followRedirects(false)
        .followSslRedirects(false).retryOnConnectionFailure(false).callTimeout(120, TimeUnit.SECONDS).build() }

    @Synchronized fun configure(endpoint: String, model: String, key: String): Boolean {
        val url = endpoint.trim().toHttpUrlOrNull() ?: return false
        if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null ||
            url.fragment != null || !url.encodedPath.endsWith("/images/generations") ||
            model.isBlank() || model.length > 128 || key.isBlank() || key.length > 2048 || key.any { it.code !in 33..126 }) return false
        val config = PainterConfig(url.toString(), model.trim(), key)
        if (!secrets.replaceSlot(slot, CoreJson.encodeToString(PainterConfig.serializer(), config))) return false
        generation++
        return true
    }
    @Synchronized fun disconnect(): Boolean {
        if (!secrets.replaceSlot(slot, null)) return false
        generation++
        return true
    }

    suspend fun draw(art: PlanArt, epoch: Long, current: () -> Boolean): String? {
        try {
            val config = read() ?: return null
            val json = buildJsonObject {
                put("model", config.model); put("prompt", OutboundPrivacyGateway.redact(art.prompt).text); put("n", 1)
                if (!config.model.startsWith("gpt-image")) put("response_format", "b64_json")
            }
            val request = Request.Builder().url(config.endpoint).header("Authorization", "Bearer ${config.key}")
                .post(json.toString().toRequestBody("application/json".toMediaType())).build()
            val response = client.newCall(request).awaitResponse { submit -> synchronized(this) {
                if (epoch != generation || !current()) false else { submit(); true }
            } }
            return response.use {
                if (!it.isSuccessful || epoch != generation || !current()) return null
                val source = it.body?.source() ?: return null
                if (source.request(8L * 1024 * 1024 + 1)) return null
                val data = CoreJson.parseToJsonElement(source.readUtf8()).jsonObject["data"]?.jsonArray ?: return null
                val encoded = data.firstOrNull()?.jsonObject?.get("b64_json")?.jsonPrimitive?.content ?: return null
                val bytes = Base64.getDecoder().decode(encoded)
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                encoded.takeIf { bounds.outWidth in 64..4096 && bounds.outHeight in 64..4096 &&
                    bounds.outMimeType in setOf("image/png", "image/jpeg", "image/webp") }
            }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { return null }
    }
}
