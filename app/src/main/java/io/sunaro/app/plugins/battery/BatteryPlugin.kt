// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.plugins.battery

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.core.content.ContextCompat
import io.sunaro.app.core.actuator.ActionCommand
import io.sunaro.app.core.actuator.CapabilityTier
import io.sunaro.app.core.bus.Signal
import io.sunaro.app.core.bus.Topics
import io.sunaro.app.core.evolution.TunePolarity
import io.sunaro.app.core.plugin.SunaroPlugin
import io.sunaro.app.core.plugin.PluginCategory
import io.sunaro.app.core.plugin.PluginContext
import io.sunaro.app.core.plugin.PluginDescriptor
import io.sunaro.app.core.reflex.CompareOp
import io.sunaro.app.core.reflex.ReflexRule
import io.sunaro.app.core.reflex.RuleCondition
import io.sunaro.app.core.reflex.RuleOrigin

/**
 * First L1 compliant hardware telemetry plugin.
 * Observes public [Intent.ACTION_BATTERY_CHANGED] broadcasts for charge level,
 * temperature (°C), and charging status with zero special permissions.
 */
class BatteryPlugin : SunaroPlugin {

    override val descriptor: PluginDescriptor = PluginDescriptor(
        id = "plugin.l1.battery",
        title = "电池温控与电量哨兵",
        summary = "通过系统公开 BatteryManager 实时监听电量、充电状态与电池温度，驱动本地自动护航",
        tier = CapabilityTier.L1_STANDARD,
        category = PluginCategory.HARDWARE
    )

    private var appContext: Context? = null
    private var receiver: BroadcastReceiver? = null
    private var lastStateSignature: Triple<Int, Double, Boolean>? = null

    override fun defaultRules(): List<ReflexRule> = listOf(
        ReflexRule(
            id = "battery.hot.guard",
            title = "机身偏热柔光守护",
            topic = Topics.HW_BATTERY,
            condition = RuleCondition(
                key = "tempC",
                op = CompareOp.GT,
                threshold = 42.0,
                tunedParam = PARAM_HOT_C
            ),
            actions = listOf(
                ActionCommand(
                    target = "l1.comfort",
                    verb = "dim",
                    args = mapOf("level" to "0.15")
                ),
                ActionCommand(
                    target = "l1.notice",
                    verb = "say",
                    args = mapOf(
                        "text" to "察觉到机身温度有些升高，已为你轻微柔化画面亮度，记得让手机歇一歇。"
                    )
                )
            ),
            origin = RuleOrigin.FACTORY
        ),
        ReflexRule(
            id = "battery.low.guard",
            title = "低电量柔光节能",
            topic = Topics.HW_BATTERY,
            condition = RuleCondition(
                key = "level",
                op = CompareOp.LT,
                threshold = 20.0,
                tunedParam = PARAM_LOW_PCT,
                requireTag = mapOf("charging" to "0")
            ),
            actions = listOf(
                ActionCommand(
                    target = "l1.comfort",
                    verb = "dim",
                    args = mapOf("level" to "0.10")
                ),
                ActionCommand(
                    target = "l1.notice",
                    verb = "say",
                    args = mapOf(
                        "text" to "电量已经偏低且尚未充电，已轻轻调柔界面光线帮你多留一点续航。"
                    )
                )
            ),
            origin = RuleOrigin.FACTORY
        )
    )

    override suspend fun start(ctx: PluginContext) {
        if (receiver != null) stop()
        ctx.tuner.declare(
            key = PARAM_HOT_C,
            default = 42.0,
            min = 38.0,
            max = 48.0,
            step = 1.0,
            polarity = TunePolarity.HIGHER_IS_STRICTER
        )
        ctx.tuner.declare(
            key = PARAM_LOW_PCT,
            default = 20.0,
            min = 10.0,
            max = 35.0,
            step = 5.0,
            polarity = TunePolarity.LOWER_IS_STRICTER
        )

        val app = ctx.app.applicationContext
        appContext = app

        val br = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent == null) return
                emitFromIntent(ctx, intent)
            }
        }
        receiver = br

        val sticky = ContextCompat.registerReceiver(
            app,
            br,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        if (sticky != null) {
            emitFromIntent(ctx, sticky)
        }
    }

    override fun stop() {
        val app = appContext
        val br = receiver
        if (app != null && br != null) {
            runCatching { app.unregisterReceiver(br) }
        }
        receiver = null
        appContext = null
        lastStateSignature = null
    }

    private fun emitFromIntent(ctx: PluginContext, intent: Intent) {
        val rawLevel = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val pct = if (rawLevel >= 0) {
            (rawLevel.toDouble() * 100.0 / scale).coerceIn(0.0, 100.0)
        } else {
            0.0
        }
        val tempTenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0)
        val tempC = (tempTenths / 10.0).coerceIn(-50.0, 150.0)
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL

        val sig = Triple(pct.toInt(), tempC, charging)
        if (sig == lastStateSignature) return
        lastStateSignature = sig

        ctx.bus.tryEmit(
            Signal(
                topic = Topics.HW_BATTERY,
                values = mapOf(
                    "level" to pct,
                    "tempC" to tempC,
                    "charging" to if (charging) 1.0 else 0.0
                ),
                tags = mapOf(
                    "charging" to if (charging) "1" else "0"
                )
            )
        )
    }

    companion object {
        const val PARAM_HOT_C = "battery.hot_c"
        const val PARAM_LOW_PCT = "battery.low_pct"
    }
}
