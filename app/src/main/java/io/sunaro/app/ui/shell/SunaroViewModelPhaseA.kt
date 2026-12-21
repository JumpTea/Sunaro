// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.shell

import android.app.Application
import androidx.lifecycle.viewModelScope
import io.sunaro.app.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import io.sunaro.app.core.brain.BrainTestResult
import io.sunaro.app.core.digest.InfoItem
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

val SunaroViewModel.infoItems: StateFlow<List<InfoItem>> get() = core.infoBuffer.itemsFlow

fun SunaroViewModel.testBrainConnection(
    forVision: Boolean,
    onResult: (BrainTestResult) -> Unit
) {
    viewModelScope.launch {
        val result = core.brain.testCloudConnection(forVision = forVision)
        onResult(result)
    }
}

private fun SunaroViewModel.changeInbox(update: () -> Boolean) {
    viewModelScope.launch {
        val saved = infoWrites.withLock {
            withContext(Dispatchers.IO) {
                val success = update()
                core.digest.rebuildLocal()
                success
            }
        }
        if (!saved) postBanner(getApplication<Application>().getString(R.string.info_save_failed))
    }
}

fun SunaroViewModel.markInfoHandled(id: String, handled: Boolean = true) =
    changeInbox { core.infoBuffer.markHandled(id, handled) }

fun SunaroViewModel.markVisibleInfo(ids: Set<String>, handled: Boolean) =
    changeInbox { core.infoBuffer.markVisible(ids, handled) }

fun SunaroViewModel.clearHandledInfo(ids: Set<String>) = changeInbox { core.infoBuffer.clearHandled(ids) }

fun SunaroViewModel.setBlockOtpCodes(enabled: Boolean) = changeInbox {
    core.settings.update { it.copy(notifFilter = it.notifFilter.copy(blockOtpCodes = enabled)) }
}

fun SunaroViewModel.muteNotificationPackage(pkg: String) {
    val name = pkg.trim()
    if (name.isEmpty()) return
    changeInbox {
        core.settings.update {
            it.copy(notifFilter = it.notifFilter.copy(mutedPackages = it.notifFilter.mutedPackages + name))
        }
    }
}

fun SunaroViewModel.unmuteNotificationPackage(pkg: String) {
    val name = pkg.trim()
    if (name.isEmpty()) return
    changeInbox {
        core.settings.update {
            it.copy(notifFilter = it.notifFilter.copy(mutedPackages = it.notifFilter.mutedPackages - name))
        }
    }
}

fun SunaroViewModel.rateInfoSource(pkg: String, important: Boolean?) {
    val name = pkg.trim()
    if (name.isEmpty()) return
    changeInbox {
        if (important == null) core.tuner.resetNotificationPriority(name)
        else core.tuner.notifyFeedback(name, opened = important)
    }
}
