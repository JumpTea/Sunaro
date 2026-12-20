// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.brain

import io.sunaro.app.core.store.CoreHttp
import io.sunaro.app.core.store.SecretStore
import io.sunaro.app.core.store.awaitResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject

object DeepSeekAccount {
    const val ENDPOINT = "https://api.deepseek.com"
    fun official(url: String) = url.trim().trimEnd('/') in setOf(ENDPOINT, "$ENDPOINT/v1", "$ENDPOINT/chat/completions", "$ENDPOINT/v1/chat/completions")

    private val modelId = Regex("deepseek-[a-z0-9]+(?:[.-][a-z0-9]+)*")
    internal fun supportsWhale(config: BrainConfig) = official(config.endpoint) && modelId.matches(config.model)

    suspend fun balance(secrets: SecretStore, current: () -> BrainConfig): String = withContext(Dispatchers.IO) {
        val (config, key) = apiCredentials(current, null, secrets::get)
        require(official(config.endpoint) && key.isNotBlank())
        val request = Request.Builder().url("$ENDPOINT/user/balance")
            .header("Authorization", "Bearer $key").build()
        CoreHttp.shared.newBuilder().followRedirects(false).build().newCall(request).awaitResponse().use {
            check(it.isSuccessful)
            val rows = JSONObject(requireNotNull(it.body).string()).getJSONArray("balance_infos")
            (0 until rows.length()).joinToString(" · ") { i ->
                val row = rows.getJSONObject(i)
                row.getString("currency") + " " + row.getString("total_balance")
            }
        }
    }
}
