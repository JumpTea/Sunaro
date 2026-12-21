// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.hub

import android.content.Context
import android.os.SystemClock
import io.sunaro.app.core.EmanatorCore
import io.sunaro.app.core.actuator.HubDevicePort
import io.sunaro.app.core.bus.Topics
import io.sunaro.app.core.digest.InboxAccess
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.core.store.SecretStore
import io.sunaro.app.core.store.HistoryCipher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

internal fun EmanatorCore.buildMobileHub(context: Context): MobileHub {
    val config = { settings.current().brain }
    val key = { secrets.get(SecretStore.KEY_BRAIN_API) }
    return MobileHub(
        scope, JsonStore(context.noBackupFilesDir), HubDevicePort(actuators, ruleBook, tuner),
        access = { InboxAccess.notificationsAllowed(context) },
        target = { HubTarget.from(config())?.takeIf { !key().isNullOrBlank() } },
        visible = {
            val muted = settings.current().notifFilter.mutedPackages
            if (muted.isEmpty()) infoBuffer.itemsFlow.value
            else infoBuffer.itemsFlow.value.filter { it.sourcePkg !in muted }
        },
        weights = { tuner.state.value.pkgImportance },
        model = HubCloudClient(config, key),
        battery = { bus.latestFor(Topics.HW_BATTERY) },
        elapsed = SystemClock::elapsedRealtime,
        details = HubDetails(infoBuffer::markHandled) { draft ->
            (actuators.get("l1.schedule") as? io.sunaro.app.core.actuator.CalendarAlarmActuator)
                ?.openDraft(draft.title, draft.start) == true
        },
        context = AndroidContextPort(context),
        vault = HubVault(JsonStore(context.noBackupFilesDir), store.historyCipher ?: HistoryCipher.android())
    )
}

internal suspend fun EmanatorCore.startMobileHub() {
    mobileHub.load()
    reflex.onDeviceSignal = mobileHub::signal
    mobileHub.watchContext()
    scope.launch(Dispatchers.IO) {
        infoBuffer.itemsFlow.collect {
            if (mobileHub.config.allows(Scene.INBOX)) mobileHub.refreshInbox()
        }
    }
    scope.launch(Dispatchers.IO) {
        settings.settings.map { it.brain to it.notifFilter }.distinctUntilChanged().drop(1).collect {
            mobileHub.refresh()
        }
    }
    scope.launch(Dispatchers.IO) {
        tuner.state.map { it.pkgImportance }.distinctUntilChanged().drop(1).collect {
            if (mobileHub.config.allows(Scene.PRIORITY)) mobileHub.refresh()
        }
    }
}

internal fun MobileHub.watchContext() {
    scope.launch(dispatcher) {
        state.map { it.config.allows(Scene.CALENDAR) to it.config.allows(Scene.MISSED) }
            .distinctUntilChanged().collectLatest { (calendar, calls) ->
                if (!calendar && !calls) return@collectLatest
                context.changes(calendar, calls).collect { locked { updateContext() } }
            }
    }
    scope.launch(dispatcher) {
        state.map { it.context.slots }.distinctUntilChanged().collectLatest { slots ->
            if (slots == null) return@collectLatest
            while (true) {
                val at = now()
                val next = HubContext(slots = slots).nextBoundary(at) ?: break
                val wait = try {
                    Math.subtractExact(next, at)
                } catch (_: ArithmeticException) {
                    Long.MAX_VALUE
                }
                delay(wait.coerceAtLeast(1))
                locked { if (config.allows(Scene.CALENDAR)) updateContext() }
            }
        }
    }
}
