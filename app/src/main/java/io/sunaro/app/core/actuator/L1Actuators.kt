// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.actuator

import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager
import android.provider.Settings
import io.sunaro.app.core.bus.Signal
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.bus.Topics
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

data class ComfortState(
    val dim: Float = 0f,
    val warmth: Float = 0f
)

class ComfortChannel {
    private val _state = MutableStateFlow(ComfortState())
    val state: StateFlow<ComfortState> = _state.asStateFlow()

    fun update(transform: (ComfortState) -> ComfortState) {
        _state.update { current ->
            val next = transform(current)
            ComfortState(
                dim = next.dim.coerceIn(0f, 0.7f),
                warmth = next.warmth.coerceIn(0f, 0.6f)
            )
        }
    }

    fun setDim(dim: Float) = update { it.copy(dim = dim) }
    fun setWarmth(warmth: Float) = update { it.copy(warmth = warmth) }
    fun reset() { _state.value = ComfortState() }
    internal fun replaceIfUnchanged(before: ComfortState, after: ComfortState) =
        _state.compareAndSet(before, after)
}

class VolumeActuator(context: Context) : Actuator {
    private val audio = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    internal val mediaService get() = audio
    private val savedLevels = ConcurrentHashMap<Int, Int>()

    override val id: String = "l1.volume"
    override val tier: CapabilityTier = CapabilityTier.L1_STANDARD
    override val title: String = "多通道音量调控"

    override fun available(): Boolean = true

    fun getFraction(channel: String = "music"): Float {
        val stream = resolveStream(channel)
        val max = audio.getStreamMaxVolume(stream).coerceAtLeast(1)
        return audio.getStreamVolume(stream).toFloat() / max.toFloat()
    }

    fun setFraction(channel: String = "music", fraction: Float): Int {
        val stream = resolveStream(channel)
        val max = audio.getStreamMaxVolume(stream).coerceAtLeast(1)
        val target = (max * fraction.coerceIn(0f, 1f)).roundToInt().coerceIn(0, max)
        runCatching { audio.setStreamVolume(stream, target, 0) }
            .onFailure { return (getFraction(channel) * 100f).roundToInt() }
        return (fraction.coerceIn(0f, 1f) * 100f).roundToInt()
    }

    override suspend fun execute(command: ActionCommand): ActuatorResult {
        val ch = command.args["channel"] ?: "music"
        val stream = resolveStream(ch)
        val label = channelLabel(ch)
        val max = audio.getStreamMaxVolume(stream).coerceAtLeast(1)

        return try {
            when (command.verb.lowercase()) {
                "set" -> {
                    val fraction = command.args["fraction"]?.toFloatOrNull()?.coerceIn(0f, 1f)
                        ?: return ActuatorResult.Failed("缺少有效的 fraction 参数")
                    val target = (max * fraction).roundToInt().coerceIn(0, max)
                    audio.setStreamVolume(stream, target, 0)
                    val pct = (fraction * 100f).roundToInt()
                    ActuatorResult.Done("${label}音量已调至 $pct%")
                }
                "adjust" -> {
                    val delta = command.args["delta"]?.toFloatOrNull() ?: 0.1f
                    val next = (getFraction(ch) + delta).coerceIn(0f, 1f)
                    val target = (max * next).roundToInt().coerceIn(0, max)
                    audio.setStreamVolume(stream, target, 0)
                    val pct = (next * 100f).roundToInt()
                    ActuatorResult.Done("${label}音量已调至 $pct%")
                }
                "mute" -> {
                    val current = audio.getStreamVolume(stream)
                    if (current > 0) savedLevels[stream] = current
                    audio.setStreamVolume(stream, 0, 0)
                    ActuatorResult.Done("${label}音量已静音")
                }
                "restore" -> {
                    val prev = savedLevels.remove(stream) ?: (max / 3).coerceAtLeast(1)
                    audio.setStreamVolume(stream, prev.coerceIn(0, max), 0)
                    ActuatorResult.Done("已恢复${label}音量")
                }
                else -> ActuatorResult.Failed("未知音量指令: ${command.verb}")
            }
        } catch (_: SecurityException) {
            ActuatorResult.NeedsPermission(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
        }
    }

    private fun resolveStream(channel: String): Int = when (channel.lowercase()) {
        "ring", "ringtone" -> AudioManager.STREAM_RING
        "notification", "notif" -> AudioManager.STREAM_NOTIFICATION
        "alarm" -> AudioManager.STREAM_ALARM
        else -> AudioManager.STREAM_MUSIC
    }

    private fun channelLabel(channel: String): String = when (channel.lowercase()) {
        "ring", "ringtone" -> "铃声"
        "notification", "notif" -> "通知"
        "alarm" -> "闹钟"
        else -> "媒体"
    }
}

class DndActuator(context: Context) : Actuator {
    private val nm = context.applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private var previousFilter: Int? = null

    override val id: String = "l1.dnd"
    override val tier: CapabilityTier = CapabilityTier.L1_STANDARD
    override val title: String = "细分勿扰模式调控"

    override fun available(): Boolean = nm.isNotificationPolicyAccessGranted

    fun currentFilter(): Int = nm.currentInterruptionFilter

    override suspend fun execute(command: ActionCommand): ActuatorResult {
        if (!nm.isNotificationPolicyAccessGranted) {
            return ActuatorResult.NeedsPermission(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
        }
        return try {
            when (command.verb.lowercase()) {
                "on", "enable", "priority" -> {
                    savePriorFilter()
                    nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
                    ActuatorResult.Done("已开启优先勿扰模式")
                }
                "alarms" -> {
                    savePriorFilter()
                    nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALARMS)
                    ActuatorResult.Done("已开启仅闹钟勿扰模式")
                }
                "none", "silent" -> {
                    savePriorFilter()
                    nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_NONE)
                    ActuatorResult.Done("已开启完全静音勿扰")
                }
                "off", "disable" -> {
                    nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
                    previousFilter = null
                    ActuatorResult.Done("已关闭勿扰模式")
                }
                "restore" -> {
                    val target = previousFilter ?: NotificationManager.INTERRUPTION_FILTER_ALL
                    previousFilter = null
                    nm.setInterruptionFilter(target)
                    ActuatorResult.Done("已恢复原勿扰状态")
                }
                else -> ActuatorResult.Failed("未知勿扰指令: ${command.verb}")
            }
        } catch (_: SecurityException) {
            ActuatorResult.NeedsPermission(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
        }
    }

    private fun savePriorFilter() {
        if (previousFilter == null) {
            previousFilter = nm.currentInterruptionFilter
        }
    }
}

class ComfortActuator(private val channel: ComfortChannel) : Actuator {
    internal val guardedChannel get() = channel
    override val id: String = "l1.comfort"
    override val tier: CapabilityTier = CapabilityTier.L1_STANDARD
    override val title: String = "柔光护眼与屏幕舒缓"

    override fun available(): Boolean = true

    override suspend fun execute(command: ActionCommand): ActuatorResult {
        return when (command.verb.lowercase()) {
            "dim" -> {
                val clamped = (command.args["level"]?.toFloatOrNull() ?: 0.15f).coerceIn(0f, 0.7f)
                channel.update { it.copy(dim = clamped) }
                ActuatorResult.Done("已调柔和亮度遮罩 (${(clamped * 100).roundToInt()}%)")
            }
            "warm" -> {
                val clamped = (command.args["level"]?.toFloatOrNull() ?: 0.2f).coerceIn(0f, 0.6f)
                channel.update { it.copy(warmth = clamped) }
                ActuatorResult.Done("已开启暖色护眼滤光 (${(clamped * 100).roundToInt()}%)")
            }
            "reset" -> {
                channel.reset()
                ActuatorResult.Done("已恢复默认显示舒适度")
            }
            else -> ActuatorResult.Failed("未知护眼指令: ${command.verb}")
        }
    }
}

class NoticeActuator(private val bus: SignalBus) : Actuator {
    override val id: String = "l1.notice"
    override val tier: CapabilityTier = CapabilityTier.L1_STANDARD
    override val title: String = "陪伴流轻提示"

    override fun available(): Boolean = true

    override suspend fun execute(command: ActionCommand): ActuatorResult {
        if (command.verb.lowercase() != "say") {
            return ActuatorResult.Failed("未知提示指令: ${command.verb}")
        }
        val text = command.args["text"].orEmpty()
        if (text.isBlank()) return ActuatorResult.Failed("提示文案为空")
        val tags = buildMap {
            put("text", text)
            command.args["ruleId"]?.let { put("ruleId", it) }
            command.args["param"]?.let { put("param", it) }
        }
        bus.emit(Signal(topic = Topics.REFLEX_NOTICE, tags = tags))
        return ActuatorResult.Done(text)
    }
}
