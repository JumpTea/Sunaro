// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import android.content.Context
import io.sunaro.app.core.CoreSettingsRepository
import io.sunaro.app.core.EmanatorCore
import io.sunaro.app.core.actuator.CalendarAlarmActuator
import io.sunaro.app.core.actuator.ComfortActuator
import io.sunaro.app.core.actuator.ComfortChannel
import io.sunaro.app.core.actuator.DndActuator
import io.sunaro.app.core.actuator.HapticsActuator
import io.sunaro.app.core.actuator.MediaControlActuator
import io.sunaro.app.core.actuator.NoticeActuator
import io.sunaro.app.core.actuator.ShizukuL2Bridge
import io.sunaro.app.core.actuator.VolumeActuator
import io.sunaro.app.core.agent.DshGoBridge
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.plugins.battery.BatteryPlugin
import io.sunaro.app.plugins.bluetooth.BluetoothAudioPlugin
import io.sunaro.app.plugins.infotap.InfoTapPlugin
import io.sunaro.app.plugins.sensor.EnvironmentSensorPlugin
import io.sunaro.app.plugins.world.WorldPlugin
import io.sunaro.app.surface.overlay.SystemComfortOverlayController
import io.sunaro.app.surface.widget.GlanceDeskPublisher

/**
 * Single composition root wiring hot-pluggable plugins, L1/L2 actuators,
 * world adapters, external partner bridges, and OS surface controllers.
 *
 * Adding a new capability plugin requires only creating its package under `plugins/`
 * and adding one line to the `plugins` list below.
 */
object CoreAssembly {

    data class Bundle(
        val core: EmanatorCore,
        val widgetPublisher: GlanceDeskPublisher,
        val overlayController: SystemComfortOverlayController
    )

    fun build(context: Context, store: JsonStore): Bundle {
        val app = context.applicationContext
        val bus = SignalBus()
        val settings = CoreSettingsRepository(store)
        val comfort = ComfortChannel()
        val widgetPublisher = GlanceDeskPublisher(app)
        val overlayController = SystemComfortOverlayController(app)

        val l2Bridge = ShizukuL2Bridge(
            isEnabledProvider = { settings.current().l2Enabled }
        )
        val dshGoBridge = DshGoBridge(
            context = app,
            customPackageProvider = { settings.current().dshGoPackage }
        )

        val plugins = listOf(
            BatteryPlugin(),
            EnvironmentSensorPlugin(),
            BluetoothAudioPlugin(),
            InfoTapPlugin(),
            WorldPlugin()
        )

        val actuators = listOf(
            VolumeActuator(app),
            DndActuator(app),
            ComfortActuator(comfort),
            NoticeActuator(bus),
            MediaControlActuator(app),
            CalendarAlarmActuator(app),
            HapticsActuator(app) { settings.current().hapticsEnabled }
        )

        val core = EmanatorCore(
            appContext = app,
            initialPlugins = plugins,
            initialActuators = actuators,
            comfort = comfort,
            l2Bridge = l2Bridge,
            initialWorldAdapters = emptyList(),
            initialAgentBridges = listOf(dshGoBridge),
            surfacePublishers = listOf(widgetPublisher),
            store = store,
            settings = settings,
            bus = bus
        )

        core.prepareMailReply = io.sunaro.app.plugins.infotap.NotificationReply::prepare
        return Bundle(
            core = core,
            widgetPublisher = widgetPublisher,
            overlayController = overlayController
        )
    }
}
