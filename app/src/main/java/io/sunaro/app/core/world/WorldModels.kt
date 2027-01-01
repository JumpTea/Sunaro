// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.world

import io.sunaro.app.R
import io.sunaro.app.uiString
import kotlinx.serialization.Serializable
import java.text.Normalizer

@Serializable
enum class WorldProtocol {
    HOME_ASSISTANT,
    MQTT,
    WEBHOOK,
    BLE,
    NFC
}

@Serializable
enum class NodeKind {
    LIGHT,
    CLIMATE,
    SWITCH,
    SENSOR,
    SCENE,
    TAG
}

@Serializable
data class PhysicalNode(
    val id: String,
    val adapterId: String,
    val protocol: WorldProtocol,
    val kind: NodeKind,
    val name: String,
    val state: Map<String, String> = emptyMap(),
    @kotlinx.serialization.Transient internal val connection: Long = 0L
)

internal const val HOME_CONNECTION = "_homeConnection"

internal fun PhysicalNode.dispatchParams(): Map<String, String> = when (protocol) {
    WorldProtocol.HOME_ASSISTANT, WorldProtocol.MQTT, WorldProtocol.WEBHOOK ->
        mapOf("nodeId" to id, HOME_CONNECTION to connection.toString())
    else -> mapOf("nodeId" to id)
}

@Serializable
data class WorldAction(
    val nodeId: String,
    val verb: String,
    val params: Map<String, String> = emptyMap()
) {
    internal fun matchesConnection(current: Long) = params[HOME_CONNECTION]?.toLongOrNull() == current
    internal fun publicParams() = params - HOME_CONNECTION
}

@Serializable
enum class LampOperation(private val labelRes: Int, val verb: String) {
    ON(R.string.ui_device_turn_on_light, "on"), OFF(R.string.ui_device_turn_off_light, "off");

    val label get() = uiString(labelRes)
}

fun PhysicalNode.isAvailableLamp() = protocol == WorldProtocol.HOME_ASSISTANT && canControlLight()

fun PhysicalNode.canControlLight() = kind == NodeKind.LIGHT && !isOfflineOrUnavailable()

private fun isUnsafeTextCodePoint(code: Int): Boolean {
    if (Character.isISOControl(code)) return true
    if (code == 0x2028 || code == 0x2029) return true
    val type = Character.getType(code)
    return type == Character.FORMAT.toInt() || type == Character.SURROGATE.toInt()
}

internal fun CharSequence.hasUnsafeTextChars(): Boolean {
    var offset = 0
    while (offset < length) {
        val code = Character.codePointAt(this, offset)
        if (isUnsafeTextCodePoint(code)) return true
        offset += Character.charCount(code)
    }
    return false
}

internal fun CharSequence.sanitizeForDisplay(): String {
    val out = StringBuilder(length)
    var offset = 0
    while (offset < length) {
        val code = Character.codePointAt(this, offset)
        if (isUnsafeTextCodePoint(code)) out.append('?') else out.appendCodePoint(code)
        offset += Character.charCount(code)
    }
    return out.toString()
}

fun PhysicalNode.protocolDisplayName(): String = when (protocol) {
    WorldProtocol.HOME_ASSISTANT -> "Home Assistant"
    WorldProtocol.MQTT -> "MQTT"
    WorldProtocol.WEBHOOK -> "Webhook"
    WorldProtocol.BLE -> uiString(R.string.ui_device_bluetooth)
    WorldProtocol.NFC -> "NFC"
}

fun PhysicalNode.stateDisplayLabel(): String {
    val reported = state["state"].orEmpty().trim()
    val label = when (reported.lowercase()) {
        "on" -> uiString(R.string.ui_device_on)
        "off" -> uiString(R.string.ui_device_off)
        "offline", "unavailable" -> uiString(R.string.ui_device_unavailable_offline)
        "unknown" -> uiString(R.string.ui_device_unknown_state)
        "" -> when (kind) {
            NodeKind.SCENE -> uiString(R.string.ui_device_scene)
            NodeKind.SENSOR -> uiString(R.string.ui_health_read_only)
            else -> uiString(R.string.ui_device_unknown_state)
        }
        else -> reported.take(24).dropLastWhile(Char::isHighSurrogate)
    }
    val area = state["area"]?.takeIf { it.isNotBlank() } ?: state["room"]
    return buildString {
        append(label)
        if (!area.isNullOrBlank()) append(" · ").append(area.trim().take(24).dropLastWhile(Char::isHighSurrogate))
    }.sanitizeForDisplay()
}

fun PhysicalNode.isOfflineOrUnavailable(): Boolean = when (state["state"]?.trim()?.lowercase()) {
    "offline", "unavailable", "unknown" -> true
    else -> false
}

internal fun PhysicalNode.isDeviceGroup() = state["group"]?.trim().equals("true", ignoreCase = true)

private val homeSpaces = Regex("""[\t\p{Zs}]+""")

/** Compare compatibility forms without ever rewriting the ID sent to a device. */
internal fun String.normalizedDeviceName(): String =
    Normalizer.normalize(this, Normalizer.Form.NFKC).trim().replace(homeSpaces, " ")

fun PhysicalNode.hasDuplicateNameIn(nodes: List<PhysicalNode>): Boolean {
    val target = name.normalizedDeviceName()
    return nodes.count { it.name.normalizedDeviceName().equals(target, ignoreCase = true) } > 1
}

fun PhysicalNode.reportedLightResult(verb: String, discovered: List<PhysicalNode>): String =
    reportedPowerResult(verb, discovered, "灯光")

private fun PhysicalNode.reportedPowerResult(verb: String, discovered: List<PhysicalNode>, subject: String): String {
    val current = discovered.singleOrNull { it.adapterId == adapterId && it.id == id }?.takeIf {
        it.connection == connection && it.protocol == protocol && it.kind == kind && it.name == name
    }
    val expected = when (verb) {
        "on", "off" -> verb
        "toggle" -> when (state["state"]) {
            "on" -> "off"
            "off" -> "on"
            else -> null
        }
        else -> null
    }
    val status = when {
        expected != null && current?.state?.get("state") == expected ->
            "设备报告${if (expected == "on") "已开启" else "已关闭"}"
        current == null ->
            "请求已接收，但刷新后未找到${if (subject == "灯光") "设备" else "该设备"}，尚未确认${subject}状态。"
        current.isOfflineOrUnavailable() ->
            "请求已接收，但刷新后设备显示${current.stateDisplayLabel()}，尚未确认${subject}状态。"
        else ->
            "请求已接收，尚未确认${subject}状态。"
    }
    return "$name · $status".sanitizeForDisplay()
}

fun PhysicalNode.reportedDeviceResult(
    verb: String,
    discovered: List<PhysicalNode>,
    fallbackMessage: String = ""
): String {
    if (protocol == WorldProtocol.HOME_ASSISTANT && kind == NodeKind.SWITCH) {
        return reportedPowerResult(verb, discovered, "设备")
    }
    val status = when (kind) {
        NodeKind.SENSOR -> "只读传感器，不支持开关控制，未执行操作。"
        NodeKind.SCENE -> "场景请求已发出（场景无开关状态回读，请以实际设备为准）"
        else -> fallbackMessage.ifBlank { "请求已发出，协议不支持状态回读，请以设备实际状态为准。" }
    }
    return "$name · $status".sanitizeForDisplay()
}

fun PhysicalNode.quickVerb(): String? = when {
    kind == NodeKind.SENSOR || isOfflineOrUnavailable() -> null
    protocol != WorldProtocol.HOME_ASSISTANT -> "toggle"
    kind == NodeKind.SCENE -> "on"
    kind == NodeKind.CLIMATE -> null
    else -> "toggle"
}

private val deviceVerbs = listOf("打开", "开启", "启动", "关闭", "关掉", "开", "关")
private const val homePunctuation = "，,。．.！!、：:；;“”‘’\"'「」『』【】[]（）()"

private fun String.trimHomeEdges() = trim { it.isWhitespace() || it in homePunctuation }

// A restored utterance must not be redirected to a similarly named real device.
private val retiredEnglishCommand = Regex(
    """(?:please )?(?:turn on|turn off|enable|disable) eye comfort(?: mode)?""",
    RegexOption.IGNORE_CASE
)

internal fun isRetiredCommand(text: String): Boolean {
    val request = text.normalizedDeviceName().trimHomeEdges().removePrefix("能不能帮我").trimHomeEdges()
        .removePrefix("请").trimHomeEdges().removePrefix("麻烦").trimHomeEdges()
        .removePrefix("帮我").trimHomeEdges()
    if (request == "开暖光" || request == "恢复亮度" || retiredEnglishCommand.matches(request)) return true
    return when (request.homeCommand()?.target) {
        "护眼", "护眼模式", "护眼柔光" -> true
        else -> false
    }
}

internal fun normalizedHomeCommand(text: String): String? {
    if (text.hasUnsafeTextChars()) return null
    val input = text.normalizedDeviceName().trimHomeEdges()
    // Only the complete polite prefix is a request. Keep explicit questions and refusals blocked.
    val request = input.removePrefix("能不能帮我").trimHomeEdges()
    if (isQuestionOrRefusal(request) || isRetiredCommand(request)) return null
    return request.removePrefix("请").trimHomeEdges()
        .removePrefix("麻烦").trimHomeEdges()
        .removePrefix("帮我").trimHomeEdges()
}

internal data class HomeCommand(val word: String, val target: String) {
    val verb get() = if (word == "关闭" || word == "关掉" || word == "关") "off" else "on"

    fun matches(node: PhysicalNode) = node.name.normalizedDeviceName().equals(target, ignoreCase = true)
}

/** Use the same target boundaries for previews, duplicate diagnostics and offline notices. */
internal fun String.homeCommand(): HomeCommand? {
    val reverse = startsWith("把")
    val word = deviceVerbs.firstOrNull { if (reverse) endsWith(it) else startsWith(it) } ?: return null
    val target = if (reverse) removePrefix("把").removeSuffix(word).trimHomeEdges()
        else removePrefix(word).trimHomeEdges().removePrefix("一下").trimHomeEdges()
    if (target.isEmpty()) return null
    return HomeCommand(word, target)
}

internal fun localDeviceCommand(text: String, nodes: List<PhysicalNode>): Pair<PhysicalNode, String>? {
    val command = normalizedHomeCommand(text)?.homeCommand() ?: return null
    if (command.word.length == 1) return null // Short forms are for lights only.
    val node = nodes.singleOrNull(command::matches) ?: return null
    val verb = command.verb
    if (node.kind == NodeKind.SENSOR || node.isOfflineOrUnavailable()) return null
    if (node.kind == NodeKind.SCENE && verb != "on") return null
    return node to verb
}
