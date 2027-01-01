// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.plugins.world

import io.sunaro.app.core.actuator.ActionCommand
import io.sunaro.app.core.actuator.CapabilityTier
import io.sunaro.app.core.bus.Topics
import io.sunaro.app.core.plugin.SunaroPlugin
import io.sunaro.app.core.plugin.PluginCategory
import io.sunaro.app.core.plugin.PluginContext
import io.sunaro.app.core.plugin.PluginDescriptor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Hot-pluggable physical-world integration plugin registering concrete
 * Home Assistant, MQTT, Webhook, BLE, and NFC adapters into [io.sunaro.app.core.world.WorldHub].
 */
class WorldPlugin : SunaroPlugin {

    override val descriptor: PluginDescriptor = PluginDescriptor(
        id = "plugin.l1.world",
        title = "物理世界与智能家居枢纽",
        summary = "统一接入 Home Assistant、MQTT、Webhook、BLE 低功耗硬件与 NFC 桌面贴纸联动",
        tier = CapabilityTier.L1_STANDARD,
        category = PluginCategory.WORLD
    )

    private var nfcListenerJob: Job? = null

    override suspend fun start(ctx: PluginContext) {
        ctx.world.register(HomeAssistantAdapter(ctx.worldConfig, ctx.secrets))
        ctx.world.register(MqttAdapter(ctx.worldConfig, ctx.secrets))
        ctx.world.register(WebhookAdapter(ctx.worldConfig, ctx.secrets))
        ctx.world.register(BleWorldAdapter(ctx.app, ctx.worldConfig))
        ctx.world.register(NfcWorldAdapter(ctx.app, ctx.worldConfig, ctx.bus))

        ctx.scope.launch {
            try {
                ctx.world.refreshNodes()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Throwable) {
            }
        }

        nfcListenerJob?.cancel()
        nfcListenerJob = ctx.scope.launch {
            ctx.bus.stream(Topics.WORLD_NFC_TAG).collect { signal ->
                val tagId = signal.tags["tagId"].orEmpty()
                if (tagId.isBlank() || !isValidTagId(tagId)) return@collect
                val saved = runCatching {
                    ctx.worldConfig.update { cur ->
                        cur.copy(nfc = cur.nfc.copy(lastScannedTag = tagId))
                    }
                }.getOrDefault(false)
                if (!saved) return@collect
                val binding = ctx.worldConfig.current().nfc.bindings.firstOrNull {
                    it.tagId.equals(tagId, ignoreCase = true)
                }
                if (binding != null && binding.target.isNotBlank() && binding.verb.isNotBlank()) {
                    ctx.actuators.dispatch(
                        ActionCommand(target = binding.target, verb = binding.verb)
                    )
                }
            }
        }
    }

    override fun stop() {
        nfcListenerJob?.cancel()
        nfcListenerJob = null
    }

    private fun isValidTagId(value: String): Boolean {
        if (value.length > MAX_TAG_ID_LENGTH || value.any { it.isISOControl() }) return false
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (c.isHighSurrogate()) {
                if (i + 1 >= value.length || !value[i + 1].isLowSurrogate()) return false
                i += 2
            } else if (c.isLowSurrogate()) {
                return false
            } else {
                i++
            }
        }
        return true
    }

    private companion object {
        const val MAX_TAG_ID_LENGTH = 256
    }
}
