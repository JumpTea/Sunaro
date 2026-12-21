// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.plugins.world

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import io.sunaro.app.core.actuator.ActuatorResult
import io.sunaro.app.core.world.NodeKind
import io.sunaro.app.core.world.PhysicalNode
import io.sunaro.app.core.world.WorldAction
import io.sunaro.app.core.world.WorldAdapter
import io.sunaro.app.core.world.WorldConfigRepository
import io.sunaro.app.core.world.WorldProtocol
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/**
 * Low-energy Bluetooth (BLE) physical peripheral adapter using standard public Android GATT APIs.
 * Strictly checks runtime `BLUETOOTH_CONNECT` permission on Android 12+ before accessing bonded devices.
 */
class BleWorldAdapter(
    context: Context,
    private val configRepo: WorldConfigRepository
) : WorldAdapter {

    private val appContext = context.applicationContext
    override val id: String = "ble"
    override val protocol: WorldProtocol = WorldProtocol.BLE

    fun hasConnectPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    @SuppressLint("MissingPermission")
    override suspend fun discover(): List<PhysicalNode> {
        val cfg = configRepo.current().ble
        if (!cfg.enabled || !hasConnectPermission()) return emptyList()
        val btManager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = btManager?.adapter ?: return emptyList()
        if (!adapter.isEnabled) return emptyList()

        return runCatching {
            adapter.bondedDevices.orEmpty()
                .filter { it.type != BluetoothDevice.DEVICE_TYPE_CLASSIC }
                .map { dev ->
                    PhysicalNode(
                        id = dev.address,
                        adapterId = id,
                        protocol = protocol,
                        kind = NodeKind.SWITCH,
                        name = dev.name?.takeIf { it.isNotBlank() } ?: dev.address,
                        state = mapOf("address" to dev.address)
                    )
                }
        }.getOrDefault(emptyList())
    }

    @SuppressLint("MissingPermission")
    override suspend fun perform(action: WorldAction): ActuatorResult {
        val cfg = configRepo.current().ble
        if (!cfg.enabled) {
            return ActuatorResult.Unavailable("BLE 硬件联动尚未启用")
        }
        if (!hasConnectPermission()) {
            return ActuatorResult.NeedsPermission(Settings.ACTION_BLUETOOTH_SETTINGS)
        }
        val btManager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = btManager?.adapter ?: return ActuatorResult.Unavailable("当前设备不支持蓝牙")
        if (!adapter.isEnabled) {
            return ActuatorResult.Unavailable("系统蓝牙当前处于关闭状态")
        }

        val device = runCatching { adapter.getRemoteDevice(action.nodeId) }.getOrNull()
            ?: return ActuatorResult.Failed("无效的 BLE 设备地址: ${action.nodeId}")
        val svcUuid = runCatching { UUID.fromString(cfg.serviceUuid.trim()) }.getOrNull()
            ?: return ActuatorResult.Failed("无效的 BLE Service UUID")
        val chrUuid = runCatching { UUID.fromString(cfg.charUuid.trim()) }.getOrNull()
            ?: return ActuatorResult.Failed("无效的 BLE Characteristic UUID")

        if (action.verb.isEmpty()) {
            return ActuatorResult.Failed("BLE 指令内容不能为空")
        }
        if (action.verb.length > MAX_PAYLOAD_BYTES) {
            return ActuatorResult.Failed("BLE 指令载荷超过 $MAX_PAYLOAD_BYTES 字节上限")
        }
        val payloadBytes = action.verb.toByteArray(Charsets.UTF_8)
        if (payloadBytes.size > MAX_PAYLOAD_BYTES) {
            return ActuatorResult.Failed("BLE 指令载荷超过 $MAX_PAYLOAD_BYTES 字节上限")
        }

        val result = withTimeoutOrNull(6500L) {
            runCatching {
                writeGattCommand(device, svcUuid, chrUuid, payloadBytes)
            }.getOrElse { err ->
                if (err is CancellationException) throw err
                ActuatorResult.Failed("BLE 指令发送失败: ${err.message ?: err::class.java.simpleName}")
            }
        }
        return result ?: ActuatorResult.Failed("BLE 设备连接超时 (${action.nodeId})")
    }

    @SuppressLint("MissingPermission")
    private suspend fun writeGattCommand(
        device: BluetoothDevice,
        serviceUuid: UUID,
        charUuid: UUID,
        payload: ByteArray
    ): ActuatorResult = suspendCancellableCoroutine { cont ->
        var gattRef: BluetoothGatt? = null
        val completed = AtomicBoolean(false)

        fun finish(res: ActuatorResult) {
            if (!completed.compareAndSet(false, true)) return
            runCatching {
                gattRef?.disconnect()
                gattRef?.close()
            }
            if (cont.isActive) cont.resume(res)
        }

        val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                try {
                    if (status != BluetoothGatt.GATT_SUCCESS) {
                        finish(ActuatorResult.Failed("BLE 连接失败 (status=$status)"))
                        return
                    }
                    if (newState == BluetoothProfile.STATE_CONNECTED) {
                        if (!gatt.discoverServices()) {
                            finish(ActuatorResult.Failed("BLE 服务发现启动失败"))
                        }
                    } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                        finish(ActuatorResult.Failed("BLE 连接已断开"))
                    }
                } catch (t: Throwable) {
                    finish(ActuatorResult.Failed("BLE 连接异常: ${t.message ?: t::class.java.simpleName}"))
                }
            }

            @Suppress("DEPRECATION")
            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                try {
                    if (status != BluetoothGatt.GATT_SUCCESS) {
                        finish(ActuatorResult.Failed("BLE 服务发现失败"))
                        return
                    }
                    val ch = gatt.getService(serviceUuid)?.getCharacteristic(charUuid)
                    if (ch == null) {
                        finish(ActuatorResult.Unavailable("未在设备上找到匹配的 GATT 特征值"))
                        return
                    }
                    val started = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        gatt.writeCharacteristic(
                            ch,
                            payload,
                            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                        ) == BluetoothStatusCodes.SUCCESS
                    } else {
                        ch.value = payload
                        gatt.writeCharacteristic(ch)
                    }
                    if (!started) finish(ActuatorResult.Failed("无法向 BLE 特征值写入数据"))
                } catch (t: Throwable) {
                    finish(ActuatorResult.Failed("BLE 写入异常: ${t.message ?: t::class.java.simpleName}"))
                }
            }

            override fun onCharacteristicWrite(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                status: Int
            ) {
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    finish(ActuatorResult.Done("已向 BLE 设备发送指令"))
                } else {
                    finish(ActuatorResult.Failed("BLE 写入返回状态码 $status"))
                }
            }
        }

        val gatt = runCatching {
            device.connectGatt(appContext, false, callback, BluetoothDevice.TRANSPORT_LE)
        }.getOrNull()
        if (gatt == null) {
            finish(ActuatorResult.Failed("无法建立 BLE GATT 连接"))
            return@suspendCancellableCoroutine
        }
        gattRef = gatt
        if (completed.get()) {
            runCatching {
                gatt.disconnect()
                gatt.close()
            }
        } else if (!cont.isActive) {
            finish(ActuatorResult.Failed("BLE 连接已取消"))
        }
        cont.invokeOnCancellation {
            if (completed.compareAndSet(false, true)) {
                runCatching {
                    gattRef?.disconnect()
                    gattRef?.close()
                }
            }
        }
    }

    private companion object {
        const val MAX_PAYLOAD_BYTES = 512
    }
}
