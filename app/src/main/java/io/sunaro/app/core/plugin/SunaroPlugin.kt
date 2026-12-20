// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.plugin

import android.content.Context
import io.sunaro.app.core.CoreSettingsRepository
import io.sunaro.app.core.actuator.ActuatorHub
import io.sunaro.app.core.actuator.CapabilityTier
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.digest.InfoSourceRegistry
import io.sunaro.app.core.evolution.AdaptiveTuner
import io.sunaro.app.core.reflex.ReflexRule
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.core.store.SecretStore
import io.sunaro.app.core.world.WorldConfigRepository
import io.sunaro.app.core.world.WorldHub
import kotlinx.coroutines.CoroutineScope

enum class PluginCategory {
    HARDWARE,
    INFORMATION,
    WORLD,
    COMPANION
}

data class PluginDescriptor(
    val id: String,
    val title: String,
    val summary: String,
    val tier: CapabilityTier,
    val category: PluginCategory
)

data class PluginContext(
    val app: Context,
    val bus: SignalBus,
    val actuators: ActuatorHub,
    val tuner: AdaptiveTuner,
    val infoSources: InfoSourceRegistry,
    val world: WorldHub,
    val worldConfig: WorldConfigRepository,
    val settings: CoreSettingsRepository,
    val secrets: SecretStore,
    val store: JsonStore,
    val scope: CoroutineScope
)

/**
 * Hot-pluggable capability contract. Plugins may depend ONLY on `io.sunaro.app.core.*`,
 * never on UI, appearance, surface, or sibling plugins.
 */
interface SunaroPlugin {
    val descriptor: PluginDescriptor
    fun defaultRules(): List<ReflexRule> = emptyList()
    suspend fun start(ctx: PluginContext)
    fun stop()
}

data class PluginStatus(
    val descriptor: PluginDescriptor,
    val running: Boolean,
    val error: String? = null
)
