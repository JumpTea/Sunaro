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
            if (!hostname.equals("api.deepseek.com", ignoreCase = true) || uptimeMs() > 6000L) throw error
            try {
                waitMs(2200L)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw error
            }
            return resolver.lookup(hostname)
        }
    }
}
