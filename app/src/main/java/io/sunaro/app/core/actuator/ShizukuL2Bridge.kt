// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.actuator

import android.content.pm.PackageManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import rikka.shizuku.Shizuku
import java.util.concurrent.ConcurrentHashMap

/**
 * Optional Shizuku-backed [L2Bridge] implementation using only public Shizuku SDK APIs.
 * Remains completely dormant and hidden from UI unless the user explicitly enables
 * advanced extension tiers in Settings.
 */
class ShizukuL2Bridge(
    private val isEnabledProvider: () -> Boolean
) : L2Bridge {

    override val id: String = "l2.shizuku"

    override val enabled: Boolean
        get() = try {
            isEnabledProvider()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            false
        }

    private val customHandlers = ConcurrentHashMap<String, suspend (ActionCommand) -> ActuatorResult>()

    private val _binderAlive = MutableStateFlow(probe())
    val binderAlive: StateFlow<Boolean> = _binderAlive.asStateFlow()

    private val _permissionGranted = MutableStateFlow(hasPermission())
    val permissionGranted: StateFlow<Boolean> = _permissionGranted.asStateFlow()

    private val receivedListener = Shizuku.OnBinderReceivedListener {
        refreshState()
    }
    private val deadListener = Shizuku.OnBinderDeadListener {
        refreshState()
    }
    private val permListener = Shizuku.OnRequestPermissionResultListener { _, grantResult ->
        _permissionGranted.value = (grantResult == PackageManager.PERMISSION_GRANTED)
    }

    init {
        runCatching {
            Shizuku.addBinderReceivedListenerSticky(receivedListener)
            Shizuku.addBinderDeadListener(deadListener)
            Shizuku.addRequestPermissionResultListener(permListener)
        }
    }

    fun registerHandler(target: String, handler: suspend (ActionCommand) -> ActuatorResult) {
        require(target.isNotBlank()) { "L2 处理器 target 不能为空" }
        customHandlers[target] = handler
    }

    fun refreshState() {
        _binderAlive.value = probe()
        _permissionGranted.value = hasPermission()
    }

    override fun probe(): Boolean {
        return runCatching {
            Shizuku.pingBinder() && !Shizuku.isPreV11()
        }.getOrDefault(false)
    }

    override fun hasPermission(): Boolean {
        return runCatching {
            probe() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
    }

    override fun requestPermission(): Boolean {
        return runCatching {
            if (!probe()) return false
            if (hasPermission()) {
                refreshState()
                return true
            }
            Shizuku.requestPermission(REQUEST_CODE_SHIZUKU)
            true
        }.getOrDefault(false)
    }

    override fun statusSummary(): String {
        if (!enabled) return "已关闭"
        if (!probe()) return "未检测到运行中的 Shizuku 服务"
        return if (hasPermission()) {
            val uid = runCatching { Shizuku.getUid() }.getOrDefault(-1)
            val mode = when (uid) {
                0 -> "Root"
                2000 -> "ADB"
                else -> "UID $uid"
            }
            "已连接并授权 ($mode)"
        } else {
            "Shizuku 在线，待授权"
        }
    }

    override suspend fun execute(command: ActionCommand): ActuatorResult {
        if (!enabled) {
            return ActuatorResult.Unavailable("Shizuku 扩展层处于关闭状态")
        }
        if (!probe()) {
            return ActuatorResult.Unavailable("未检测到活跃的 Shizuku 服务")
        }
        if (!hasPermission()) {
            return ActuatorResult.Unavailable("尚未授予 Sunaro 使用 Shizuku 的权限")
        }

        customHandlers[command.target]?.let { handler ->
            return try {
                handler(command)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                ActuatorResult.Failed(t.message ?: "L2 扩展指令执行失败")
            }
        }

        return when (command.verb.lowercase()) {
            "ping", "status" -> {
                val ver = runCatching { Shizuku.getVersion() }.getOrDefault(0)
                val uid = runCatching { Shizuku.getUid() }.getOrDefault(-1)
                ActuatorResult.Done("Shizuku 通道正常 (v$ver, UID=$uid)")
            }
            else -> ActuatorResult.Unavailable("未注册对应的 L2 扩展处理器: ${command.target}/${command.verb}")
        }
    }

    companion object {
        private const val REQUEST_CODE_SHIZUKU = 2602
    }
}
