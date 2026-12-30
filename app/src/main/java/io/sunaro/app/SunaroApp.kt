// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import android.app.Application
import android.content.Context
import io.sunaro.app.appearance.AppearanceHost
import io.sunaro.app.appearance.AppearanceRepository
import io.sunaro.app.core.CoreHost
import io.sunaro.app.core.EmanatorCore
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.core.surface.LiveIslandSnapshot
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** The activity only needs the usage callback. Launcher registration stays in the app layer. */
internal fun interface ShortcutReporter {
    fun reportUsed(context: Context, target: String?)
}

internal val SunaroShortcuts = ShortcutReporter(io.sunaro.app.surface.SunaroShortcuts::reportUsed)

class SunaroApp : Application(), CoreHost, AppearanceHost {

    private lateinit var store: JsonStore
    override lateinit var appearance: AppearanceRepository
        private set
    override lateinit var core: EmanatorCore
        private set

    private data class OverlaySyncKey(
        val comfort: io.sunaro.app.core.actuator.ComfortState,
        val globalOverlay: Boolean,
        val comfortTintHex: String,
        val backgroundHex: String
    )

    override fun onCreate() {
        super.onCreate()
        UiStrings.initialize(resources)
        store = JsonStore(this)
        val bundle = CoreAssembly.build(this, store)
        core = bundle.core
        appearance = AppearanceRepository(store, persistScope = core.scope)
        core.start()
        io.sunaro.app.surface.SunaroShortcuts.sync(this)

        // Audio levels, captions and the on-screen clock must never trigger a system repost.
        core.scope.launch {
            val publicActivity = core.liveIsland.state.map { snapshot ->
                LiveIslandSnapshot(
                    active = snapshot.active,
                    kind = snapshot.kind,
                    safeLockscreenTitle = snapshot.safeLockscreenTitle,
                    launchTarget = snapshot.launchTarget
                )
            }.distinctUntilChanged()
            combine(
                core.settings.settings.map { it.dynamicIslandEnabled }.distinctUntilChanged(),
                publicActivity, ::Pair
            ).collect { (enabled, status) -> bundle.islandPublisher.sync(enabled, status) }
        }

        // Keep desktop Glance widget synchronized with live theme changes (debounced)
        core.scope.launch {
            appearance.config.drop(1).collectLatest {
                delay(350L)
                bundle.widgetPublisher.refreshOnly()
            }
        }

        // Keep opt-in global floating eye-comfort overlay synchronized with state & theme palette
        core.scope.launch {
            combine(
                core.comfort.state,
                core.settings.settings,
                appearance.config
            ) { comfortState, settingsState, _ ->
                val preset = appearance.activePreset()
                OverlaySyncKey(
                    comfort = comfortState,
                    globalOverlay = settingsState.globalComfortOverlay,
                    comfortTintHex = preset.palette.comfortTint,
                    backgroundHex = preset.palette.background
                )
            }
                .distinctUntilChanged()
                .collect { key ->
                    bundle.overlayController.sync(
                        globalEnabled = key.globalOverlay,
                        comfort = key.comfort,
                        comfortTintHex = key.comfortTintHex,
                        backgroundHex = key.backgroundHex
                    )
                }
        }
    }
}
