// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.connectors.oauth

import java.net.URI

/** Whether a connector action only reads data or must be explicitly approved before any write scope is requested. */
enum class ConnectorActionAccess { READ_ONLY, REQUIRES_APPROVAL }

/**
 * One user-visible capability of a connector with the exact OAuth scopes (or Notion
 * capabilities) it needs. Approval-required actions are never included in the
 * default authorization request; the caller must opt in with their ids.
 */
data class ConnectorAction(
    val id: String,
    val title: String,
    val access: ConnectorActionAccess,
    val scopes: List<String>,
    val note: String? = null,
)

/** RFC 7636 PKCE support advertised by the provider. S256 is the only method this framework sends. */
enum class PkceSupport { S256, UNSUPPORTED }

/** How the provider expects the token exchange request to be encoded. */
enum class TokenRequestStyle { FORM_URLENCODED, JSON, JSON_BASIC_AUTH, QUERY }

/**
 * Immutable metadata for one OAuth connector. It contains no client IDs, no client
 * secrets and no connection state; both are supplied at runtime by configuration
 * and [OAuthSessionManager] respectively.
 */
data class OAuthConnector(
    val id: String,
    val displayName: String,
    val provider: String,
    val summary: String,
    val authorizationEndpoint: String,
    val tokenEndpoint: String,
    val refreshEndpoint: String? = null,
    val revocationEndpoint: String? = null,
    val clientIdParameterName: String = "client_id",
    /** `scope`, Slack's `user_scope`, or null when the provider configures scopes in its console (Notion). */
    val scopeParameterName: String? = "scope",
    val scopeSeparator: String = " ",
    /** Some providers append a fixed fragment such as WeChat's `#wechat_redirect`. */
    val authorizationFragment: String? = null,
    val extraAuthorizationParameters: Map<String, String> = emptyMap(),
    val pkceSupport: PkceSupport,
    /** True when the token exchange needs a confidential client secret or service-side adapter. */
    val requiresBroker: Boolean,
    val tokenRequestStyle: TokenRequestStyle = TokenRequestStyle.FORM_URLENCODED,
    val readOnlyActions: List<ConnectorAction>,
    val approvalActions: List<ConnectorAction> = emptyList(),
    /** Scope that enables refresh tokens but grants no data access (for example Feishu `offline_access`). */
    val refreshScope: String? = null,
    val consoleUrl: String,
    val documentationUrl: String,
    val setupNotes: List<String> = emptyList(),
) {
    val supportsPkce: Boolean get() = pkceSupport == PkceSupport.S256
    val effectiveRefreshEndpoint: String get() = refreshEndpoint ?: tokenEndpoint
    val actions: List<ConnectorAction> get() = readOnlyActions + approvalActions

    /** Minimal scopes requested when the user has not approved any write action. */
    val readOnlyScopes: List<String>
        get() = (readOnlyActions.flatMap { it.scopes } + listOfNotNull(refreshScope)).distinct()

    val approvalScopes: List<String>
        get() = approvalActions.flatMap { it.scopes }.distinct()

    /**
     * Scopes for an authorization request. Read-only scopes are always included;
     * approval-required scopes are added only for the explicitly approved action ids.
     */
    fun authorizationScopes(approvedActionIds: Set<String> = emptySet()): List<String> {
        val known = approvalActions.associateBy { it.id }
        val unknown = approvedActionIds - known.keys
        require(unknown.isEmpty()) {
            "Unknown or non-approval action ids for $id: ${unknown.sorted().joinToString()}"
        }
        val scopes = LinkedHashSet<String>(readOnlyScopes)
        for (actionId in approvedActionIds) {
            scopes += known.getValue(actionId).scopes
        }
        return scopes.toList()
    }

    init {
        require(idPattern.matches(id)) { "Invalid connector id: $id" }
        require(displayName.isNotBlank()) { "$id displayName must not be blank" }
        require(printableText(displayName, 128)) { "$id displayName is not printable" }
        require(provider.isNotBlank()) { "$id provider must not be blank" }
        require(printableText(provider, 256)) { "$id provider is not printable" }
        require(summary.isNotBlank()) { "$id summary must not be blank" }
        requireHttpsEndpoint("authorizationEndpoint", authorizationEndpoint)
        requireHttpsEndpoint("tokenEndpoint", tokenEndpoint)
        refreshEndpoint?.let { requireHttpsEndpoint("refreshEndpoint", it) }
        revocationEndpoint?.let { requireHttpsEndpoint("revocationEndpoint", it) }
        requireHttpsPage("consoleUrl", consoleUrl)
        requireHttpsPage("documentationUrl", documentationUrl)

        require(parameterNamePattern.matches(clientIdParameterName)) { "Invalid clientIdParameterName" }
        scopeParameterName?.let { require(parameterNamePattern.matches(it)) { "Invalid scopeParameterName" } }
        require(scopeSeparator == " " || scopeSeparator == ",") { "scopeSeparator must be a space or comma" }
        authorizationFragment?.let {
            require(fragmentPattern.matches(it)) { "Invalid authorizationFragment" }
        }
        require(extraAuthorizationParameters.size <= 8)
        val reserved = setOf(
            "response_type", "client_id", "appid", "redirect_uri", "state",
            "code_challenge", "code_challenge_method", "scope", "user_scope",
            clientIdParameterName,
        ) + listOfNotNull(scopeParameterName)
        for ((key, value) in extraAuthorizationParameters) {
            require(parameterNamePattern.matches(key)) { "Invalid extra authorization parameter: $key" }
            require(key !in reserved) { "Extra authorization parameter overrides a reserved key: $key" }
            require(printableValue(value, 2048)) { "Invalid value for extra authorization parameter: $key" }
        }

        require(readOnlyActions.isNotEmpty()) { "$id needs at least one read-only action" }
        val allActions = readOnlyActions + approvalActions
        val actionIds = allActions.map { it.id }
        require(actionIds.size == actionIds.toSet().size) { "$id has duplicate action ids" }
        for (action in readOnlyActions) {
            require(action.access == ConnectorActionAccess.READ_ONLY) { "${action.id} must be read-only" }
        }
        for (action in approvalActions) {
            require(action.access == ConnectorActionAccess.REQUIRES_APPROVAL) {
                "${action.id} must require approval"
            }
        }
        for (action in allActions) {
            require(actionPattern.matches(action.id)) { "Invalid action id: ${action.id}" }
            require(action.title.isNotBlank()) { "Action ${action.id} title must not be blank" }
            require(printableText(action.title, 128)) { "Action ${action.id} title is not printable" }
            action.note?.let { require(printableText(it, 1024)) { "Action ${action.id} note is not printable" } }
            require(action.scopes.isNotEmpty()) { "Action ${action.id} must declare its scopes" }
            require(action.scopes.size == action.scopes.toSet().size) { "Action ${action.id} repeats a scope" }
            for (scope in action.scopes) requireValidScope(scope, scopeSeparator, action.id)
        }
        refreshScope?.let { requireValidScope(it, scopeSeparator, "$id.refreshScope") }

        val readScopes = readOnlyScopes
        require(readScopes.size == readScopes.toSet().size) { "$id repeats a read-only scope" }
        val writes = approvalScopes
        require(writes.none { it in readScopes }) {
            "$id must not grant approval-required scopes by default"
        }
        require(printableText(summary, 512)) { "$id summary is not printable" }
        require(setupNotes.size <= 8 && setupNotes.all { printableText(it, 1024) })
    }

    private companion object {
        val idPattern = Regex("^[a-z][a-z0-9-]{1,40}$")
        val actionPattern = Regex("^[a-z][a-z0-9-]{0,48}$")
        val parameterNamePattern = Regex("^[a-z][a-z0-9_.-]{0,40}$")
        val fragmentPattern = Regex("^[A-Za-z0-9._~-]{1,64}$")

        fun requireHttpsEndpoint(name: String, value: String) {
            require(value.length <= 2048 && printableValue(value, 2048)) { "$name must be a printable URI" }
            val uri = try {
                URI(value)
            } catch (_: Exception) {
                throw IllegalArgumentException("$name is not a valid URI")
            }
            require(uri.scheme.equals("https", ignoreCase = true)) { "$name must use https" }
            require(!uri.host.isNullOrBlank()) { "$name must include a host" }
            require(uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null) {
                "$name must not contain credentials, a query or a fragment"
            }
            require(uri.port == -1 || uri.port in 1..65535) { "$name has an invalid port" }
        }

        fun requireHttpsPage(name: String, value: String) {
            require(value.length <= 2048 && printableValue(value, 2048)) { "$name must be a printable URI" }
            val uri = try {
                URI(value)
            } catch (_: Exception) {
                throw IllegalArgumentException("$name is not a valid URI")
            }
            require(uri.scheme.equals("https", ignoreCase = true)) { "$name must use https" }
            require(!uri.host.isNullOrBlank()) { "$name must include a host" }
            require(uri.rawUserInfo == null) { "$name must not contain credentials" }
            require(uri.port == -1 || uri.port in 1..65535) { "$name has an invalid port" }
        }

        fun requireValidScope(scope: String, separator: String, owner: String) {
            require(scope.length in 1..512 && printableValue(scope, 512)) {
                "$owner has an invalid scope"
            }
            require(scope.none { it.isWhitespace() }) { "$owner scope must not contain whitespace: $scope" }
            if (separator == ",") require(',' !in scope) { "$owner scope must not contain a comma: $scope" }
        }

        fun printableValue(value: String, max: Int): Boolean =
            value.length <= max && value.all { it.code in 0x20..0x7E }

        fun printableText(value: String, max: Int): Boolean =
            value.length <= max && value.none {
                it.isISOControl() || Character.isSurrogate(it) ||
                    Character.getType(it).toByte() == Character.FORMAT
            }
    }
}

/** Setup state of a connector. This never reports a connection; sessions live in [OAuthSessionManager]. */
enum class ConnectorSetupState { NEEDS_CONFIGURATION, NEEDS_BROKER, READY }

data class ConnectorOnboarding(
    val consoleUrl: String,
    val documentationUrl: String,
    val callbackUriExample: String,
    val steps: List<String>,
)

/**
 * Result of evaluating connector metadata against local client configuration.
 * [canBeginAuthorization] means setup prerequisites are met, not that the user
 * has authorized anything. A connector only becomes connected after a verified
 * callback and token exchange in [OAuthSessionManager].
 */
data class ConnectorSetup(
    val connectorId: String,
    val state: ConnectorSetupState,
    val message: String,
    val onboarding: ConnectorOnboarding,
    val canBeginAuthorization: Boolean,
)

/**
 * Built-in catalog of first-party ecosystem connectors.
 *
 * Official endpoints, minimal read-only scopes and approval-required write
 * actions are declared as data. No client ID, client secret or token is stored
 * here, and no connector is ever shown as connected by metadata alone.
 */
object ConnectorCatalog {
    const val CALLBACK_URI_EXAMPLE = "sunaro://oauth/callback"

    const val FEISHU = "feishu"
    const val SLACK = "slack"
    const val NOTION = "notion"
    const val GOOGLE_GMAIL = "google-gmail"
    const val GOOGLE_CALENDAR = "google-calendar"
    const val GOOGLE_DRIVE = "google-drive"
    const val WECHAT_OPEN = "wechat-open"
    const val WECOM = "wecom"
    const val GITHUB = "github"
    const val LINEAR = "linear"

    private const val GOOGLE_AUTHORIZE = "https://accounts.google.com/o/oauth2/v2/auth"
    private const val GOOGLE_TOKEN = "https://oauth2.googleapis.com/token"
    private const val GOOGLE_REVOKE = "https://oauth2.googleapis.com/revoke"

    private fun readOnly(id: String, title: String, vararg scopes: String, note: String? = null) =
        ConnectorAction(id, title, ConnectorActionAccess.READ_ONLY, scopes.toList(), note)

    private fun approval(id: String, title: String, vararg scopes: String, note: String? = null) =
        ConnectorAction(id, title, ConnectorActionAccess.REQUIRES_APPROVAL, scopes.toList(), note)

    private val googleExtraParameters = mapOf(
        "access_type" to "offline",
        "include_granted_scopes" to "true",
    )
    private const val GOOGLE_SETUP =
        "启用对应的 Google API，并核对客户端类型与允许的回调。PKCE 使用 S256，Android 端不能假定平台接受示例自定义 URI。"
    private const val GOOGLE_GRANTS =
        "本次只请求读取权限。Google 可能合并以前授予的权限，可在 Google 账号中检查并撤销旧授权。"

    val feishu = OAuthConnector(
        id = FEISHU,
        displayName = "飞书 / Lark",
        provider = "Feishu Open Platform (ByteDance)",
        summary = "只读访问飞书消息、日历与云文档；发送消息、修改日程和编辑文档需逐项审批。",
        authorizationEndpoint = "https://accounts.feishu.cn/open-apis/authen/v1/authorize",
        tokenEndpoint = "https://accounts.feishu.cn/oauth/v3/token",
        revocationEndpoint = null,
        scopeParameterName = "scope",
        scopeSeparator = " ",
        pkceSupport = PkceSupport.S256,
        requiresBroker = true,
        tokenRequestStyle = TokenRequestStyle.JSON,
        refreshScope = "offline_access",
        readOnlyActions = listOf(
            readOnly("read-messages", "读取单聊与群组消息", "im:message:readonly"),
            readOnly("read-calendar", "读取日历、日程与忙闲", "calendar:calendar:readonly"),
            readOnly("read-documents", "读取新版云文档", "docx:document:readonly"),
        ),
        approvalActions = listOf(
            approval("send-message", "以用户身份发送消息", "im:message.send_as_user"),
            approval("update-calendar", "创建或修改日历日程", "calendar:calendar"),
            approval("edit-document", "编辑新版云文档内容", "docx:document:write_only"),
        ),
        consoleUrl = "https://open.feishu.cn/app",
        documentationUrl = "https://open.feishu.cn/document/common-capabilities/sso/api/obtain-oauth-code",
        setupNotes = listOf(
            "Lark 国际版应用需在 accounts.larksuite.com / open.larksuite.com 创建，飞书与 Lark 应用及令牌不互通。",
            "获取 refresh_token 需在应用后台开通 offline_access，授权链接已固定附带该只读刷新 Scope。",
        ),
    )

    val slack = OAuthConnector(
        id = SLACK,
        displayName = "Slack",
        provider = "Slack Technologies (Salesforce)",
        summary = "以用户身份只读访问频道、私信与成员资料；发送消息需逐项审批。",
        authorizationEndpoint = "https://slack.com/oauth/v2/authorize",
        tokenEndpoint = "https://slack.com/api/oauth.v2.access",
        revocationEndpoint = "https://slack.com/api/auth.revoke",
        scopeParameterName = "user_scope",
        scopeSeparator = ",",
        pkceSupport = PkceSupport.S256,
        requiresBroker = false,
        tokenRequestStyle = TokenRequestStyle.FORM_URLENCODED,
        readOnlyActions = listOf(
            readOnly("read-channels", "读取公开频道列表", "channels:read"),
            readOnly("read-channel-history", "读取公开频道消息历史", "channels:history"),
            readOnly("read-private-channels", "读取私有频道列表与历史", "groups:read", "groups:history"),
            readOnly("read-direct-messages", "读取私信列表与历史", "im:read", "im:history"),
            readOnly("read-users", "读取成员资料", "users:read"),
        ),
        approvalActions = listOf(
            approval("post-message", "以用户身份发送消息", "chat:write"),
        ),
        consoleUrl = "https://api.slack.com/apps",
        documentationUrl = "https://docs.slack.dev/authentication/using-pkce",
        setupNotes = listOf(
            "在 Slack App 的 OAuth & Permissions 中开启 PKCE（开启后成为公共客户端，无需内置 Client Secret）。",
            "自定义 URI Scheme 或 loopback 回调属于桌面重定向，只能申请 user_scope，不能申请 bot Scope。",
            "令牌启用轮换，刷新时可能返回新的 refresh_token，必须整体替换保存。",
        ),
    )

    val notion = OAuthConnector(
        id = NOTION,
        displayName = "Notion",
        provider = "Notion Labs",
        summary = "只读访问用户授权的 Notion 页面；写入或更新页面内容需逐项审批。",
        authorizationEndpoint = "https://api.notion.com/v1/oauth/authorize",
        tokenEndpoint = "https://api.notion.com/v1/oauth/token",
        revocationEndpoint = null,
        scopeParameterName = null,
        extraAuthorizationParameters = mapOf("owner" to "user"),
        pkceSupport = PkceSupport.UNSUPPORTED,
        requiresBroker = true,
        tokenRequestStyle = TokenRequestStyle.JSON_BASIC_AUTH,
        readOnlyActions = listOf(
            readOnly("read-content", "读取已授权页面的内容", "read_content"),
        ),
        approvalActions = listOf(
            approval("insert-content", "向页面追加内容", "insert_content"),
            approval("update-content", "更新已有页面内容", "update_content"),
        ),
        consoleUrl = "https://app.notion.com/developers/connections",
        documentationUrl = "https://developers.notion.com/guides/authorization/overview",
        setupNotes = listOf(
            "Notion 授权链接不携带 scope 参数，能力需在开发者后台 Configuration → Capabilities 中勾选；默认只开启 read_content。",
            "令牌交换要求 Authorization: Basic(client_id:client_secret)，且官方不支持 PKCE，必须由服务端代理完成。",
            "Notion 未提供公共吊销端点；断开连接时彻底清除本地会话，并提示用户在 Notion 设置中移除连接。",
        ),
    )

    val gmail = OAuthConnector(
        id = GOOGLE_GMAIL,
        displayName = "Google Workspace · Gmail",
        provider = "Google Workspace",
        summary = "只读列出 Gmail 邮件。发送权限需单独审批，本次连接不申请草稿或发送权限。",
        authorizationEndpoint = GOOGLE_AUTHORIZE,
        tokenEndpoint = GOOGLE_TOKEN,
        revocationEndpoint = GOOGLE_REVOKE,
        scopeParameterName = "scope",
        scopeSeparator = " ",
        extraAuthorizationParameters = googleExtraParameters,
        pkceSupport = PkceSupport.S256,
        requiresBroker = false,
        tokenRequestStyle = TokenRequestStyle.FORM_URLENCODED,
        readOnlyActions = listOf(
            readOnly("read-mail", "读取邮件（只读）", "https://www.googleapis.com/auth/gmail.readonly"),
        ),
        approvalActions = listOf(
            approval("send-mail", "发送邮件", "https://www.googleapis.com/auth/gmail.send",
                note = "gmail.send 仅用于发送。创建云端草稿需另行授权 gmail.compose，当前连接不申请该权限。"),
        ),
        consoleUrl = "https://console.cloud.google.com/apis/credentials",
        documentationUrl = "https://developers.google.com/identity/protocols/oauth2/native-app",
        setupNotes = listOf(
            GOOGLE_SETUP,
            GOOGLE_GRANTS,
            "授权链接固定附带 access_type=offline，以便首次授权返回 refresh_token。",
        ),
    )

    val googleCalendar = OAuthConnector(
        id = GOOGLE_CALENDAR,
        displayName = "Google Calendar · 日历",
        provider = "Google Workspace",
        summary = "只读访问 Google 日历与日程；创建或修改日程需逐项审批。",
        authorizationEndpoint = GOOGLE_AUTHORIZE,
        tokenEndpoint = GOOGLE_TOKEN,
        revocationEndpoint = GOOGLE_REVOKE,
        scopeParameterName = "scope",
        scopeSeparator = " ",
        extraAuthorizationParameters = googleExtraParameters,
        pkceSupport = PkceSupport.S256,
        requiresBroker = false,
        tokenRequestStyle = TokenRequestStyle.FORM_URLENCODED,
        readOnlyActions = listOf(
            readOnly("read-calendar", "读取日历与日程（只读）", "https://www.googleapis.com/auth/calendar.readonly"),
        ),
        approvalActions = listOf(
            approval("write-events", "创建或修改日程", "https://www.googleapis.com/auth/calendar.events", note = "使用 calendar.events 而非完整 calendar 权限。"),
        ),
        consoleUrl = "https://console.cloud.google.com/apis/credentials",
        documentationUrl = "https://developers.google.com/identity/protocols/oauth2/native-app",
        setupNotes = listOf(
            GOOGLE_SETUP,
            GOOGLE_GRANTS,
            "仅写日程使用 calendar.events，不申请删除日历或修改 ACL 的完整 calendar Scope。",
        ),
    )

    val googleDrive = OAuthConnector(
        id = GOOGLE_DRIVE,
        displayName = "Google Drive · 云端硬盘",
        provider = "Google Workspace",
        summary = "只读访问 Google Drive 文件；仅对应用创建或用户选定的文件申请写入。",
        authorizationEndpoint = GOOGLE_AUTHORIZE,
        tokenEndpoint = GOOGLE_TOKEN,
        revocationEndpoint = GOOGLE_REVOKE,
        scopeParameterName = "scope",
        scopeSeparator = " ",
        extraAuthorizationParameters = googleExtraParameters,
        pkceSupport = PkceSupport.S256,
        requiresBroker = false,
        tokenRequestStyle = TokenRequestStyle.FORM_URLENCODED,
        readOnlyActions = listOf(
            readOnly("read-files", "读取云端硬盘文件（只读）", "https://www.googleapis.com/auth/drive.readonly"),
        ),
        approvalActions = listOf(
            approval("edit-app-files", "创建或修改应用打开/创建的文件", "https://www.googleapis.com/auth/drive.file", note = "drive.file 仅覆盖应用创建或用户通过选择器授权的文件，不申请完整 drive 权限。"),
        ),
        consoleUrl = "https://console.cloud.google.com/apis/credentials",
        documentationUrl = "https://developers.google.com/identity/protocols/oauth2/native-app",
        setupNotes = listOf(
            GOOGLE_SETUP,
            GOOGLE_GRANTS,
            "写操作使用最小范围的 drive.file，而不是完整 drive 或 drive.readonly 之外的宽泛权限。",
        ),
    )

    val wechatOpen = OAuthConnector(
        id = WECHAT_OPEN,
        displayName = "微信开放平台 · WeChat Open",
        provider = "Tencent WeChat Open Platform",
        summary = "微信开放平台网站应用扫码登录与身份识别；OAuth 凭证不授予内容写入能力。",
        authorizationEndpoint = "https://open.weixin.qq.com/connect/qrconnect",
        tokenEndpoint = "https://api.weixin.qq.com/sns/oauth2/access_token",
        refreshEndpoint = "https://api.weixin.qq.com/sns/oauth2/refresh_token",
        revocationEndpoint = null,
        clientIdParameterName = "appid",
        scopeParameterName = "scope",
        scopeSeparator = ",",
        authorizationFragment = "wechat_redirect",
        pkceSupport = PkceSupport.UNSUPPORTED,
        requiresBroker = true,
        tokenRequestStyle = TokenRequestStyle.QUERY,
        readOnlyActions = listOf(
            readOnly("login-identity", "网站应用扫码登录并获取 OpenID / UnionID", "snsapi_login"),
        ),
        approvalActions = emptyList(),
        consoleUrl = "https://open.weixin.qq.com/",
        documentationUrl = "https://developers.weixin.qq.com/doc/oplatform/Website_App/WeChat_Login/Wechat_Login.html",
        setupNotes = listOf(
            "微信开放平台使用 appid/secret 与固定片段 #wechat_redirect，不是标准 OAuth2 + PKCE 流程。",
            "令牌交换需要 AppSecret，只能由服务端代理完成，禁止把 secret 放入客户端。",
            "该授权仅用于身份识别，不提供写入 Scope，因此没有需审批的写动作。",
        ),
    )

    val wecom = OAuthConnector(
        id = WECOM,
        displayName = "企业微信 WeCom",
        provider = "Tencent WeCom",
        summary = "仅通过服务端代理读取企业成员身份，不读取聊天记录，也不提供消息发送权限。",
        authorizationEndpoint = "https://open.weixin.qq.com/connect/oauth2/authorize",
        tokenEndpoint = "https://qyapi.weixin.qq.com/cgi-bin/auth/getuserinfo",
        revocationEndpoint = null,
        clientIdParameterName = "appid",
        scopeParameterName = "scope",
        scopeSeparator = ",",
        authorizationFragment = "wechat_redirect",
        pkceSupport = PkceSupport.UNSUPPORTED,
        requiresBroker = true,
        tokenRequestStyle = TokenRequestStyle.QUERY,
        readOnlyActions = listOf(
            readOnly("login-identity", "企业成员网页授权并获取 UserID", "snsapi_base"),
        ),
        approvalActions = emptyList(),
        consoleUrl = "https://work.weixin.qq.com/wework_admin/frame#apps",
        documentationUrl = "https://developer.work.weixin.qq.com/document/path/91022",
        setupNotes = listOf(
            "企业微信网页授权使用 appid（企业 CorpID）/agentid 与 #wechat_redirect，不支持 PKCE。",
            "授权码需先以 corpid/corpsecret 获取应用 access_token，再换取成员身份；secret 必须留在服务端代理。",
            "OAuth 仅用于成员身份读取；消息发送等写操作不属于该只读连接器，需另行审批应用级凭证。",
        ),
    )

    val github = OAuthConnector(
        id = GITHUB,
        displayName = "GitHub",
        provider = "GitHub, Inc.",
        summary = "只读访问 GitHub 用户资料与邮箱；写入公开仓库需逐项审批。",
        authorizationEndpoint = "https://github.com/login/oauth/authorize",
        tokenEndpoint = "https://github.com/login/oauth/access_token",
        revocationEndpoint = null,
        scopeParameterName = "scope",
        scopeSeparator = ",",
        pkceSupport = PkceSupport.S256,
        requiresBroker = true,
        tokenRequestStyle = TokenRequestStyle.FORM_URLENCODED,
        readOnlyActions = listOf(
            readOnly("read-profile", "读取用户公开资料", "read:user"),
            readOnly("read-email", "读取已验证邮箱", "user:email"),
        ),
        approvalActions = listOf(
            approval("write-public-repositories", "在公开仓库创建或修改内容", "public_repo", note = "public_repo 仅覆盖公开仓库；私有仓库的 repo 权限更宽，默认不申请。"),
        ),
        consoleUrl = "https://github.com/settings/developers",
        documentationUrl = "https://docs.github.com/apps/oauth-apps/building-oauth-apps/authorizing-oauth-apps",
        setupNotes = listOf(
            "GitHub 自 2025-07 起接受 S256 PKCE，但 OAuth App / GitHub App 的令牌交换仍需 client_secret。",
            "禁止在 APK 中内置 client_secret；请使用后端代理，或改用 GitHub App 细粒度权限模型。",
            "应用凭据参与的令牌吊销只能在代理侧完成；客户端断开连接时至少彻底清除本地会话。",
        ),
    )

    val linear = OAuthConnector(
        id = LINEAR,
        displayName = "Linear",
        provider = "Linear",
        summary = "只读访问 Linear 工作区、Issue 与评论；创建 Issue 或评论需逐项审批。",
        authorizationEndpoint = "https://linear.app/oauth/authorize",
        tokenEndpoint = "https://api.linear.app/oauth/token",
        revocationEndpoint = "https://api.linear.app/oauth/revoke",
        scopeParameterName = "scope",
        scopeSeparator = ",",
        pkceSupport = PkceSupport.S256,
        requiresBroker = false,
        tokenRequestStyle = TokenRequestStyle.FORM_URLENCODED,
        readOnlyActions = listOf(
            readOnly("read-workspace", "读取工作区、Issue 与评论", "read"),
        ),
        approvalActions = listOf(
            approval("create-issue", "创建 Issue", "issues:create"),
            approval("create-comment", "发表评论", "comments:create", note = "使用 comments:create 而非宽泛的 write Scope。"),
        ),
        consoleUrl = "https://linear.app/settings/api/applications/new",
        documentationUrl = "https://linear.app/developers/oauth-2-0-authentication",
        setupNotes = listOf(
            "Linear 公共客户端 PKCE 交换只需 client_id 与 code_verifier，无需 client_secret。",
            "Scope 使用逗号分隔；默认仅申请 read，写操作需逐项批准后追加。",
        ),
    )

    val all: List<OAuthConnector> = listOf(
        feishu, slack, notion, gmail, googleCalendar, googleDrive, wechatOpen, wecom, github, linear,
    )

    private val byId: Map<String, OAuthConnector> = linkedMapOf<String, OAuthConnector>().apply {
        for (connector in all) {
            require(put(connector.id, connector) == null) { "Duplicate connector id: ${connector.id}" }
        }
    }

    fun find(connectorId: String): OAuthConnector? = byId[connectorId]

    fun require(connectorId: String): OAuthConnector =
        byId[connectorId] ?: throw IllegalArgumentException("Unknown connector: $connectorId")

    /**
     * Evaluates setup state. A client ID that is missing, blank or a placeholder
     * yields NEEDS_CONFIGURATION with guided onboarding; this never represents a
     * connection. [brokerConfigured] only unlocks providers that support S256 PKCE
     * but require a confidential token exchange.
     */
    fun setup(
        connectorId: String,
        clientId: String?,
        brokerConfigured: Boolean = false,
    ): ConnectorSetup = setup(require(connectorId), clientId, brokerConfigured)

    fun setup(
        connector: OAuthConnector,
        clientId: String?,
        brokerConfigured: Boolean = false,
    ): ConnectorSetup {
        val state: ConnectorSetupState
        val message: String
        when {
            !isUsableClientId(clientId) -> {
                state = ConnectorSetupState.NEEDS_CONFIGURATION
                message = "待配置：尚未填写 ${connector.displayName} 的可用 Client ID（当前尚未连接）。"
            }
            !connector.supportsPkce -> {
                state = ConnectorSetupState.NEEDS_BROKER
                message = "${connector.displayName} 的官方授权不支持 RFC 7636 PKCE 或使用非标准参数；需经服务端代理适配（当前尚未连接）。"
            }
            connector.requiresBroker && !brokerConfigured -> {
                state = ConnectorSetupState.NEEDS_BROKER
                message = "${connector.displayName} 的令牌交换需要客户端密钥或服务端代理；请先配置受控代理，禁止在 APK 内置 Client Secret（当前尚未连接）。"
            }
            else -> {
                state = ConnectorSetupState.READY
                message = "${connector.displayName} 的 Client ID${if (connector.requiresBroker) "与服务端代理" else ""}已配置，可发起 PKCE 授权；当前尚未连接。"
            }
        }
        return ConnectorSetup(
            connectorId = connector.id,
            state = state,
            message = message,
            onboarding = onboarding(connector, state),
            canBeginAuthorization = state == ConnectorSetupState.READY,
        )
    }

    private fun onboarding(connector: OAuthConnector, state: ConnectorSetupState): ConnectorOnboarding {
        val scopes = connector.readOnlyScopes.joinToString(connector.scopeSeparator)
        val scopeStep = when {
            connector.approvalActions.isEmpty() -> "仅申请只读范围 $scopes，本连接器不提供写入操作。"
            connector.scopeParameterName == null -> "在开发者后台能力页只勾选只读能力 $scopes，写能力默认关闭。"
            else -> "默认只请求读取范围 $scopes，写入权限需逐项批准。"
        }
        val statusStep = when (state) {
            ConnectorSetupState.NEEDS_CONFIGURATION ->
                "当前状态：待配置 Client ID，尚未连接；填写可用 Client ID 后再发起授权。"
            ConnectorSetupState.NEEDS_BROKER ->
                "当前状态：需要服务端代理，尚未连接；普通客户端不得直接携带密钥调用令牌端点。"
            ConnectorSetupState.READY ->
                "当前状态：可以发起授权，尚未连接；只有完成回调校验与令牌交换后才会建立会话。"
        }
        val steps = buildList {
            add("打开 ${connector.consoleUrl}，创建或选择用于 Sunaro 的 OAuth 应用。")
            add(if (connector.requiresBroker) "在开发者后台登记受控代理适配的回调地址。"
                else "登记平台允许且本应用可接收的回调地址。示例 $CALLBACK_URI_EXAMPLE 仅供核对。")
            add(scopeStep)
            add("只把 Client ID 填入本机配置；不要把 Client Secret、App Secret 或令牌写入源码、APK 或日志。")
            add(statusStep)
            addAll(connector.setupNotes)
        }
        return ConnectorOnboarding(
            consoleUrl = connector.consoleUrl,
            documentationUrl = connector.documentationUrl,
            callbackUriExample = CALLBACK_URI_EXAMPLE,
            steps = steps,
        )
    }

    private val placeholderClientIds = setOf(
        "client_id", "client-id", "your_client_id", "your-client-id", "your_client",
        "changeme", "change-me", "placeholder", "todo", "tbd", "example", "demo",
        "test", "fake", "none", "null",
    )

    /** Rejects missing, malformed and obvious placeholder values so setup cannot look configured by accident. */
    fun isUsableClientId(value: String?): Boolean {
        val candidate = value?.trim() ?: return false
        if (candidate.length !in 6..512) return false
        if (candidate.any { it.code !in 0x21..0x7E }) return false
        val lower = candidate.lowercase()
        if (lower.startsWith("gocspx-") || lower.startsWith("ya29.") || lower.startsWith("xox") ||
            lower.startsWith("sk-") || lower.startsWith("ghp_") || lower.startsWith("github_pat_") ||
            "client_secret" in lower || "access_token" in lower || "refresh_token" in lower) return false
        if (lower in placeholderClientIds) return false
        if (lower.startsWith("your_") || lower.startsWith("your-") || lower.startsWith("replace")) return false
        if ("placeholder" in lower || "changeme" in lower) return false
        return true
    }
}
