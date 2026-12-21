// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.world.DefaultLamp
import io.sunaro.app.core.world.DiscoveryFailure
import io.sunaro.app.core.world.DiscoveryIssue
import io.sunaro.app.core.world.HomeAccess
import io.sunaro.app.core.world.HomeAssistantConfig
import io.sunaro.app.core.world.HomeAuthorization
import io.sunaro.app.core.world.HomeAttempt
import io.sunaro.app.core.world.HomeGrant
import io.sunaro.app.core.world.HomeTemplate
import io.sunaro.app.core.world.LampOperation
import io.sunaro.app.core.world.LampSelection
import io.sunaro.app.core.world.NodeKind
import io.sunaro.app.core.world.PhysicalNode
import io.sunaro.app.core.world.SunaroActionDraft
import io.sunaro.app.core.world.WorldProtocol
import io.sunaro.app.core.world.canControlLight
import io.sunaro.app.core.world.describeAction
import io.sunaro.app.core.world.eligibleForDefault
import io.sunaro.app.core.world.exampleLamp
import io.sunaro.app.core.world.homeCall
import io.sunaro.app.core.world.homeOffers
import io.sunaro.app.core.world.isAvailableLamp
import io.sunaro.app.core.world.isQuestionOrRefusal
import io.sunaro.app.core.world.lampAction
import io.sunaro.app.core.world.planLights
import io.sunaro.app.core.world.secureHomeAddress
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream
import kotlin.random.Random

/**
 * T40_CoreWorld_1 fuzz suite for:
 * ActionSuggestion, HomeAuthorization, HomeDiscovery, HomeHttp, HomeTemplate, LightRequest.
 *
 * Every test uses a fixed seed and 200..500 deterministic mutation rounds.
 * Tests deliberately assert security/state invariants so known defects fail loudly
 * and can be picked up by the repair loop.
 */
class Fuzz_T40_CoreWorld_1_Test {

    private val address = "https://example.com"
    private val canonicalClientId = "http://127.0.0.1:12345/sunaro"
    private val validRedirect = "http://127.0.0.1:54321/oauth/callback"

    private fun offlineClient(): OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .addInterceptor { throw java.io.IOException("offline") }
        .build()

    private fun fakeClient(status: Int, body: String): OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .addInterceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(status)
                .message("fuzz-fake")
                .body(body.toResponseBody())
                .build()
        }
        .build()

    private fun Random.weirdString(maxLen: Int): String {
        val tokens = listOf(
            "a", "Z", "0", " ", "\u0000", "\n", "\t", "\u007F", "é", "汉", "🌙",
            "\u202E", "\u200B", "\"", "\\", "/", "@", ":", "?", "#", "[", "]",
            "{", "}", "\uD800", "\uDC00", "？", "。", "灯", "开", "关", "把",
            "请", "帮我", "所有", "别"
        )
        val len = nextInt(0, maxLen + 1)
        return buildString {
            repeat(len) { append(tokens[nextInt(tokens.size)]) }
        }
    }

    private fun Random.asciiToken(maxLen: Int): String {
        val len = nextInt(1, maxLen + 1)
        return buildString(len) {
            repeat(len) { append(nextInt(33, 127).toChar()) }
        }
    }

    private fun Random.tokenCandidate(): String = when (nextInt(14)) {
        0 -> ""
        1 -> "a"
        2 -> "a".repeat(8192)
        3 -> "a".repeat(8193)
        4 -> "a b"
        5 -> "a\nb"
        6 -> "a\u0000b"
        7 -> "🌙"
        8 -> "\uD800"
        9 -> "\u202Eabc"
        10 -> asciiToken(30)
        else -> {
            val len = when (nextInt(4)) {
                0 -> nextInt(0, 5)
                1 -> nextInt(32, 128)
                2 -> nextInt(8180, 8200)
                else -> nextInt(0, 300)
            }
            buildString(len) {
                repeat(len) {
                    append(if (nextInt(5) == 0) nextInt(0, 128).toChar() else nextInt(33, 127).toChar())
                }
            }
        }
    }

    private fun Random.extremeInt(): Int = when (nextInt(12)) {
        0 -> Int.MIN_VALUE
        1 -> Int.MAX_VALUE
        2 -> 0
        3 -> -1
        4 -> 23
        5 -> 24
        6 -> 59
        7 -> 60
        8 -> 5
        9 -> 86400
        else -> nextInt(-100_000, 200_000)
    }

    private fun Random.extremeFloat(): Float = when (nextInt(12)) {
        0 -> Float.NaN
        1 -> Float.POSITIVE_INFINITY
        2 -> Float.NEGATIVE_INFINITY
        3 -> Float.MIN_VALUE
        4 -> -0.0f
        5 -> Float.MAX_VALUE
        6 -> -Float.MAX_VALUE
        else -> nextDouble(-2.0, 2.6).toFloat()
    }

    private fun Random.templateTitle(): String {
        val pool = listOf(
            "a", "Z", "0", "汉", "字", "台", "灯", "\"", "\\", ":", "-", "_",
            "🌙", "é", "\u0301", "؟", "别", "("
        )
        val target = nextInt(1, 13)
        val sb = StringBuilder()
        while (sb.length < 24) {
            val part = pool[nextInt(pool.size)]
            if (sb.length + part.length > 24) break
            sb.append(part)
            if (sb.length >= target && nextInt(3) == 0) break
        }
        return if (sb.isBlank()) "a" else sb.toString()
    }

    private fun Random.mutateString(original: String): String {
        val sb = StringBuilder(original)
        repeat(nextInt(1, 4)) {
            when (nextInt(4)) {
                0 -> if (sb.isNotEmpty()) sb.setCharAt(nextInt(sb.length), weirdString(1).firstOrNull() ?: '?')
                1 -> sb.insert(nextInt(sb.length + 1), weirdString(2))
                2 -> if (sb.isNotEmpty()) sb.deleteCharAt(nextInt(sb.length))
                else -> sb.append(weirdString(4))
            }
        }
        return sb.toString()
    }

    private fun randomNode(rnd: Random, idx: Int): PhysicalNode {
        val names = listOf(
            "台灯", "客厅灯", "书桌氛围灯", "灯", "所有灯", "别致台灯", "Desk Lamp",
            " 台灯 ", "", "\u202Enode", "a".repeat(100), "🌙灯", "灯光"
        )
        val ids = listOf(
            "light.desk", "light.kitchen", "light.a_b1", "light.", "LIGHT.bad",
            "switch.x", "light.中文", "", "light.0"
        )
        val adapters = listOf("ha", "mqtt", "webhook", "", "HA")
        val protocols = WorldProtocol.values()
        val kinds = NodeKind.values()
        val states = listOf(
            mapOf("state" to "on"),
            mapOf("state" to "off"),
            mapOf("state" to "unavailable"),
            mapOf("state" to "unknown"),
            emptyMap(),
            mapOf("state" to "on", "group" to "true"),
            mapOf("state" to "off", "group" to "false"),
            mapOf("state" to "\u0000")
        )
        return PhysicalNode(
            id = ids[rnd.nextInt(ids.size)] + if (rnd.nextInt(5) == 0) idx.toString() else "",
            adapterId = adapters[rnd.nextInt(adapters.size)],
            protocol = protocols[rnd.nextInt(protocols.size)],
            kind = kinds[rnd.nextInt(kinds.size)],
            name = names[rnd.nextInt(names.size)],
            state = states[rnd.nextInt(states.size)],
            connection = rnd.nextLong(0, 3)
        )
    }

    @Test
    fun fuzzSecureHomeAddressAndOffers() {
        val rnd = Random(20261220)
        val bases = listOf(
            "example.com", "home.local:8443", "127.0.0.1:8123", "[::1]:8123",
            "HTTPS://Example.COM/", "https://example.com/", "https://example.com/sub/"
        )
        repeat(350) { i ->
            val raw = when (i % 6) {
                0 -> bases[rnd.nextInt(bases.size)] + rnd.weirdString(12)
                1 -> "https://" + bases[rnd.nextInt(bases.size)] + rnd.weirdString(20)
                2 -> "http://" + bases[rnd.nextInt(bases.size)] + rnd.weirdString(16)
                3 -> rnd.weirdString(80)
                4 -> "https://example.com/" + "a".repeat(rnd.nextInt(0, 1200))
                else -> bases[rnd.nextInt(bases.size)]
            }
            val outcome = runCatching { secureHomeAddress(raw) }
            assertTrue("secureHomeAddress must not throw for <$raw>: ${outcome.exceptionOrNull()}", outcome.isSuccess)
            val parsed = outcome.getOrNull()
            val trimmed = raw.trim()
            if (parsed != null) {
                assertEquals("secureHomeAddress must be idempotent", parsed, secureHomeAddress(parsed))
                assertTrue("normalized address must stay https", parsed.startsWith("https://"))
                assertFalse("normalized address must not keep trailing slash", parsed.endsWith("/"))
                assertTrue(
                    "normalized address must not contain unsafe chars",
                    parsed.none { it.isWhitespace() || it.isISOControl() || it == '@' || it == '\\' }
                )
                val url = parsed.toHttpUrlOrNull()
                assertNotNull("normalized address must remain parseable", url)
                assertTrue(url!!.isHttps)
                assertNull(url.query)
                assertNull(url.fragment)
                assertTrue(url.username.isEmpty() && url.password.isEmpty())
                if ("://" in trimmed && !trimmed.startsWith("https://", ignoreCase = true)) {
                    fail("non-https scheme must be rejected, input=<$raw> parsed=<$parsed>")
                }
            } else if ("://" in trimmed && !trimmed.startsWith("https://", ignoreCase = true)) {
                assertNull(parsed)
            }

            val properties = mutableMapOf<String, ByteArray>()
            val keys = listOf("internal_url", "base_url", "external_url", "other", "")
            repeat(rnd.nextInt(0, 5)) {
                val key = keys[rnd.nextInt(keys.size)]
                val bytes = when (rnd.nextInt(5)) {
                    0 -> ("https://example.com/" + rnd.weirdString(20)).toByteArray()
                    1 -> byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x00, 0x41)
                    2 -> ("http://" + bases[rnd.nextInt(bases.size)] + rnd.weirdString(10)).toByteArray()
                    3 -> rnd.weirdString(50).toByteArray()
                    else -> ("HTTPS://" + bases[rnd.nextInt(bases.size)]).toByteArray()
                }
                properties[key] = bytes
            }
            val offersOutcome = runCatching { homeOffers(properties) }
            assertTrue("homeOffers must not throw: ${offersOutcome.exceptionOrNull()}", offersOutcome.isSuccess)
            val offers = offersOutcome.getOrThrow()
            assertEquals("addresses must be distinct", offers.addresses.distinct(), offers.addresses)
            offers.addresses.forEach { addr ->
                assertTrue(addr.startsWith("https://"))
                assertEquals(addr, secureHomeAddress(addr))
            }
            val advertised = listOf("internal_url", "base_url", "external_url")
                .mapNotNull { properties[it]?.decodeToString()?.trim() }
            val expectedPlain = advertised.any { it.startsWith("http://", ignoreCase = true) }
            assertEquals("plain flag must reflect advertised http entries", expectedPlain, offers.plain)
        }

        assertNull(secureHomeAddress(""))
        assertNull(secureHomeAddress("   "))
        assertNull(secureHomeAddress("http://example.com"))
        assertNull(secureHomeAddress(java.net.URI("https", "user:pass", "example.com", -1, null, null, null).toASCIIString()))
        assertNull(secureHomeAddress("https://example.com/?q=1"))
        assertNull(secureHomeAddress("https://example.com/#frag"))
        assertNull(secureHomeAddress("https://example.com\\@evil"))
        assertNull(secureHomeAddress("foo@bar.example"))
        assertNull(secureHomeAddress("https://example.com:99999"))
        assertNull(secureHomeAddress("https://" + "a".repeat(1030)))
        assertEquals("https://example.com", secureHomeAddress("  HTTPS://Example.COM:443/  "))
        assertEquals("https://example.com/sub", secureHomeAddress("https://example.com/a/../sub/"))

        // Defect probe: single-slash malformed scheme must not be silently retargeted to host "https".
        assertNull("malformed https:/ URL must be rejected", secureHomeAddress("https:/example.com"))
    }

    @Test
    fun fuzzHomeGrantParseAndTokens() {
        val rnd = Random(20261221)
        val addresses = listOf("https://example.com", "https://home.local:8443")
        repeat(350) { i ->
            val token = rnd.tokenCandidate()
            val expectedValid = token.length in 1..8192 && token.all { it.code in 33..126 }
            assertEquals(
                "validToken mismatch for length=${token.length}",
                expectedValid,
                HomeGrant.validToken(token)
            )

            val addr = addresses[rnd.nextInt(addresses.size)]
            val port = when (i % 7) {
                0 -> 1
                1 -> 80
                2 -> 443
                3 -> 65535
                else -> rnd.nextInt(1, 65536)
            }
            val clientId = "http://127.0.0.1:$port/sunaro"
            val expires = when (rnd.nextInt(6)) {
                0 -> 1L
                1 -> Long.MAX_VALUE
                2 -> 0L
                3 -> -1L
                4 -> Long.MIN_VALUE
                else -> rnd.nextLong(1, 1_000_000)
            }
            val refresh = if (rnd.nextBoolean()) rnd.asciiToken(40) else token
            val access = rnd.asciiToken(40)
            val grant = HomeGrant(addr, clientId, refresh, access, expires)
            val sealed = grant.sealInput()
            val parsed = HomeGrant.parse(sealed, addr)
            if (HomeGrant.validToken(refresh) && HomeGrant.validToken(access) && expires > 0L) {
                assertNotNull("valid grant must parse", parsed)
                assertEquals(addr, parsed!!.address)
                assertEquals(clientId, parsed.clientId)
                assertEquals(refresh, parsed.refresh)
                assertEquals(access, parsed.access)
                assertEquals(expires, parsed.expires)
            } else {
                assertNull("invalid grant must be rejected", parsed)
            }

            val randomRaw = if (rnd.nextBoolean()) rnd.weirdString(80) else HOME_MARKER_PREFIX + rnd.weirdString(120)
            val rawOutcome = runCatching { HomeGrant.parse(randomRaw, addr) }
            assertTrue("HomeGrant.parse must not throw: ${rawOutcome.exceptionOrNull()}", rawOutcome.isSuccess)
            val rawParsed = rawOutcome.getOrNull()
            if (rawParsed != null) {
                assertEquals(addr, rawParsed.address)
                assertTrue(HomeGrant.validToken(rawParsed.refresh))
                assertTrue(HomeGrant.validToken(rawParsed.access))
                assertTrue(rawParsed.expires > 0L)
                assertTrue(rawParsed.clientId.matches(Regex("http://127\\.0\\.0\\.1:[0-9]{1,5}/sunaro")))
            }
        }

        val valid = HomeGrant(address, canonicalClientId, "refresh-ok", "access-ok", 1000L)
        assertNull(HomeGrant.parse(valid.sealInput(), "https://other.example.com"))
        assertNull(HomeGrant.parse(HomeGrant(address, canonicalClientId, "refresh-ok", "access-ok", 0L).sealInput(), address))
        assertNull(HomeGrant.parse(HomeGrant(address, canonicalClientId, "bad token", "access-ok", 1000L).sealInput(), address))
        assertNull(HomeGrant.parse(HomeGrant(address, canonicalClientId, "refresh-ok", "access-ok", 1000L).sealInput().removePrefix("ha-oauth-1\n"), address))
        assertNull(HomeGrant.parse(homeMarker() + "{broken", address))
        assertNotNull(HomeGrant.parse(valid.sealInput(), address))

        // Defect probe: clientId() only ever emits ports 1..65535 without leading zeroes.
        val badPort99999 = HomeGrant(address, "http://127.0.0.1:99999/sunaro", "refresh-ok", "access-ok", 1000L)
        assertNull(
            "HomeGrant.parse must reject out-of-range loopback port 99999",
            HomeGrant.parse(badPort99999.sealInput(), address)
        )
    }

    @Test
    fun fuzzHomeAccessAndClockBoundaries() = runTest {
        val rnd = Random(20261222)
        val address = "https://example.com"
        val clientId = "http://127.0.0.1:12345/sunaro"
        val baseTimes = longArrayOf(0L, 1_000L, 1_700_000_000_000L)

        repeat(300) { i ->
            val now = baseTimes[i % baseTimes.size] + rnd.nextLong(0, 10_000)
            val enabled = rnd.nextInt(5) != 0
            val isCurrent = rnd.nextInt(5) != 0
            val mode = rnd.nextInt(7)

            var saved = ""
            var plainExpected: String? = null
            if (mode == 0) {
                var candidate = rnd.tokenCandidate()
                if (candidate.startsWith(HomeGrant.MARKER)) candidate = "x$candidate"
                saved = candidate
                plainExpected = candidate.takeIf(HomeGrant::validToken)
            } else if (mode == 1) {
                saved = if (rnd.nextBoolean()) {
                    "invalid-" + rnd.weirdString(30)
                } else {
                    HomeGrant(address, clientId, "bad token", "access-ok", 1000L).sealInput()
                }
            } else if (mode == 2) {
                val expires = now + rnd.nextLong(-100_000L, 200_001L)
                val g = HomeGrant(address, clientId, rnd.asciiToken(30), rnd.asciiToken(30), expires)
                saved = g.sealInput()
            } else if (mode == 3) {
                val g = HomeGrant(address, clientId, rnd.asciiToken(30), rnd.asciiToken(30), now + 30_000L)
                saved = g.sealInput()
            } else if (mode == 4) {
                val g = HomeGrant("https://other.example.com", clientId, "refresh-ok", "access-ok", now + 100_000L)
                saved = g.sealInput()
            } else if (mode == 5) {
                val token = rnd.asciiToken(40)
                saved = token
                plainExpected = token
            } else {
                val g = HomeGrant(address, clientId, "refresh-ok", "access-ok", Long.MAX_VALUE)
                saved = g.sealInput()
            }

            var renewCalls = 0
            var expireCalls = 0
            val freshAccess = rnd.asciiToken(40)
            val failure: DiscoveryIssue? = if (rnd.nextInt(4) == 0) {
                if (rnd.nextBoolean()) DiscoveryIssue.ACCESS else DiscoveryIssue.SERVER
            } else null

            val access = HomeAccess(
                current = { _ -> enabled && isCurrent },
                read = { _ -> saved },
                expire = { _ -> expireCalls++ },
                renew = { old ->
                    renewCalls++
                    failure?.let { throw DiscoveryFailure(it) }
                    HomeGrant(address, clientId, old.refresh, freshAccess, now + 100_000L)
                },
                clock = { now }
            )
            val home = HomeAssistantConfig(enabled = enabled, baseUrl = address)
            val outcome = runCatching { access.token(home) }

            outcome.exceptionOrNull()?.let { error ->
                assertTrue("HomeAccess.token must only throw DiscoveryFailure, got $error", error is DiscoveryFailure)
            }
            if (!enabled || !isCurrent) {
                assertNull(outcome.getOrNull())
                assertEquals(0, renewCalls)
                assertEquals(0, expireCalls)
            } else if (saved.startsWith(HomeGrant.MARKER)) {
                val parsed = HomeGrant.parse(saved, address)
                if (parsed == null) {
                    assertNull(outcome.getOrNull())
                    assertEquals(0, renewCalls)
                } else if (parsed.expires > now + 30_000L) {
                    assertEquals(parsed.access, outcome.getOrNull())
                    assertEquals(0, renewCalls)
                    assertEquals(0, expireCalls)
                } else if (failure != null) {
                    val thrown = outcome.exceptionOrNull()
                    assertTrue("expected DiscoveryFailure, got $thrown", thrown is DiscoveryFailure)
                    assertEquals(failure, (thrown as DiscoveryFailure).issue)
                    assertEquals(1, renewCalls)
                    assertEquals(if (failure == DiscoveryIssue.ACCESS) 1 else 0, expireCalls)
                } else {
                    assertEquals(freshAccess, outcome.getOrNull())
                    assertEquals(1, renewCalls)
                    assertEquals(0, expireCalls)
                }
            } else {
                assertEquals(plainExpected, outcome.getOrNull())
                assertEquals(0, renewCalls)
                assertEquals(0, expireCalls)
            }
            if (mode == 6 && enabled && isCurrent) {
                assertEquals("access-ok", outcome.getOrNull())
            }
        }

        // Boundary: expires == clock + 30s must renew (strict > comparison).
        val boundaryNow = 10_000L
        val boundaryGrant = HomeGrant(address, clientId, "refresh-ok", "boundary-access", boundaryNow + 30_000L)
        var boundaryRenew = 0
        val boundaryAccess = HomeAccess(
            current = { _ -> true },
            read = { _ -> boundaryGrant.sealInput() },
            expire = { _ -> },
            renew = { old ->
                boundaryRenew++
                HomeGrant(address, clientId, old.refresh, "renewed-access", boundaryNow + 200_000L)
            },
            clock = { boundaryNow }
        )
        assertEquals(
            "renewed-access",
            boundaryAccess.token(HomeAssistantConfig(enabled = true, baseUrl = address))
        )
        assertEquals(1, boundaryRenew)

        // Defect probe: clock + 30_000L overflows near Long.MAX_VALUE and returns an expired token.
        val expired = HomeGrant(address, clientId, "refresh-ok", "stale-access", 1L)
        var overflowRenew = 0
        val overflowAccess = HomeAccess(
            current = { _ -> true },
            read = { _ -> expired.sealInput() },
            expire = { _ -> },
            renew = { old ->
                overflowRenew++
                HomeGrant(address, clientId, old.refresh, "fresh-access", Long.MAX_VALUE)
            },
            clock = { Long.MAX_VALUE }
        )
        val overflowToken = overflowAccess.token(HomeAssistantConfig(enabled = true, baseUrl = address))
        assertTrue(
            "expired grant at clock=Long.MAX_VALUE must renew instead of returning stale access; " +
                "token=$overflowToken renewCalls=$overflowRenew",
            overflowRenew > 0
        )
        assertFalse(overflowToken == "stale-access")
    }

    @Test
    fun fuzzHomeAuthorizationReplacementAndStateMachine() = runTest {
        val rnd = Random(20261223)
        val http = offlineClient()
        val auth = HomeAuthorization(address, http, clock = { 1000L })

        repeat(300) {
            val token = rnd.tokenCandidate()
            var currentCalls = 0
            val thrown = runCatching {
                auth.checkReplacement(token) {
                    currentCalls++
                    false
                }
            }.exceptionOrNull()
            assertTrue("checkReplacement must fail with DiscoveryFailure, got $thrown", thrown is DiscoveryFailure)
            val issue = (thrown as DiscoveryFailure).issue
            if (HomeGrant.validToken(token)) {
                assertEquals(DiscoveryIssue.CONNECTION, issue)
                assertEquals(1, currentCalls)
            } else {
                assertEquals(DiscoveryIssue.ACCESS, issue)
                assertEquals(0, currentCalls)
            }
        }

        repeat(250) { i ->
            val redirect = when (i % 10) {
                0 -> "http://127.0.0.1:${rnd.nextInt(1, 65536)}/oauth/callback"
                1 -> validRedirect
                2 -> "https://127.0.0.1:12345/oauth/callback"
                3 -> "http://localhost:12345/oauth/callback"
                4 -> "http://127.0.0.1:0/oauth/callback"
                5 -> "http://127.0.0.1:65536/oauth/callback"
                6 -> "$validRedirect?x=1"
                7 -> "$validRedirect#frag"
                8 -> java.net.URI("http", "user:pass", "127.0.0.1", 12345, "/oauth/callback", null, null).toASCIIString()
                else -> "not a url " + rnd.weirdString(20)
            }
            val fresh = HomeAuthorization(address, http, clock = { 1L })
            val earlyExchange = runCatching { fresh.exchange(redirect, "code", "verifier") }
            assertTrue(
                "exchange before begin must fail with IllegalStateException",
                earlyExchange.exceptionOrNull() is IllegalStateException
            )
            val begun = runCatching { fresh.begin(redirect, "state-$i", "challenge-$i") }
            if (begun.isSuccess) {
                val url = begun.getOrThrow()
                assertTrue(url.isHttps)
                assertEquals("/auth/authorize", url.encodedPath)
                assertEquals("code", url.queryParameter("response_type"))
                assertEquals("S256", url.queryParameter("code_challenge_method"))
                assertEquals("http://127.0.0.1:" + url.queryParameter("redirect_uri")!!.substringAfter("127.0.0.1:").substringBefore("/") + "/sunaro", url.queryParameter("client_id"))
                val second = runCatching { fresh.begin(redirect, "s2", "c2") }
                assertTrue(second.exceptionOrNull() is IllegalStateException)
            } else {
                val error = begun.exceptionOrNull()
                assertTrue("invalid redirect must throw IllegalArgumentException, got $error", error is IllegalArgumentException)
                val recovery = runCatching { fresh.begin(validRedirect, "state", "challenge") }
                assertTrue("rejected redirect must not poison state: ${recovery.exceptionOrNull()}", recovery.isSuccess)
            }
        }

        // Defect probe: cancel() before exchange returns early without clearing initiated.
        val cancelled = HomeAuthorization(address, http, clock = { 1L })
        cancelled.begin(validRedirect, "state", "challenge")
        cancelled.cancel("verifier")
        val retry = runCatching { cancelled.begin(validRedirect, "state2", "challenge2") }
        assertTrue(
            "cancel before exchange must release initiated state; got ${retry.exceptionOrNull()}",
            retry.isSuccess
        )
    }

    @Test
    fun fuzzHomeAuthorizationGrantResponseHandling() = runTest {
        val rnd = Random(20261224)
        val http = offlineClient()
        val auth = HomeAuthorization(address, http, clock = { 1000L })
        val validOld = HomeGrant(address, canonicalClientId, "refresh-ok", "access-old", 500L)

        repeat(200) { i ->
            val badAddress = if (rnd.nextBoolean()) {
                "https://other$i.example.com"
            } else {
                "http://example.com/$i"
            }
            val old = HomeGrant(badAddress, canonicalClientId, "refresh-ok", "access-old", 500L)
            val thrown = runCatching { auth.renew(old) }.exceptionOrNull()
            assertTrue("renew must reject mismatched address with IllegalArgumentException, got $thrown", thrown is IllegalArgumentException)
        }

        val okBody = """{"access_token":"newAccess_1","token_type":"bearer","expires_in":3600}"""
        val okAuth = HomeAuthorization(address, fakeClient(200, okBody), clock = { 1_700_000_000_000L })
        val fresh = okAuth.renew(validOld)
        assertEquals(address, fresh.address)
        assertEquals(canonicalClientId, fresh.clientId)
        assertEquals("refresh-ok", fresh.refresh)
        assertEquals("newAccess_1", fresh.access)
        assertEquals(1_700_000_000_000L + 3_600_000L, fresh.expires)
        assertNotNull(HomeGrant.parse(fresh.sealInput(), address))

        val grantStatuses = listOf(
            400 to DiscoveryIssue.ACCESS,
            401 to DiscoveryIssue.ACCESS,
            403 to DiscoveryIssue.ACCESS,
            404 to DiscoveryIssue.SERVER,
            500 to DiscoveryIssue.SERVER,
            503 to DiscoveryIssue.SERVER
        )
        grantStatuses.forEach { (code, issue) ->
            val statusAuth = HomeAuthorization(address, fakeClient(code, "{}"), clock = { 0L })
            val thrown = runCatching { statusAuth.renew(validOld) }.exceptionOrNull()
            assertTrue(
                "token endpoint status $code must map to $issue, got $thrown",
                thrown is DiscoveryFailure && thrown.issue == issue
            )
        }

        val goodToken = "token-ok_1"
        val checkAuth = HomeAuthorization(address, fakeClient(200, """{"message":"API running."}"""), clock = { 0L })
        checkAuth.checkReplacement(goodToken) { true }

        val checkStatuses = listOf(
            401 to DiscoveryIssue.ACCESS,
            403 to DiscoveryIssue.ACCESS,
            404 to DiscoveryIssue.ADDRESS,
            302 to DiscoveryIssue.ADDRESS,
            500 to DiscoveryIssue.SERVER
        )
        checkStatuses.forEach { (code, issue) ->
            val check = HomeAuthorization(address, fakeClient(code, "{}"), clock = { 0L })
            val thrown = runCatching { check.checkReplacement(goodToken) { true } }.exceptionOrNull()
            assertTrue(
                "checkReplacement status $code must map to $issue, got $thrown",
                thrown is DiscoveryFailure && thrown.issue == issue
            )
        }

        val badCheckBodies = listOf(
            "",
            "not json",
            "[]",
            """{"message":12}""",
            """{"message":"wrong"}""",
            """{"message":"API running."}""" + " ".repeat(5000)
        )
        badCheckBodies.forEach { body ->
            val check = HomeAuthorization(address, fakeClient(200, body), clock = { 0L })
            val thrown = runCatching { check.checkReplacement(goodToken) { true } }.exceptionOrNull()
            assertTrue(
                "malformed checkReplacement body must map to RESPONSE, got $thrown",
                thrown is DiscoveryFailure && thrown.issue == DiscoveryIssue.RESPONSE
            )
        }

        val malformedGrantBodies = listOf(
            "not json",
            "",
            "[]",
            """{"refresh_token":"r","token_type":"Bearer","expires_in":3600}""",
            """{"access_token":"abc","token_type":"Bearer","expires_in":0,"refresh_token":"r"}""",
            """{"access_token":"abc","token_type":"Basic","expires_in":3600,"refresh_token":"r"}""",
            """{"access_token":"abc","token_type":"Bearer"}""",
            """{"access_token":"abc","token_type":"Bearer","expires_in":"3600","refresh_token":"r"}"""
        )
        val grantOutcomes = malformedGrantBodies.map { body ->
            val a = HomeAuthorization(address, fakeClient(200, body), clock = { 0L })
            runCatching { a.renew(validOld) }.exceptionOrNull()
        }
        assertTrue(
            "malformed token endpoint responses must be mapped to DiscoveryFailure(RESPONSE), got $grantOutcomes",
            grantOutcomes.all { (it as? DiscoveryFailure)?.issue == DiscoveryIssue.RESPONSE }
        )
    }

    @Test
    fun fuzzActionSuggestionMalformedFields() {
        val rnd = Random(20261225)
        val kinds = listOf("comfort", "dnd", "media", "volume", "schedule", "node", "", "unknown", "\u0000")
        val verbs = listOf(
            "off", "reset", "on", "priority", "alarms", "none", "restore", "pause", "play",
            "next", "previous", "play_pause", "mute", "set", "alarm", "timer", "calendar",
            "toggle", "", "ON", "\u202E", "a".repeat(200)
        )
        val channels = listOf("music", "ring", "notification", "alarm", "", "unknown", "\uD800")
        val titles = listOf("", " ", "早睡", "a".repeat(80), "a".repeat(81), "a\nb", "\u0000", "\u202Egnp.exe", "\uD800", "🌙")
        val nodeIds = listOf("light.desk", "switch.x", "", "\u0000", "a".repeat(100))
        val adapterIds = listOf("ha", "mqtt", "", "HA")

        repeat(400) { i ->
            val nodes = List(rnd.nextInt(0, 4)) { randomNode(rnd, it) }
            val draft = SunaroActionDraft(
                kind = if (rnd.nextBoolean()) kinds[rnd.nextInt(kinds.size)] else rnd.weirdString(8),
                verb = if (rnd.nextBoolean()) verbs[rnd.nextInt(verbs.size)] else rnd.weirdString(8),
                channel = if (rnd.nextBoolean()) channels[rnd.nextInt(channels.size)] else rnd.weirdString(8),
                fraction = rnd.extremeFloat(),
                warmth = rnd.extremeFloat(),
                dim = rnd.extremeFloat(),
                hour = rnd.extremeInt(),
                minute = rnd.extremeInt(),
                seconds = rnd.extremeInt(),
                title = if (rnd.nextBoolean()) titles[rnd.nextInt(titles.size)] else rnd.weirdString(100),
                nodeId = if (rnd.nextBoolean()) nodeIds[rnd.nextInt(nodeIds.size)] else rnd.weirdString(20),
                adapterId = if (rnd.nextBoolean()) adapterIds[rnd.nextInt(adapterIds.size)] else rnd.weirdString(10)
            )
            val outcome = runCatching { describeAction(draft, nodes) }
            assertTrue("describeAction must not throw for $draft: ${outcome.exceptionOrNull()}", outcome.isSuccess)
            val suggestion = outcome.getOrNull()
            if (suggestion != null) {
                assertTrue(suggestion.label.isNotEmpty())
                assertEquals(draft, suggestion.action)
                if (draft.kind != "node") {
                    assertNull("non-node suggestion must not carry connection", suggestion.connection)
                    assertTrue(
                        "accepted non-node label must not contain ISO controls: ${suggestion.label}",
                        suggestion.label.none { it.isISOControl() }
                    )
                } else {
                    assertNotNull(suggestion.connection)
                }
            }
        }

        assertEquals("关闭护眼", describeAction(SunaroActionDraft(kind = "comfort", verb = "off"), emptyList())?.label)
        assertNull(describeAction(SunaroActionDraft(kind = "comfort", verb = "on", warmth = Float.NaN), emptyList()))
        assertNull(describeAction(SunaroActionDraft(kind = "comfort", verb = "on", dim = Float.POSITIVE_INFINITY), emptyList()))
        assertNull(describeAction(SunaroActionDraft(kind = "comfort", verb = "on", warmth = 0.61f, dim = 0.1f), emptyList()))
        assertNotNull(describeAction(SunaroActionDraft(kind = "comfort", verb = "on", warmth = 0.6f, dim = 0.7f), emptyList()))
        assertNull(
            describeAction(
                SunaroActionDraft(kind = "volume", verb = "set", channel = "music", fraction = Float.POSITIVE_INFINITY),
                emptyList()
            )
        )
        assertNotNull(
            describeAction(
                SunaroActionDraft(kind = "volume", verb = "set", channel = "music", fraction = 0f),
                emptyList()
            )
        )
        assertEquals(
            "仅优先通知",
            describeAction(SunaroActionDraft(kind = "dnd", verb = "priority"), emptyList())?.label
        )
        assertEquals(
            "切换播放状态",
            describeAction(SunaroActionDraft(kind = "media", verb = "play_pause"), emptyList())?.label
        )
        assertNull(describeAction(SunaroActionDraft(kind = "schedule", verb = "alarm", hour = 24, minute = 0, title = "x"), emptyList()))
        assertNull(describeAction(SunaroActionDraft(kind = "schedule", verb = "alarm", hour = 0, minute = 59, title = "a\nb"), emptyList()))
        assertNull(describeAction(SunaroActionDraft(kind = "schedule", verb = "timer", seconds = 4, title = "x"), emptyList()))
        assertNull(describeAction(SunaroActionDraft(kind = "schedule", verb = "timer", seconds = 86401, title = "x"), emptyList()))
        assertNotNull(describeAction(SunaroActionDraft(kind = "schedule", verb = "timer", seconds = 5, title = "x"), emptyList()))
        assertNull(describeAction(SunaroActionDraft(kind = "schedule", verb = "calendar", title = "x".repeat(81)), emptyList()))

        // Defect probe: FORMAT bidi characters are not ISO controls and are accepted into confirmation labels.
        assertNull(
            "schedule title containing bidi FORMAT control must be rejected",
            describeAction(
                SunaroActionDraft(kind = "schedule", verb = "calendar", title = "\u202Egnp.exe"),
                emptyList()
            )
        )
    }

    @Test
    fun fuzzHomeTemplateAndLampSelection() {
        val rnd = Random(20261226)
        repeat(300) { i ->
            val title = rnd.templateTitle()
            val operation = if (rnd.nextBoolean()) LampOperation.ON else LampOperation.OFF
            val template = HomeTemplate(1, title, operation)
            val exported = template.export()
            assertEquals(template, HomeTemplate.parse(exported))
            assertEquals(template, HomeTemplate.read(ByteArrayInputStream(exported.toByteArray(Charsets.UTF_8))))

            val bytes = exported.toByteArray(Charsets.UTF_8)
            val oneByteStream = object : InputStream() {
                private var idx = 0
                override fun read(): Int = if (idx < bytes.size) bytes[idx++].toInt() and 0xFF else -1
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (idx >= bytes.size) return -1
                    b[off] = bytes[idx++]
                    return 1
                }
            }
            assertEquals(template, HomeTemplate.read(oneByteStream))

            val raw = when (i % 5) {
                0 -> rnd.mutateString(exported)
                1 -> exported.replace("\"version\":1", "\"version\":${rnd.extremeInt()}")
                2 -> exported.replace("\"title\":\"", "\"title\":\"${rnd.weirdString(10)}")
                3 -> rnd.weirdString(120)
                else -> exported + rnd.weirdString(10)
            }
            val parsedOutcome = runCatching { HomeTemplate.parse(raw) }
            assertTrue("HomeTemplate.parse must not throw: ${parsedOutcome.exceptionOrNull()}", parsedOutcome.isSuccess)
            val parsed = parsedOutcome.getOrNull()
            if (parsed != null) {
                assertTrue(parsed.version == 1)
                assertTrue(parsed.title.length in 1..24 && parsed.title.isNotBlank())
                assertTrue(parsed.title.hasOnlyTemplateTitleChars())
                assertEquals(parsed, HomeTemplate.parse(parsed.export()))
            }
        }

        val badTitles = listOf(
            "", " ", "   ", "\u0000", "\n", "\t", "\u007F", "\u202E", "\uD800", "\uDC00",
            "a".repeat(25), "🌙".repeat(13)
        )
        badTitles.forEach { bad ->
            val thrown = runCatching { HomeTemplate(1, bad, LampOperation.ON) }.exceptionOrNull()
            assertTrue("invalid title must throw IllegalArgumentException for <$bad>: $thrown", thrown is IllegalArgumentException)
        }
        assertNotNull(HomeTemplate(1, "🌙", LampOperation.ON))
        assertNotNull(HomeTemplate(1, "a".repeat(24), LampOperation.OFF))

        val invalidJson = listOf(
            """{"version":1,"title":"a","operation":"ON","extra":1}""",
            """{"version":1,"title":["a"],"operation":"ON"}""",
            """{"version":1,"title":{"x":"a"},"operation":"ON"}""",
            """{"version":1,"title":"a","title":"b","operation":"ON"}""",
            """{"version":"1","title":"a","operation":"ON"}""",
            """{"version":1,"title":"a","operation":123}""",
            """{"version":1,"title":"a","operation":"BAD"}""",
            """{"version":2,"title":"a","operation":"ON"}""",
            """{"version":1,"operation":"ON"}""",
            """[{"version":1,"title":"a","operation":"ON"}]""",
            """{"version":1,"title":"a","operation":"ON"}""" + " ".repeat(600)
        )
        invalidJson.forEach { raw ->
            assertNull("invalid template must be rejected: <$raw>", HomeTemplate.parse(raw))
        }
        assertNull(HomeTemplate.read(ByteArrayInputStream(byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x00))))
        assertNull(HomeTemplate.read(ByteArrayInputStream(byteArrayOf(0xED.toByte(), 0xA0.toByte(), 0x80.toByte()))))
        assertNull(
            HomeTemplate.read(
                ByteArrayInputStream(
                    ("""{"version":1,"title":"a","operation":"ON"}""" + " ".repeat(3000)).toByteArray()
                )
            )
        )

        val selRnd = Random(20261227)
        repeat(200) { i ->
            val template = HomeTemplate(1, selRnd.templateTitle(), if (selRnd.nextBoolean()) LampOperation.ON else LampOperation.OFF)
            val state = when (selRnd.nextInt(5)) {
                0 -> "unavailable"
                1 -> "unknown"
                2 -> "on"
                3 -> "off"
                else -> ""
            }
            val lamp = PhysicalNode(
                id = if (selRnd.nextInt(10) == 0) "" else "light.lamp$i",
                adapterId = "ha",
                protocol = WorldProtocol.HOME_ASSISTANT,
                kind = NodeKind.LIGHT,
                name = "台灯$i",
                state = mapOf("state" to state),
                connection = 7L
            )
            val duplicate = lamp.copy(connection = 8L)
            val nodes = if (selRnd.nextInt(7) == 0) listOf(lamp, duplicate) else listOf(lamp)
            val selection = LampSelection(template, lamp)
            val cancelled = selRnd.nextInt(4) == 0
            if (cancelled) selection.cancel()
            val refreshing = selRnd.nextInt(5) == 0
            val current = when {
                selRnd.nextInt(6) == 0 -> null
                selRnd.nextInt(8) == 0 -> HomeTemplate(1, "其他", template.operation)
                else -> template
            }
            val outcome = runCatching { selection.consume(current, nodes, refreshing) }
            assertTrue("LampSelection.consume must not throw: ${outcome.exceptionOrNull()}", outcome.isSuccess)
            val expected = if (
                !cancelled && !refreshing && current == template && lamp.isAvailableLamp() && lamp.id.isNotBlank() &&
                nodes.singleOrNull { it.adapterId == lamp.adapterId && it.id == lamp.id } == lamp
            ) {
                lamp to template.operation.verb
            } else null
            assertEquals(expected, outcome.getOrNull())
            assertNull("selection is valid only once", selection.consume(template, listOf(lamp), false))
        }

        val lamp = PhysicalNode(
            id = "light.desk",
            adapterId = "ha",
            protocol = WorldProtocol.HOME_ASSISTANT,
            kind = NodeKind.LIGHT,
            name = "台灯",
            state = mapOf("state" to "on"),
            connection = 7L
        )
        val template = HomeTemplate(1, "柔光", LampOperation.OFF)
        val okSelection = LampSelection(template, lamp)
        assertEquals(lamp to "off", okSelection.consume(template, listOf(lamp), false))
        assertNull(okSelection.consume(template, listOf(lamp), false))

        val cancelledSelection = LampSelection(template, lamp)
        cancelledSelection.cancel()
        assertNull(cancelledSelection.consume(template, listOf(lamp), false))

        val refreshingSelection = LampSelection(template, lamp)
        assertNull(refreshingSelection.consume(template, listOf(lamp), true))
        assertNull(refreshingSelection.consume(template, listOf(lamp), false))

        val staleSelection = LampSelection(template, lamp)
        assertNull(staleSelection.consume(HomeTemplate(1, "其他", LampOperation.OFF), listOf(lamp), false))

        val duplicateSelection = LampSelection(template, lamp)
        assertNull(duplicateSelection.consume(template, listOf(lamp, lamp.copy(connection = 8L)), false))

        val movedSelection = LampSelection(template, lamp)
        assertNull(movedSelection.consume(template, listOf(lamp.copy(connection = 9L)), false))

        val unavailableSelection = LampSelection(template, lamp.copy(state = mapOf("state" to "unavailable")))
        assertNull(unavailableSelection.consume(template, listOf(lamp.copy(state = mapOf("state" to "unavailable"))), false))

        val blankIdSelection = LampSelection(template, lamp.copy(id = ""))
        assertNull(blankIdSelection.consume(template, listOf(lamp.copy(id = "")), false))

        val wrongProtocolSelection = LampSelection(template, lamp.copy(protocol = WorldProtocol.MQTT))
        assertNull(wrongProtocolSelection.consume(template, listOf(lamp.copy(protocol = WorldProtocol.MQTT)), false))
    }

    @Test
    fun fuzzLightPlanningDefaultLampAndHomeAttempt() {
        val rnd = Random(20261228)
        val names = listOf(
            "台灯", "客厅灯", "书桌氛围灯", "灯", "所有灯", "灯光", "别致台灯",
            "Desk Lamp", "台灯 ", " 台灯", "", "\u202E灯", "🌙灯", "a".repeat(120)
        )
        val ids = listOf(
            "light.desk", "light.kitchen", "light.a_b1", "light.", "LIGHT.bad",
            "light.中文", "switch.x", "light.0", ""
        )
        val adapters = listOf("ha", "mqtt", "webhook", "", "HA")
        val protocols = WorldProtocol.values()
        val kinds = NodeKind.values()
        val stateMaps = listOf(
            mapOf("state" to "on"),
            mapOf("state" to "off"),
            mapOf("state" to "unavailable"),
            mapOf("state" to "unknown"),
            emptyMap(),
            mapOf("state" to "on", "group" to "true"),
            mapOf("state" to "off", "group" to "false")
        )
        val commandSeeds = listOf(
            "打开台灯", "关闭台灯", "开灯", "关灯", "把台灯打开", "把灯关闭",
            "请打开台灯！", "帮我关掉客厅灯。", "打开所有灯", "打开别致台灯",
            "打开台灯？", "台灯", "打开", "打开 ", "把", "开灯。", "请 开灯",
            "打开\u202E台灯", "打开\uD800", "打开" + "a".repeat(200), ""
        )

        repeat(300) { i ->
            val nodes = List(rnd.nextInt(0, 7)) { randomNode(rnd, i * 10 + it) }
            val text = if (rnd.nextInt(3) == 0) {
                rnd.mutateString(commandSeeds[rnd.nextInt(commandSeeds.size)])
            } else {
                commandSeeds[rnd.nextInt(commandSeeds.size)]
            }
            val outcome = runCatching { planLights(text, nodes) }
            assertTrue("planLights must not throw for <$text>: ${outcome.exceptionOrNull()}", outcome.isSuccess)
            val plan = outcome.getOrNull()
            if (plan != null) {
                assertTrue("plan options must be controllable lights", plan.options.all { it.kind == NodeKind.LIGHT && it.canControlLight() })
                if (plan.direct) {
                    assertFalse("direct plan cannot also be simple", plan.simple)
                    assertEquals("direct plan must target exactly one lamp", 1, plan.options.size)
                    assertTrue(plan.options.single().state["group"] != "true")
                }
            }
            if (isQuestionOrRefusal(text)) {
                assertNull("question/refusal text must never produce plan: <$text>", plan)
            }

            val def = DefaultLamp(
                id = ids[rnd.nextInt(ids.size)],
                name = names[rnd.nextInt(names.size)]
            )
            val home = HomeAssistantConfig(
                enabled = rnd.nextInt(4) != 0,
                baseUrl = address,
                connection = rnd.nextLong(0, 3)
            )
            val resolvedOutcome = runCatching { def.resolve(nodes, home) }
            assertTrue("DefaultLamp.resolve must not throw: ${resolvedOutcome.exceptionOrNull()}", resolvedOutcome.isSuccess)
            val resolved = resolvedOutcome.getOrNull()
            if (resolved != null) {
                assertTrue(home.enabled)
                assertEquals("ha", resolved.adapterId)
                assertEquals(def.id, resolved.id)
                assertEquals(def.name, resolved.name)
                assertEquals(home.connection, resolved.connection)
                assertTrue(resolved.eligibleForDefault(nodes))
            }

            val exOutcome = runCatching { exampleLamp(nodes) }
            assertTrue("exampleLamp must not throw: ${exOutcome.exceptionOrNull()}", exOutcome.isSuccess)
            val example = exOutcome.getOrNull()
            if (example != null) {
                assertTrue(example.isAvailableLamp())
                assertTrue(example.name.isNotBlank())
                val key = example.name.trim().lowercase()
                assertEquals(1, nodes.count { it.name.trim().lowercase() == key })
                assertEquals(true, planLights("打开${example.name}", listOf(example))?.direct)
            }
        }

        val lamp = PhysicalNode(
            id = "light.desk",
            adapterId = "ha",
            protocol = WorldProtocol.HOME_ASSISTANT,
            kind = NodeKind.LIGHT,
            name = "台灯",
            state = mapOf("state" to "off"),
            connection = 5L
        )
        val nodes = listOf(lamp)
        val home = HomeAssistantConfig(enabled = true, baseUrl = address, connection = 5L)
        assertEquals(lamp, DefaultLamp("light.desk", "台灯").resolve(nodes, home))
        assertNull(DefaultLamp("light.desk", "台灯").resolve(nodes, home.copy(enabled = false)))
        assertNull(DefaultLamp("light.desk", "台灯").resolve(nodes, AddressOnlyConfig(address, connection = 6L).asHome()))
        assertNull(DefaultLamp("light.desk", "台灯").resolve(nodes, home.copy(enabled = true, connection = 6L)))
        assertNull(DefaultLamp("light.other", "台灯").resolve(nodes, home))
        assertNull(DefaultLamp("LIGHT.desk", "台灯").resolve(listOf(lamp.copy(id = "LIGHT.desk")), home))
        assertNull(DefaultLamp("light.desk", "灯").resolve(listOf(lamp.copy(name = "灯")), home))
        assertNull(DefaultLamp("light.desk", "台灯").resolve(listOf(lamp.copy(state = mapOf("state" to "on", "group" to "true"))), home))
        assertNull(DefaultLamp("light.desk", "台灯").resolve(listOf(lamp, lamp.copy(state = mapOf("state" to "on"))), home))
        assertNull(DefaultLamp("light.desk", "台灯").resolve(listOf(lamp, lamp.copy(id = "light.other", name = "台灯 ")), home))
        assertNull(DefaultLamp("light.desk", "台灯").resolve(listOf(lamp.copy(name = " ")), home))
        assertNull(DefaultLamp("light.", "台灯").resolve(listOf(lamp.copy(id = "light.")), home))

        val onPlan = planLights("打开台灯", nodes)
        assertNotNull(onPlan)
        assertEquals(LampOperation.ON, onPlan!!.operation)
        assertEquals(listOf(lamp), onPlan.options)
        assertTrue(onPlan.direct)
        assertFalse(onPlan.simple)
        assertEquals("on", lamp.lampAction()?.verb)
        assertEquals(LampOperation.OFF, lamp.copy(state = mapOf("state" to "on")).lampAction())
        assertNull(lamp.copy(state = mapOf("state" to "unavailable")).lampAction())
        assertNull(lamp.copy(protocol = WorldProtocol.MQTT).lampAction())
        assertNull(lamp.copy(kind = NodeKind.SWITCH).lampAction())

        val offPlan = planLights("关闭台灯", nodes)
        assertEquals(LampOperation.OFF, offPlan?.operation)
        assertEquals(LampOperation.ON, planLights("把台灯打开", nodes)?.operation)
        assertEquals(LampOperation.ON, planLights("请帮我打开台灯！", nodes)?.operation)
        val simplePlan = planLights("开灯", nodes)
        assertNotNull(simplePlan)
        assertTrue(simplePlan!!.simple)
        assertFalse(simplePlan.direct)
        assertNull(planLights("打开台灯吗", nodes))
        assertNull(planLights("不要打开台灯", nodes))
        assertNull(planLights("打开不存在的灯", nodes))

        // Current behavior observation (potential P2): refusal substring "别" blocks exact device names containing it.
        val specialLamp = lamp.copy(id = "light.special", name = "别致台灯")
        assertNull(planLights("打开别致台灯", listOf(specialLamp)))

        val attemptRnd = Random(20261229)
        repeat(250) {
            val decision = attemptRnd.nextBoolean()
            val throwIt = attemptRnd.nextInt(10) == 0
            var currentCalls = 0
            val attempt = HomeAttempt {
                currentCalls++
                if (throwIt) throw IllegalStateException("fuzz-current-failure")
                decision
            }
            val first = runCatching { attempt.claim() }
            if (throwIt) {
                assertTrue(first.exceptionOrNull() is IllegalStateException)
            } else {
                assertEquals(decision, first.getOrNull())
            }
            assertFalse("second claim must always be rejected", attempt.claim())
            assertEquals("current() must be consulted at most once", 1, currentCalls)
        }

        val baseClient = offlineClient()
        val request = Request.Builder().url("https://example.com/").build()
        val call = baseClient.homeCall(request)
        assertNotNull(call)
        assertEquals(request, call.request())
        assertTrue("homeCall must not mutate the base client", baseClient.networkInterceptors.isEmpty())
        val callWithGuard = baseClient.homeCall(request) { true }
        assertEquals(request, callWithGuard.request())
    }

    private fun homeMarker(): String = HomeGrant.MARKER

    private fun String.hasOnlyTemplateTitleChars(): Boolean {
        if (length !in 1..24 || isBlank()) return false
        var offset = 0
        while (offset < length) {
            val code = codePointAt(offset)
            val type = Character.getType(code)
            if (Character.isISOControl(code) || type == Character.FORMAT.toInt() || type == Character.SURROGATE.toInt()) {
                return false
            }
            offset += Character.charCount(code)
        }
        return true
    }

    /** Small compile-friendly helper used only to build a connection-mismatched config without relying on copy. */
    private data class AddressOnlyConfig(val baseUrl: String, val connection: Long) {
        fun asHome(): HomeAssistantConfig = HomeAssistantConfig(
            enabled = true,
            baseUrl = baseUrl,
            connection = connection
        )
    }

    companion object {
        private const val HOME_MARKER_PREFIX = "ha-oauth-1\n"
    }
}
