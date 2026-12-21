// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.device

import io.sunaro.app.core.DeferralPermission
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.StatFs

internal data class DeviceState(
    val percent: Int? = null,
    val plugged: Boolean? = null,
    val saver: Boolean? = null,
    val thermal: Int? = null,
    val memoryPressure: Boolean? = null,
    val availableMemory: Long? = null,
    val storageFree: Long? = null
) {
    val reasons: List<String> get() = buildList {
        if (thermal != null && thermal >= PowerManager.THERMAL_STATUS_MODERATE) add("系统热压力升高")
        if (memoryPressure == true) add("系统内存紧张")
        if (storageFree != null && storageFree < 1024L * 1024 * 1024) add("可用存储不足 1 GiB")
        if (saver == true) add("省电模式已开启")
        if (percent != null && percent <= 20 && plugged != true) add("电量较低")
    }

    val advice: String get() = when {
        thermal != null && thermal >= PowerManager.THERMAL_STATUS_MODERATE -> "先暂停高负载任务，等手机降温。"
        memoryPressure == true -> "先保存正在编辑的内容，稍后再打开大型应用。"
        storageFree != null && storageFree < 1024L * 1024 * 1024 -> "建议检查下载目录，整理不再需要的文件。"
        saver == true || (percent != null && percent <= 20 && plugged != true) -> "建议接通电源后再处理耗时任务。"
        else -> "已读取的指标中没有发现需要暂缓的情况。"
    }
}

internal inline fun shouldDeferMemory(permission: DeferralPermission, sample: () -> DeviceState): Boolean =
    permission == DeferralPermission.ALLOWED && sample().reasons.isNotEmpty()

internal fun readDeviceState(context: Context): DeviceState {
    val battery = runCatching {
        context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    }.getOrNull()
    val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
    val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
    val power = runCatching { context.getSystemService(PowerManager::class.java) }.getOrNull()
    val memory = runCatching {
        context.getSystemService(ActivityManager::class.java)?.let { manager ->
            ActivityManager.MemoryInfo().also { manager.getMemoryInfo(it) }
        }
    }.getOrNull()
    return DeviceState(
        percent = if (scale != null && scale > 0 && level != null && level in 0..scale)
            (level * 100L / scale).toInt() else null,
        plugged = battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1)?.takeIf { it >= 0 }?.let { it > 0 },
        saver = runCatching { power?.isPowerSaveMode }.getOrNull(),
        thermal = if (Build.VERSION.SDK_INT >= 29) runCatching { power?.currentThermalStatus }.getOrNull() else null,
        memoryPressure = memory?.lowMemory,
        availableMemory = memory?.availMem,
        storageFree = runCatching { StatFs(context.filesDir.path).availableBytes }.getOrNull()
    )
}

private val statusQuery = Regex(
    """(?:请|帮我)?(?:看看|看下|查看|检查一下|检查|打开)?(?:我的)?(?:本机|手机|设备)(?:现在|当前)?(?:状态|怎么样|状态怎么样|还剩多少电|电量|内存|存储空间|发热吗)[？?。！!]*"""
)

internal fun requestsDeviceStatus(input: String) = statusQuery.matches(input.trim())
