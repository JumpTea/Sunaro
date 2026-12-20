// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.shell

import io.sunaro.app.R
import io.sunaro.app.core.brain.BrowserSignIn
import io.sunaro.app.core.world.DiscoveryFailure
import io.sunaro.app.core.world.DiscoveryIssue
import io.sunaro.app.core.world.HomeAssistantConfig
import io.sunaro.app.core.world.HomeAuthorization
import io.sunaro.app.core.world.HomeGrant
import io.sunaro.app.core.world.secureHomeAddress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl

private fun SunaroViewModel.currentGrant(home: HomeAssistantConfig): HomeGrant? {
    val value = core.secrets.get(home.slot) ?: return null
    return HomeGrant.parse(value, home.baseUrl)
}

private suspend fun SunaroViewModel.changedHome(old: HomeGrant?) {
    core.world.invalidateHomeAssistant()
    core.conversation.invalidateHomeConfirmations()
    refreshWorldNodes()
    if (old != null && !HomeAuthorization(old.address).revoke(old)) {
        postBanner(getApplication<android.app.Application>().getString(R.string.ha_revoke_local))
    }
}

internal suspend fun SunaroViewModel.disconnectHome(expected: HomeAssistantConfig): Boolean =
    withContext(Dispatchers.IO + NonCancellable) {
        if (!core.worldConfig.stillCurrent(expected)) return@withContext false
        val previous = currentGrant(expected)
        val ok = core.worldConfig.disconnectHome(expected, core.secrets::removeAccount)
        // A failed slot cleanup can still leave the account detached. Revoke its grant too.
        if (ok || !core.worldConfig.current().homeAssistant.enabled) changedHome(previous)
        ok
    }

internal suspend fun SunaroViewModel.saveHomeAssistant(address: String, tokenInput: String): Boolean {
    val secret = tokenInput.trim()
    val previous = core.worldConfig.current().homeAssistant
    if (!HomeGrant.validToken(secret)) throw DiscoveryFailure(DiscoveryIssue.ACCESS)
    if (secureHomeAddress(address) != address) throw DiscoveryFailure(DiscoveryIssue.ADDRESS)
    if (previous.enabled) {
        HomeAuthorization(address).checkReplacement(secret) { core.worldConfig.stillCurrent(previous) }
    }
    currentCoroutineContext().ensureActive()
    return linkHome(previous, address, secret)
}

internal suspend fun SunaroViewModel.signInHome(
    address: String,
    page: String,
    open: suspend (HttpUrl) -> Unit
): Boolean {
    val original = core.worldConfig.current().homeAssistant
    val provider = HomeAuthorization(address)
    val grant = BrowserSignIn(page).signIn(provider, timeoutMs = 180_000, openBrowser = open)
    var saved = false
    try {
        currentCoroutineContext().ensureActive()
        withContext(NonCancellable) {
            saved = linkHome(original, address, grant.sealInput())
        }
        return saved
    } finally {
        if (!saved) provider.revoke(grant)
    }
}

private suspend fun SunaroViewModel.linkHome(
    expected: HomeAssistantConfig,
    address: String,
    input: String
): Boolean = withContext(Dispatchers.IO + NonCancellable) {
    if (secureHomeAddress(address) != address || !core.worldConfig.stillCurrent(expected)) return@withContext false
    val old = currentGrant(expected)
    val saved = runCatching {
        core.worldConfig.saveHomeAssistant(true, address, { slot -> core.secrets.saveAccount(slot, input) },
            core.secrets::remove, expected)
    }.getOrDefault(false)
    if (saved) changedHome(old)
    saved
}
