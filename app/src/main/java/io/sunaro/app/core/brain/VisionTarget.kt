// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.brain

import io.sunaro.app.core.letters.LetterTarget
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** One reviewed destination. Only the public origin and model are shown to the user. */
class VisionTarget private constructor(
    private val url: String,
    val origin: String,
    val model: String,
    internal val dispatchId: String,
    private val login: Any? = null
) {
    val isAccount get() = login != null
    val isDeepSeek get() = origin == DEEPSEEK
    fun matches(other: VisionTarget?): Boolean =
        other != null && url == other.url && model == other.model && login === other.login

    companion object {
        const val DEEPSEEK = "https://api.deepseek.com"
        const val FLASH = "deepseek-flash"

        internal fun account(login: Any) =
            VisionTarget("$DEEPSEEK/anthropic/v1/messages", DEEPSEEK, FLASH, LetterTarget.ACCOUNT, login)

        fun from(config: BrainConfig): VisionTarget? {
            val url = config.endpoint.trim().trimEnd('/').toHttpUrlOrNull() ?: return null
            val model = config.model.trim()
            if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty() ||
                url.query != null || url.fragment != null || model.isBlank()
            ) return null
            val host = url.host.trimEnd('.')
            if (host.isEmpty()) return null
            val normalized = if (host == url.host) url else url.newBuilder().host(host).build()
            val origin = normalized.newBuilder().encodedPath("/").build().toString().trimEnd('/')
            if (origin == DEEPSEEK && model !in setOf(FLASH, "deepseek-v4-flash-vision-exp")) return null
            return VisionTarget(normalized.toString(), origin, model, LetterTarget.api(config)?.id ?: return null)
        }
    }
}
