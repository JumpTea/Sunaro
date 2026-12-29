// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.connectors.oauth

import io.sunaro.app.R
import io.sunaro.app.uiString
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
    const val DINGTALK = "dingtalk"
    const val SLACK = "slack"
    const val NOTION = "notion"
    const val GOOGLE_GMAIL = "google-gmail"
    const val GOOGLE_CALENDAR = "google-calendar"
    const val GOOGLE_DRIVE = "google-drive"
    const val WECHAT_OPEN = "wechat-open"
    const val WECOM = "wecom"
    const val GITHUB = "github"
    const val LINEAR = "linear"

    private val loopbackIds = setOf(FEISHU, DINGTALK, GOOGLE_GMAIL, GOOGLE_CALENDAR, GOOGLE_DRIVE, SLACK)
    internal val brokerIds = loopbackIds + NOTION

    fun defaultRedirect(id: String): String =
        if (id in loopbackIds) ConnectorLoopbackCallback.DEFAULT_REDIRECT else CALLBACK_URI_EXAMPLE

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
    private val GOOGLE_SETUP =
        uiString(R.string.ui_oauth_enable_google_api_verify_client)
    private val GOOGLE_GRANTS =
        uiString(R.string.ui_oauth_read_access_only_google_may)

    val feishu = OAuthConnector(
        id = FEISHU,
        displayName = uiString(R.string.ui_oauth_feishu_lark),
        provider = "Feishu Open Platform (ByteDance)",
        summary = uiString(R.string.ui_oauth_read_messages_calendar_documents_approve),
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
            readOnly("read-messages", uiString(R.string.ui_oauth_read_individual_group_messages), "im:message:readonly"),
            readOnly("read-calendar", uiString(R.string.ui_oauth_read_calendars_events_availability), "calendar:calendar:readonly"),
            readOnly("read-documents", uiString(R.string.ui_oauth_read_cloud_documents), "docx:document:readonly"),
            readOnly("read-tasks", uiString(R.string.ui_oauth_read_tasks), "task:task:read"),
            readOnly("read-files", uiString(R.string.ui_oauth_read_drive_files), "drive:drive:readonly"),
            readOnly("read-contacts", uiString(R.string.ui_oauth_read_member_profiles), "contact:user.base:readonly"),
        ),
        approvalActions = listOf(
            approval("send-message", uiString(R.string.ui_oauth_send_messages_as_user), "im:message.send_as_user"),
            approval("update-calendar", uiString(R.string.ui_oauth_create_update_events), "calendar:calendar"),
            approval("edit-document", uiString(R.string.ui_oauth_edit_cloud_documents), "docx:document"),
            approval("update-message", uiString(R.string.ui_oauth_manage_messages), "im:message"),
            approval("update-task", uiString(R.string.ui_oauth_write_tasks), "task:task:write"),
        ),
        consoleUrl = "https://open.feishu.cn/app",
        documentationUrl = "https://open.feishu.cn/document/common-capabilities/sso/api/obtain-oauth-code",
        setupNotes = listOf(
            uiString(R.string.ui_oauth_create_international_apps_accounts_larksuite),
            uiString(R.string.ui_oauth_enable_offline_access_refresh_token),
        ),
    )

    // Business capabilities are granted in the tenant console. Only identity scopes go to login.
    val dingtalk = OAuthConnector(
        id = DINGTALK,
        displayName = uiString(R.string.ui_cap_dingtalk),
        provider = "DingTalk",
        summary = uiString(R.string.ui_cap_dingtalk_desc),
        authorizationEndpoint = "https://login.dingtalk.com/oauth2/auth",
        tokenEndpoint = "https://api.dingtalk.com/v1.0/oauth2/userAccessToken",
        scopeSeparator = " ",
        extraAuthorizationParameters = mapOf("prompt" to "consent"),
        pkceSupport = PkceSupport.UNSUPPORTED,
        requiresBroker = true,
        tokenRequestStyle = TokenRequestStyle.JSON,
        readOnlyActions = listOf(
            readOnly("read-identity", uiString(R.string.ui_oauth_read_public_profile), "openid", "corpid"),
            readOnly("read-messages", uiString(R.string.ui_oauth_read_individual_group_messages), "messages:read"),
            readOnly("read-calendar", uiString(R.string.ui_oauth_read_calendars_events), "calendar:read"),
            readOnly("read-todo", uiString(R.string.ui_oauth_read_tasks), "todo:read"),
            readOnly("read-documents", uiString(R.string.ui_oauth_read_cloud_documents), "docs:read"),
            readOnly("read-contacts", uiString(R.string.ui_oauth_read_member_profiles), "contacts:read"),
        ),
        approvalActions = listOf(
            approval("send-message", uiString(R.string.ui_oauth_send_messages_as_user), "messages:write"),
            approval("update-calendar", uiString(R.string.ui_oauth_create_update_events), "calendar:write"),
            approval("update-todo", uiString(R.string.ui_oauth_write_tasks), "todo:write"),
            approval("edit-document", uiString(R.string.ui_oauth_edit_cloud_documents), "docs:write"),
            approval("update-contacts", uiString(R.string.ui_oauth_write_contacts), "contacts:write"),
        ),
        consoleUrl = "https://open.dingtalk.com/",
        documentationUrl = "https://open.dingtalk.com/document/app/obtain-user-token",
        setupNotes = listOf(uiString(R.string.ui_cap_ding_help)),
    )

    val slack = OAuthConnector(
        id = SLACK,
        displayName = "Slack",
        provider = "Slack Technologies (Salesforce)",
        summary = uiString(R.string.ui_oauth_read_channels_direct_messages_profiles),
        authorizationEndpoint = "https://slack.com/oauth/v2/authorize",
        tokenEndpoint = "https://slack.com/api/oauth.v2.access",
        revocationEndpoint = "https://slack.com/api/auth.revoke",
        scopeParameterName = "user_scope",
        scopeSeparator = ",",
        pkceSupport = PkceSupport.S256,
        requiresBroker = false,
        tokenRequestStyle = TokenRequestStyle.FORM_URLENCODED,
        readOnlyActions = listOf(
            readOnly("read-channels", uiString(R.string.ui_oauth_list_public_channels), "channels:read"),
            readOnly("read-channel-history", uiString(R.string.ui_oauth_read_public_channel_history), "channels:history"),
            readOnly("read-private-channels", uiString(R.string.ui_oauth_list_read_private_channels), "groups:read", "groups:history"),
            readOnly("read-direct-messages", uiString(R.string.ui_oauth_list_read_direct_messages), "im:read", "im:history"),
            readOnly("read-users", uiString(R.string.ui_oauth_read_member_profiles), "users:read"),
        ),
        approvalActions = listOf(
            approval("post-message", uiString(R.string.ui_oauth_send_messages_as_user), "chat:write"),
        ),
        consoleUrl = "https://api.slack.com/apps",
        documentationUrl = "https://docs.slack.dev/authentication/using-pkce",
        setupNotes = listOf(
            uiString(R.string.ui_oauth_enable_pkce_under_oauth_permissions),
            uiString(R.string.ui_oauth_custom_uri_loopback_desktop_redirects),
            uiString(R.string.ui_oauth_save_entire_rotated_token_set),
        ),
    )

    val notion = OAuthConnector(
        id = NOTION,
        displayName = "Notion",
        provider = "Notion Labs",
        summary = uiString(R.string.ui_oauth_read_approved_notion_pages_approve),
        authorizationEndpoint = "https://api.notion.com/v1/oauth/authorize",
        tokenEndpoint = "https://api.notion.com/v1/oauth/token",
        revocationEndpoint = null,
        scopeParameterName = null,
        extraAuthorizationParameters = mapOf("owner" to "user"),
        pkceSupport = PkceSupport.UNSUPPORTED,
        requiresBroker = true,
        tokenRequestStyle = TokenRequestStyle.JSON_BASIC_AUTH,
        readOnlyActions = listOf(
            readOnly("read-content", uiString(R.string.ui_oauth_read_authorized_pages), "read_content"),
        ),
        approvalActions = listOf(
            approval("insert-content", uiString(R.string.ui_oauth_append_page_content), "insert_content"),
            approval("update-content", uiString(R.string.ui_oauth_update_page_content), "update_content"),
        ),
        consoleUrl = "https://app.notion.com/developers/connections",
        documentationUrl = "https://developers.notion.com/guides/authorization/overview",
        setupNotes = listOf(
            uiString(R.string.ui_oauth_notion_uses_configuration_capabilities_instead),
            uiString(R.string.ui_oauth_token_exchange_requires_basic_client),
            uiString(R.string.ui_oauth_no_public_revocation_endpoint_disconnect),
        ),
    )

    val gmail = OAuthConnector(
        id = GOOGLE_GMAIL,
        displayName = "Google Workspace · Gmail",
        provider = "Google Workspace",
        summary = uiString(R.string.ui_oauth_read_gmail_messages_sending_needs),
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
            readOnly("read-mail", uiString(R.string.ui_oauth_read_mail), "https://www.googleapis.com/auth/gmail.readonly"),
        ),
        approvalActions = listOf(
            approval("send-mail", uiString(R.string.ui_oauth_send_email), "https://www.googleapis.com/auth/gmail.send",
                note = uiString(R.string.ui_oauth_gmail_send_only_sends_mail)),
            approval("modify-mail", uiString(R.string.ui_oauth_modify_mail), "https://www.googleapis.com/auth/gmail.modify"),
        ),
        consoleUrl = "https://console.cloud.google.com/apis/credentials",
        documentationUrl = "https://developers.google.com/identity/protocols/oauth2/native-app",
        setupNotes = listOf(
            GOOGLE_SETUP,
            GOOGLE_GRANTS,
            uiString(R.string.ui_oauth_link_includes_access_type_offline),
        ),
    )

    val googleCalendar = OAuthConnector(
        id = GOOGLE_CALENDAR,
        displayName = uiString(R.string.ui_oauth_google_calendar),
        provider = "Google Workspace",
        summary = uiString(R.string.ui_oauth_read_calendars_events_approve_each),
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
            readOnly("read-calendar", uiString(R.string.ui_oauth_read_calendars_events), "https://www.googleapis.com/auth/calendar.readonly"),
        ),
        approvalActions = listOf(
            approval("write-events", uiString(R.string.ui_oauth_create_edit_events), "https://www.googleapis.com/auth/calendar.events", note = uiString(R.string.ui_oauth_uses_calendar_events_instead_full)),
            approval("manage-calendar", uiString(R.string.ui_oauth_manage_calendar), "https://www.googleapis.com/auth/calendar"),
        ),
        consoleUrl = "https://console.cloud.google.com/apis/credentials",
        documentationUrl = "https://developers.google.com/identity/protocols/oauth2/native-app",
        setupNotes = listOf(
            GOOGLE_SETUP,
            GOOGLE_GRANTS,
            uiString(R.string.ui_oauth_uses_calendar_events_event_writes),
        ),
    )

    val googleDrive = OAuthConnector(
        id = GOOGLE_DRIVE,
        displayName = uiString(R.string.ui_oauth_google_drive),
        provider = "Google Workspace",
        summary = uiString(R.string.ui_oauth_read_drive_files_write_access),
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
            readOnly("read-files", uiString(R.string.ui_oauth_read_drive_files), "https://www.googleapis.com/auth/drive.readonly"),
        ),
        approvalActions = listOf(
            approval("edit-app-files", uiString(R.string.ui_oauth_create_edit_files_opened_created), "https://www.googleapis.com/auth/drive.file", note = uiString(R.string.ui_oauth_drive_file_covers_only_app)),
            approval("manage-drive", uiString(R.string.ui_oauth_manage_drive), "https://www.googleapis.com/auth/drive"),
        ),
        consoleUrl = "https://console.cloud.google.com/apis/credentials",
        documentationUrl = "https://developers.google.com/identity/protocols/oauth2/native-app",
        setupNotes = listOf(
            GOOGLE_SETUP,
            GOOGLE_GRANTS,
            uiString(R.string.ui_oauth_writes_use_narrower_drive_file),
        ),
    )

    val wechatOpen = OAuthConnector(
        id = WECHAT_OPEN,
        displayName = uiString(R.string.ui_oauth_wechat_open),
        provider = "Tencent WeChat Open Platform",
        summary = uiString(R.string.ui_oauth_qr_sign_identity_only_no),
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
            readOnly("login-identity", uiString(R.string.ui_oauth_qr_sign_openid_unionid_access), "snsapi_login"),
        ),
        approvalActions = emptyList(),
        consoleUrl = "https://open.weixin.qq.com/",
        documentationUrl = "https://developers.weixin.qq.com/doc/oplatform/Website_App/WeChat_Login/Wechat_Login.html",
        setupNotes = listOf(
            uiString(R.string.ui_oauth_wechat_open_uses_appid_secret),
            uiString(R.string.ui_oauth_only_server_proxy_can_exchange),
            uiString(R.string.ui_oauth_identity_access_only_no_write),
        ),
    )

    val wecom = OAuthConnector(
        id = WECOM,
        displayName = uiString(R.string.ui_oauth_wecom),
        provider = "Tencent WeCom",
        summary = uiString(R.string.ui_oauth_read_member_identity_via_server),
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
            readOnly("login-identity", uiString(R.string.ui_oauth_authorize_member_identity_get_userid), "snsapi_base"),
        ),
        approvalActions = emptyList(),
        consoleUrl = "https://work.weixin.qq.com/wework_admin/frame#apps",
        documentationUrl = "https://developer.work.weixin.qq.com/document/path/91022",
        setupNotes = listOf(
            uiString(R.string.ui_oauth_wecom_uses_appid_corpid_agentid),
            uiString(R.string.ui_oauth_use_server_proxy_obtain_access),
            uiString(R.string.ui_oauth_oauth_grants_member_identity_only),
        ),
    )

    val github = OAuthConnector(
        id = GITHUB,
        displayName = "GitHub",
        provider = "GitHub, Inc.",
        summary = uiString(R.string.ui_oauth_read_github_profile_email_approve),
        authorizationEndpoint = "https://github.com/login/oauth/authorize",
        tokenEndpoint = "https://github.com/login/oauth/access_token",
        revocationEndpoint = null,
        scopeParameterName = "scope",
        scopeSeparator = ",",
        pkceSupport = PkceSupport.S256,
        requiresBroker = true,
        tokenRequestStyle = TokenRequestStyle.FORM_URLENCODED,
        readOnlyActions = listOf(
            readOnly("read-profile", uiString(R.string.ui_oauth_read_public_profile), "read:user"),
            readOnly("read-email", uiString(R.string.ui_oauth_read_verified_email_addresses), "user:email"),
        ),
        approvalActions = listOf(
            approval("write-public-repositories", uiString(R.string.ui_oauth_create_edit_public_repository_content), "public_repo", note = uiString(R.string.ui_oauth_public_repo_covers_public_repositories)),
        ),
        consoleUrl = "https://github.com/settings/developers",
        documentationUrl = "https://docs.github.com/apps/oauth-apps/building-oauth-apps/authorizing-oauth-apps",
        setupNotes = listOf(
            uiString(R.string.ui_oauth_github_accepts_s256_pkce_token),
            uiString(R.string.ui_oauth_keep_client_secret_out_apk),
            uiString(R.string.ui_oauth_revoke_tokens_requiring_app_credentials),
        ),
    )

    val linear = OAuthConnector(
        id = LINEAR,
        displayName = "Linear",
        provider = "Linear",
        summary = uiString(R.string.ui_oauth_read_linear_workspace_issues_comments),
        authorizationEndpoint = "https://linear.app/oauth/authorize",
        tokenEndpoint = "https://api.linear.app/oauth/token",
        revocationEndpoint = "https://api.linear.app/oauth/revoke",
        scopeParameterName = "scope",
        scopeSeparator = ",",
        pkceSupport = PkceSupport.S256,
        requiresBroker = false,
        tokenRequestStyle = TokenRequestStyle.FORM_URLENCODED,
        readOnlyActions = listOf(
            readOnly("read-workspace", uiString(R.string.ui_oauth_read_workspace_issues_comments), "read"),
        ),
        approvalActions = listOf(
            approval("create-issue", uiString(R.string.ui_oauth_create_issue), "issues:create"),
            approval("create-comment", uiString(R.string.ui_oauth_post_comment), "comments:create", note = uiString(R.string.ui_oauth_uses_comments_create_instead_broad)),
        ),
        consoleUrl = "https://linear.app/settings/api/applications/new",
        documentationUrl = "https://linear.app/developers/oauth-2-0-authentication",
        setupNotes = listOf(
            uiString(R.string.ui_oauth_linear_public_clients_use_pkce),
            uiString(R.string.ui_oauth_comma_separated_scopes_only_read),
        ),
    )

    val all: List<OAuthConnector> = listOf(
        feishu, dingtalk, slack, notion, gmail, googleCalendar, googleDrive, wechatOpen, wecom, github, linear,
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
     * connection. Non-PKCE providers require an explicitly supported broker adapter.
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
                message = uiString(R.string.ui_oauth_enter_valid_client_id_disconnected, connector.displayName)
            }
            !connector.supportsPkce && connector.id !in setOf(DINGTALK, NOTION) -> {
                state = ConnectorSetupState.NEEDS_BROKER
                message = uiString(R.string.ui_oauth_needs_proxy_nonstandard_authorization_missing, connector.displayName)
            }
            connector.requiresBroker && !brokerConfigured -> {
                state = ConnectorSetupState.NEEDS_BROKER
                message = uiString(R.string.ui_oauth_requires_controlled_server_proxy_token, connector.displayName)
            }
            else -> {
                state = ConnectorSetupState.READY
                message = uiString(R.string.ui_oauth_client_id_configured_ready_pkce, connector.displayName, if (connector.requiresBroker) uiString(R.string.ui_oauth_proxy) else "")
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
            connector.approvalActions.isEmpty() -> uiString(R.string.ui_oauth_read_only_scopes_no_write, scopes)
            connector.scopeParameterName == null -> uiString(R.string.ui_oauth_enable_only_read_access_under, scopes)
            else -> uiString(R.string.ui_oauth_default_read_access_approve_each, scopes)
        }
        val statusStep = when (state) {
            ConnectorSetupState.NEEDS_CONFIGURATION ->
                uiString(R.string.ui_oauth_disconnected_enter_valid_client_id)
            ConnectorSetupState.NEEDS_BROKER ->
                uiString(R.string.ui_oauth_disconnected_server_proxy_required_never)
            ConnectorSetupState.READY ->
                uiString(R.string.ui_oauth_ready_authorize_session_starts_after)
        }
        val steps = buildList {
            add(uiString(R.string.ui_oauth_open_select_create_an_oauth, connector.consoleUrl))
            add(if (connector.requiresBroker) uiString(R.string.ui_oauth_register_managed_proxy_callback_developer)
                else uiString(R.string.ui_oauth_register_provider_approved_callback_that, defaultRedirect(connector.id)))
            add(scopeStep)
            add(uiString(R.string.ui_oauth_enter_only_client_id_locally))
            add(statusStep)
            addAll(connector.setupNotes)
        }
        return ConnectorOnboarding(
            consoleUrl = connector.consoleUrl,
            documentationUrl = connector.documentationUrl,
            callbackUriExample = defaultRedirect(connector.id),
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
