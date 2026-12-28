// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.world

/** Local speech can offer a confirmation, never dispatch an action or resolve a partial name. */
internal fun localDevicePlan(text: String, nodes: List<PhysicalNode>): ActionSuggestion? {
    if (planLights(text, nodes) != null) return null
    val (node, verb) = localDeviceCommand(text, nodes) ?: return null
    if (!node.eligibleLocalDevice(nodes)) return null
    return describeAction(
        SunaroActionDraft(kind = "node", adapterId = node.adapterId, nodeId = node.id, verb = verb),
        nodes
    )
}

// Do not infer an access-control action from a scene or an apparently generic switch.
private val restrictedDevice = Regex(
    "门|锁|车库|闸|安防|报警|警报|燃气|煤气|气阀|水阀|总电|总开关|" +
        "(?:^|[._ -])(?:door|lock|unlock|gate|garage|alarm|security|valve|gas|frontdoor|doorlock)(?:$|[._ -])",
    RegexOption.IGNORE_CASE
)
private val multipleDevices = Regex("全屋|全家|全部|所有|一切|整组|(?:^|[._ -])(?:all|group)(?:$|[._ -])", RegexOption.IGNORE_CASE)
private val switchId = Regex("(?:switch|input_boolean|fan)[.][a-z0-9_]+")
private val sceneId = Regex("scene[.][a-z0-9_]+")

private fun PhysicalNode.screeningText() = "${name.normalizedDeviceName()} ${id.normalizedDeviceName()}"

internal fun PhysicalNode.hasRestrictedName() = restrictedDevice.containsMatchIn(screeningText())

/** Recheck against the latest list when accepting the confirmation. */
internal fun PhysicalNode.eligibleLocalDevice(nodes: List<PhysicalNode>): Boolean {
    if (kind != NodeKind.SWITCH && kind != NodeKind.SCENE) return false
    if (isDeviceGroup() || isOfflineOrUnavailable()) return false
    if (name.isBlank() || id.isBlank() || name.length > 80 || id.length > 255) return false
    if (name.hasUnsafeTextChars() || id.hasUnsafeTextChars()) return false
    val candidate = screeningText()
    if (restrictedDevice.containsMatchIn(candidate) || multipleDevices.containsMatchIn(candidate)) return false
    if (nodes.singleOrNull { it.adapterId == adapterId && it.id == id } != this || hasDuplicateNameIn(nodes)) return false
    return when (protocol) {
        WorldProtocol.HOME_ASSISTANT -> adapterId == "ha" && when (kind) {
            NodeKind.SWITCH -> switchId.matches(id) && state["state"] in setOf("on", "off")
            NodeKind.SCENE -> sceneId.matches(id)
            else -> false
        }
        WorldProtocol.MQTT -> adapterId == "mqtt" && kind == NodeKind.SWITCH
        WorldProtocol.WEBHOOK -> adapterId == "webhook" && kind == NodeKind.SCENE
        else -> false
    }
}
