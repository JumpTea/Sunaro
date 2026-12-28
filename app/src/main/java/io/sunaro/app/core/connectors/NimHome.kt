// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.connectors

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
                val suffix = if (duplicate) " · 同名设备" else ""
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
                val hint = discovery.homeAssistantMessage() ?: "请检查设备供电或网络后在「应用 → 智能家居」刷新设备。"
                return "找到 ${offlineLights.size} 盏灯但当前离线或状态未知（$list），未执行操作。$hint".sanitizeForDisplay()
            }
            val issue = discovery.homeAssistantMessage()
            return if (issue != null) "没找到可用的灯。$issue".sanitizeForDisplay()
            else "没找到可用的灯。可以在「应用 → 智能家居」连接或刷新设备。"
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
                return ("发现多台同名设备「${command.target}」（共 ${matches.size} 台：$details），" +
                    "未自动执行。请先在「应用 → 智能家居」按设备 ID 核对或重命名后再操作。").sanitizeForDisplay()
            }
            val node = matches.single()
            if (node.kind == NodeKind.SENSOR) {
                return ("「${node.name}」是只读传感器（当前状态：${node.stateDisplayLabel()}），" +
                    "不支持开关控制，未执行操作。").sanitizeForDisplay()
            }
            if (node.isOfflineOrUnavailable() ||
                (node.kind == NodeKind.SWITCH && node.protocol == WorldProtocol.HOME_ASSISTANT &&
                    node.state["state"] !in setOf("on", "off"))
            ) {
                val hint = discovery.homeAssistantMessage() ?: "请检查设备供电或网络后在「应用 → 智能家居」刷新设备。"
                return ("「${node.name}」当前${node.stateDisplayLabel()}" +
                    "（${node.protocolDisplayName()} · ${node.id}），未执行操作。$hint").sanitizeForDisplay()
            }
            return null
        }
    }
}
