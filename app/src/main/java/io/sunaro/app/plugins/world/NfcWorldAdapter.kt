// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.plugins.world

import android.content.Context
import android.nfc.NfcAdapter
import io.sunaro.app.core.actuator.ActuatorResult
import io.sunaro.app.core.bus.Signal
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.bus.Topics
import io.sunaro.app.core.world.NodeKind
import io.sunaro.app.core.world.PhysicalNode
import io.sunaro.app.core.world.WorldAction
import io.sunaro.app.core.world.WorldAdapter
import io.sunaro.app.core.world.WorldConfigRepository
import io.sunaro.app.core.world.WorldProtocol

/**
 * Physical NFC sticker/tag scene adapter.
 * Exposes bound NFC tag triggers as [PhysicalNode]s and allows testing/invoking tag scenes.
 */
class NfcWorldAdapter(
    context: Context,
    private val configRepo: WorldConfigRepository,
    private val bus: SignalBus
) : WorldAdapter {

    private val appContext = context.applicationContext
    override val id: String = "nfc"
    override val protocol: WorldProtocol = WorldProtocol.NFC

    fun isHardwareReady(): Boolean {
        return NfcAdapter.getDefaultAdapter(appContext)?.isEnabled == true
    }

    override suspend fun discover(): List<PhysicalNode> {
        val cfg = configRepo.current().nfc
        if (!cfg.enabled) return emptyList()
        val hwState = if (isHardwareReady()) "ready" else "disabled"
        return cfg.bindings.map { binding ->
            PhysicalNode(
                id = binding.tagId,
                adapterId = id,
                protocol = protocol,
                kind = NodeKind.TAG,
                name = binding.label,
                state = mapOf(
                    "nfc" to hwState,
                    "action" to "${binding.target}:${binding.verb}"
                )
            )
        }
    }

    override suspend fun perform(action: WorldAction): ActuatorResult {
        val cfg = configRepo.current().nfc
        if (!cfg.enabled) {
            return ActuatorResult.Unavailable("NFC 贴纸联动已关闭")
        }
        val tagId = action.nodeId.ifBlank { cfg.lastScannedTag }.ifBlank { "demo_tag" }
        bus.emit(
            Signal(
                topic = Topics.WORLD_NFC_TAG,
                values = mapOf("touched" to 1.0),
                tags = mapOf(
                    "tagId" to tagId,
                    "verb" to action.verb.ifBlank { "touch" }
                )
            )
        )
        return ActuatorResult.Done("已触发 NFC 贴纸场景 ($tagId)")
    }
}
