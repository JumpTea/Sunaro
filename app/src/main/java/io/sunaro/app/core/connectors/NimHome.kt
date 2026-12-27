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
    }
}
