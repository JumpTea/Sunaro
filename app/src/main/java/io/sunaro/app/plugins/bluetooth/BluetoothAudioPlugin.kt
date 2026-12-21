// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.plugins.bluetooth

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import io.sunaro.app.core.actuator.ActionCommand
import io.sunaro.app.core.actuator.CapabilityTier
import io.sunaro.app.core.bus.Signal
import io.sunaro.app.core.bus.Topics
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
 * Zero-permission-first Bluetooth audio peripheral sensing via [AudioManager.AudioDeviceCallback].
 * Detects Bluetooth A2DP / SCO / BLE headsets & speakers without requiring runtime permission dialogs.
 */
class BluetoothAudioPlugin : SunaroPlugin {

    override val descriptor: PluginDescriptor = PluginDescriptor(
        id = "plugin.l1.bluetooth_audio",
        title = "蓝牙音频外设感知",
        summary = "免权限监听蓝牙耳机/车载/音箱连接与断开，支持断耳机防外放静音与安全音量守护",
        tier = CapabilityTier.L1_STANDARD,
        category = PluginCategory.HARDWARE
    )

    private var audioManager: AudioManager? = null
    private var callback: AudioDeviceCallback? = null
    private var hadBtAudio: Boolean = false

    override fun defaultRules(): List<ReflexRule> = listOf(
        ReflexRule(
            id = "bt.disconnect.mute",
            title = "断耳机防外放静音",
            topic = Topics.HW_AUDIO_ROUTE,
            condition = RuleCondition(
                key = "connected",
                op = CompareOp.EQ,
                threshold = 0.0,
                requireTag = mapOf("kind" to "bt_audio")
            ),
            actions = listOf(
                ActionCommand(target = "l1.volume", verb = "mute", args = mapOf("channel" to "music")),
                ActionCommand(target = "l1.notice", verb = "say", args = mapOf("text" to "蓝牙音频已断开，已自动静音媒体防外放。"))
            ),
            state = RuleState.ACTIVE,
            origin = RuleOrigin.FACTORY
        ),
        ReflexRule(
            id = "bt.connect.safe_volume",
            title = "连耳机舒适音量",
            topic = Topics.HW_AUDIO_ROUTE,
            condition = RuleCondition(
                key = "connected",
                op = CompareOp.EQ,
                threshold = 1.0,
                requireTag = mapOf("kind" to "bt_audio")
            ),
            actions = listOf(
                ActionCommand(target = "l1.volume", verb = "set", args = mapOf("channel" to "music", "fraction" to "0.40"))
            ),
            state = RuleState.DORMANT,
            origin = RuleOrigin.FACTORY
        )
    )

    override suspend fun start(ctx: PluginContext) {
        if (callback != null || audioManager != null) stop()
        val mgr = ctx.app.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        audioManager = mgr
        val initialBt = currentBtDevices(mgr)
        hadBtAudio = initialBt.isNotEmpty()
        if (hadBtAudio) {
            val name = initialBt.firstOrNull()?.productName?.toString().orEmpty().ifBlank { "蓝牙音频设备" }
            emitRoute(ctx, connected = true, deviceName = name)
        }

        val cb = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                val btList = currentBtDevices(mgr)
                if (btList.isNotEmpty() && !hadBtAudio) {
                    hadBtAudio = true
                    val name = btList.firstOrNull()?.productName?.toString().orEmpty().ifBlank { "蓝牙音频设备" }
                    emitRoute(ctx, connected = true, deviceName = name)
                }
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                val btList = currentBtDevices(mgr)
                if (btList.isEmpty() && hadBtAudio) {
                    hadBtAudio = false
                    val removedName = removedDevices?.firstOrNull { isBtAudio(it) }?.productName?.toString().orEmpty()
                        .ifBlank { "蓝牙音频设备" }
                    emitRoute(ctx, connected = false, deviceName = removedName)
                }
            }
        }
        callback = cb
        mgr.registerAudioDeviceCallback(cb, Handler(Looper.getMainLooper()))
    }

    override fun stop() {
        val mgr = audioManager
        val cb = callback
        if (mgr != null && cb != null) {
            runCatching { mgr.unregisterAudioDeviceCallback(cb) }
        }
        callback = null
        audioManager = null
        hadBtAudio = false
    }

    private fun currentBtDevices(mgr: AudioManager): List<AudioDeviceInfo> {
        return mgr.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter(::isBtAudio)
    }

    private fun isBtAudio(info: AudioDeviceInfo): Boolean {
        val type = info.type
        if (type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
            return true
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            (type == AudioDeviceInfo.TYPE_BLE_HEADSET || type == AudioDeviceInfo.TYPE_BLE_SPEAKER)
        ) {
            return true
        }
        return false
    }

    private fun emitRoute(ctx: PluginContext, connected: Boolean, deviceName: String) {
        ctx.bus.tryEmit(
            Signal(
                topic = Topics.HW_AUDIO_ROUTE,
                values = mapOf("connected" to if (connected) 1.0 else 0.0),
                tags = mapOf(
                    "kind" to "bt_audio",
                    "device" to deviceName
                )
            )
        )
    }
}
