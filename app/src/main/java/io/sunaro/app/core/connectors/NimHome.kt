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
        private val restrictedName = Regex(
            "门|锁|车库|闸|安防|报警|警报|燃气|煤气|气阀|水阀|总电|总开关|" +
                "(?:^|[._ -])(?:door|lock|unlock|gate|garage|alarm|security|valve|gas|frontdoor|doorlock)(?:$|[._ -])",
            RegexOption.IGNORE_CASE
        )
        private val genericLightName = Regex("(?:(?:所有|全部|全屋|全家|每一盏|一切)的?)?灯光?")

        fun parse(text: String, nodes: List<PhysicalNode>): NimHome? {
            val input = text.trim()
            when (input) {
                "连接智能家居", "管理智能家居", "智能家居", "连接家居", "连接家庭设备", "打开智能家居" -> return Manage
                "查看家居设备", "我的家居设备", "查看智能家居", "查看智能家居设备" -> return ListDevices
            }
            val plan = planLights(input, nodes)
            if (plan != null) return if (plan.options.isEmpty()) Missing
                else Lights(LightConfirmation(plan.options, plan.operation))
            return localDevicePlan(input, nodes)?.let(::Device)
        }

        fun describeDevices(nodes: List<PhysicalNode>): List<String> {
            val counts = nodes.groupingBy { it.name.trim().lowercase() }.eachCount()
            return nodes.map { node ->
                val isDup = (counts[node.name.trim().lowercase()] ?: 0) > 1
                "${node.name.sanitizeForDisplay()} · ${node.stateDisplayLabel()} · " +
                    "${node.protocolDisplayName()} (${node.id.sanitizeForDisplay()})" +
                    if (isDup) " · 同名设备" else ""
            }
        }

        fun missingLightsNotice(
            text: String,
            nodes: List<PhysicalNode>,
            discovery: DiscoveryState = DiscoveryState()
        ): String {
            val name = extractCommandTarget(text, listOf("打开", "开启", "关闭", "关掉", "开", "关"))
                ?.removePrefix("一下")?.trim()
            val matches = when {
                name.isNullOrBlank() || genericLightName.matches(name) -> nodes
                else -> {
                    val exact = nodes.filter { it.name.trim().equals(name, ignoreCase = true) }
                    when {
                        exact.isNotEmpty() -> exact
                        name.endsWith("灯") -> nodes.filter { it.name.contains(name) }
                        else -> emptyList()
                    }
                }
            }
            val offlineLights = matches.filter { it.kind == NodeKind.LIGHT && !it.canControlLight() }
            if (offlineLights.isNotEmpty()) {
                val list = offlineLights.take(3).joinToString("、") {
                    "${it.name.sanitizeForDisplay()}（${it.id.sanitizeForDisplay()} · ${it.stateDisplayLabel()}）"
                }
                val hint = discovery.homeAssistantMessage() ?: "请检查设备供电或网络后在「应用 → 智能家居」刷新设备。"
                return "找到 ${offlineLights.size} 盏灯但当前离线或状态未知（$list），未执行操作。$hint"
            }
            val issue = discovery.homeAssistantMessage()
            return if (issue != null) "没找到可用的灯。$issue"
            else "没找到可用的灯。可以在「应用 → 智能家居」连接或刷新设备。"
        }

        fun issueNotice(
            text: String,
            nodes: List<PhysicalNode>,
            discovery: DiscoveryState = DiscoveryState()
        ): String? {
            if (isQuestionOrRefusal(text)) return null
            val name = extractCommandTarget(text, listOf("打开", "开启", "启动", "关闭", "关掉")) ?: return null
            val matches = nodes.filter { it.name.trim().equals(name, ignoreCase = true) }
            if (matches.isEmpty()) return null
            if (matches.any { restrictedName.containsMatchIn("${it.name} ${it.id}") }) return null
            if (matches.size > 1) {
                val details = matches.take(4).joinToString("、") {
                    "${it.protocolDisplayName()} ${it.id.sanitizeForDisplay()}（${it.stateDisplayLabel()}）"
                }
                return "发现多台同名设备「${name.sanitizeForDisplay()}」（共 ${matches.size} 台：$details），" +
                    "未自动执行。请先在「应用 → 智能家居」按设备 ID 核对或重命名后再操作。"
            }
            val node = matches.single()
            if (node.isOfflineOrUnavailable() ||
                (node.kind == NodeKind.SWITCH && node.protocol == WorldProtocol.HOME_ASSISTANT &&
                    node.state["state"] !in setOf("on", "off"))
            ) {
                val hint = discovery.homeAssistantMessage() ?: "请检查设备供电或网络后在「应用 → 智能家居」刷新设备。"
                return "「${node.name.sanitizeForDisplay()}」当前${node.stateDisplayLabel()}" +
                    "（${node.protocolDisplayName()} · ${node.id.sanitizeForDisplay()}），未执行操作。$hint"
            }
            if (node.kind == NodeKind.SENSOR) {
                return "「${node.name.sanitizeForDisplay()}」是只读传感器（当前状态：${node.stateDisplayLabel()}），不支持开关控制。"
            }
            return null
        }

        private fun extractCommandTarget(text: String, verbs: List<String>): String? {
            val command = text.trim().trimEnd('。', '！', '!')
                .removePrefix("请").trim().removePrefix("帮我").trim()
            val reverse = command.startsWith("把")
            val verb = verbs.firstOrNull {
                if (reverse) command.endsWith(it) else command.startsWith(it)
            } ?: return null
            val target = if (reverse) command.removePrefix("把").removeSuffix(verb).trim()
                else command.removePrefix(verb).trim()
            return target.takeIf { it.isNotBlank() }
        }
    }
}
