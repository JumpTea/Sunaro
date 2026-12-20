// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.world

import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/** Check again after DNS and TLS, just before writing any credentials or commands. */
internal class HomeAttempt(private val current: () -> Boolean) {
    private val used = AtomicBoolean()

    fun claim(): Boolean = used.compareAndSet(false, true) && current()
}

/** HTTP follow-ups (for example 503 with Retry-After: 0) can replay even a GET webhook. */
internal fun OkHttpClient.homeCall(request: Request, current: () -> Boolean = { true }): Call {
    val attempt = HomeAttempt(current)
    return newBuilder().addNetworkInterceptor { chain ->
        if (!attempt.claim()) throw IOException("Stale or repeated home request")
        chain.proceed(chain.request())
    }.build().newCall(request)
}
