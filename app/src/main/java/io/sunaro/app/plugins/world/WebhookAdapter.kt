// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.plugins.world

import io.sunaro.app.core.actuator.ActuatorResult
import io.sunaro.app.core.store.CoreHttp
import io.sunaro.app.core.store.SecretStore
import io.sunaro.app.core.store.awaitResponse
import io.sunaro.app.core.world.PhysicalNode
import io.sunaro.app.core.world.WorldAction
import io.sunaro.app.core.world.WorldAdapter
import io.sunaro.app.core.world.WorldConfigRepository
import io.sunaro.app.core.world.WorldProtocol
import io.sunaro.app.core.world.secureHook
import io.sunaro.app.core.world.homeCall
import io.sunaro.app.core.world.validHookToken
import io.sunaro.app.core.world.slot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * HTTPS Webhook physical-world adapter for custom IoT hubs,
 * Node-RED, Shortcut bridges, and local automation gateways.
 */
class WebhookAdapter internal constructor(
    private val configRepo: WorldConfigRepository,
    private val readSecret: (String) -> String?
) : WorldAdapter {
    constructor(config: WorldConfigRepository, secrets: SecretStore) : this(config, secrets::get)

    override val id: String = "webhook"
    override val protocol: WorldProtocol = WorldProtocol.WEBHOOK

    private val client = CoreHttp.client(connectSec = 8, readSec = 12).newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .callTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
        .build()

    override suspend fun discover(): List<PhysicalNode> {
        val cfg = configRepo.current().webhook
        if (!cfg.enabled) return emptyList()
        return cfg.endpoints.map { ep ->
            PhysicalNode(
                id = ep.id,
                adapterId = id,
                protocol = protocol,
                kind = ep.kind,
                name = ep.name,
                connection = cfg.connection,
                state = mapOf("method" to ep.method)
            )
        }
    }

    override suspend fun perform(action: WorldAction): ActuatorResult = withContext(Dispatchers.IO) {
        val cfg = configRepo.current().webhook
        if (!cfg.enabled) {
            return@withContext ActuatorResult.Unavailable("Webhook 适配器尚未开启")
        }
        if (!action.matchesConnection(cfg.connection)) return@withContext ActuatorResult.Unavailable("连接已更改")
        val endpoint = cfg.endpoints.singleOrNull { it.id == action.nodeId }
            ?: return@withContext ActuatorResult.Unavailable("请重新选择 Webhook 场景")
        val url = secureHook(endpoint.url)
            ?: return@withContext ActuatorResult.Failed("请使用 HTTPS 地址")
        val useGet = endpoint.method.equals("GET", ignoreCase = true)
        if (!useGet && !endpoint.method.equals("POST", ignoreCase = true)) {
            return@withContext ActuatorResult.Failed("不支持的 Webhook 请求方法")
        }
        val bearer = if (cfg.authenticated == false) "" else readSecret(cfg.slot).orEmpty()
        if (configRepo.current().webhook !== cfg || !validHookToken(bearer) ||
            (cfg.authenticated == true && bearer.isEmpty()) ||
            (bearer.isNotEmpty() && cfg.endpoints.size != 1)) {
            return@withContext ActuatorResult.Unavailable("请重新检查 Webhook 连接")
        }
        val payload = buildJsonObject {
            put("source", "Sunaro")
            put("nodeId", endpoint.id)
            put("verb", action.verb)
            put("timestamp", System.currentTimeMillis())
            put(
                "params",
                buildJsonObject {
                    action.publicParams().forEach { (k, v) -> put(k, v) }
                }
            )
        }.toString()

        val builder = Request.Builder().url(url)
        if (bearer.isNotEmpty()) {
            builder.header("Authorization", "Bearer $bearer")
        }
        if (useGet) {
            builder.get()
        } else {
            builder.header("Content-Type", "application/json")
            builder.post(payload.toRequestBody(JSON_MEDIA))
        }

        return@withContext try {
            client.homeCall(builder.build()) { configRepo.current().webhook === cfg }.awaitResponse().use { resp ->
                if (resp.isSuccessful) {
                    ActuatorResult.Done("对方已接收 Webhook 请求「${endpoint.name}」")
                } else {
                    ActuatorResult.Failed("Webhook 返回 HTTP ${resp.code}")
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            ActuatorResult.Failed("没有收到回执，请先核实场景是否已执行")
        }
    }

    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }
}
