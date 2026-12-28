// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.connectors

import io.sunaro.app.R
import io.sunaro.app.uiString
import io.sunaro.app.core.world.*

/** Resolve only explicit local requests. Neither imported text nor model output is executed. */
internal sealed interface NimHome {
    data object Manage : NimHome
    data object ListDevices : NimHome
    data class Lights(val request: LightConfirmation) : NimHome
    data class Device(val request: ActionSuggestion) : NimHome
    data object Missing : NimHome

    companion object {
        fun parse(text: String, nodes: List<PhysicalNode>): NimHome? {
            when (text.trim(' ').lowercase().removePrefix("please ").trimEnd('.', '!')) {
                "manage smart home", "open smart home" -> return Manage
                "list smart home devices", "show smart home devices", "list my smart home devices" -> return ListDevices
            }
            englishSystemPlan(text)?.let { return describeAction(it, nodes)?.let(::Device) }
            englishLightPlan(text, nodes)?.let {
                return if (it.options.isEmpty()) Missing else Lights(LightConfirmation(it.options, it.operation))
            }
            val input = normalizedHomeCommand(text) ?: return null
            when (input) {
                "连接智能家居", "管理智能家居", "智能家居", "连接家居", "连接家庭设备", "打开智能家居" -> return Manage
                "查看家居设备", "我的家居设备", "查看智能家居", "查看智能家居设备" -> return ListDevices
            }
            val command = input.homeCommand() ?: return null
            val exact = nodes.filter(command::matches)
            val generic = genericLightName.matches(command.target)
            if (exact.any { it.kind != NodeKind.LIGHT }) {
                if (exact.size != 1 || generic) return null
                return localDevicePlan(text, nodes)?.let(::Device)
            }
            if (command.word == "启动") return null
            if (exact.isNotEmpty() && !generic) {
                val options = exact.filter { it.canControlLight() }
                if (options.isEmpty()) return Missing
                val operation = if (command.verb == "on") LampOperation.ON else LampOperation.OFF
                return Lights(LightConfirmation(options, operation))
            }
            // Keep the existing generic and partial-name light rules, always requiring a tap.
            val plan = planLights("把${command.target}${command.word}", nodes) ?: return null
            return if (plan.options.isEmpty()) Missing else Lights(LightConfirmation(plan.options, plan.operation))
        }

        fun describeDevices(nodes: List<PhysicalNode>): List<String> {
            val counts = nodes.groupingBy { it.name.normalizedDeviceName().lowercase() }.eachCount()
            return nodes.map { node ->
                val duplicate = counts.getValue(node.name.normalizedDeviceName().lowercase()) > 1
                val suffix = if (duplicate) uiString(R.string.ui_device_duplicate_name) else ""
                "${node.name} · ${node.stateDisplayLabel()} · ${node.protocolDisplayName()} (${node.id})$suffix"
                    .sanitizeForDisplay()
            }
        }

        fun missingLightsNotice(
            text: String,
            nodes: List<PhysicalNode>,
            discovery: DiscoveryState = DiscoveryState()
        ): String {
            val name = normalizedHomeCommand(text)?.homeCommand()?.target
            val matches = when {
                name.isNullOrBlank() || genericLightName.matches(name) -> nodes
                else -> {
                    val exact = nodes.filter { it.name.normalizedDeviceName().equals(name, ignoreCase = true) }
                    when {
                        exact.isNotEmpty() -> exact
                        name.endsWith("灯") -> nodes.filter { it.name.normalizedDeviceName().contains(name, ignoreCase = true) }
                        else -> emptyList()
                    }
                }
            }
            val offlineLights = matches.filter { it.kind == NodeKind.LIGHT && !it.canControlLight() }
            if (offlineLights.isNotEmpty()) {
                val list = offlineLights.take(3).joinToString("、") {
                    "${it.name}（${it.id} · ${it.stateDisplayLabel()}）"
                }
                val hint = discovery.homeAssistantMessage() ?: uiString(R.string.ui_device_check_power_network_then_refresh)
                return uiString(R.string.ui_device_found_lights_offline_an_unknown, offlineLights.size, list, hint).sanitizeForDisplay()
            }
            val issue = discovery.homeAssistantMessage()
            return if (issue != null) uiString(R.string.ui_device_no_available_lights, issue).sanitizeForDisplay()
            else uiString(R.string.ui_device_no_lights_available_connect_refresh)
        }

        fun issueNotice(
            text: String,
            nodes: List<PhysicalNode>,
            discovery: DiscoveryState = DiscoveryState()
        ): String? {
            val command = normalizedHomeCommand(text)?.homeCommand() ?: return null
            val matches = nodes.filter(command::matches)
            if (matches.isEmpty()) return null
            if (matches.any { it.hasRestrictedName() }) return null
            if (matches.size > 1) {
                val details = matches.take(4).joinToString("、") {
                    "${it.protocolDisplayName()} ${it.id}（${it.stateDisplayLabel()}）"
                }
                return (uiString(R.string.ui_device_multiple_devices_named_devices, command.target, matches.size, details) +
                    uiString(R.string.ui_device_no_action_taken_check_ids)).sanitizeForDisplay()
            }
            val node = matches.single()
            if (node.kind == NodeKind.SENSOR) {
                return (uiString(R.string.ui_device_is_read_only_sensor_state, node.name, node.stateDisplayLabel()) +
                    uiString(R.string.ui_device_switching_unavailable_no_action_taken)).sanitizeForDisplay()
            }
            if (node.isOfflineOrUnavailable() ||
                (node.kind == NodeKind.SWITCH && node.protocol == WorldProtocol.HOME_ASSISTANT &&
                    node.state["state"] !in setOf("on", "off"))
            ) {
                val hint = discovery.homeAssistantMessage() ?: uiString(R.string.ui_device_check_power_network_then_refresh)
                return (uiString(R.string.ui_device_is_currently, node.name, node.stateDisplayLabel()) +
                    uiString(R.string.ui_device_no_action_taken, node.protocolDisplayName(), node.id, hint)).sanitizeForDisplay()
            }
            return null
        }
    }
}
