// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.agent

import kotlinx.serialization.Serializable
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

@Serializable
enum class AgentTaskKind {
    TERMINAL,
    CODE,
    DEVOPS
}

@Serializable
data class AgentTask(
    val kind: AgentTaskKind,
    val prompt: String,
    val createdAt: Long = System.currentTimeMillis()
)

sealed interface HandoffResult {
    data class Delivered(val agentName: String) : HandoffResult
    data class NotInstalled(val agentName: String) : HandoffResult
    data class Failed(val reason: String) : HandoffResult
}

/**
 * Lightweight external agent collaboration contract so Sunaro stays focused on
 * ambient companionship while handing off heavy terminal/coding work cleanly.
 */
interface ExternalAgentBridge {
    val id: String
    val displayName: String
    fun isInstalled(): Boolean
    suspend fun handoff(task: AgentTask): HandoffResult
}

class AgentRegistry(initialBridges: List<ExternalAgentBridge> = emptyList()) {
    private val bridges = ConcurrentHashMap<String, ExternalAgentBridge>()

    init {
        initialBridges.forEach { bridges[it.id] = it }
    }

    fun register(bridge: ExternalAgentBridge) {
        bridges[bridge.id] = bridge
    }

    fun get(id: String): ExternalAgentBridge? = bridges[id]

    fun primary(): ExternalAgentBridge? = bridges.values.firstOrNull()

    fun all(): List<ExternalAgentBridge> = bridges.values.sortedBy { it.id }
}

/**
 * Local zero-token classifier that detects hardcore terminal / coding / DevOps tasks
 * better served by an external specialist partner such as DSH-GO.
 */
object HandoffClassifier {
    private val terminalTerms = listOf("终端", "命令行", "linux")
    private val terminalRegex = Regex("\\b(ssh|shell|bash|tmux|adb)\\b", RegexOption.IGNORE_CASE)
    private val codeTerms = listOf("代码", "编译", "重构", "python", "kotlin", "脚本")
    private val codeRegex = Regex("\\b(debug|git|gradle)\\b", RegexOption.IGNORE_CASE)
    private val devopsTerms = listOf("docker", "nginx", "服务器", "部署", "容器", "端口")
    private val devopsRegex = Regex("\\b(k8s)\\b", RegexOption.IGNORE_CASE)

    fun classify(input: String): AgentTaskKind? {
        val lower = input.lowercase(Locale.ROOT)
        return when {
            terminalTerms.any { lower.contains(it) } || terminalRegex.containsMatchIn(input) -> AgentTaskKind.TERMINAL
            devopsTerms.any { lower.contains(it) } || devopsRegex.containsMatchIn(input) -> AgentTaskKind.DEVOPS
            codeTerms.any { lower.contains(it) } || codeRegex.containsMatchIn(input) -> AgentTaskKind.CODE
            else -> null
        }
    }
}
