// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import androidx.compose.ui.graphics.toArgb
import io.sunaro.app.appearance.AppearanceHost
import io.sunaro.app.appearance.AppearanceRepository
import io.sunaro.app.appearance.ThemeMode
import io.sunaro.app.core.CoreHost
import io.sunaro.app.core.EmanatorCore
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.core.surface.IslandActivityKind
import io.sunaro.app.core.surface.OrbEnvironment
import io.sunaro.app.core.surface.publicNonCall
import io.sunaro.app.surface.overlay.OrbPalette
import io.sunaro.app.surface.overlay.OrbPresentation
import io.sunaro.app.core.live.LiveOverlay
import io.sunaro.app.ui.theme.sunaroColorScheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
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

    private val environment = MutableStateFlow(OrbEnvironment(visible = true, locked = true, live = false))
    private val configuration = MutableStateFlow(Configuration())
    private var overlayBinding: Job? = null
    private var assistant: (Context) -> Boolean = { false }
    internal var openAssistantSettings: (Context) -> Boolean = { false }
        private set

    internal fun bindLiveOverlay(
        state: Flow<OrbEnvironment>,
        openAssistant: (Context) -> Boolean,
        openSettings: (Context) -> Boolean
    ) {
        assistant = openAssistant
        openAssistantSettings = openSettings
        overlayBinding?.cancel()
        overlayBinding = core.scope.launch(Dispatchers.Main.immediate) {
            state.collect { environment.value = it }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        UiStrings.initialize(withAppLanguage().resources)
        configuration.value = Configuration(newConfig)
    }

    override fun onCreate() {
        super.onCreate()
        UiStrings.initialize(withAppLanguage().resources)
        store = JsonStore(this)
        configuration.value = Configuration(resources.configuration)
        val bundle = CoreAssembly.build(this, store) { assistant(it) }
        core = bundle.core
        appearance = AppearanceRepository(store, persistScope = core.scope)
        core.start()
        core.liveCalls.install()
        bindLiveOverlay(
            LiveOverlay.state.map { state ->
                OrbEnvironment(visible = state.visible, locked = state.locked, live = state.call != null)
            },
            LiveOverlay::openAssistant,
            LiveOverlay::openAssistantSettings
        )
        io.sunaro.app.surface.SunaroShortcuts.sync(this)

        core.scope.launch(Dispatchers.Main.immediate) {
            val colors = combine(appearance.config, configuration) { config, device ->
                val preset = appearance.activePreset()
                val dark = when (preset.mode) {
                    ThemeMode.DARK -> true
                    ThemeMode.LIGHT -> false
                    ThemeMode.SYSTEM -> device.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
                }
                val scheme = sunaroColorScheme(this@SunaroApp, preset, config, dark)
                OrbPalette(scheme.background.toArgb(), scheme.surface.toArgb(), scheme.onSurface.toArgb(),
                    scheme.tertiary.toArgb(), scheme.error.toArgb())
            }
            val pending = core.liveIsland.state.map {
                it.satellite != null || it.kind == IslandActivityKind.WORKFLOW_PENDING
            }.distinctUntilChanged()
            combine(core.settings.settings, colors, pending, environment) { settings, palette, badge, status ->
                OrbPresentation(
                    enabled = settings.globalFloatingOrbEnabled,
                    edgeSnap = settings.floatingOrbEdgeSnap,
                    idleOpacity = settings.floatingOrbIdleOpacity,
                    palette = palette,
                    environment = status,
                    pending = badge
                )
            }.collect(bundle.floatingOrbController::sync)
        }

        // Never repost a call, audio level, caption or clock through the ordinary publisher.
        core.scope.launch {
            val publicActivity = core.liveIsland.state.map { it.publicNonCall() }.distinctUntilChanged()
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
    }
}
