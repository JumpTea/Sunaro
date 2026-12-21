// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.store

import java.net.InetAddress
import java.net.UnknownHostException
import okhttp3.Dns

/** Retry only name resolution during process startup. Never replay an HTTP request. */
internal class StartupDns(
    private val resolver: Dns = Dns.SYSTEM,
    private val uptimeMs: () -> Long = { android.os.SystemClock.elapsedRealtime() - android.os.Process.getStartElapsedRealtime() },
    private val waitMs: (Long) -> Unit = { Thread.sleep(it) }
) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        try {
            return resolver.lookup(hostname)
        } catch (error: UnknownHostException) {
            if (!isDeepSeekHost(hostname) || uptimeMs() > 6000L) throw error
            try {
                waitMs(2200L)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw error
            }
            return resolver.lookup(hostname)
        }
    }

    // ASCII-only case-insensitive match: Unicode equals(ignoreCase = true) folds lookalikes
    // such as U+017F, U+0131 and U+212A onto "api.deepseek.com".
    private fun isDeepSeekHost(hostname: String): Boolean {
        if (hostname.length != DEEPSEEK_HOST.length) return false
        for (i in hostname.indices) {
            val c = hostname[i]
            if (c.code >= 128) return false
            val lower = if (c in 'A'..'Z') (c.code + 32).toChar() else c
            if (lower != DEEPSEEK_HOST[i]) return false
        }
        return true
    }

    private companion object {
        const val DEEPSEEK_HOST = "api.deepseek.com"
    }
}
