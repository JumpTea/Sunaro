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

    private fun isModelChar(c: Char) = c in 'a'..'z' || c in '0'..'9'
    private fun matchesModelId(model: String): Boolean {
        val prefix = "deepseek-"
        if (!model.startsWith(prefix)) return false
        var i = prefix.length
        if (i >= model.length || !isModelChar(model[i])) return false
        i++
        while (i < model.length) {
            val c = model[i]
            when {
                isModelChar(c) -> i++
                c == '.' || c == '-' -> {
                    i++
                    if (i >= model.length || !isModelChar(model[i])) return false
                    i++
                }
                else -> return false
            }
        }
        return true
    }
    internal fun supportsWhale(config: BrainConfig) = official(config.endpoint) && matchesModelId(config.model)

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
