// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.live

internal enum class LiveMode { SMART, FULL, HALF }

private val currentView = Regex(
    """(?:读一下|查看|研究|分析|总结|看看|看一下|识别|描述|提取|解释)(?:一下)?(?:当前|我|这个|这|我的|这个应用的)?(?:屏幕|页面|页|画面|镜头)|""" +
        """(?:屏幕|画面|镜头|摄像头|当前页面|这一页)(?:上|里|中|显示|写|有)|你(?:能)?看到(?:了)?什么|""" +
        """\b(?:what (?:do|can) you see|(?:read|describe|summarize|analyze|explain|look at) (?:my |the |this )?(?:current )?(?:page|screen|camera view))\b""",
    RegexOption.IGNORE_CASE
)
internal fun requiresCurrentView(words: String) = currentView.containsMatchIn(words)

internal class LiveMediaPolicy(var mode: LiveMode, var video: Boolean) {
    var headset = false
    var echoCancellation = false
    var muted = false
    var playing = false
    var ready = false
    val capture get() = ready && !muted && (!playing || duplex())
    fun duplex(phones: Boolean = headset, aec: Boolean = echoCancellation) =
        video || mode == LiveMode.FULL || (mode == LiveMode.SMART && (phones || aec))

    fun accept(words: String): Boolean {
        val requested = liveMode(words) ?: return false
        if (video && requested != LiveMode.FULL) return false
        mode = requested
        return true
    }
}

private fun command(words: String) = words.trim().trimEnd('。','！','!','.').trim().lowercase()
    .removePrefix("请").removePrefix("please ").trim()

internal fun liveMode(words: String) = when (command(words).removeSuffix("模式")
    .removePrefix("切换到").removePrefix("切到").removePrefix("切换为").removePrefix("switch to ")) {
    "全双工", "full duplex", "full-duplex" -> LiveMode.FULL
    "半双工", "half duplex", "half-duplex" -> LiveMode.HALF
    "智能双工", "智能", "smart duplex", "auto duplex" -> LiveMode.SMART
    else -> null
}

internal enum class LiveControl {
    STOP, HANG_UP, MUTE, UNMUTE, SNAPSHOT, SHARE, END_SHARE, PAUSE_CAMERA, RESUME_CAMERA,
    FLIP_CAMERA, RESUME_DETAIL, RETURN
}

internal fun liveControl(words: String) = when (command(words)) {
    "停", "停下", "停一下", "暂停", "先停", "别说了", "停止", "停止播报", "stop", "stop talking", "pause" -> LiveControl.STOP
    "挂断", "挂电话", "结束通话", "挂断电话", "hang up", "end call" -> LiveControl.HANG_UP
    "静音", "关麦", "关闭麦克风", "mute", "mute microphone" -> LiveControl.MUTE
    "取消静音", "开麦", "打开麦克风", "unmute" -> LiveControl.UNMUTE
    "截屏", "截图", "截个图", "把截图放回原会话", "截图放回会话", "把截图放回会话", "截屏发给会话",
    "截图发给会话", "take a screenshot", "add a screenshot to this chat" -> LiveControl.SNAPSHOT
    "共享屏幕", "打开共享屏幕", "开始共享屏幕", "share screen", "share my screen" -> LiveControl.SHARE
    "停止共享屏幕", "停止共享", "关闭共享屏幕", "退出共享", "stop sharing", "stop screen sharing" -> LiveControl.END_SHARE
    "关镜头", "关摄像头", "关闭摄像头", "关闭镜头", "turn off the camera" -> LiveControl.PAUSE_CAMERA
    "打开摄像头", "打开镜头", "继续视频", "turn on the camera" -> LiveControl.RESUME_CAMERA
    "切换镜头", "切换摄像头", "翻转镜头", "flip camera", "switch camera" -> LiveControl.FLIP_CAMERA
    "继续写", "继续写完", "接着写", "continue writing", "finish writing" -> LiveControl.RESUME_DETAIL
    "回到会话", "返回会话", "回到原会话", "back to chat", "return to chat" -> LiveControl.RETURN
    else -> null
}
