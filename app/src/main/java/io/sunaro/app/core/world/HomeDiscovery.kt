// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.world

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Parse before displaying. The exact normalized URL the user chooses is the one the adapter uses. */
internal fun secureHomeAddress(raw: String): String? {
    val input = raw.trim()
    val explicitHttps = input.startsWith("https://", ignoreCase = true)
    val looksLikeScheme = explicitHttps || "://" in input ||
        input.startsWith("http:", ignoreCase = true) || input.startsWith("https:", ignoreCase = true)
    if (input.isBlank() || input.length > 1024 || input.any { it.isWhitespace() || it.isISOControl() } ||
        '@' in input || '\\' in input || (looksLikeScheme && !explicitHttps)) return null
    val endpoint = (if (explicitHttps) input else "https://$input").toHttpUrlOrNull() ?: return null
    if (!endpoint.isHttps || endpoint.query != null || endpoint.fragment != null ||
        endpoint.username.isNotEmpty() || endpoint.password.isNotEmpty()) return null
    return endpoint.toString().trimEnd('/')
}

internal data class HomeDiscovery(val addresses: List<String> = emptyList(), val plain: Boolean = false)

internal fun homeOffers(properties: Map<String, ByteArray>): HomeDiscovery {
    val advertised = listOf("internal_url", "base_url", "external_url").mapNotNull {
        properties[it]?.decodeToString()?.trim()
    }
    return HomeDiscovery(
        advertised.filter { it.startsWith("https://", ignoreCase = true) }
            .mapNotNull(::secureHomeAddress).distinct(),
        advertised.any { it.startsWith("http://", ignoreCase = true) }
    )
}

/**
 * Only DNS-SD. Advertisements are untrusted suggestions, never destinations for a stored token.
 * The picker owns the timeout and cancels the whole flow on stop, selection or leaving the screen.
 */
@Suppress("DEPRECATION")
internal fun nearbyHomes(context: Context) = callbackFlow<HomeDiscovery> {
    val nsd = context.applicationContext.getSystemService(NsdManager::class.java)
        ?: throw IllegalStateException()
    val listener = object : NsdManager.DiscoveryListener {
        private val queue = ArrayDeque<NsdServiceInfo>()
        private val seen = mutableSetOf<String>()
        private var active = true
        private var resolving = false

        @Synchronized
        override fun onServiceFound(info: NsdServiceInfo) {
            if (!active || seen.size >= 12 || !seen.add(info.serviceName)) return
            queue.addLast(info)
            next()
        }

        @Synchronized
        private fun next() {
            if (!active || resolving) return
            val service = queue.removeFirstOrNull() ?: return
            resolving = true
            val resolver = object : NsdManager.ResolveListener {
                override fun onServiceResolved(info: NsdServiceInfo) {
                    val record = runCatching { homeOffers(info.attributes) }.getOrNull()
                    if (record != null) trySend(record)
                    finished()
                }

                override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) = finished()
            }
            try {
                nsd.resolveService(service, resolver)
            } catch (_: RuntimeException) {
                close(IllegalStateException())
            }
        }

        @Synchronized
        private fun finished() {
            resolving = false
            next()
        }

        @Synchronized
        fun stop() {
            active = false
            queue.clear()
        }

        override fun onStartDiscoveryFailed(type: String, errorCode: Int) { close(IllegalStateException()) }
        override fun onDiscoveryStarted(type: String) = Unit
        override fun onServiceLost(info: NsdServiceInfo) = Unit
        override fun onStopDiscoveryFailed(type: String, errorCode: Int) { close() }
        override fun onDiscoveryStopped(type: String) { close() }
    }
    nsd.discoverServices("_home-assistant._tcp.", NsdManager.PROTOCOL_DNS_SD, listener)
    awaitClose {
        listener.stop()
        runCatching { nsd.stopServiceDiscovery(listener) }
    }
}
