// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.plugins.world

import io.sunaro.app.core.actuator.ActuatorResult
import io.sunaro.app.core.store.CoreHttp
import io.sunaro.app.core.store.CoreJson
import io.sunaro.app.core.store.SecretStore
import io.sunaro.app.core.store.awaitResponse
import io.sunaro.app.core.world.DiscoveryFailure
import io.sunaro.app.core.world.DiscoveryIssue
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import io.sunaro.app.core.world.NodeKind
import io.sunaro.app.core.world.PhysicalNode
import io.sunaro.app.core.world.WorldAction
import io.sunaro.app.core.world.WorldAdapter
import io.sunaro.app.core.world.WorldConfigRepository
import io.sunaro.app.core.world.WorldProtocol
import io.sunaro.app.core.world.HomeAccess
import io.sunaro.app.core.world.homeCall
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.util.Locale
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Concrete Home Assistant REST API adapter (`GET /api/states` & `POST /api/services/<domain>/<service>`).
 * Browser grants and manually supplied tokens are stored exclusively in [SecretStore].
 */
class HomeAssistantAdapter(
    private val configRepo: WorldConfigRepository,
    secrets: SecretStore
) : WorldAdapter {

    private val access = HomeAccess(configRepo::stillCurrent, secrets::get, { home ->
        configRepo.disconnectHome(home, secrets::removeAccount)
    })
    override val id: String = "ha"
    override val protocol: WorldProtocol = WorldProtocol.HOME_ASSISTANT

    private val client = CoreHttp.client(connectSec = 8, readSec = 12).newBuilder()
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .callTimeout(20, java.util.concurrent.TimeUnit.SECONDS).build()

    override suspend fun discover(): List<PhysicalNode> = withContext(Dispatchers.IO) {
        val cfg = configRepo.current().homeAssistant
        val token = try {
            access.token(cfg).orEmpty()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: DiscoveryFailure) {
            throw failure
        } catch (_: Exception) {
            throw DiscoveryFailure(DiscoveryIssue.CONNECTION)
        }
        if (!configRepo.stillCurrent(cfg)) return@withContext emptyList()
        val baseUrl = cfg.baseUrl.trim().trimEnd('/')
        if (!cfg.enabled) return@withContext emptyList()
        if (!isValidHttpUrl(baseUrl)) throw DiscoveryFailure(DiscoveryIssue.ADDRESS)
        if (!permitsTransport(baseUrl)) throw DiscoveryFailure(DiscoveryIssue.TRANSPORT)
        if (token.isBlank()) throw DiscoveryFailure(DiscoveryIssue.TOKEN)

        val req = Request.Builder()
            .url("$baseUrl/api/states")
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
            .get()
            .build()

        try {
            client.homeCall(req) { configRepo.stillCurrent(cfg) }.awaitResponse().use { resp ->
                if (!resp.isSuccessful) throw DiscoveryFailure(when (resp.code) {
                    401, 403 -> DiscoveryIssue.ACCESS
                    404 -> DiscoveryIssue.ADDRESS
                    else -> DiscoveryIssue.SERVER
                })
                val body = resp.body ?: throw DiscoveryFailure(DiscoveryIssue.RESPONSE)
                if (body.source().request(MAX_STATE_BYTES + 1)) throw DiscoveryFailure(DiscoveryIssue.RESPONSE)
                val raw = body.string()
                val arr = try {
                    CoreJson.parseToJsonElement(raw) as? JsonArray
                } catch (_: StackOverflowError) {
                    null
                } catch (_: IllegalArgumentException) {
                    null
                } ?: throw DiscoveryFailure(DiscoveryIssue.RESPONSE)
                arr.mapNotNull { elem ->
                    val obj = elem as? JsonObject ?: return@mapNotNull null
                    val entityId = (obj["entity_id"] as? JsonPrimitive)?.contentOrNull
                        ?: return@mapNotNull null
                    val domain = entityId.substringBefore('.', "")
                    val kind = mapDomainToKind(domain) ?: return@mapNotNull null
                    if (!validEntityId(entityId)) throw DiscoveryFailure(DiscoveryIssue.RESPONSE)
                    val stateVal = (obj["state"] as? JsonPrimitive)?.contentOrNull
                        ?.takeIf { it.isNotBlank() } ?: "unknown"
                    val attrs = obj["attributes"] as? JsonObject
                    val friendly = (attrs?.get("friendly_name") as? JsonPrimitive)?.contentOrNull
                        ?: entityId
                    PhysicalNode(
                        id = entityId,
                        adapterId = id,
                        protocol = protocol,
                        kind = kind,
                        name = friendly,
                        state = buildMap {
                            put("state", stateVal)
                            put("domain", domain)
                            if ((kind == NodeKind.LIGHT || kind == NodeKind.SWITCH) &&
                                attrs?.containsKey("entity_id") == true) put("group", "true")
                        },
                        connection = cfg.connection
                    )
                }.sortedBy { it.kind != NodeKind.LIGHT }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: DiscoveryFailure) {
            throw e
        } catch (_: java.io.IOException) {
            throw DiscoveryFailure(DiscoveryIssue.CONNECTION)
        } catch (_: IllegalArgumentException) {
            throw DiscoveryFailure(DiscoveryIssue.RESPONSE)
        } catch (_: StackOverflowError) {
            throw DiscoveryFailure(DiscoveryIssue.RESPONSE)
        }
    }

    override suspend fun perform(action: WorldAction): ActuatorResult = withContext(Dispatchers.IO) {
        val cfg = configRepo.current().homeAssistant
        if (!action.matchesConnection(cfg.connection))
            return@withContext ActuatorResult.Unavailable("设备信息已变化，请刷新后重试")
        val domain = action.nodeId.substringBefore('.')
        val service = serviceFor(action.nodeId, action.verb)
            ?: return@withContext ActuatorResult.Failed("无效的 Home Assistant 实体或服务名")
        val token = try {
            access.token(cfg).orEmpty()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            return@withContext ActuatorResult.Unavailable("请检查 Home Assistant 连接或重新登录")
        }
        if (!configRepo.stillCurrent(cfg))
            return@withContext ActuatorResult.Unavailable("设备信息已变化，请刷新后重试")
        val baseUrl = cfg.baseUrl.trim().trimEnd('/')
        if (!cfg.enabled || baseUrl.isEmpty() || token.isEmpty()) {
            return@withContext ActuatorResult.Unavailable("请先连接 Home Assistant")
        }
        if (!isValidHttpUrl(baseUrl)) {
            return@withContext ActuatorResult.Failed("请输入有效的 Home Assistant 服务地址")
        }
        if (!permitsTransport(baseUrl)) {
            return@withContext ActuatorResult.Failed("当前系统不允许明文连接，请使用 HTTPS 服务地址")
        }
        // A command targets only the confirmed entity. Never forward area, device or group selectors.
        val payload = buildJsonObject {
            put("entity_id", action.nodeId)
        }.toString()

        val req = Request.Builder()
            .url("$baseUrl/api/services/$domain/$service")
            .header("Authorization", "Bearer $token")
            .header("Content-Type", "application/json")
            .post(payload.toRequestBody(JSON_MEDIA))
            .build()

        return@withContext try {
            client.homeCall(req) { configRepo.stillCurrent(cfg) }.awaitResponse().use { resp ->
                when {
                    resp.isSuccessful -> ActuatorResult.Done("Home Assistant 已接收请求，请核对设备状态")
                    resp.code == 401 || resp.code == 403 -> ActuatorResult.Failed("Home Assistant 令牌鉴权失败 (HTTP ${resp.code})")
                    else -> ActuatorResult.Failed("Home Assistant HTTP ${resp.code}")
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            ActuatorResult.Failed("未收到 Home Assistant 回执，请检查连接和设备状态")
        }
    }

    private fun mapDomainToKind(domain: String): NodeKind? = when (domain) {
        "light" -> NodeKind.LIGHT
        "switch", "input_boolean", "fan" -> NodeKind.SWITCH
        "climate" -> NodeKind.CLIMATE
        "scene", "script" -> NodeKind.SCENE
        "sensor", "binary_sensor" -> NodeKind.SENSOR
        else -> null
    }

    private fun permitsTransport(url: String): Boolean {
        val endpoint = url.toHttpUrlOrNull() ?: return false
        return endpoint.isHttps
    }

    private fun isValidHttpUrl(url: String): Boolean =
        url.toHttpUrlOrNull()?.let {
            it.username.isEmpty() && it.password.isEmpty() && it.query == null && it.fragment == null
        } == true

    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private const val MAX_STATE_BYTES = 8 * 1024 * 1024L
        private val SINGLE_ENTITY = Regex("[a-z0-9_]+[.][a-z0-9_]+")

        private fun validEntityId(id: String) = SINGLE_ENTITY.matches(id)

        internal fun serviceFor(id: String, verb: String): String? {
            if (!validEntityId(id)) return null
            val service = when (verb.lowercase(Locale.ROOT)) {
                "on", "turn_on" -> "turn_on"
                "off", "turn_off" -> "turn_off"
                "toggle" -> "toggle"
                else -> return null
            }
            return when (id.substringBefore('.')) {
                "light", "switch", "input_boolean", "fan" -> service
                "scene", "script" -> service.takeIf { it == "turn_on" }
                else -> null
            }
        }
    }
}
