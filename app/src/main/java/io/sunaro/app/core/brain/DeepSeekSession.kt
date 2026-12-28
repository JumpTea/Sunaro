// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.brain

import io.sunaro.app.core.store.SecretStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import java.io.IOException

internal enum class LoginState {
    IDLE, CONNECTING, IN_BROWSER, VERIFYING, SAVING, SIGNING_OUT, SIGNED_OUT,
    NO_BROWSER, DENIED, TIMED_OUT, NETWORK_ERROR, BUSY, PLATFORM_ERROR, MODEL_UNAVAILABLE,
    STORAGE_ERROR, REMOVAL_FAILED, REMOTE_UNCONFIRMED, EXPIRED;

    val cancellable get() = this == CONNECTING || this == IN_BROWSER || this == VERIFYING
    val working get() = cancellable || this == SAVING || this == SIGNING_OUT
}

internal class ConnectionFailure(val reason: LoginState) : IllegalStateException()

internal interface AccountCredentials {
    fun read(): String?
    fun save(value: String): Boolean
    fun clear(): Boolean
}

internal class StoredGrant(private val store: SecretStore) : AccountCredentials {
    private val slot = "deepseek.browser.v1"
    override fun read() = store.get(slot)
    override fun save(value: String) = store.saveAccount(slot, value)
    override fun clear() = store.removeAccount(slot)
}

/**
 * A browser attempt belongs to its initiating ViewModel and can survive activity recreation.
 * Only the encrypted grant survives process death. Never persist a pending URL, code or verifier.
 */
internal class DeepSeekSession(
    private val credentials: AccountCredentials,
    private val resetUses: () -> Unit,
    private val cancelCalls: () -> Unit,
    private val transport: () -> OkHttpClient = { DeepSeekBrowser.client }
) {
    private val _signedIn = MutableStateFlow(credentials.read()?.let(DeepSeekBrowser::validToken) == true)
    val signedIn = _signedIn.asStateFlow()
    private val _state = MutableStateFlow(LoginState.IDLE)
    val state = _state.asStateFlow()
    private val access = Any()
    private val actions = Any()
    private var action: Job? = null
    private val epoch = MutableStateFlow(Any())
    val accountEpoch = epoch.asStateFlow()
    val generation: Any get() = epoch.value

    fun current(expected: Any): String? = synchronized(access) {
        if (generation === expected && signedIn.value) credentials.read() else null
    }

    fun connect(scope: CoroutineScope, returnPage: String, open: suspend (HttpUrl) -> Unit): Boolean =
        start(scope, LoginState.CONNECTING) {
            val provider = DeepSeekBrowser(transport()) { _state.value = LoginState.VERIFYING }
            var saved = false
            try {
                val token = BrowserSignIn(returnPage).signIn(provider) {
                    _state.value = LoginState.IN_BROWSER
                    open(it)
                }
                currentCoroutineContext().ensureActive()
                provider.verifyCatalog(token)
                val context = currentCoroutineContext()
                // Serialize user cancellation with the admission of this short durable write.
                synchronized(actions) {
                    context.ensureActive()
                    _state.value = LoginState.SAVING
                }
                synchronized(access) {
                    try {
                        resetUses()
                        saved = credentials.save(token)
                    } catch (_: Exception) {
                        throw ConnectionFailure(LoginState.STORAGE_ERROR)
                    }
                    if (!saved) throw ConnectionFailure(LoginState.STORAGE_ERROR)
                    epoch.value = Any()
                    _signedIn.value = true
                }
                LoginState.IDLE
            } finally {
                if (!saved) provider.revokeUncommitted()
            }
        }

    fun cancel() = synchronized(actions) {
        if (_state.value.cancellable) action?.cancel()
    }

    fun disconnect(scope: CoroutineScope): Boolean = start(scope, LoginState.SIGNING_OUT) {
        val (grant, removed) = synchronized(access) {
            val prior = credentials.read()
            prior to invalidate()
        }
        val revoked = grant == null || try {
            DeepSeekBrowser(transport()).revoke(grant)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { false }
        when {
            !removed -> LoginState.REMOVAL_FAILED
            !revoked -> LoginState.REMOTE_UNCONFIRMED
            else -> LoginState.SIGNED_OUT
        }
    }

    /** An old 401, including one from another active request, cannot clear a replacement login. */
    fun expire(expected: Any) = synchronized(access) {
        if (generation === expected && signedIn.value) {
            _state.value = if (invalidate()) LoginState.EXPIRED else LoginState.REMOVAL_FAILED
        }
    }

    private fun invalidate(): Boolean {
        epoch.value = Any()
        _signedIn.value = false
        cancelCalls()
        val removed = runCatching { credentials.clear() }.getOrDefault(false)
        val reset = runCatching { resetUses() }.isSuccess
        return removed && reset
    }

    private fun start(scope: CoroutineScope, initial: LoginState, block: suspend () -> LoginState): Boolean =
        synchronized(actions) {
            val logout = initial == LoginState.SIGNING_OUT
            if (action != null || logout != (_signedIn.value || _state.value == LoginState.REMOVAL_FAILED)) {
                return false
            }
            var next = LoginState.IDLE
            val task = scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
                next = try { block() }
                catch (_: TimeoutCancellationException) { LoginState.TIMED_OUT }
                catch (e: CancellationException) { throw e }
                catch (e: ConnectionFailure) { e.reason }
                catch (_: BrowserSignIn.Denied) { LoginState.DENIED }
                catch (_: IOException) { LoginState.NETWORK_ERROR }
                catch (_: Exception) { LoginState.PLATFORM_ERROR }
            }
            action = task
            _state.value = initial
            task.invokeOnCompletion {
                synchronized(actions) {
                    action = null
                    if (_state.value.working) _state.value = next
                }
            }
            task.start()
            true
        }
}
