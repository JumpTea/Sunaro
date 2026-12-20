// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.plugins.sensor

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.PowerManager
import androidx.core.content.ContextCompat
import io.sunaro.app.core.actuator.ActionCommand
import io.sunaro.app.core.actuator.CapabilityTier
import io.sunaro.app.core.bus.Signal
import io.sunaro.app.core.bus.Topics
import io.sunaro.app.core.evolution.AdaptiveTuner
import io.sunaro.app.core.evolution.TunePolarity
import io.sunaro.app.core.plugin.SunaroPlugin
import io.sunaro.app.core.plugin.PluginCategory
import io.sunaro.app.core.plugin.PluginContext
import io.sunaro.app.core.plugin.PluginDescriptor
import io.sunaro.app.core.reflex.CompareOp
import io.sunaro.app.core.reflex.ReflexRule
import io.sunaro.app.core.reflex.RuleCondition
import io.sunaro.app.core.reflex.RuleOrigin
import io.sunaro.app.core.reflex.RuleState

/**
 * Low-power L1 environment & posture sensing plugin using Android [SensorManager]:
 * - Light (`TYPE_LIGHT`), Proximity (`TYPE_PROXIMITY`), Gravity (`TYPE_GRAVITY` / `TYPE_ACCELEROMETER`)
 * - Debounces face-down detection (2.5s) to prevent accidental triggers.
 */
class EnvironmentSensorPlugin : SunaroPlugin, SensorEventListener {

    override val descriptor: PluginDescriptor = PluginDescriptor(
        id = "plugin.l1.sensor",
        title = "环境光线与姿态感知",
        summary = "低功耗监听环境光、距离与扣屏姿态，支持暗光柔光护眼及可选扣屏静音",
        tier = CapabilityTier.L1_STANDARD,
        category = PluginCategory.HARDWARE
    )

    private var sensorManager: SensorManager? = null
    private var ctx: PluginContext? = null
    private var lightSensor: Sensor? = null
    private var proxSensor: Sensor? = null
    private var gravitySensor: Sensor? = null
    private var screenReceiver: BroadcastReceiver? = null
    private var sensorsRegistered: Boolean = false

    private var lastLux: Double = 120.0
    private var isNear: Boolean = false
    private var gravityZ: Float = 9.8f
    private var faceDownCandidateSince: Long = 0L
    private var faceDownConfirmed: Boolean = false
    private var lastEmitMs: Long = 0L
    private var lastEmittedLux: Double = Double.NaN
    private var lastEmittedNear: Boolean = false
    private var lastEmittedFaceDown: Boolean = false

    override fun defaultRules(): List<ReflexRule> = listOf(
        ReflexRule(
            id = "sensor.dark.comfort",
            title = "暗光柔和护眼",
            topic = Topics.HW_SENSOR,
            condition = RuleCondition(
                key = "lux",
                op = CompareOp.LT,
                threshold = 12.0,
                tunedParam = PARAM_DARK_LUX
            ),
            actions = listOf(
                ActionCommand(target = "l1.comfort", verb = "warm", args = mapOf("level" to "0.24")),
                ActionCommand(target = "l1.comfort", verb = "dim", args = mapOf("level" to "0.14"))
            ),
            state = RuleState.ACTIVE,
            origin = RuleOrigin.FACTORY
        ),
        ReflexRule(
            id = "sensor.facedown.dnd",
            title = "手机扣屏静默勿扰",
            topic = Topics.HW_SENSOR,
            condition = RuleCondition(
                key = "faceDown",
                op = CompareOp.EQ,
                threshold = 1.0
            ),
            actions = listOf(
                ActionCommand(target = "l1.dnd", verb = "priority"),
                ActionCommand(target = "l1.haptics", verb = "tick")
            ),
            state = RuleState.DORMANT,
            origin = RuleOrigin.FACTORY
        )
    )

    override suspend fun start(ctx: PluginContext) {
        this.ctx = ctx
        declareDarkThreshold(ctx.tuner)

        val mgr = ctx.app.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return
        sensorManager = mgr
        lightSensor = mgr.getDefaultSensor(Sensor.TYPE_LIGHT)
        proxSensor = mgr.getDefaultSensor(Sensor.TYPE_PROXIMITY)
        gravitySensor = mgr.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: mgr.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                when (intent?.action) {
                    Intent.ACTION_SCREEN_OFF -> unregisterSensors()
                    Intent.ACTION_SCREEN_ON -> registerSensors()
                }
            }
        }
        screenReceiver = receiver
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        ContextCompat.registerReceiver(ctx.app, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)

        val power = ctx.app.getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (power?.isInteractive != false) {
            registerSensors()
        }
    }

    override fun stop() {
        unregisterSensors()
        val receiver = screenReceiver
        screenReceiver = null
        if (receiver != null) {
            runCatching { ctx?.app?.unregisterReceiver(receiver) }
        }
        sensorManager = null
        ctx = null
    }

    private fun registerSensors() {
        if (sensorsRegistered) return
        val mgr = sensorManager ?: return
        sensorsRegistered = true
        lightSensor?.let { mgr.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL, BATCH_LATENCY_US) }
        proxSensor?.let { mgr.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL, BATCH_LATENCY_US) }
        gravitySensor?.let { mgr.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL, BATCH_LATENCY_US) }
    }

    private fun unregisterSensors() {
        if (!sensorsRegistered) return
        sensorsRegistered = false
        faceDownCandidateSince = 0L
        runCatching { sensorManager?.unregisterListener(this) }
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event == null) return
        val now = System.currentTimeMillis()
        when (event.sensor.type) {
            Sensor.TYPE_LIGHT -> {
                lastLux = event.values.firstOrNull()?.toDouble() ?: lastLux
            }
            Sensor.TYPE_PROXIMITY -> {
                val maxRange = event.sensor.maximumRange.coerceAtLeast(1f)
                val dist = event.values.firstOrNull() ?: maxRange
                isNear = dist < maxRange && dist < 5f
            }
            Sensor.TYPE_GRAVITY, Sensor.TYPE_ACCELEROMETER -> {
                gravityZ = event.values.getOrNull(2) ?: gravityZ
            }
        }

        val rawFaceDown = isNear && gravityZ < -8.2f
        if (rawFaceDown) {
            if (faceDownCandidateSince == 0L) faceDownCandidateSince = now
            if (!faceDownConfirmed && now - faceDownCandidateSince >= FACE_DOWN_DEBOUNCE_MS) {
                faceDownConfirmed = true
                emitSignal(now, force = true)
                return
            }
        } else {
            faceDownCandidateSince = 0L
            if (faceDownConfirmed) {
                faceDownConfirmed = false
                emitSignal(now, force = true)
                return
            }
        }

        val changed = isNear != lastEmittedNear ||
            faceDownConfirmed != lastEmittedFaceDown ||
            isSignificantLuxDelta(lastLux, lastEmittedLux)
        val elapsed = now - lastEmitMs
        if ((changed && elapsed >= EMIT_THROTTLE_MS) || elapsed >= HEARTBEAT_INTERVAL_MS) {
            emitSignal(now, force = true)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun emitSignal(now: Long, force: Boolean) {
        if (!force && now - lastEmitMs < EMIT_THROTTLE_MS) return
        lastEmitMs = now
        lastEmittedLux = lastLux
        lastEmittedNear = isNear
        lastEmittedFaceDown = faceDownConfirmed
        ctx?.bus?.tryEmit(
            Signal(
                topic = Topics.HW_SENSOR,
                values = mapOf(
                    "lux" to lastLux,
                    "near" to if (isNear) 1.0 else 0.0,
                    "faceDown" to if (faceDownConfirmed) 1.0 else 0.0
                ),
                tags = mapOf(
                    "faceDown" to if (faceDownConfirmed) "1" else "0"
                )
            )
        )
    }

    companion object {
        const val PARAM_DARK_LUX = "sensor.dark_lux"
        private const val FACE_DOWN_DEBOUNCE_MS = 2500L
        private const val EMIT_THROTTLE_MS = 1200L
        private const val HEARTBEAT_INTERVAL_MS = 15_000L
        private const val BATCH_LATENCY_US = 1_500_000

        internal fun declareDarkThreshold(tuner: AdaptiveTuner) = tuner.declare(
                key = PARAM_DARK_LUX,
                default = 12.0,
                min = 2.0,
                max = 50.0,
                step = 2.0,
                polarity = TunePolarity.LOWER_IS_STRICTER
            )

        internal fun isSignificantLuxDelta(currentLux: Double, previousLux: Double): Boolean {
            if (previousLux.isNaN()) return true
            return kotlin.math.abs(currentLux - previousLux) >= maxOf(2.0, previousLux * 0.12)
        }
    }
}
