// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.world

/** Local speech can offer a confirmation, never dispatch an action or resolve a partial name. */
internal fun localDevicePlan(text: String, nodes: List<PhysicalNode>): ActionSuggestion? {
    englishSystemPlan(text)?.let { return describeAction(it, nodes) }
    if (planLights(text, nodes) != null) return null
    val (node, verb) = localDeviceCommand(text, nodes) ?: return null
    if (!node.eligibleLocalDevice(nodes)) return null
    return describeAction(
        SunaroActionDraft(kind = "node", adapterId = node.adapterId, nodeId = node.id, verb = verb),
        nodes
    )
}

private val volumeRequest = Regex("""(?:set|change) (?:the )?(?:media )?volume to (100|[1-9]?[0-9])%""")

internal fun englishSystemPlan(text: String): SunaroActionDraft? {
    if (text.length > 80 || text.hasUnsafeTextChars()) return null
    val command = text.trim().lowercase().removePrefix("please ").trimEnd('.', '!')
    volumeRequest.matchEntire(command)?.let {
        return SunaroActionDraft(kind = "volume", verb = "set", channel = "music", fraction = it.groupValues[1].toInt() / 100f)
    }
    return when (command) {
        "turn on eye comfort", "turn on eye comfort mode", "enable eye comfort" ->
            SunaroActionDraft(kind = "comfort", verb = "on", warmth = 0.36f, dim = 0.22f)
        "turn off eye comfort", "turn off eye comfort mode", "disable eye comfort" ->
            SunaroActionDraft(kind = "comfort", verb = "off")
        else -> null
    }
}

// Explicit, single named lights only. Always present a picker, even for one exact match.
private val englishLight = Regex("""(?i)(?:please )?(?:turn|switch) (on|off) (?:the )?([a-z0-9][a-z0-9 -]{0,70} (?:lamp|light))[.!]?""")
private val unsafeTarget = Regex("""(?i)\b(?:and|or|then|all|group|every|if|not|except|never|unless|instead)\b""")

internal fun englishLightPlan(text: String, nodes: List<PhysicalNode>): LightPlan? {
    if (text.length > 120 || text.hasUnsafeTextChars()) return null
    val (verb, name) = englishLight.matchEntire(text.trim())?.destructured ?: return null
    if (unsafeTarget.containsMatchIn(name) || restrictedDevice.containsMatchIn(name)) return null
    val matches = nodes.filter { it.name.normalizedDeviceName().equals(name, true) }
    if (matches.any { it.kind != NodeKind.LIGHT || it.hasRestrictedName() || it.isDeviceGroup() }) return null
    val operation = if (verb.equals("on", true)) LampOperation.ON else LampOperation.OFF
    return LightPlan(matches.filter { it.canControlLight() }, operation, direct = false, simple = false)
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
