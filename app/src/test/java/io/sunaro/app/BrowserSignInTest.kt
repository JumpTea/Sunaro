// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.brain.BrowserSignIn
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Base64
import kotlinx.coroutines.*
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test

class BrowserSignInTest {
    private class Fake : BrowserSignIn.Provider<Boolean> {
        override val authorizationOrigin = "https://example.invalid/".toHttpUrl()
        var destination = authorizationOrigin
        lateinit var redirectUri: String
        lateinit var nonce: String
        lateinit var challenge: String
        var calls = 0
        override suspend fun begin(redirect: String, state: String, challengeS256: String): HttpUrl {
            redirectUri = redirect
            nonce = state
            challenge = challengeS256
            return destination
        }
        override suspend fun exchange(redirect: String, code: String, verifier: String): Boolean {
            calls++
            assertEquals(redirectUri, redirect)
            assertEquals("sample", code)
            assertEquals(challenge, Base64.getUrlEncoder().withoutPadding().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray())))
            return true
        }
        fun reply(query: String): Int {
            val connection = URL("$redirectUri?$query").openConnection(java.net.Proxy.NO_PROXY) as HttpURLConnection
            connection.connectTimeout = 1000
            connection.readTimeout = 1500
            return try { connection.responseCode } finally { connection.disconnect() }
        }
    }

    @Test fun callbackAcceptsOnlyMatchingSingleStateAndExchangesOnce() = runBlocking {
        val fake = Fake()
        val login = BrowserSignIn()
        val browser = async(Dispatchers.IO, start = CoroutineStart.LAZY) {
            assertEquals(400, fake.reply("state=other&code=sample"))
            assertEquals(400, fake.reply("state=${fake.nonce}&state=x&code=sample"))
            assertEquals(400, fake.reply("state=${fake.nonce}&code=a&code=b"))
            assertEquals(200, fake.reply("state=${fake.nonce}&code=sample"))
        }
        assertTrue(login.signIn(fake, 5000) { browser.start() })
        browser.await()
        assertEquals(1, fake.calls)
        assertTrue(runCatching { fake.reply("state=${fake.nonce}&code=sample") }.isFailure)
    }

    @Test fun rejectsUnexpectedOriginAndUserDenial() = runBlocking {
        val fake = Fake()
        val login = BrowserSignIn()
        fake.destination = "https://example.invalid.other/".toHttpUrl()
        assertTrue(runCatching { login.signIn(fake) { fail() } }.exceptionOrNull() is IllegalArgumentException)
        fake.destination = fake.authorizationOrigin
        val browser = async(Dispatchers.IO, start = CoroutineStart.LAZY) {
            fake.reply("state=${fake.nonce}&error=access_denied")
        }
        assertTrue(runCatching { login.signIn(fake, 4000) { browser.start() } }
            .exceptionOrNull() is IllegalStateException)
        assertEquals(200, browser.await())
        assertEquals(0, fake.calls)
    }

    @Test fun cancelAndTimeoutReleaseListener() = runBlocking {
        val fake = Fake()
        val login = BrowserSignIn()
        val ready = CompletableDeferred<Unit>()
        val job = launch { login.signIn(fake) { ready.complete(Unit) } }
        ready.await()
        assertTrue(runCatching { login.signIn(fake) {} }.exceptionOrNull() is IllegalStateException)
        job.cancelAndJoin()
        assertTrue(runCatching { fake.reply("state=${fake.nonce}&code=sample") }.isFailure)
        assertTrue(runCatching { login.signIn(fake, 300) {} }.exceptionOrNull() is TimeoutCancellationException)
        assertEquals(0, fake.calls)
    }
}
