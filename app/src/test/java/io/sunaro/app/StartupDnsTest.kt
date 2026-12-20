// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.store.StartupDns
import java.net.InetAddress
import java.net.UnknownHostException
import okhttp3.Dns
import org.junit.Assert.*
import org.junit.Test

class StartupDnsTest {
    private class Resolver : Dns {
        var calls = 0
        var recover = true
        override fun lookup(hostname: String): List<InetAddress> {
            calls++
            if (calls == 1 || !recover) throw UnknownHostException()
            return listOf(InetAddress.getLoopbackAddress())
        }
    }

    @Test fun onlyRetriesEarlyDeepSeekLookupBeforeRequest() {
        val resolver = Resolver()
        var waited = 0L
        val dns = StartupDns(resolver, { 150L }) { waited += it }
        assertTrue(dns.lookup("api.deepseek.com").single().isLoopbackAddress)
        assertEquals(2200L, waited)
        assertEquals(2, resolver.calls)
    }

    @Test fun boundedAndScoped() {
        for ((time, host, expected) in listOf(
            Triple(100L, "api.deepseek.com", 2),
            Triple(100L, "api.deepseek.com.invalid", 1),
            Triple(7000L, "api.deepseek.com", 1)
        )) {
            val resolver = Resolver().apply { recover = false }
            val dns = StartupDns(resolver, { time }) {}
            assertTrue(runCatching { dns.lookup(host) }.exceptionOrNull() is UnknownHostException)
            assertEquals(expected, resolver.calls)
        }
    }
}
