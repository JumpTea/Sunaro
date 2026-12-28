// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import io.sunaro.app.core.connectors.ConnectorHubOverview
import io.sunaro.app.core.connectors.ConnectorScopes
import io.sunaro.app.core.connectors.McpServerTile
import io.sunaro.app.core.connectors.NimConnectorHub
import io.sunaro.app.core.connectors.OAuthAppTile
import io.sunaro.app.core.connectors.oauth.ConnectorAction
import io.sunaro.app.core.connectors.oauth.ConnectorCatalog
import io.sunaro.app.core.connectors.oauth.ConnectorSetupState
import io.sunaro.app.core.connectors.remote.RemotePcState
import io.sunaro.app.core.sync.AgentProxyAddress
import io.sunaro.app.ui.panels.PreferenceDetail
import io.sunaro.app.ui.panels.PreferenceGroup
import io.sunaro.app.ui.panels.PreferenceIcons
import io.sunaro.app.ui.panels.PreferenceToggle
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.theme.*
import java.net.URI
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun OAuthAppTile.connectionLabel() = when {
    connected -> "已连接"
    setupState == ConnectorSetupState.READY -> "可授权"
    else -> "待配置"
}

internal fun RemotePcState.bridgeLabel() = when (this) {
    RemotePcState.UNPAIRED -> "未配对"
    RemotePcState.CONNECTED -> "已连接"
    RemotePcState.OFFLINE, RemotePcState.DISCONNECTED -> "离线"
    RemotePcState.REVOKED -> "已撤销"
}

@Composable
internal fun OAuthConnectorDetailSheet(hub: NimConnectorHub, app: OAuthAppTile, dismiss: () -> Unit) {
    val connector = ConnectorCatalog.find(app.id)
    val browser = LocalUriHandler.current
    var clientId by remember(app.id) { mutableStateOf("") }
    var error by remember(app.id) { mutableStateOf<String?>(null) }
    var saved by remember(app.id) { mutableStateOf(false) }
    val scope = remember(app) { ConnectorScopes.oauthScope(app) }
    SunaroSheet(app.displayName, dismiss) {
        PreferenceGroup("连接状态") {
            PreferenceDetail(SunaroIcons.Link, scope.statusLabel, app.statusDetail)
        }
        PreferenceGroup("权限与授权范围") {
            PreferenceDetail(SunaroIcons.Search, "读取范围", scope.readScope)
            PreferenceDetail(SunaroIcons.Note, "写入范围", scope.writeScope)
            PreferenceDetail(
                SunaroIcons.Link,
                "授权状态",
                scope.reauthHint ?: "默认仅申请最小只读范围；写入操作需逐项审批。"
            )
        }
        if (connector == null) {
            ConnectorError("暂时无法读取官方配置，请稍后重试。")
            return@SunaroSheet
        }
        ConnectorSection("应用配置") {
            connector.setupNotes.forEach { ConnectorText(it) }
            SelectionContainer { ConnectorText("回调地址\n${ConnectorCatalog.CALLBACK_URI_EXAMPLE}") }
            var linkError by remember { mutableStateOf(false) }
            listOf("开发者控制台" to connector.consoleUrl, "官方文档" to connector.documentationUrl)
                .forEach { (label, url) ->
                    ConnectorButton(label) { linkError = !attempt { browser.openUri(url) } }
                }
            if (linkError) ConnectorError("无法打开链接，请检查浏览器设置。")
            ConnectorText("仅填写公开的 Client ID。请勿填写密钥或访问令牌。保存后仍需官方授权。")
            ConnectorField("Client ID", clientId, KeyboardType.Ascii) {
                clientId = it
                saved = false
                error = null
            }
            ConnectorError(error)
            if (saved) ConnectorText("Client ID 已保存。")
            ConnectorButton("保存 Client ID", enabled = clientId.isNotBlank()) {
                val id = clientId.trim()
                when {
                    !ConnectorCatalog.isUsableClientId(id) -> error = "请从控制台复制有效的 Client ID（6–512 个字符）。"
                    attempt {
                        val setup = hub.configureOAuthClient(app.id, id)
                        check(setup.state != ConnectorSetupState.NEEDS_CONFIGURATION)
                    } -> {
                        clientId = ""
                        error = null
                        saved = true
                    }
                    else -> error = "配置未保存，请核对 Client ID 和回调地址后重试。"
                }
            }
            if (app.setupState == ConnectorSetupState.READY && (!app.connected || app.needsReauth)) {
                val authLabel = if (app.needsReauth) "重新授权（PKCE）" else "发起官方 PKCE 授权"
                ConnectorButton(authLabel) {
                    val outcome = runCatching { hub.beginOAuthAuthorization(app.id) }.getOrNull()
                    when (outcome) {
                        is io.sunaro.app.core.connectors.oauth.OAuthStart.Ready -> {
                            val opened = attempt { browser.openUri(outcome.request.authorizationUrl) }
                            if (!opened) error = "无法打开授权页面，请检查浏览器设置。"
                        }
                        is io.sunaro.app.core.connectors.oauth.OAuthStart.NeedsSetup -> {
                            error = outcome.setup.message
                        }
                        null -> error = "未能发起授权，请确认已配置可用 Client ID 并检查浏览器设置。"
                    }
                }
            }
            if (app.connected) {
                val disconnectScope = rememberCoroutineScope()
                ConfirmRemoval("断开授权", "断开后将清除本地会话令牌；写入权限立即失效。") {
                    disconnectScope.launch(Dispatchers.IO) {
                        runCatching { hub.disconnectOAuth(app.id) }
                    }
                }
            }
        }
        ActionList("只读权限", connector.readOnlyActions)
        ActionList("需审批权限", connector.approvalActions)
        PreferenceGroup("官方端点") {
            SelectionContainer {
                Column {
                    PreferenceDetail(SunaroIcons.Link, "授权", connector.authorizationEndpoint)
                    PreferenceDetail(SunaroIcons.Link, "令牌交换", connector.tokenEndpoint)
                    connector.refreshEndpoint?.let { PreferenceDetail(SunaroIcons.Link, "刷新", it) }
                    connector.revocationEndpoint?.let { PreferenceDetail(SunaroIcons.Link, "撤销", it) }
                }
            }
        }
    }
}

@Composable
private fun ActionList(title: String, actions: List<ConnectorAction>) {
    ConnectorSection("$title · ${actions.size} 项") {
        if (actions.isEmpty()) ConnectorText("没有此类权限。")
        actions.forEachIndexed { index, action ->
            if (index > 0) HorizontalDivider(color = LocalSunaroVisuals.current.materials.hairline)
            Text(action.title, style = MaterialTheme.typography.titleSmall)
            ConnectorText(action.scopes.joinToString(" · "))
            action.note?.let { ConnectorText(it) }
        }
    }
}

@Composable
internal fun McpManagerSheet(hub: NimConnectorHub, servers: List<McpServerTile>, dismiss: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var endpoint by remember { mutableStateOf("") }
    // Keep credentials out of saved instance state, feedback and server summaries.
    var token by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var added by remember { mutableStateOf(false) }
    SunaroSheet("自定义 MCP 服务", dismiss) {
        val auditCount = remember(servers) { hub.mcp.auditReceipts(limit = 64).size }
        ConnectorText("最近工具调用审计回执：$auditCount 条（所有参数均经隐私与 Schema 校验）")
        servers.forEach { server ->
            key(server.id) { McpService(hub, server) }
        }
        ConnectorSection("新增服务") {
            ConnectorText("仅添加你信任的 HTTPS 服务。请将令牌单独填写，不要放入地址中。")
            ConnectorField("服务名称", name) { name = it; error = null; added = false }
            ConnectorField("HTTPS 端点", endpoint, KeyboardType.Uri) { endpoint = it; error = null; added = false }
            ConnectorField("Bearer Token（可选）", token, KeyboardType.Password) {
                token = it
                error = null
                added = false
            }
            ConnectorError(error)
            if (added) ConnectorText("已添加，可在上方检查服务健康状态。")
            ConnectorButton("添加服务", enabled = name.isNotBlank() && endpoint.isNotBlank()) {
                val url = endpoint.trim()
                val trimmedName = name.trim()
                val trimmedToken = token.trim()
                val uri = runCatching { URI(url) }.getOrNull()
                when {
                    trimmedName.isEmpty() || !validMcpName(trimmedName) ->
                        error = "服务名称需为 1–128 个字符，且不能包含控制字符。"
                    uri == null || !uri.scheme.equals("https", true) || uri.host.isNullOrBlank() ||
                        uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null ||
                        (uri.port != -1 && uri.port !in 1..65535) ->
                        error = "请输入 HTTPS 地址，去掉登录信息、查询参数和片段，并使用有效端口。"
                    trimmedToken.any { it.code !in 33..126 } -> error = "请检查令牌中是否包含空格或换行。"
                    attempt {
                        hub.registerMcpServer(UUID.randomUUID().toString(), trimmedName, url,
                            trimmedToken.ifEmpty { null }).getOrThrow()
                    } -> {
                        token = ""
                        name = ""
                        endpoint = ""
                        error = null
                        added = true
                    }
                    else -> error = "添加失败，请核对公网 HTTPS 地址和身份验证信息。"
                }
            }
        }
    }
}

@Composable
private fun McpService(hub: NimConnectorHub, server: McpServerTile) {
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val host = remember(server.endpoint) { runCatching { URI(server.endpoint).host }.getOrNull() }
    PreferenceGroup(server.name) {
        PreferenceToggle(SunaroIcons.Tiles, "启用服务", server.enabled, { enabled ->
            error = if (attempt { hub.setMcpServerEnabled(server.id, enabled).getOrThrow() }) null
                else "未能更改服务状态，请重试。"
        }, listOfNotNull(host, server.statusLabel, "${server.toolCount} 个工具").joinToString(" · "))
        ConnectorBody {
            ConnectorError(error)
            ConnectorButton(if (checking) "正在检查…" else "健康检查", enabled = server.enabled && !checking) {
                checking = true
                error = null
                scope.launch {
                    try {
                        val health = withContext(Dispatchers.IO) { hub.checkMcpHealth(server.id) }
                        if (!health.healthy) error = "服务未通过检查，请核对地址、令牌和网络。"
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        error = "无法完成检查，请确认网络连接后重试。"
                    } finally {
                        checking = false
                    }
                }
            }
            if (!checking) ConfirmRemoval("删除服务", "删除后需重新添加服务并填写凭证。") {
                if (!attempt { check(hub.removeMcpServer(server.id)) }) error = "删除失败，请重试。"
            }
        }
    }
}

@Composable
internal fun RemotePcSheet(hub: NimConnectorHub, overview: ConnectorHubOverview, dismiss: () -> Unit) {
    val state = overview.remotePcState
    var failed by remember(state) { mutableStateOf(false) }
    SunaroSheet("远程电脑桥接", dismiss) {
        PreferenceGroup("配对状态") {
            PreferenceDetail(SunaroIcons.Keyboard, state.bridgeLabel(), when (state) {
                RemotePcState.UNPAIRED -> "尚未配对电脑，无法执行远程操作。"
                RemotePcState.REVOKED -> "桥接权限已撤销。重新使用前需要再次配对。"
                else -> overview.remotePcHostName ?: "已配对的电脑"
            })
            PreferenceDetail(SunaroIcons.History, "审计记录", "共 ${overview.remotePcAuditCount} 条")
        }
        if (state != RemotePcState.UNPAIRED && state != RemotePcState.REVOKED) {
            ConnectorSection("访问权限") {
                if (failed) ConnectorError("撤销失败，请检查设备状态并重试。")
                ConfirmRemoval("撤销配对", "这台电脑将失去桥接权限，恢复访问需要重新配对。") {
                    failed = !attempt { hub.revokeRemotePc() }
                }
            }
        }
    }
}

@Composable
internal fun ProxyMailboxSheet(hub: NimConnectorHub, overview: ConnectorHubOverview, dismiss: () -> Unit) {
    val current = overview.proxyMailboxAddress
    var address by remember(current) { mutableStateOf(current.orEmpty()) }
    var error by remember(current) { mutableStateOf<String?>(null) }
    fun update(value: String?) {
        if (attempt { hub.setProxyMailbox(value).getOrThrow() }) dismiss()
        else error = "未能更新代理身份，请检查地址与私人账户是否冲突后重试。"
    }
    SunaroSheet("代理邮箱身份", dismiss) {
        PreferenceGroup("当前身份") {
            PreferenceDetail(SunaroIcons.Envelope, current ?: "未设置",
                "与私人发信账户严格隔离 · 私人账户 ${overview.personalMailboxCount} 个")
        }
        ConnectorSection("设置代理地址") {
            ConnectorText("代理身份仅用于独立收信与表单中继，无法直接发起新发信；身份切换须逐次确认并核验回执。")
            ConnectorText("填写已分配的地址，例如 nim+work@example.com。设置身份不会创建邮箱。")
            ConnectorField("代理邮箱", address, KeyboardType.Email) { address = it; error = null }
            ConnectorError(error)
            ConnectorButton("保存地址", enabled = address.isNotBlank() && address.trim() != current) {
                val parsed = AgentProxyAddress.parse(address)
                if (parsed == null) error = "请使用 nim+别名@域名 格式，检查别名和域名。"
                else update(parsed.address)
            }
            if (current != null) ConfirmRemoval("清除代理地址", "清除后将停用此代理身份，私人账户不受影响。") {
                update(null)
            }
        }
    }
}

@Composable
internal fun DeviceSyncSheet(
    hub: NimConnectorHub,
    overview: ConnectorHubOverview,
    dismiss: () -> Unit,
    onReconcile: (suspend () -> String)? = null
) {
    val scope = rememberCoroutineScope()
    var failed by remember { mutableStateOf(false) }
    var reconciling by remember { mutableStateOf(false) }
    var reconcileResult by remember { mutableStateOf<String?>(null) }
    SunaroSheet("跨设备加密同步", dismiss) {
        PreferenceGroup("同步设置") {
            PreferenceToggle(PreferenceIcons.Cloud, "启用加密同步", overview.syncEnabled, {
                failed = !attempt { hub.setSyncEnabled(it) }
            }, "AES-GCM 端到端加密，不上传邮件全文与私钥。")
            if (failed) ConnectorBody { ConnectorError("同步设置未保存，请重试。") }
            HorizontalDivider(color = LocalSunaroVisuals.current.materials.hairline)
            PreferenceDetail(SunaroIcons.Device, "本机设备 ID", overview.syncDeviceId)
            PreferenceDetail(PreferenceIcons.Clock, "待同步", "${overview.syncPendingCount} 条")
        }
        ConnectorSection("跨设备接续策略") {
            ConnectorText("断线重连后先按任务指纹核对进度，相同任务自动合并进度、避免重复创建；已完成或已删除任务不会复活。")
            reconcileResult?.let { ConnectorText(it) }
            if (onReconcile != null) {
                ConnectorButton(
                    label = if (reconciling) "正在核对…" else "核对跨设备进度",
                    enabled = overview.syncEnabled && !reconciling
                ) {
                    reconciling = true
                    scope.launch {
                        try {
                            reconcileResult = onReconcile()
                        } catch (cancel: CancellationException) {
                            throw cancel
                        } catch (_: Exception) {
                            reconcileResult = "核对未完成，请稍后重试。"
                        } finally {
                            reconciling = false
                        }
                    }
                }
            }
        }
    }
}

private fun validMcpName(name: String): Boolean {
    if (name.length > 128) return false
    var index = 0
    while (index < name.length) {
        val char = name[index]
        if (Character.isISOControl(char) || Character.getType(char) == Character.FORMAT.toInt()) return false
        if (char.isHighSurrogate()) {
            if (index + 1 >= name.length || !name[index + 1].isLowSurrogate()) return false
            index += 2
        } else if (char.isLowSurrogate()) {
            return false
        } else {
            index++
        }
    }
    return true
}

// Provider exceptions may include request details. Only show local, action-specific messages.
private inline fun attempt(action: () -> Unit): Boolean = try {
    action()
    true
} catch (cancel: CancellationException) {
    throw cancel
} catch (_: Exception) {
    false
}

@Composable
private fun ConnectorSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    PreferenceGroup(title) { ConnectorBody(content) }
}

@Composable
private fun ConnectorBody(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = SunaroSpace.lg, vertical = SunaroSpace.sm),
        verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm), content = content)
}

@Composable
private fun ConnectorText(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
}

@Composable
private fun ConnectorError(message: String?) {
    if (message == null) return
    Surface(shape = SunaroRadius.Sm, color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer) {
        Text(message, Modifier.fillMaxWidth().padding(SunaroSpace.md)
            .semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun ConnectorField(label: String, value: String, type: KeyboardType = KeyboardType.Text,
    change: (String) -> Unit) {
    OutlinedTextField(value, change, Modifier.fillMaxWidth().heightIn(min = 56.dp),
        label = { Text(label) }, singleLine = true, shape = SunaroRadius.Sm,
        keyboardOptions = KeyboardOptions(keyboardType = type),
        visualTransformation = if (type == KeyboardType.Password) PasswordVisualTransformation()
            else VisualTransformation.None)
}

@Composable
private fun ConnectorButton(label: String, enabled: Boolean = true, destructive: Boolean = false,
    action: () -> Unit) {
    OutlinedButton(action, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = enabled,
        shape = SunaroRadius.Pill) {
        Text(label, color = if (destructive) MaterialTheme.colorScheme.error else LocalContentColor.current)
    }
}

@Composable
private fun ConfirmRemoval(label: String, warning: String, action: () -> Unit) {
    var confirming by remember { mutableStateOf(false) }
    if (confirming) {
        ConnectorText(warning)
        ConnectorButton("取消") { confirming = false }
    }
    ConnectorButton(if (confirming) "确认$label" else label, destructive = true) {
        if (confirming) {
            confirming = false
            action()
        } else confirming = true
    }
}
