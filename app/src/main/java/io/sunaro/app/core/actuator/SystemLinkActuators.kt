// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.actuator

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.view.KeyEvent
import kotlinx.coroutines.CancellationException
import java.util.Locale

/**
 * Global L1 media playback controller via public [AudioManager.dispatchMediaKeyEvent].
 */
class MediaControlActuator(context: Context) : Actuator {
    private val audio = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    override val id: String = "l1.media"
    override val tier: CapabilityTier = CapabilityTier.L1_STANDARD
    override val title: String = "全局媒体播放控制"

    override fun available(): Boolean = true

    override suspend fun execute(command: ActionCommand): ActuatorResult {
        val (keyCode, label) = when (command.verb.lowercase()) {
            "play_pause", "toggle" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE to "已切换媒体播放/暂停"
            "play" -> KeyEvent.KEYCODE_MEDIA_PLAY to "已发送继续播放指令"
            "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE to "已发送暂停播放指令"
            "next" -> KeyEvent.KEYCODE_MEDIA_NEXT to "已切换至下一首"
            "previous", "prev" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS to "已切换至上一首"
            else -> return ActuatorResult.Failed("未知媒体指令: ${command.verb}")
        }
        return try {
            audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
            ActuatorResult.Done(label)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            if (t is Error) throw t
            ActuatorResult.Failed("媒体控制失败: ${t.message ?: "系统拒绝"}")
        }
    }
}

/**
 * Public Intent-based alarm, timer, and calendar event writer.
 */
class CalendarAlarmActuator(context: Context) : Actuator {
    private val app = context.applicationContext

    internal fun openDraft(title: String, start: Long): Boolean {
        if (title.isBlank() || start <= System.currentTimeMillis()) return false
        val intent = Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI).apply {
            putExtra(CalendarContract.Events.TITLE, title)
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, start)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching { app.startActivity(intent) }.isSuccess
    }

    override val id: String = "l1.schedule"
    override val tier: CapabilityTier = CapabilityTier.L1_STANDARD
    override val title: String = "系统闹钟与日程写入"

    override fun available(): Boolean = true

    override suspend fun execute(command: ActionCommand): ActuatorResult {
        return when (command.verb.lowercase()) {
            "alarm" -> {
                val hour = command.args["hour"]?.toIntOrNull()?.coerceIn(0, 23) ?: 8
                val minute = command.args["minute"]?.toIntOrNull()?.coerceIn(0, 59) ?: 0
                val message = command.args["label"]?.ifBlank { null } ?: "Sunaro 提醒"
                val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                    putExtra(AlarmClock.EXTRA_HOUR, hour)
                    putExtra(AlarmClock.EXTRA_MINUTES, minute)
                    putExtra(AlarmClock.EXTRA_MESSAGE, message)
                    putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                launchOrFail(intent, alarmDoneMessage(hour, minute))
            }
            "timer" -> {
                val seconds = command.args["seconds"]?.toIntOrNull()?.coerceIn(5, 86400) ?: 300
                val message = command.args["label"]?.ifBlank { null } ?: "Sunaro 倒计时"
                val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
                    putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                    putExtra(AlarmClock.EXTRA_MESSAGE, message)
                    putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                launchOrFail(intent, timerDoneMessage(seconds))
            }
            "calendar" -> {
                val title = command.args["title"]?.ifBlank { null } ?: "Sunaro 日程"
                val parsedBegin = command.args["beginMs"]?.toLongOrNull()
                val beginMs = if (parsedBegin != null && parsedBegin >= 0L) {
                    parsedBegin
                } else {
                    System.currentTimeMillis() + HOUR_MS
                }
                val endMs = if (beginMs > Long.MAX_VALUE - HOUR_MS) Long.MAX_VALUE else beginMs + HOUR_MS
                val intent = Intent(Intent.ACTION_INSERT).apply {
                    data = CalendarContract.Events.CONTENT_URI
                    putExtra(CalendarContract.Events.TITLE, title)
                    putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, beginMs)
                    putExtra(CalendarContract.EXTRA_EVENT_END_TIME, endMs)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                launchOrFail(intent, calendarDoneMessage(title))
            }
            else -> ActuatorResult.Failed("未知日程指令: ${command.verb}")
        }
    }

    private fun launchOrFail(intent: Intent, successMsg: String): ActuatorResult {
        return try {
            app.startActivity(intent)
            ActuatorResult.Done(successMsg)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            if (t is Error) throw t
            ActuatorResult.Unavailable("未找到可用的系统时钟或日历应用")
        }
    }

    companion object {
        private const val HOUR_MS = 3_600_000L

        internal fun formatDurationZh(seconds: Int): String = when {
            seconds < 60 -> "$seconds 秒"
            seconds % 60 == 0 -> "${seconds / 60} 分钟"
            else -> "${seconds / 60} 分 ${seconds % 60} 秒"
        }

        // Opening the clock app is only a handoff; never claim the timer/alarm was started or saved.
        internal fun timerDoneMessage(seconds: Int): String =
            "已交给时钟应用设置 ${formatDurationZh(seconds)} 计时，请在时钟中确认并查看计时状态，尚未确认开始"

        internal fun alarmDoneMessage(hour: Int, minute: Int): String =
            "已打开闹钟设置 ${String.format(Locale.ROOT, "%02d:%02d", hour.coerceIn(0, 23), minute.coerceIn(0, 59))}，请在时钟应用核对并保存，尚未保存或开启"

        internal fun calendarDoneMessage(title: String): String =
            "已打开日历草稿，请在日历中核对并保存，尚未保存：$title"
    }
}

/**
 * Refined linear-motor haptic feedback actuator gated by user's [isEnabledProvider].
 */
class HapticsActuator(
    context: Context,
    private val isEnabledProvider: () -> Boolean
) : Actuator {

    private val vibrator = touchVibrator(context)

    override val id: String = "l1.haptics"
    override val tier: CapabilityTier = CapabilityTier.L1_STANDARD
    override val title: String = "线性马达触感反馈"

    override fun available(): Boolean = vibrator?.hasVibrator() == true

    override suspend fun execute(command: ActionCommand): ActuatorResult {
        val vib = vibrator
        val enabled = try {
            isEnabledProvider()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            false
        }
        if (!enabled || vib == null || !vib.hasVibrator()) {
            return ActuatorResult.Done("触感反馈已跳过")
        }
        val effect = when (command.verb.lowercase()) {
            "tick" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)
            } else {
                VibrationEffect.createOneShot(12L, 60)
            }
            "confirm", "heavy" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK)
            } else {
                VibrationEffect.createOneShot(28L, 140)
            }
            "click" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK)
            } else {
                VibrationEffect.createOneShot(18L, 95)
            }
            else -> return ActuatorResult.Failed("未知触感指令: ${command.verb}")
        }
        runCatching { vib.playTouchEffect(effect) }
        return ActuatorResult.Done("已触发轻触感反馈")
    }
}

internal fun touchVibrator(context: Context): Vibrator? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val mgr = context.applicationContext.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
        mgr?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.applicationContext.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }

internal fun Vibrator.playTouchEffect(effect: VibrationEffect) {
    if (Build.VERSION.SDK_INT >= 33) {
        vibrate(effect, android.os.VibrationAttributes.createForUsage(android.os.VibrationAttributes.USAGE_TOUCH))
    } else {
        @Suppress("DEPRECATION")
        vibrate(effect, android.media.AudioAttributes.Builder()
            .setUsage(android.media.AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
    }
}
