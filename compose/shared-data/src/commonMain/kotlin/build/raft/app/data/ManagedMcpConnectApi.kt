package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.ServerId
import build.raft.app.network.RaftFailedRequestTraceIds
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.put

private val managedMcpConnectJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    coerceInputValues = true
}

/**
 * Managed MCP App connection authorization & account choice API (RFC 087 §7.1, `#wg-mobile-sync:#228`,
 * parity with `botiverse/slock` `#15635`, `#16087`, `#16241`, `#16986`):
 *
 * - `GET /api/mcp/servers/:appId/connection-authorization?agentId=:agentId`
 * - `PUT /api/mcp/connections/:connectionId/agents/:agentId`
 * - `PUT /api/mcp/agents/:agentId/assignments/:appId`
 * - `POST /api/mcp/apps/:appId/connections/oauth/start`
 * - `GET /api/mcp/oauth/attempts/:attemptId`
 */
@RaftCoreInternalApi enum class McpConnectionAuthKind(val wire: String) {
    None("none"),
    Headers("headers"),
    OAuth("oauth");

    companion object {
        fun fromWire(raw: String?): McpConnectionAuthKind? =
            entries.firstOrNull { it.wire.equals(raw?.trim(), ignoreCase = true) }
    }
}

@RaftCoreInternalApi enum class McpConnectionViewerRole(val wire: String) {
    ServerManager("server_manager"),
    AgentManager("agent_manager"),
    Observer("observer");

    companion object {
        fun fromWire(raw: String?): McpConnectionViewerRole? =
            entries.firstOrNull { it.wire.equals(raw?.trim(), ignoreCase = true) }
    }
}

@RaftCoreInternalApi enum class McpAccountKind(val wire: String) {
    Personal("personal"),
    Shared("shared");

    companion object {
        fun fromWire(raw: String?): McpAccountKind? =
            entries.firstOrNull { it.wire.equals(raw?.trim(), ignoreCase = true) }
    }
}

@RaftCoreInternalApi enum class McpConnectionStatus(val wire: String) {
    Ready("ready"),
    Pending("pending"),
    NeedsAuth("needs_auth"),
    Expired("expired"),
    Error("error");

    companion object {
        fun fromWire(raw: String?): McpConnectionStatus? =
            entries.firstOrNull { it.wire.equals(raw?.trim(), ignoreCase = true) }
    }
}

@RaftCoreInternalApi enum class McpOAuthAttemptStatus(val wire: String) {
    Pending("pending"),
    Connected("connected"),
    Failed("failed"),
    Expired("expired");

    companion object {
        fun fromWire(raw: String?): McpOAuthAttemptStatus? =
            entries.firstOrNull { it.wire.equals(raw?.trim(), ignoreCase = true) }
    }
}

@RaftCoreInternalApi enum class McpOAuthTokenEndpointAuthMethod(val wire: String) {
    ClientSecretPost("client_secret_post"),
    ClientSecretBasic("client_secret_basic"),
    None("none"),
}

@RaftCoreInternalApi data class McpConnectionAuthorizationApp(
    val name: String,
    val authKind: McpConnectionAuthKind,
)

@RaftCoreInternalApi data class McpAccountOption(
    val connectionId: String,
    val name: String?,
    val label: String?,
    val status: McpConnectionStatus,
    val agentIds: List<String> = emptyList(),
)

@RaftCoreInternalApi data class McpSharedAccountOption(
    val connectionId: String,
    val name: String?,
    val label: String?,
    val status: McpConnectionStatus,
    val agentIds: List<String> = emptyList(),
    val allAgents: Boolean = false,
    val signedInByUserId: String? = null,
    val signedInByDisplayName: String? = null,
    val signedInByDeparted: Boolean = false,
    val signedInByPresent: Boolean = false,
    val signedInByAt: String? = null,
) {
    fun toAccountOption(): McpAccountOption =
        McpAccountOption(
            connectionId = connectionId,
            name = name,
            label = label,
            status = status,
            agentIds = agentIds,
        )
}

@RaftCoreInternalApi data class McpPersonalAccountOptions(
    val connections: List<McpAccountOption> = emptyList(),
    val canConnectPersonal: Boolean = false,
)

@RaftCoreInternalApi data class McpSharedAccountOptions(
    val connections: List<McpSharedAccountOption> = emptyList(),
    val canConnectShared: Boolean = false,
)

@RaftCoreInternalApi data class McpConnectionAuthorizationOptions(
    val personal: McpPersonalAccountOptions,
    val shared: McpSharedAccountOptions? = null,
)

@RaftCoreInternalApi data class McpCurrentAccountSummary(
    val kind: McpAccountKind,
    val connectionId: String? = null,
    val name: String? = null,
    val label: String? = null,
    val ownerUserId: String? = null,
    val ownerDisplayName: String? = null,
    /** True when the server explicitly returned `ownerDisplayName: null` (deleted/former member). */
    val ownerDeparted: Boolean = false,
)

@RaftCoreInternalApi data class McpConnectionCandidate(
    val connectionId: String,
    val name: String?,
    val isServerDefault: Boolean,
    val status: McpConnectionStatus,
)

@RaftCoreInternalApi data class McpConnectionBinding(
    val present: Boolean = false,
    val visibleToViewer: Boolean = false,
    val connectionId: String? = null,
)

@RaftCoreInternalApi data class McpConnectionAuthorizationView(
    val viewerRole: McpConnectionViewerRole,
    val app: McpConnectionAuthorizationApp?,
    /** Present while server flag `mcp_personal_accounts` is ON; null when OFF on the server. */
    val options: McpConnectionAuthorizationOptions? = null,
    /** The account the Agent currently uses when any (null when none). */
    val account: McpCurrentAccountSummary? = null,
    val canAuthorizeNew: Boolean = false,
    val canSetServerDefault: Boolean = false,
    val newConnectionPinnable: Boolean = false,
    val candidates: List<McpConnectionCandidate> = emptyList(),
    val binding: McpConnectionBinding = McpConnectionBinding(),
)

@RaftCoreInternalApi enum class McpAgentConnectionMode(val wire: String) {
    Default("default"),
    Pinned("pinned"),
    Off("off");

    companion object {
        fun fromWire(raw: String?): McpAgentConnectionMode? =
            entries.firstOrNull { it.wire.equals(raw?.trim(), ignoreCase = true) }
    }
}

@RaftCoreInternalApi enum class McpAgentConnectionStatus(val wire: String) {
    Ready("ready"),
    LoginRequired("login_required"),
    AuthorizationExpired("authorization_expired"),
    Disabled("disabled");

    companion object {
        fun fromWire(raw: String?): McpAgentConnectionStatus? =
            entries.firstOrNull { it.wire.equals(raw?.trim(), ignoreCase = true) }
    }
}

@RaftCoreInternalApi enum class McpAgentGrantKind(val wire: String) {
    Automatic("automatic"),
    Person("person"),
    Revoked("revoked"),
    NotGranted("not_granted");

    companion object {
        fun fromWire(raw: String?): McpAgentGrantKind? =
            entries.firstOrNull { it.wire.equals(raw?.trim(), ignoreCase = true) }
    }
}

@RaftCoreInternalApi enum class McpAgentAppRowState {
    Default,
    Pinned,
    NoConnection,
    LoginRequired,
    AuthorizationExpired,
    Disabled,
    Off,
}

/**
 * Why an MCP App can't be used now (parity with `botiverse/slock#17645` / `#17650`
 * `McpAppStatusReason` & `mcpAgentConnectionReason`, `#wg-apps-ux:#51`).
 */
@RaftCoreInternalApi enum class McpAppStatusReason(val wire: String) {
    SignInExpired("sign_in_expired"),
    NeedsSignIn("needs_sign_in"),
    NeedsApiKey("needs_api_key"),
    Unreachable("unreachable"),
    Disabled("disabled");

    companion object {
        fun fromWire(raw: String?): McpAppStatusReason? =
            entries.firstOrNull { it.wire.equals(raw?.trim(), ignoreCase = true) }
    }
}

/**
 * Maps an Agent profile › Apps row state and App [authKind] to the shared [McpAppStatusReason]
 * wording used across the Apps list, App details, and Agent Apps tab (`slock#17650`).
 */
@RaftCoreInternalApi fun mcpAgentConnectionReason(
    state: McpAgentAppRowState,
    authKind: McpConnectionAuthKind,
): McpAppStatusReason? =
    when (state) {
        McpAgentAppRowState.AuthorizationExpired -> McpAppStatusReason.SignInExpired
        McpAgentAppRowState.LoginRequired ->
            if (authKind == McpConnectionAuthKind.Headers) {
                McpAppStatusReason.NeedsApiKey
            } else {
                McpAppStatusReason.NeedsSignIn
            }
        McpAgentAppRowState.Disabled -> McpAppStatusReason.Disabled
        McpAgentAppRowState.Default,
        McpAgentAppRowState.Pinned,
        McpAgentAppRowState.NoConnection,
        McpAgentAppRowState.Off,
        -> null
    }

@RaftCoreInternalApi data class McpAgentAppConnectionView(
    val mode: McpAgentConnectionMode = McpAgentConnectionMode.Default,
    val status: McpAgentConnectionStatus = McpAgentConnectionStatus.Ready,
    val connectionName: String? = null,
    val connectionMissing: Boolean = false,
    val grant: McpAgentGrantKind? = null,
    val account: McpCurrentAccountSummary? = null,
    /** True when the server included the `account` field (even as JSON `null`, meaning `mcp_personal_accounts` is on and no usable account is admitted). */
    val accountPresent: Boolean = account != null,
)

@RaftCoreInternalApi data class McpAgentAppView(
    val id: String,
    val name: String,
    val description: String? = null,
    val authKind: McpConnectionAuthKind = McpConnectionAuthKind.OAuth,
    val logoUrl: String? = null,
    val homepageUrl: String? = null,
    val toolCount: Int = 0,
    val lastInvokedAt: String? = null,
    val enabled: Boolean = true,
    val assignmentEnabled: Boolean? = null,
    val agentConnection: McpAgentAppConnectionView? = null,
) {
    fun effectiveConnection(): McpAgentAppConnectionView {
        if (agentConnection != null) return agentConnection
        return if (assignmentEnabled == false) {
            McpAgentAppConnectionView(mode = McpAgentConnectionMode.Off, status = McpAgentConnectionStatus.Ready)
        } else {
            McpAgentAppConnectionView(mode = McpAgentConnectionMode.Default, status = McpAgentConnectionStatus.Ready)
        }
    }

    fun effectiveGrant(): McpAgentGrantKind {
        val conn = effectiveConnection()
        return conn.grant
            ?: if (conn.mode == McpAgentConnectionMode.Off) McpAgentGrantKind.Revoked else McpAgentGrantKind.Automatic
    }

    fun isGrantedToAgent(): Boolean {
        val grant = effectiveGrant()
        return grant == McpAgentGrantKind.Automatic || grant == McpAgentGrantKind.Person
    }
}

@RaftCoreInternalApi fun McpAgentAppConnectionView.rowState(): McpAgentAppRowState =
    when {
        mode == McpAgentConnectionMode.Off -> McpAgentAppRowState.Off
        status == McpAgentConnectionStatus.Disabled -> McpAgentAppRowState.Disabled
        connectionMissing -> McpAgentAppRowState.NoConnection
        status == McpAgentConnectionStatus.LoginRequired -> McpAgentAppRowState.LoginRequired
        status == McpAgentConnectionStatus.AuthorizationExpired -> McpAgentAppRowState.AuthorizationExpired
        mode == McpAgentConnectionMode.Pinned -> McpAgentAppRowState.Pinned
        else -> McpAgentAppRowState.Default
    }

/**
 * Optional registered OAuth client parameters for `POST /api/mcp/apps/:appId/connections/oauth/start`
 * (botiverse/slock `#16986`: accepted for both `personal` and `shared` accounts).
 */
@RaftCoreInternalApi data class McpOAuthClientInput(
    val clientId: String,
    val tokenEndpointAuthMethod: McpOAuthTokenEndpointAuthMethod,
    val clientSecret: String? = null,
    val scope: String? = null,
    val requestOfflineAccess: Boolean? = null,
)

@RaftCoreInternalApi data class McpOAuthSignInIntent(
    val agentIds: List<String> = emptyList(),
    val actionCardMessageId: String? = null,
)

@RaftCoreInternalApi data class McpOAuthStartRequest(
    val kind: McpAccountKind,
    /** Optional since `slock#18091`: omitted (null/blank), the new Connection takes the App's name. */
    val name: String? = null,
    val makeDefault: Boolean = false,
    val connectionId: String? = null,
    val oauthClient: McpOAuthClientInput? = null,
    val intent: McpOAuthSignInIntent? = null,
)

@RaftCoreInternalApi data class McpOAuthStartResult(
    val authorizationUrl: String,
    val attemptId: String,
    val connectionId: String,
)

@RaftCoreInternalApi data class McpOAuthAttemptResult(
    val attemptId: String,
    val status: McpOAuthAttemptStatus,
    val connectionId: String?,
    val result: McpGiveOutcome? = null,
)

// ── Addressed MCP Account-Request Card (`slock#17647` / `#17657`, `#wg-apps-ux:#46`) ──

@RaftCoreInternalApi data class McpAccountRequestAccount(
    val connectionId: String,
    val name: String?,
    val label: String?,
)

@RaftCoreInternalApi data class McpAccountRequestAppRef(
    val id: String,
    val name: String,
)

@RaftCoreInternalApi data class McpAccountRequestAgentRef(
    val id: String,
    val name: String,
)

@RaftCoreInternalApi data class McpAccountRequestAgentOwner(
    val userId: String,
    val displayName: String?,
)

@RaftCoreInternalApi data class McpAccountRequestSubject(
    val app: McpAccountRequestAppRef,
    val agent: McpAccountRequestAgentRef,
    val agentIsYours: Boolean,
    /** Null when no live person owns the Agent on this server. */
    val agentOwner: McpAccountRequestAgentOwner?,
)

@RaftCoreInternalApi enum class McpAccountRequestAnswerKind(val wire: String) {
    Granted("granted"),
    Declined("declined");

    companion object {
        fun fromWire(raw: String?): McpAccountRequestAnswerKind? =
            entries.firstOrNull { it.wire == raw }
    }
}

/** Addressee's private view of an addressed MCP account-request card (`GET /mcp/account-requests/:messageId`). */
@RaftCoreInternalApi data class McpAccountRequestView(
    val subject: McpAccountRequestSubject,
    val myAnswer: McpAccountRequestAnswerKind?,
    val account: McpAccountRequestAccount?,
    val stopAsking: Boolean,
)

/**
 * Known server reasons for `POST /mcp/account-requests/:messageId/use` answering
 * `{ outcome: "not_given", reason }` (`slock#18160`, `#wg-apps-ux:#61`). Unknown reasons map to
 * `null` and display generic wording.
 */
@RaftCoreInternalApi enum class McpAccountRequestNotGivenReason(val wire: String) {
    UsesAnotherPersonalAccount("uses_another_personal_account"),
    AppOffForAgent("app_off_for_agent"),
    ExcludedByAdmin("excluded_by_admin");

    companion object {
        fun fromWire(raw: String?): McpAccountRequestNotGivenReason? =
            entries.firstOrNull { it.wire == raw }
    }
}

/**
 * Outcome of `POST /mcp/account-requests/:messageId/use`. `tools.readOnlyCount` is intentionally
 * never read (App's own unchecked claim, Tenny `#wg-apps-ux:#49`).
 */
@RaftCoreInternalApi sealed interface McpAccountRequestUseOutcome {
    val subject: McpAccountRequestSubject

    data class Granted(
        override val subject: McpAccountRequestSubject,
        val account: McpAccountRequestAccount?,
    ) : McpAccountRequestUseOutcome

    data class Confirm(
        override val subject: McpAccountRequestSubject,
        val accounts: List<McpAccountRequestAccount>,
        val toolCount: Int,
    ) : McpAccountRequestUseOutcome

    data class SignIn(
        override val subject: McpAccountRequestSubject,
    ) : McpAccountRequestUseOutcome

    /**
     * `#wg-apps-ux:#61` (`slock#18160`): the Agent couldn't be given this person's account by the
     * App's rule; nothing was written and the card stays open with a neutral note.
     */
    data class NotGiven(
        override val subject: McpAccountRequestSubject,
        val reason: String,
    ) : McpAccountRequestUseOutcome
}

// ── MCP Shared / Personal Account Model (`slock#18162`, `#18150`, `#18187`, `#wg-apps-ux:#61`) ──

@RaftCoreInternalApi const val MCP_ACCOUNT_MODEL_OFF_CODE: String = "managed_mcp_account_model_off"
@RaftCoreInternalApi const val MCP_LEGACY_WRITE_RETIRED_CODE: String = "managed_mcp_legacy_write_retired"
@RaftCoreInternalApi const val MCP_ACCOUNT_EXISTS_CODE: String = "managed_mcp_account_exists"
@RaftCoreInternalApi const val MCP_APP_COMPLETION_UNAVAILABLE_CODE: String = "managed_mcp_app_completion_unavailable"
@RaftCoreInternalApi const val MCP_AGENT_NOT_FOUND_CODE: String = "managed_mcp_agent_not_found"
@RaftCoreInternalApi const val MCP_EXCLUSION_NOT_FOUND_CODE: String = "managed_mcp_exclusion_not_found"
@RaftCoreInternalApi const val MCP_EXCLUSION_FORBIDDEN_CODE: String = "managed_mcp_exclusion_forbidden"

/** One Agent the server did not give an account to, and why (`slock#18291` / PR C `McpNotGiven`). */
@RaftCoreInternalApi data class McpNotGiven(
    val agentId: String,
    val reason: String,
)

/** What a give or sign-in did, as the server decided (`McpGiveOutcome`). */
@RaftCoreInternalApi data class McpGiveOutcome(
    val given: List<String> = emptyList(),
    val notGiven: List<McpNotGiven> = emptyList(),
    val removed: List<String> = emptyList(),
)

@RaftCoreInternalApi data class McpModelUserRef(
    val userId: String,
    val displayName: String? = null,
)

@RaftCoreInternalApi data class McpModelGivenAgent(
    val agentId: String,
    val canTakeBack: Boolean = false,
    val status: String = "active",
)

@RaftCoreInternalApi data class McpModelPersonalAccount(
    val accountId: String,
    val isMine: Boolean,
    val owner: McpModelUserRef,
    val label: String? = null,
    val status: McpModelAgentAppStatus = McpModelAgentAppStatus.Ready,
    val agents: List<McpModelGivenAgent> = emptyList(),
    val canEdit: Boolean = false,
    val canSignIn: Boolean = false,
    val canRemove: Boolean = false,
)

@RaftCoreInternalApi data class McpModelSharedAccount(
    val accountId: String,
    val isDefault: Boolean = true,
    val status: McpModelAgentAppStatus = McpModelAgentAppStatus.Ready,
    val label: String? = null,
)

@RaftCoreInternalApi data class McpModelAccountAgentRow(
    val agentId: String,
    val excluded: Boolean = false,
    val uses: McpModelAgentUses = McpModelAgentUses.NoSignIn,
    val status: McpModelAgentAppStatus = McpModelAgentAppStatus.None,
    val creatorOff: Boolean = false,
    val adminExcluded: Boolean = false,
)

@RaftCoreInternalApi data class McpModelAccountsCan(
    val connectShared: Boolean = false,
    val connectPersonal: Boolean = false,
    val manageExclusions: Boolean = false,
    val addShared: Boolean = false,
)

/** `GET /api/mcp/apps/:appId/accounts` (`mcp_account_model`, `slock#18275` / `#18291`). */
@RaftCoreInternalApi data class McpModelAccountsView(
    val appId: String,
    val authMode: String,
    val membersCanConnect: Boolean = false,
    val can: McpModelAccountsCan = McpModelAccountsCan(),
    val excludedAgentIds: List<String> = emptyList(),
    val shared: McpModelSharedAccount? = null,
    val sharedAccounts: List<McpModelSharedAccount> = emptyList(),
    val personal: List<McpModelPersonalAccount> = emptyList(),
    val agents: List<McpModelAccountAgentRow> = emptyList(),
)

/** `GET /api/mcp/apps/:appId` profile slice for the Connect dialog title & logo. */
@RaftCoreInternalApi data class McpModelAppProfile(
    val id: String,
    val name: String,
    val logoUrl: String? = null,
)

/** Which account kinds a viewer can connect right now (`mcpModelConnectKinds`). */
@RaftCoreInternalApi data class McpModelConnectKinds(
    val shared: Boolean,
    val addShared: Boolean,
    val personal: Boolean,
)

@RaftCoreInternalApi fun mcpModelConnectKinds(view: McpModelAccountsView): McpModelConnectKinds {
    val hasAnyShared = view.shared != null || view.sharedAccounts.isNotEmpty()
    val shared = view.can.connectShared && !hasAnyShared
    val addShared = !shared && view.can.addShared && hasAnyShared
    val personal = view.can.connectPersonal && view.authMode != "headers" && view.personal.none { it.isMine }
    return McpModelConnectKinds(shared = shared, addShared = addShared, personal = personal)
}

/** `POST /api/mcp/apps/:appId/accounts` response: either an OAuth sign-in start or an immediate account id. */
@RaftCoreInternalApi sealed interface McpModelCreateAccountResult {
    data class SignInStart(
        val attemptId: String,
        val authorizationUrl: String,
        val accountId: String? = null,
        val connectionId: String? = null,
    ) : McpModelCreateAccountResult

    data class Created(val accountId: String) : McpModelCreateAccountResult
}

@RaftCoreInternalApi enum class McpModelAgentAppStatus(val wire: String) {
    Ready("ready"),
    NeedsSignIn("needs_sign_in"),
    None("none");

    companion object {
        fun fromWire(raw: String?): McpModelAgentAppStatus =
            entries.firstOrNull { it.wire.equals(raw?.trim(), ignoreCase = true) } ?: None
    }
}

@RaftCoreInternalApi enum class McpExclusionSetBy(val wire: String) {
    Admin("admin"),
    Creator("creator");

    companion object {
        fun fromWire(raw: String?): McpExclusionSetBy? =
            entries.firstOrNull { it.wire.equals(raw?.trim(), ignoreCase = true) }
    }
}

/**
 * Why an Agent can't use a personal account it is given to (`slock#18187` `mcpGivenAgentBlock`):
 * null only when `status == "active"`; unknown values never read as usable.
 */
@RaftCoreInternalApi enum class McpModelGivenAgentBlock {
    Admin,
    Creator,
    Other,
}

@RaftCoreInternalApi fun mcpModelGivenAgentBlock(status: String?): McpModelGivenAgentBlock? =
    when (status) {
        "active" -> null
        "disabled_by_admin" -> McpModelGivenAgentBlock.Admin
        "disabled_by_creator" -> McpModelGivenAgentBlock.Creator
        else -> McpModelGivenAgentBlock.Other
    }

@RaftCoreInternalApi sealed interface McpModelAgentUses {
    data class Shared(
        val accountId: String? = null,
        val isDefault: Boolean = true,
        val label: String? = null,
        val legacyPin: Boolean = false,
    ) : McpModelAgentUses {
        /** Mirror of web `mcpModelUsesNamedShared`: named shared account (not default) with a usable id. */
        val isNamedShared: Boolean
            get() = !isDefault && !accountId.isNullOrBlank()
    }

    data class Personal(
        val accountId: String,
        val ownerUserId: String?,
        val ownerDisplayName: String?,
    ) : McpModelAgentUses

    data class None(
        val reason: String,
        val setBy: McpExclusionSetBy? = null,
    ) : McpModelAgentUses

    data object NoSignIn : McpModelAgentUses

    data class Unknown(val rawKind: String) : McpModelAgentUses
}

@RaftCoreInternalApi data class McpModelAgentAppRef(
    val id: String,
    val name: String,
    val logoUrl: String? = null,
)

/** One row returned by `GET /api/mcp/agents/:agentId/apps` while `mcp_account_model` is on. */
@RaftCoreInternalApi data class McpModelAgentApp(
    val appId: String,
    val app: McpModelAgentAppRef,
    val uses: McpModelAgentUses,
    val status: McpModelAgentAppStatus,
    val excluded: Boolean? = null,
    val setBy: McpExclusionSetBy? = null,
    val creatorOff: Boolean = false,
    val adminExcluded: Boolean = false,
    val canExclude: Boolean = false,
    val canUnexclude: Boolean = false,
) {
    val isExcluded: Boolean
        get() = excluded ?: (uses is McpModelAgentUses.None && uses.reason == "excluded")

    val effectiveSetBy: McpExclusionSetBy?
        get() =
            when {
                creatorOff -> McpExclusionSetBy.Creator
                adminExcluded -> McpExclusionSetBy.Admin
                else -> setBy ?: (uses as? McpModelAgentUses.None)?.setBy
            }

    /** Query param (`?mcp_account=`) highlighting this account row on the App's Accounts page. */
    val accountParam: String?
        get() =
            when (uses) {
                is McpModelAgentUses.Shared ->
                    if (uses.isNamedShared) uses.accountId?.trim() else "shared"
                is McpModelAgentUses.Personal -> uses.accountId.trim().takeIf { it.isNotEmpty() }
                else -> null
            }
}

@RaftCoreInternalApi fun ScreenError.isMcpAccountModelOff(): Boolean =
    code == "http_404" && serverCode.equals(MCP_ACCOUNT_MODEL_OFF_CODE, ignoreCase = true)

@RaftCoreInternalApi fun ScreenError.isMcpLegacyWriteRetired(): Boolean =
    code == "http_409" && serverCode.equals(MCP_LEGACY_WRITE_RETIRED_CODE, ignoreCase = true)

@RaftCoreInternalApi fun ScreenError.isMcpAccountExists(): Boolean =
    code == "http_409" && serverCode.equals(MCP_ACCOUNT_EXISTS_CODE, ignoreCase = true)

/**
 * Shared-account connect race (409 on a shared connect, excluding unrelated 409 codes;
 * mirrors web `isMcpSharedAccountConflict`). Call only for a shared connect.
 */
@RaftCoreInternalApi fun ScreenError.isMcpSharedAccountConflict(): Boolean =
    code == "http_409" &&
        !serverCode.equals(MCP_LEGACY_WRITE_RETIRED_CODE, ignoreCase = true) &&
        !serverCode.equals(MCP_APP_COMPLETION_UNAVAILABLE_CODE, ignoreCase = true)

/**
 * Stale per-Agent exclusion toggle refusal (`slock#18150` `isMcpExclusionStale`): Agent/exclusion
 * gone (404) or exclusion now held by an admin (403); caller re-reads instead of showing an error.
 */
@RaftCoreInternalApi fun ScreenError.isMcpExclusionStale(): Boolean =
    (code == "http_404" &&
        (serverCode.equals(MCP_AGENT_NOT_FOUND_CODE, ignoreCase = true) ||
            serverCode.equals(MCP_EXCLUSION_NOT_FOUND_CODE, ignoreCase = true))) ||
        (code == "http_403" && serverCode.equals(MCP_EXCLUSION_FORBIDDEN_CODE, ignoreCase = true))

/**
 * Result wrapper for `/mcp/account-requests/:messageId` calls branching on HTTP status (never on
 * error codes): 410 expired, 404 not this viewer's, 409 conflict (re-read `GET`), 401 auth required.
 */
@RaftCoreInternalApi sealed interface McpAccountRequestCallResult<out T> {
    data class Success<T>(val value: T) : McpAccountRequestCallResult<T>

    data object Expired : McpAccountRequestCallResult<Nothing>

    data object NotAddressee : McpAccountRequestCallResult<Nothing>

    data class Conflict(val serverCode: String?, val error: ScreenError) : McpAccountRequestCallResult<Nothing>

    data class Error(val error: ScreenError) : McpAccountRequestCallResult<Nothing>

    data class NoPermission(val blocker: PermissionBlocker) : McpAccountRequestCallResult<Nothing>
}

@RaftCoreInternalApi const val MCP_ACCOUNT_REQUEST_APP_DISABLED_CODE: String = "MCP_ACCOUNT_REQUEST_APP_DISABLED"

/** Body of `POST /api/mcp/account-requests/:messageId/use`. */
@RaftCoreInternalApi fun buildMcpAccountRequestUseBody(
    connectionId: String? = null,
    confirmed: Boolean = false,
): String =
    buildJsonObject {
        val cleanConnectionId = connectionId?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanConnectionId != null) {
            put("connectionId", cleanConnectionId)
        } else if (confirmed) {
            put("confirmed", true)
        }
    }.toString()

/** Body of `POST /api/mcp/account-requests/:messageId/decline`. */
@RaftCoreInternalApi fun buildMcpAccountRequestDeclineBody(
    stopAsking: Boolean = false,
): String =
    buildJsonObject {
        if (stopAsking) {
            put("stopAsking", true)
        }
    }.toString()

/**
 * One radio choice in the Connect card account picker (mirror of web `mcpCardAccountChoices.ts`,
 * `#16087` + `#16241`).
 */
@RaftCoreInternalApi sealed interface McpCardAccountChoice {
    val key: String
    val kind: McpAccountKind

    data class Existing(
        override val key: String,
        override val kind: McpAccountKind,
        val option: McpAccountOption,
        val allAgents: Boolean = false,
    ) : McpCardAccountChoice

    data class New(
        override val key: String,
        override val kind: McpAccountKind,
    ) : McpCardAccountChoice
}

/**
 * Derives the ordered list of account choices for the Connect card from [view]:
 * 1. Viewer's own ready personal accounts (`status == Ready`, `#16241` — non-ready personal
 *    accounts are never listed on the card because granting them would fail or require reconnect).
 * 2. Team/shared accounts when visible to a server manager (including non-ready defaults shown
 *    disabled with their status text).
 * 3. New sign-in options for OAuth Apps (`new:personal` when `canConnectPersonal`, `new:shared`
 *    when `canConnectShared`). API-key (`headers`) and `none` Apps never offer new sign-in here.
 */
@RaftCoreInternalApi fun mcpCardAccountChoices(view: McpConnectionAuthorizationView): List<McpCardAccountChoice> {
    val options = view.options ?: return emptyList()
    val choices = mutableListOf<McpCardAccountChoice>()
    for (option in options.personal.connections) {
        if (option.status != McpConnectionStatus.Ready) continue
        choices +=
            McpCardAccountChoice.Existing(
                key = option.connectionId,
                kind = McpAccountKind.Personal,
                option = option,
                allAgents = false,
            )
    }
    val shared = options.shared
    if (shared != null) {
        for (option in shared.connections) {
            choices +=
                McpCardAccountChoice.Existing(
                    key = option.connectionId,
                    kind = McpAccountKind.Shared,
                    option = option.toAccountOption(),
                    allAgents = option.allAgents,
                )
        }
    }
    val oauth = (view.app?.authKind ?: McpConnectionAuthKind.OAuth) == McpConnectionAuthKind.OAuth
    if (oauth && options.personal.canConnectPersonal) {
        choices += McpCardAccountChoice.New(key = "new:personal", kind = McpAccountKind.Personal)
    }
    if (oauth && shared?.canConnectShared == true) {
        choices += McpCardAccountChoice.New(key = "new:shared", kind = McpAccountKind.Shared)
    }
    return choices
}

/** Whether [choice] can be picked and submitted (mirror of web `mcpCardChoiceUsable`). */
@RaftCoreInternalApi fun mcpCardChoiceUsable(choice: McpCardAccountChoice): Boolean =
    when (choice) {
        is McpCardAccountChoice.New -> true
        is McpCardAccountChoice.Existing -> choice.option.status == McpConnectionStatus.Ready
    }

/**
 * The choice preselected when the Connect card opens (mirror of web `initialMcpCardChoice`):
 * viewer's first ready personal account -> else the Agent's current ready account -> else the
 * ready "All agents" team account -> else the first usable choice.
 */
@RaftCoreInternalApi fun initialMcpCardChoice(
    choices: List<McpCardAccountChoice>,
    view: McpConnectionAuthorizationView,
    agentId: String,
): String? {
    val usable = choices.filter(::mcpCardChoiceUsable)
    if (usable.isEmpty()) return null
    usable.firstOrNull { it is McpCardAccountChoice.Existing && it.kind == McpAccountKind.Personal }?.let { return it.key }
    val currentId = view.account?.connectionId
    usable.firstOrNull { choice ->
        choice is McpCardAccountChoice.Existing &&
            ((currentId != null && choice.option.connectionId == currentId) || agentId in choice.option.agentIds)
    }?.let { return it.key }
    usable.firstOrNull { it is McpCardAccountChoice.Existing && it.kind == McpAccountKind.Shared && it.allAgents }?.let { return it.key }
    return usable.first().key
}

/**
 * Validates an MCP OAuth `authorizationUrl` returned by the server (mirror of web `isSafeOAuthUrl`):
 * only `https:` URLs (and loopback `http:` for local dev: `localhost`, `127.0.0.1`, `[::1]`)
 * with a non-empty host and no embedded credentials (`userinfo@`) or control characters are allowed.
 */
@RaftCoreInternalApi fun isSafeMcpAuthorizationUrl(raw: String): Boolean {
    val trimmed = raw.trim()
    if (trimmed.isEmpty() || trimmed.any { it <= ' ' || it == '\u007F' }) return false
    val schemeSep = trimmed.indexOf("://")
    if (schemeSep <= 0) return false
    val scheme = trimmed.substring(0, schemeSep).lowercase()
    if (scheme != "https" && scheme != "http") return false
    val afterScheme = trimmed.substring(schemeSep + 3)
    if (afterScheme.isEmpty()) return false
    val authorityEnd = afterScheme.indexOfAny(charArrayOf('/', '?', '#')).let { if (it < 0) afterScheme.length else it }
    val authority = afterScheme.substring(0, authorityEnd)
    if (authority.isEmpty() || '@' in authority || '\\' in authority) return false
    val host: String
    val portPart: String?
    if (authority.startsWith("[")) {
        val closeBracket = authority.indexOf(']')
        if (closeBracket <= 1) return false
        host = authority.substring(0, closeBracket + 1).lowercase()
        val rest = authority.substring(closeBracket + 1)
        portPart =
            when {
                rest.isEmpty() -> null
                rest.startsWith(":") -> rest.substring(1)
                else -> return false
            }
    } else {
        val colon = authority.indexOf(':')
        if (colon >= 0) {
            host = authority.substring(0, colon).lowercase()
            portPart = authority.substring(colon + 1)
        } else {
            host = authority.lowercase()
            portPart = null
        }
    }
    if (host.isEmpty()) return false
    if (portPart != null) {
        val port = portPart.toIntOrNull() ?: return false
        if (port !in 1..65535) return false
    }
    if (scheme == "http") {
        return host == "localhost" || host == "127.0.0.1" || host == "[::1]"
    }
    return true
}

/** Known MCP App refusal codes mapped to localized copy (mirror of web `mcpAppApi.ts`). */
@RaftCoreInternalApi enum class McpAppErrorCode {
    RateLimited,
    Unreachable,
    CredentialsRejected,
    OAuthBusy,
    OAuthRegistrationRejected,
    OAuthRegistrationUnsupported,
    OAuthDiscoveryFailed,
    OAuthSetupFailed,
    ConnectionRequestInvalid,
    HeaderNamesUnset,
    OAuthUnsafeUrl,
    LegacyWriteRetired,
    Forbidden,
    Generic,
}

@RaftCoreInternalApi const val MCP_OAUTH_UNSAFE_URL_ERROR_CODE: String = "mcp_oauth_unsafe_url"
@RaftCoreInternalApi const val MCP_OAUTH_ERROR_SERVER_FIELD: String = "oauthError"

@RaftCoreInternalApi fun ScreenError.mcpAppErrorCode(): McpAppErrorCode {
    val normalized = (serverCode ?: code).trim().lowercase()
    return when (normalized) {
        "managed_mcp_rate_limited", "mcp_rate_limited", "http_429" -> McpAppErrorCode.RateLimited
        "managed_mcp_unreachable", "managed_mcp_endpoint_blocked", "mcp_server_unreachable" -> McpAppErrorCode.Unreachable
        "managed_mcp_endpoint_auth_rejected", "mcp_credentials_rejected" -> McpAppErrorCode.CredentialsRejected
        "managed_mcp_oauth_busy", "mcp_oauth_in_progress" -> McpAppErrorCode.OAuthBusy
        "managed_mcp_oauth_registration_rejected", "mcp_oauth_dcr_rejected" -> McpAppErrorCode.OAuthRegistrationRejected
        "managed_mcp_oauth_client_registration_unsupported", "mcp_oauth_dcr_unsupported" -> McpAppErrorCode.OAuthRegistrationUnsupported
        "managed_mcp_oauth_discovery_failed", "mcp_oauth_discovery_failed" -> McpAppErrorCode.OAuthDiscoveryFailed
        "managed_mcp_oauth_setup_failed", "mcp_oauth_setup_failed" -> McpAppErrorCode.OAuthSetupFailed
        "managed_mcp_connection_request_invalid", "mcp_connection_request_invalid" -> McpAppErrorCode.ConnectionRequestInvalid
        "managed_mcp_header_names_unset", "mcp_header_names_unset" -> McpAppErrorCode.HeaderNamesUnset
        MCP_OAUTH_UNSAFE_URL_ERROR_CODE -> McpAppErrorCode.OAuthUnsafeUrl
        MCP_LEGACY_WRITE_RETIRED_CODE -> McpAppErrorCode.LegacyWriteRetired
        "managed_mcp_forbidden", "managed_mcp_pin_forbidden", "http_403", "forbidden", "insufficient_role" -> McpAppErrorCode.Forbidden
        else -> McpAppErrorCode.Generic
    }
}

private val MCP_OAUTH_PROVIDER_ERROR_PATTERN: Regex = Regex("^[a-z][a-z0-9_]{0,63}$")

@RaftCoreInternalApi fun ScreenError.mcpOAuthProviderError(): String? =
    serverFields[MCP_OAUTH_ERROR_SERVER_FIELD]
        ?.trim()
        ?.takeIf { it.isNotEmpty() && it != "oauth_error" && MCP_OAUTH_PROVIDER_ERROR_PATTERN.matches(it) }

// ── Wire Request Bodies ──

@OptIn(ExperimentalSerializationApi::class)
@Serializable
private data class McpFollowDefaultAssignmentBody(
    val enabled: Boolean = true,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS) val connectionId: String? = null,
)

@Serializable
private data class McpEnsureEnabledAssignmentBody(
    val enabled: Boolean = true,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
private data class McpOAuthClientBody(
    val clientId: String,
    val tokenEndpointAuthMethod: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val clientSecret: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val scope: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val requestOfflineAccess: Boolean? = null,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
private data class McpOAuthIntentBody(
    @EncodeDefault(EncodeDefault.Mode.NEVER) val agentIds: List<String>? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val actionCardMessageId: String? = null,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
private data class McpOAuthStartBody(
    val kind: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val name: String? = null,
    val makeDefault: Boolean = false,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val connectionId: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val oauthClient: McpOAuthClientBody? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val intent: McpOAuthIntentBody? = null,
)

/** Body of `PUT /api/mcp/agents/:agentId/assignments/:appId` to follow the team default account. */
@RaftCoreInternalApi fun buildMcpFollowDefaultBody(): String =
    managedMcpConnectJson.encodeToString(McpFollowDefaultAssignmentBody())

/** Body of `PUT /api/mcp/agents/:agentId/assignments/:appId` to enable the App for an Agent. */
@RaftCoreInternalApi fun buildMcpEnsureEnabledBody(): String =
    managedMcpConnectJson.encodeToString(McpEnsureEnabledAssignmentBody())

/**
 * Body of `PUT /api/mcp/agents/:agentId/assignments/:appId` with exact optional field presence:
 * - [includeConnectionId] == true emits `"connectionId": null` (follow server default) or string (pin).
 * - [includeConnectionId] == false omits `"connectionId"` so the existing binding is preserved.
 * - [enabled] != null emits `"enabled": true/false`; null omits `"enabled"` so tool/grant state stays untouched.
 */
@RaftCoreInternalApi fun buildMcpAgentAssignmentBody(
    includeConnectionId: Boolean = false,
    connectionId: String? = null,
    enabled: Boolean? = null,
): String =
    buildJsonObject {
        if (includeConnectionId) {
            val trimmed = connectionId?.trim()?.takeIf { it.isNotEmpty() }
            put("connectionId", if (trimmed == null) JsonNull else JsonPrimitive(trimmed))
        }
        if (enabled != null) {
            put("enabled", enabled)
        }
    }.toString()

/** Body of `POST /api/mcp/apps/:appId/connections/oauth/start`. */
@RaftCoreInternalApi fun buildMcpOAuthStartBody(request: McpOAuthStartRequest): String =
    managedMcpConnectJson.encodeToString(
        McpOAuthStartBody(
            kind = request.kind.wire,
            name = request.name?.trim()?.takeIf { it.isNotEmpty() },
            makeDefault = request.makeDefault,
            connectionId = request.connectionId?.trim()?.takeIf { it.isNotEmpty() },
            oauthClient =
                request.oauthClient?.let { client ->
                    McpOAuthClientBody(
                        clientId = client.clientId,
                        tokenEndpointAuthMethod = client.tokenEndpointAuthMethod.wire,
                        clientSecret = client.clientSecret?.takeIf { it.isNotEmpty() },
                        scope = client.scope?.trim()?.takeIf { it.isNotEmpty() },
                        requestOfflineAccess = client.requestOfflineAccess,
                    )
                },
            intent =
                request.intent?.let { intent ->
                    val agents = intent.agentIds.map(String::trim).filter(String::isNotEmpty)
                    val cardId = intent.actionCardMessageId?.trim()?.takeIf { it.isNotEmpty() }
                    if (agents.isEmpty() && cardId == null) {
                        null
                    } else {
                        McpOAuthIntentBody(
                            agentIds = agents.takeIf { it.isNotEmpty() },
                            actionCardMessageId = cardId,
                        )
                    }
                },
        )
    )

// ── Transport & API Client ──

@RaftCoreInternalApi interface RaftManagedMcpConnectApi {
    suspend fun getAgentMcpApps(
        agentId: String,
        serverIdOverride: ServerId? = null,
    ): HomeNetworkResponse = HomeNetworkResponse(code = 501, bodyText = null)

    suspend fun getConnectionAuthorization(
        appId: String,
        agentId: String,
        serverIdOverride: ServerId? = null,
    ): HomeNetworkResponse

    suspend fun addConnectionAgent(
        connectionId: String,
        agentId: String,
        serverIdOverride: ServerId? = null,
    ): HomeNetworkResponse

    suspend fun removeConnectionAgent(
        connectionId: String,
        agentId: String,
        serverIdOverride: ServerId? = null,
    ): HomeNetworkResponse = HomeNetworkResponse(code = 501, bodyText = null)

    suspend fun putAgentAssignment(
        agentId: String,
        appId: String,
        body: String,
        serverIdOverride: ServerId? = null,
    ): HomeNetworkResponse

    suspend fun startConnectionOAuth(
        appId: String,
        body: String,
        serverIdOverride: ServerId? = null,
    ): HomeNetworkResponse

    suspend fun pollOAuthAttempt(
        attemptId: String,
        serverIdOverride: ServerId? = null,
    ): HomeNetworkResponse

    suspend fun getAccountRequest(
        messageId: String,
        serverIdOverride: ServerId? = null,
    ): HomeNetworkResponse = HomeNetworkResponse(code = 501, bodyText = null)

    suspend fun useAccountRequest(
        messageId: String,
        body: String,
        serverIdOverride: ServerId? = null,
    ): HomeNetworkResponse = HomeNetworkResponse(code = 501, bodyText = null)

    suspend fun declineAccountRequest(
        messageId: String,
        body: String,
        serverIdOverride: ServerId? = null,
    ): HomeNetworkResponse = HomeNetworkResponse(code = 501, bodyText = null)

    /** `GET /api/mcp/agents/:agentId/apps` (`mcp_account_model`, `slock#18162`). */
    suspend fun getAgentMcpModelApps(
        agentId: String,
        serverIdOverride: ServerId? = null,
    ): HomeNetworkResponse = HomeNetworkResponse(code = 404, bodyText = """{"code":"$MCP_ACCOUNT_MODEL_OFF_CODE"}""")

    /** `PUT /api/mcp/apps/:appId/exclusions/:agentId` (`mcp_account_model`, `slock#18162`). */
    suspend fun putMcpModelAgentExclusion(
        appId: String,
        agentId: String,
        serverIdOverride: ServerId? = null,
    ): HomeNetworkResponse = HomeNetworkResponse(code = 501, bodyText = null)

    /** `DELETE /api/mcp/apps/:appId/exclusions/:agentId` (`mcp_account_model`, `slock#18162`). */
    suspend fun deleteMcpModelAgentExclusion(
        appId: String,
        agentId: String,
        serverIdOverride: ServerId? = null,
    ): HomeNetworkResponse = HomeNetworkResponse(code = 501, bodyText = null)

    /** `GET /api/mcp/apps/:appId/accounts` (`mcp_account_model`, `slock#18291`). */
    suspend fun getMcpModelAccounts(
        appId: String,
        serverIdOverride: ServerId? = null,
    ): HomeNetworkResponse = HomeNetworkResponse(code = 404, bodyText = """{"code":"$MCP_ACCOUNT_MODEL_OFF_CODE"}""")

    /** `GET /api/mcp/apps/:appId` (`slock#18291`). */
    suspend fun getMcpAppProfile(
        appId: String,
        serverIdOverride: ServerId? = null,
    ): HomeNetworkResponse = HomeNetworkResponse(code = 501, bodyText = null)

    /** `POST /api/mcp/apps/:appId/accounts` (`mcp_account_model`, `slock#18291`). */
    suspend fun createMcpModelAccount(
        appId: String,
        body: String,
        serverIdOverride: ServerId? = null,
    ): HomeNetworkResponse = HomeNetworkResponse(code = 501, bodyText = null)

    /** `PUT /api/mcp/accounts/:accountId/agents` (`mcp_account_model`, `slock#18291`). */
    suspend fun putMcpModelAccountAgents(
        accountId: String,
        body: String,
        serverIdOverride: ServerId? = null,
    ): HomeNetworkResponse = HomeNetworkResponse(code = 501, bodyText = null)
}

@RaftCoreInternalApi class RaftManagedMcpConnectNetworkApi(
    private val networkClient: RaftNetworkClient,
) : RaftManagedMcpConnectApi {
    override suspend fun getAgentMcpApps(
        agentId: String,
        serverIdOverride: ServerId?,
    ): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Visible,
            path = "mcp/agents/${encodeMcpPathSegment(agentId)}",
            serverIdOverride = serverIdOverride,
        )

    override suspend fun getConnectionAuthorization(
        appId: String,
        agentId: String,
        serverIdOverride: ServerId?,
    ): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Visible,
            path = "mcp/servers/${encodeMcpPathSegment(appId)}/connection-authorization",
            query = listOf("agentId" to agentId),
            serverIdOverride = serverIdOverride,
        )

    override suspend fun addConnectionAgent(
        connectionId: String,
        agentId: String,
        serverIdOverride: ServerId?,
    ): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "mcp/connections/${encodeMcpPathSegment(connectionId)}/agents/${encodeMcpPathSegment(agentId)}",
            method = "PUT",
            bodyText = "{}",
            serverIdOverride = serverIdOverride,
        )

    override suspend fun removeConnectionAgent(
        connectionId: String,
        agentId: String,
        serverIdOverride: ServerId?,
    ): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "mcp/connections/${encodeMcpPathSegment(connectionId)}/agents/${encodeMcpPathSegment(agentId)}",
            method = "DELETE",
            serverIdOverride = serverIdOverride,
        )

    override suspend fun putAgentAssignment(
        agentId: String,
        appId: String,
        body: String,
        serverIdOverride: ServerId?,
    ): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "mcp/agents/${encodeMcpPathSegment(agentId)}/assignments/${encodeMcpPathSegment(appId)}",
            method = "PUT",
            bodyText = body,
            serverIdOverride = serverIdOverride,
        )

    override suspend fun startConnectionOAuth(
        appId: String,
        body: String,
        serverIdOverride: ServerId?,
    ): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "mcp/apps/${encodeMcpPathSegment(appId)}/connections/oauth/start",
            method = "POST",
            bodyText = body,
            serverIdOverride = serverIdOverride,
        )

    override suspend fun pollOAuthAttempt(
        attemptId: String,
        serverIdOverride: ServerId?,
    ): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Visible,
            path = "mcp/oauth/attempts/${encodeMcpPathSegment(attemptId)}",
            serverIdOverride = serverIdOverride,
        )

    override suspend fun getAccountRequest(
        messageId: String,
        serverIdOverride: ServerId?,
    ): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Visible,
            path = "mcp/account-requests/${encodeMcpPathSegment(messageId)}",
            serverIdOverride = serverIdOverride,
        )

    override suspend fun useAccountRequest(
        messageId: String,
        body: String,
        serverIdOverride: ServerId?,
    ): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "mcp/account-requests/${encodeMcpPathSegment(messageId)}/use",
            method = "POST",
            bodyText = body,
            serverIdOverride = serverIdOverride,
        )

    override suspend fun declineAccountRequest(
        messageId: String,
        body: String,
        serverIdOverride: ServerId?,
    ): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "mcp/account-requests/${encodeMcpPathSegment(messageId)}/decline",
            method = "POST",
            bodyText = body,
            serverIdOverride = serverIdOverride,
        )

    override suspend fun getAgentMcpModelApps(
        agentId: String,
        serverIdOverride: ServerId?,
    ): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Visible,
            path = "mcp/agents/${encodeMcpPathSegment(agentId)}/apps",
            serverIdOverride = serverIdOverride,
        )

    override suspend fun putMcpModelAgentExclusion(
        appId: String,
        agentId: String,
        serverIdOverride: ServerId?,
    ): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "mcp/apps/${encodeMcpPathSegment(appId)}/exclusions/${encodeMcpPathSegment(agentId)}",
            method = "PUT",
            bodyText = "{}",
            serverIdOverride = serverIdOverride,
        )

    override suspend fun deleteMcpModelAgentExclusion(
        appId: String,
        agentId: String,
        serverIdOverride: ServerId?,
    ): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "mcp/apps/${encodeMcpPathSegment(appId)}/exclusions/${encodeMcpPathSegment(agentId)}",
            method = "DELETE",
            serverIdOverride = serverIdOverride,
        )

    override suspend fun getMcpModelAccounts(
        appId: String,
        serverIdOverride: ServerId?,
    ): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "mcp/apps/${encodeMcpPathSegment(appId)}/accounts",
            serverIdOverride = serverIdOverride,
        )

    override suspend fun getMcpAppProfile(
        appId: String,
        serverIdOverride: ServerId?,
    ): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "mcp/apps/${encodeMcpPathSegment(appId)}",
            serverIdOverride = serverIdOverride,
        )

    override suspend fun createMcpModelAccount(
        appId: String,
        body: String,
        serverIdOverride: ServerId?,
    ): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "mcp/apps/${encodeMcpPathSegment(appId)}/accounts",
            method = "POST",
            bodyText = body,
            serverIdOverride = serverIdOverride,
        )

    override suspend fun putMcpModelAccountAgents(
        accountId: String,
        body: String,
        serverIdOverride: ServerId?,
    ): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "mcp/accounts/${encodeMcpPathSegment(accountId)}/agents",
            method = "PUT",
            bodyText = body,
            serverIdOverride = serverIdOverride,
        )
}

@RaftCoreInternalApi class RaftManagedMcpConnectApiClient(
    private val transport: RaftManagedMcpConnectApi,
) {
    suspend fun getAgentMcpApps(
        agentId: String,
        serverIdOverride: ServerId? = null,
    ): DataResult<List<McpAgentAppView>> {
        val response = transport.getAgentMcpApps(agentId, serverIdOverride)
        if (!response.isSuccessful) return response.toMcpFailure("mcp_agent_apps_failed")
        val body =
            response.bodyText?.takeIf { it.isNotBlank() }
                ?: return DataResult.Error(ScreenError(code = "mcp_agent_apps_contract_mismatch", retryable = false, traceId = response.traceId))
        val wire =
            try {
                managedMcpConnectJson.decodeFromString(McpAgentCatalogResponseDto.serializer(), body)
            } catch (_: SerializationException) {
                return DataResult.Error(ScreenError(code = "mcp_agent_apps_contract_mismatch", retryable = false, traceId = response.traceId))
            }
        return DataResult.Content(wire.servers.mapNotNull { it.toDomain() })
    }

    suspend fun getConnectionAuthorization(
        appId: String,
        agentId: String,
        serverIdOverride: ServerId? = null,
    ): DataResult<McpConnectionAuthorizationView> {
        val response = transport.getConnectionAuthorization(appId, agentId, serverIdOverride)
        if (!response.isSuccessful) return response.toMcpFailure("mcp_connection_authorization_failed")
        val body =
            response.bodyText?.takeIf { it.isNotBlank() }
                ?: return DataResult.Error(ScreenError(code = "mcp_connection_authorization_contract_mismatch", retryable = false, traceId = response.traceId))
        val wire =
            try {
                managedMcpConnectJson.decodeFromString(McpConnectionAuthorizationViewDto.serializer(), body)
            } catch (_: SerializationException) {
                return DataResult.Error(ScreenError(code = "mcp_connection_authorization_contract_mismatch", retryable = false, traceId = response.traceId))
            }
        val mapped =
            wire.toDomain()
                ?: return DataResult.Error(ScreenError(code = "mcp_connection_authorization_contract_mismatch", retryable = false, traceId = response.traceId))
        return DataResult.Content(mapped)
    }

    suspend fun addConnectionAgent(
        connectionId: String,
        agentId: String,
        serverIdOverride: ServerId? = null,
    ): DataResult<Unit> {
        val response = transport.addConnectionAgent(connectionId, agentId, serverIdOverride)
        return if (response.isSuccessful) DataResult.Content(Unit) else response.toMcpFailure("mcp_add_connection_agent_failed")
    }

    /**
     * Atomic `DELETE /api/mcp/connections/:connectionId/agents/:agentId` (botiverse/slock `#16240`).
     * When [ignoreNotFound] is true, a `404` counts as already taken back (connection or grant gone).
     */
    suspend fun removeConnectionAgent(
        connectionId: String,
        agentId: String,
        ignoreNotFound: Boolean = false,
        serverIdOverride: ServerId? = null,
    ): DataResult<Unit> {
        val response = transport.removeConnectionAgent(connectionId, agentId, serverIdOverride)
        if (response.isSuccessful || (ignoreNotFound && response.code == 404)) {
            return DataResult.Content(Unit)
        }
        return response.toMcpFailure("mcp_remove_connection_agent_failed")
    }

    suspend fun updateAgentAssignment(
        appId: String,
        agentId: String,
        includeConnectionId: Boolean = false,
        connectionId: String? = null,
        enabled: Boolean? = null,
        serverIdOverride: ServerId? = null,
    ): DataResult<Unit> {
        val body =
            buildMcpAgentAssignmentBody(
                includeConnectionId = includeConnectionId,
                connectionId = connectionId,
                enabled = enabled,
            )
        val response = transport.putAgentAssignment(agentId, appId, body, serverIdOverride)
        return if (response.isSuccessful) DataResult.Content(Unit) else response.toMcpFailure("mcp_update_agent_assignment_failed")
    }

    suspend fun followDefaultAccount(
        appId: String,
        agentId: String,
        serverIdOverride: ServerId? = null,
    ): DataResult<Unit> {
        val response = transport.putAgentAssignment(agentId, appId, buildMcpFollowDefaultBody(), serverIdOverride)
        return if (response.isSuccessful) DataResult.Content(Unit) else response.toMcpFailure("mcp_follow_default_failed")
    }

    suspend fun ensureAppEnabled(
        appId: String,
        agentId: String,
        serverIdOverride: ServerId? = null,
    ): DataResult<Unit> {
        val response = transport.putAgentAssignment(agentId, appId, buildMcpEnsureEnabledBody(), serverIdOverride)
        return if (response.isSuccessful) DataResult.Content(Unit) else response.toMcpFailure("mcp_ensure_app_enabled_failed")
    }

    suspend fun startConnectionOAuth(
        appId: String,
        request: McpOAuthStartRequest,
        serverIdOverride: ServerId? = null,
    ): DataResult<McpOAuthStartResult> {
        val response = transport.startConnectionOAuth(appId, buildMcpOAuthStartBody(request), serverIdOverride)
        if (!response.isSuccessful) return response.toMcpFailure("mcp_oauth_start_failed")
        val body =
            response.bodyText?.takeIf { it.isNotBlank() }
                ?: return DataResult.Error(ScreenError(code = "mcp_oauth_start_contract_mismatch", retryable = false, traceId = response.traceId))
        val wire =
            try {
                managedMcpConnectJson.decodeFromString(McpOAuthStartResponseDto.serializer(), body)
            } catch (_: SerializationException) {
                return DataResult.Error(ScreenError(code = "mcp_oauth_start_contract_mismatch", retryable = false, traceId = response.traceId))
            }
        val url = wire.authorizationUrl?.trim()?.takeIf { it.isNotEmpty() }
        val attemptId = wire.attemptId?.trim()?.takeIf { it.isNotEmpty() }
        val connectionId = wire.connectionId?.trim()?.takeIf { it.isNotEmpty() }
        if (url == null || attemptId == null || connectionId == null) {
            return DataResult.Error(ScreenError(code = "mcp_oauth_start_contract_mismatch", retryable = false, traceId = response.traceId))
        }
        if (!isSafeMcpAuthorizationUrl(url)) {
            return DataResult.Error(
                ScreenError(
                    code = MCP_OAUTH_UNSAFE_URL_ERROR_CODE,
                    retryable = false,
                    serverCode = MCP_OAUTH_UNSAFE_URL_ERROR_CODE,
                    traceId = response.traceId,
                )
            )
        }
        return DataResult.Content(
            McpOAuthStartResult(
                authorizationUrl = url,
                attemptId = attemptId,
                connectionId = connectionId,
            )
        )
    }

    suspend fun pollOAuthAttempt(
        attemptId: String,
        serverIdOverride: ServerId? = null,
    ): DataResult<McpOAuthAttemptResult> {
        val response = transport.pollOAuthAttempt(attemptId, serverIdOverride)
        if (!response.isSuccessful) return response.toMcpFailure("mcp_oauth_attempt_failed")
        val body =
            response.bodyText?.takeIf { it.isNotBlank() }
                ?: return DataResult.Error(ScreenError(code = "mcp_oauth_attempt_contract_mismatch", retryable = false, traceId = response.traceId))
        val wire =
            try {
                managedMcpConnectJson.decodeFromString(McpOAuthAttemptResponseDto.serializer(), body)
            } catch (_: SerializationException) {
                return DataResult.Error(ScreenError(code = "mcp_oauth_attempt_contract_mismatch", retryable = false, traceId = response.traceId))
            }
        val id = wire.attemptId?.trim()?.takeIf { it.isNotEmpty() } ?: attemptId
        val status =
            McpOAuthAttemptStatus.fromWire(wire.status)
                ?: return DataResult.Error(ScreenError(code = "mcp_oauth_attempt_contract_mismatch", retryable = false, traceId = response.traceId))
        return DataResult.Content(
            McpOAuthAttemptResult(
                attemptId = id,
                status = status,
                connectionId = wire.connectionId?.trim()?.takeIf { it.isNotEmpty() },
                result = parseMcpGiveOutcomeElement(wire.result),
            )
        )
    }

    suspend fun getAccountRequest(
        messageId: String,
        serverIdOverride: ServerId? = null,
    ): McpAccountRequestCallResult<McpAccountRequestView> {
        val response = transport.getAccountRequest(messageId, serverIdOverride)
        if (!response.isSuccessful) return response.toMcpAccountRequestFailure("mcp_account_request_get_failed")
        val body =
            response.bodyText?.takeIf { it.isNotBlank() }
                ?: return McpAccountRequestCallResult.Error(
                    ScreenError(code = "mcp_account_request_get_contract_mismatch", retryable = false, traceId = response.traceId)
                )
        val parsed = parseMcpAccountRequestView(body)
            ?: return McpAccountRequestCallResult.Error(
                ScreenError(code = "mcp_account_request_get_contract_mismatch", retryable = false, traceId = response.traceId)
            )
        return McpAccountRequestCallResult.Success(parsed)
    }

    suspend fun useAccountRequest(
        messageId: String,
        connectionId: String? = null,
        confirmed: Boolean = false,
        serverIdOverride: ServerId? = null,
    ): McpAccountRequestCallResult<McpAccountRequestUseOutcome> {
        val bodyText = buildMcpAccountRequestUseBody(connectionId = connectionId, confirmed = confirmed)
        val response = transport.useAccountRequest(messageId, bodyText, serverIdOverride)
        if (!response.isSuccessful) return response.toMcpAccountRequestFailure("mcp_account_request_use_failed")
        val body =
            response.bodyText?.takeIf { it.isNotBlank() }
                ?: return McpAccountRequestCallResult.Error(
                    ScreenError(code = "mcp_account_request_use_contract_mismatch", retryable = false, traceId = response.traceId)
                )
        val parsed = parseMcpAccountRequestUseOutcome(body)
            ?: return McpAccountRequestCallResult.Error(
                ScreenError(code = "mcp_account_request_use_contract_mismatch", retryable = false, traceId = response.traceId)
            )
        return McpAccountRequestCallResult.Success(parsed)
    }

    suspend fun declineAccountRequest(
        messageId: String,
        stopAsking: Boolean = false,
        serverIdOverride: ServerId? = null,
    ): McpAccountRequestCallResult<Unit> {
        val bodyText = buildMcpAccountRequestDeclineBody(stopAsking = stopAsking)
        val response = transport.declineAccountRequest(messageId, bodyText, serverIdOverride)
        if (!response.isSuccessful) return response.toMcpAccountRequestFailure("mcp_account_request_decline_failed")
        return McpAccountRequestCallResult.Success(Unit)
    }

    /** `GET /api/mcp/agents/:agentId/apps` (`mcp_account_model`, `slock#18162`). */
    suspend fun getAgentMcpModelApps(
        agentId: String,
        serverIdOverride: ServerId? = null,
    ): DataResult<List<McpModelAgentApp>> {
        val response = transport.getAgentMcpModelApps(agentId, serverIdOverride)
        if (!response.isSuccessful) return response.toMcpFailure("mcp_model_agent_apps_failed")
        val body =
            response.bodyText?.takeIf { it.isNotBlank() }
                ?: return DataResult.Error(ScreenError(code = "mcp_model_agent_apps_contract_mismatch", retryable = false, traceId = response.traceId))
        val parsed =
            parseMcpModelAgentApps(body)
                ?: return DataResult.Error(ScreenError(code = "mcp_model_agent_apps_contract_mismatch", retryable = false, traceId = response.traceId))
        return DataResult.Content(parsed)
    }

    /** `PUT /api/mcp/apps/:appId/exclusions/:agentId` (`mcp_account_model`, `slock#18162`). */
    suspend fun excludeAgentFromMcpApp(
        appId: String,
        agentId: String,
        serverIdOverride: ServerId? = null,
    ): DataResult<Unit> {
        val response = transport.putMcpModelAgentExclusion(appId, agentId, serverIdOverride)
        return if (response.isSuccessful) DataResult.Content(Unit) else response.toMcpFailure("mcp_model_exclude_agent_failed")
    }

    /** `DELETE /api/mcp/apps/:appId/exclusions/:agentId` (`mcp_account_model`, `slock#18162`). */
    suspend fun unexcludeAgentFromMcpApp(
        appId: String,
        agentId: String,
        serverIdOverride: ServerId? = null,
    ): DataResult<Unit> {
        val response = transport.deleteMcpModelAgentExclusion(appId, agentId, serverIdOverride)
        return if (response.isSuccessful) DataResult.Content(Unit) else response.toMcpFailure("mcp_model_unexclude_agent_failed")
    }

    /** `GET /api/mcp/apps/:appId/accounts` (`mcp_account_model`, `slock#18291`). */
    suspend fun getMcpModelAccounts(
        appId: String,
        serverIdOverride: ServerId? = null,
    ): DataResult<McpModelAccountsView> {
        val response = transport.getMcpModelAccounts(appId, serverIdOverride)
        if (!response.isSuccessful) return response.toMcpFailure("mcp_model_accounts_failed")
        val body =
            response.bodyText?.takeIf { it.isNotBlank() }
                ?: return DataResult.Error(ScreenError(code = "mcp_model_accounts_contract_mismatch", retryable = false, traceId = response.traceId))
        val parsed =
            parseMcpModelAccountsView(body)
                ?: return DataResult.Error(ScreenError(code = "mcp_model_accounts_contract_mismatch", retryable = false, traceId = response.traceId))
        return DataResult.Content(parsed)
    }

    /** `GET /api/mcp/apps/:appId` (`slock#18291`). */
    suspend fun getMcpAppProfile(
        appId: String,
        serverIdOverride: ServerId? = null,
    ): DataResult<McpModelAppProfile> {
        val response = transport.getMcpAppProfile(appId, serverIdOverride)
        if (!response.isSuccessful) return response.toMcpFailure("mcp_app_profile_failed")
        val body =
            response.bodyText?.takeIf { it.isNotBlank() }
                ?: return DataResult.Error(ScreenError(code = "mcp_app_profile_contract_mismatch", retryable = false, traceId = response.traceId))
        val parsed =
            parseMcpModelAppProfile(body, fallbackAppId = appId)
                ?: return DataResult.Error(ScreenError(code = "mcp_app_profile_contract_mismatch", retryable = false, traceId = response.traceId))
        return DataResult.Content(parsed)
    }

    /** `POST /api/mcp/apps/:appId/accounts` (`mcp_account_model`, `slock#18291`). */
    suspend fun createMcpModelAccount(
        appId: String,
        kind: McpAccountKind,
        agentIds: List<String>? = null,
        add: Boolean = false,
        serverIdOverride: ServerId? = null,
    ): DataResult<McpModelCreateAccountResult> {
        val bodyText = buildMcpModelCreateAccountBody(kind = kind, agentIds = agentIds, add = add)
        val response = transport.createMcpModelAccount(appId, bodyText, serverIdOverride)
        if (!response.isSuccessful) return response.toMcpFailure("mcp_model_create_account_failed")
        val body =
            response.bodyText?.takeIf { it.isNotBlank() }
                ?: return DataResult.Error(ScreenError(code = "mcp_model_create_account_contract_mismatch", retryable = false, traceId = response.traceId))
        val parsed =
            parseMcpModelCreateAccountResult(body)
                ?: return DataResult.Error(ScreenError(code = "mcp_model_create_account_contract_mismatch", retryable = false, traceId = response.traceId))
        if (parsed is McpModelCreateAccountResult.SignInStart && !isSafeMcpAuthorizationUrl(parsed.authorizationUrl)) {
            return DataResult.Error(
                ScreenError(
                    code = MCP_OAUTH_UNSAFE_URL_ERROR_CODE,
                    retryable = false,
                    serverCode = MCP_OAUTH_UNSAFE_URL_ERROR_CODE,
                    traceId = response.traceId,
                )
            )
        }
        return DataResult.Content(parsed)
    }

    /** `PUT /api/mcp/accounts/:accountId/agents` (`mcp_account_model`, `slock#18291`). */
    suspend fun putMcpModelAccountAgents(
        accountId: String,
        agentIds: List<String>,
        serverIdOverride: ServerId? = null,
    ): DataResult<McpGiveOutcome> {
        val bodyText = buildMcpModelAccountAgentsBody(agentIds)
        val response = transport.putMcpModelAccountAgents(accountId, bodyText, serverIdOverride)
        if (!response.isSuccessful) return response.toMcpFailure("mcp_model_put_account_agents_failed")
        val body =
            response.bodyText?.takeIf { it.isNotBlank() }
                ?: return DataResult.Content(McpGiveOutcome())
        val parsed =
            parseMcpGiveOutcome(body)
                ?: return DataResult.Error(ScreenError(code = "mcp_model_put_account_agents_contract_mismatch", retryable = false, traceId = response.traceId))
        return DataResult.Content(parsed)
    }
}

// ── Wire Response DTOs & Error Mapping ──

@Serializable
private data class McpErrorEnvelopeDto(
    val error: String? = null,
    val code: String? = null,
    val errorCode: String? = null,
    val oauthError: String? = null,
)

@Serializable
private data class McpConnectionAuthorizationAppDto(
    val name: String? = null,
    val authKind: String? = null,
)

private const val MCP_ABSENT_OWNER_NAME_SENTINEL: String = "\u0000__absent__"

@Serializable
private data class McpUserRefDto(
    val id: String? = null,
    val userId: String? = null,
    val departed: Boolean = false,
    val displayName: String? = null,
    val signedInAt: String? = null,
)

@Serializable
private data class McpAccountOptionDto(
    val connectionId: String? = null,
    val name: String? = null,
    val label: String? = null,
    val status: String? = null,
    val agentIds: List<String> = emptyList(),
)

@Serializable
private data class McpSharedAccountOptionDto(
    val connectionId: String? = null,
    val name: String? = null,
    val label: String? = null,
    val status: String? = null,
    val agentIds: List<String> = emptyList(),
    val allAgents: Boolean = false,
    val signedInBy: McpUserRefDto? = null,
)

@Serializable
private data class McpPersonalAccountOptionsDto(
    val connections: List<McpAccountOptionDto> = emptyList(),
    val canConnectPersonal: Boolean = false,
)

@Serializable
private data class McpSharedAccountOptionsDto(
    val connections: List<McpSharedAccountOptionDto> = emptyList(),
    val canConnectShared: Boolean = false,
)

@Serializable
private data class McpConnectionAuthorizationOptionsDto(
    val personal: McpPersonalAccountOptionsDto? = null,
    val shared: McpSharedAccountOptionsDto? = null,
)

@Serializable
private data class McpCurrentAccountSummaryDto(
    val kind: String? = null,
    val connectionId: String? = null,
    val name: String? = null,
    val label: String? = null,
    val ownerUserId: String? = null,
    val ownerDisplayName: String? = MCP_ABSENT_OWNER_NAME_SENTINEL,
)

@Serializable
private data class McpConnectionCandidateDto(
    val connectionId: String? = null,
    val name: String? = null,
    val isServerDefault: Boolean = false,
    val status: String? = null,
)

@Serializable
private data class McpConnectionBindingDto(
    val present: Boolean = false,
    val visibleToViewer: Boolean = false,
    val connectionId: String? = null,
)

@Serializable
private data class McpConnectionAuthorizationViewDto(
    val viewerRole: String? = null,
    val app: McpConnectionAuthorizationAppDto? = null,
    val options: McpConnectionAuthorizationOptionsDto? = null,
    val account: McpCurrentAccountSummaryDto? = null,
    val canAuthorizeNew: Boolean = false,
    val canSetServerDefault: Boolean = false,
    val newConnectionPinnable: Boolean = false,
    val candidates: List<McpConnectionCandidateDto> = emptyList(),
    val binding: McpConnectionBindingDto? = null,
)

@Serializable
private data class McpAgentAssignmentSummaryDto(
    val enabled: Boolean = true,
)

@Serializable
private data class McpAgentUsageSummaryDto(
    val lastInvokedAt: String? = null,
)

private val MCP_ABSENT_ACCOUNT_SENTINEL: JsonElement = JsonPrimitive("__raft_absent_account__")

@Serializable
private data class McpAgentConnectionDto(
    val mode: String? = null,
    val status: String? = null,
    val connectionName: String? = null,
    val connectionMissing: Boolean = false,
    val grant: String? = null,
    val account: JsonElement? = MCP_ABSENT_ACCOUNT_SENTINEL,
)

@Serializable
private data class McpAgentToolCatalogItemDto(
    val name: String? = null,
)

@Serializable
private data class McpAgentServerDto(
    val id: String? = null,
    val name: String? = null,
    val description: String? = null,
    val authMode: String? = null,
    val enabled: Boolean = true,
    val toolCatalog: List<McpAgentToolCatalogItemDto> = emptyList(),
    val assignment: McpAgentAssignmentSummaryDto? = null,
    val usage: McpAgentUsageSummaryDto? = null,
    val agentConnection: McpAgentConnectionDto? = null,
    val logoUrl: String? = null,
    val homepageUrl: String? = null,
)

@Serializable
private data class McpAgentCatalogResponseDto(
    val servers: List<McpAgentServerDto> = emptyList(),
)

@Serializable
private data class McpOAuthStartResponseDto(
    val authorizationUrl: String? = null,
    val attemptId: String? = null,
    val connectionId: String? = null,
)

@Serializable
private data class McpOAuthAttemptResponseDto(
    val attemptId: String? = null,
    val status: String? = null,
    val connectionId: String? = null,
    val result: JsonElement? = null,
)

private fun McpConnectionAuthorizationViewDto.toDomain(): McpConnectionAuthorizationView? {
    val role = McpConnectionViewerRole.fromWire(viewerRole) ?: return null
    val mappedApp =
        app?.let { dto ->
            val authKind = McpConnectionAuthKind.fromWire(dto.authKind) ?: return null
            McpConnectionAuthorizationApp(
                name = dto.name.orEmpty(),
                authKind = authKind,
            )
        }
    val mappedOptions =
        options?.let { opts ->
            val personalDto = opts.personal ?: return null
            val personalConnections =
                personalDto.connections.mapNotNull { conn ->
                    val id = conn.connectionId?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                    val status = McpConnectionStatus.fromWire(conn.status) ?: return@mapNotNull null
                    McpAccountOption(
                        connectionId = id,
                        name = conn.name?.takeIf { it.isNotBlank() },
                        label = conn.label?.takeIf { it.isNotBlank() },
                        status = status,
                        agentIds = conn.agentIds.map(String::trim).filter(String::isNotEmpty),
                    )
                }
            val sharedOptions =
                opts.shared?.let { sharedDto ->
                    val sharedConnections =
                        sharedDto.connections.mapNotNull { conn ->
                            val id = conn.connectionId?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                            val status = McpConnectionStatus.fromWire(conn.status) ?: return@mapNotNull null
                            McpSharedAccountOption(
                                connectionId = id,
                                name = conn.name?.takeIf { it.isNotBlank() },
                                label = conn.label?.takeIf { it.isNotBlank() },
                                status = status,
                                agentIds = conn.agentIds.map(String::trim).filter(String::isNotEmpty),
                                allAgents = conn.allAgents,
                                signedInByUserId =
                                    (conn.signedInBy?.userId ?: conn.signedInBy?.id)?.trim()?.takeIf { it.isNotEmpty() },
                                signedInByDisplayName = conn.signedInBy?.displayName?.trim()?.takeIf { it.isNotEmpty() },
                                signedInByDeparted = conn.signedInBy?.departed == true,
                                signedInByPresent = conn.signedInBy != null,
                                signedInByAt = conn.signedInBy?.signedInAt?.trim()?.takeIf { it.isNotEmpty() },
                            )
                        }
                    McpSharedAccountOptions(
                        connections = sharedConnections,
                        canConnectShared = sharedDto.canConnectShared,
                    )
                }
            McpConnectionAuthorizationOptions(
                personal =
                    McpPersonalAccountOptions(
                        connections = personalConnections,
                        canConnectPersonal = personalDto.canConnectPersonal,
                    ),
                shared = sharedOptions,
            )
        }
    val mappedAccount = account?.toDomain()
    val mappedCandidates =
        candidates.mapNotNull { candidate ->
            val id = candidate.connectionId?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val status = McpConnectionStatus.fromWire(candidate.status) ?: return@mapNotNull null
            McpConnectionCandidate(
                connectionId = id,
                name = candidate.name?.takeIf { it.isNotBlank() },
                isServerDefault = candidate.isServerDefault,
                status = status,
            )
        }
    val mappedBinding =
        binding?.let {
            McpConnectionBinding(
                present = it.present,
                visibleToViewer = it.visibleToViewer,
                connectionId = it.connectionId?.trim()?.takeIf { id -> id.isNotEmpty() },
            )
        } ?: McpConnectionBinding()
    return McpConnectionAuthorizationView(
        viewerRole = role,
        app = mappedApp,
        options = mappedOptions,
        account = mappedAccount,
        canAuthorizeNew = canAuthorizeNew,
        canSetServerDefault = canSetServerDefault,
        newConnectionPinnable = newConnectionPinnable,
        candidates = mappedCandidates,
        binding = mappedBinding,
    )
}

private fun McpCurrentAccountSummaryDto.toDomain(): McpCurrentAccountSummary? {
    val mappedKind = McpAccountKind.fromWire(kind) ?: return null
    val explicitNullOwnerName = ownerDisplayName == null
    val resolvedOwnerName =
        ownerDisplayName
            ?.takeIf { it != MCP_ABSENT_OWNER_NAME_SENTINEL }
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    return McpCurrentAccountSummary(
        kind = mappedKind,
        connectionId = connectionId?.trim()?.takeIf { it.isNotEmpty() },
        name = name?.takeIf { it.isNotBlank() },
        label = label?.takeIf { it.isNotBlank() },
        ownerUserId = ownerUserId?.trim()?.takeIf { it.isNotEmpty() },
        ownerDisplayName = resolvedOwnerName,
        ownerDeparted = explicitNullOwnerName,
    )
}

private fun McpAgentServerDto.toDomain(): McpAgentAppView? {
    val cleanId = id?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val cleanName = name?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val mappedAuthKind = McpConnectionAuthKind.fromWire(authMode) ?: McpConnectionAuthKind.OAuth
    val mappedConnection =
        agentConnection?.let { conn ->
            val rawAccount = conn.account
            val accountPresent = rawAccount != MCP_ABSENT_ACCOUNT_SENTINEL
            val decodedAccount =
                if (rawAccount is JsonObject) {
                    runCatching {
                        managedMcpConnectJson.decodeFromJsonElement<McpCurrentAccountSummaryDto>(rawAccount).toDomain()
                    }.getOrNull()
                } else {
                    null
                }
            McpAgentAppConnectionView(
                mode = McpAgentConnectionMode.fromWire(conn.mode) ?: McpAgentConnectionMode.Default,
                status = McpAgentConnectionStatus.fromWire(conn.status) ?: McpAgentConnectionStatus.Ready,
                connectionName = conn.connectionName?.trim()?.takeIf { it.isNotEmpty() },
                connectionMissing = conn.connectionMissing,
                grant = McpAgentGrantKind.fromWire(conn.grant),
                account = decodedAccount,
                accountPresent = accountPresent,
            )
        }
    return McpAgentAppView(
        id = cleanId,
        name = cleanName,
        description = description?.trim()?.takeIf { it.isNotEmpty() },
        authKind = mappedAuthKind,
        logoUrl = logoUrl?.trim()?.takeIf { it.isNotEmpty() },
        homepageUrl = homepageUrl?.trim()?.takeIf { it.isNotEmpty() },
        toolCount = toolCatalog.size,
        lastInvokedAt = usage?.lastInvokedAt?.trim()?.takeIf { it.isNotEmpty() },
        enabled = enabled,
        assignmentEnabled = assignment?.enabled,
        agentConnection = mappedConnection,
    )
}

private fun HomeNetworkResponse.toMcpFailure(fallbackCode: String): DataResult<Nothing> {
    val payload = errorBodyText?.takeIf { it.isNotBlank() } ?: bodyText?.takeIf { it.isNotBlank() }
    val envelope =
        payload?.let { raw ->
            runCatching { managedMcpConnectJson.decodeFromString(McpErrorEnvelopeDto.serializer(), raw) }.getOrNull()
        }
    val serverMessage = envelope?.error?.takeIf { it.isNotBlank() }
    val resolvedTraceId = traceId ?: RaftFailedRequestTraceIds.recent()
    if (code == 401) {
        return DataResult.NoPermission(
            PermissionBlocker(
                code = "auth_required",
                requiredCapability = "auth_session",
                serverMessage = serverMessage,
                traceId = resolvedTraceId,
            )
        )
    }
    val refusalCode =
        looseRefusalCode(code = envelope?.code, errorCode = envelope?.errorCode, error = envelope?.error)
            ?: when (code) {
                403 -> "http_403"
                429 -> "http_429"
                else -> null
            }
    val serverFields =
        buildMap {
            envelope?.oauthError?.trim()?.takeIf { it.isNotEmpty() }?.let { put(MCP_OAUTH_ERROR_SERVER_FIELD, it) }
        }
    return DataResult.Error(
        ScreenError(
            code = if (code > 0) "http_$code" else fallbackCode,
            retryable = code == 0 || code >= 500 || code == 429,
            serverMessage = serverMessage,
            serverCode = refusalCode,
            serverFields = serverFields,
            traceId = resolvedTraceId,
        )
    )
}

private fun HomeNetworkResponse.toMcpAccountRequestFailure(fallbackCode: String): McpAccountRequestCallResult<Nothing> {
    if (code == 410) return McpAccountRequestCallResult.Expired
    if (code == 404) return McpAccountRequestCallResult.NotAddressee
    return when (val mapped = toMcpFailure(fallbackCode)) {
        is DataResult.NoPermission -> McpAccountRequestCallResult.NoPermission(mapped.blocker)
        is DataResult.Error ->
            if (code == 409) {
                McpAccountRequestCallResult.Conflict(serverCode = mapped.error.serverCode, error = mapped.error)
            } else {
                McpAccountRequestCallResult.Error(mapped.error)
            }
        else -> McpAccountRequestCallResult.Error(ScreenError(code = fallbackCode, retryable = false, traceId = traceId))
    }
}

private fun JsonObject.strictStringOrNull(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.strictBooleanOrNull(key: String): Boolean? =
    (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull

private fun JsonObject.strictIntOrNull(key: String): Int? =
    (this[key] as? JsonPrimitive)
        ?.takeIf { !it.isString }
        ?.content
        ?.toDoubleOrNull()
        ?.takeIf { it.isFinite() && it % 1.0 == 0.0 && it >= Int.MIN_VALUE && it <= Int.MAX_VALUE }
        ?.toInt()

private fun parseMcpAccountRequestAccount(element: JsonElement?): McpAccountRequestAccount? {
    val obj = element as? JsonObject ?: return null
    val connectionId = obj.strictStringOrNull("connectionId") ?: return null
    return McpAccountRequestAccount(
        connectionId = connectionId,
        name = obj.strictStringOrNull("name"),
        label = obj.strictStringOrNull("label"),
    )
}

private fun parseMcpAccountRequestSubject(obj: JsonObject): McpAccountRequestSubject? {
    val appObj = obj["app"] as? JsonObject ?: return null
    val appId = appObj.strictStringOrNull("id") ?: return null
    val appName = appObj.strictStringOrNull("name") ?: return null
    val agentObj = obj["agent"] as? JsonObject ?: return null
    val agentId = agentObj.strictStringOrNull("id") ?: return null
    val agentName = agentObj.strictStringOrNull("name") ?: return null
    val agentIsYours = obj.strictBooleanOrNull("agentIsYours") ?: return null
    val ownerObj = obj["agentOwner"] as? JsonObject
    val owner =
        if (ownerObj != null) {
            val ownerUserId = ownerObj.strictStringOrNull("userId")
            val rawDisplayName = ownerObj["displayName"]
            val validDisplayName =
                rawDisplayName == null ||
                    rawDisplayName is JsonNull ||
                    (rawDisplayName is JsonPrimitive && rawDisplayName.isString)
            if (ownerUserId != null && validDisplayName) {
                McpAccountRequestAgentOwner(
                    userId = ownerUserId,
                    displayName = ownerObj.strictStringOrNull("displayName"),
                )
            } else {
                null
            }
        } else {
            null
        }
    return McpAccountRequestSubject(
        app = McpAccountRequestAppRef(id = appId, name = appName),
        agent = McpAccountRequestAgentRef(id = agentId, name = agentName),
        agentIsYours = agentIsYours,
        agentOwner = owner,
    )
}

@RaftCoreInternalApi fun parseMcpAccountRequestView(raw: String): McpAccountRequestView? {
    val obj = runCatching { managedMcpConnectJson.parseToJsonElement(raw) }.getOrNull() as? JsonObject ?: return null
    val subject = parseMcpAccountRequestSubject(obj) ?: return null
    val myAnswer = McpAccountRequestAnswerKind.fromWire(obj.strictStringOrNull("myAnswer"))
    return McpAccountRequestView(
        subject = subject,
        myAnswer = myAnswer,
        account = parseMcpAccountRequestAccount(obj["account"]),
        stopAsking = obj.strictBooleanOrNull("stopAsking") == true,
    )
}

@RaftCoreInternalApi fun parseMcpAccountRequestUseOutcome(raw: String): McpAccountRequestUseOutcome? {
    val obj = runCatching { managedMcpConnectJson.parseToJsonElement(raw) }.getOrNull() as? JsonObject ?: return null
    val subject = parseMcpAccountRequestSubject(obj) ?: return null
    return when (obj.strictStringOrNull("outcome")) {
        "granted" ->
            McpAccountRequestUseOutcome.Granted(
                subject = subject,
                account = parseMcpAccountRequestAccount(obj["account"]),
            )
        "sign_in" -> McpAccountRequestUseOutcome.SignIn(subject = subject)
        "not_given" ->
            McpAccountRequestUseOutcome.NotGiven(
                subject = subject,
                reason = obj.strictStringOrNull("reason").orEmpty(),
            )
        "confirm" -> {
            val rawAccounts = obj["accounts"] as? JsonArray ?: return null
            val toolsObj = obj["tools"] as? JsonObject ?: return null
            // `tools.readOnlyCount` is intentionally never read (Tenny, `#wg-apps-ux:#49`).
            val toolCount = toolsObj.strictIntOrNull("count") ?: return null
            val accounts = ArrayList<McpAccountRequestAccount>(rawAccounts.size)
            for (entry in rawAccounts) {
                val parsed = parseMcpAccountRequestAccount(entry) ?: return null
                accounts += parsed
            }
            McpAccountRequestUseOutcome.Confirm(
                subject = subject,
                accounts = accounts,
                toolCount = toolCount,
            )
        }
        else -> null
    }
}

private fun parseMcpModelAgentUses(element: JsonElement?): McpModelAgentUses? {
    val obj = element as? JsonObject ?: return null
    val kind = obj.strictStringOrNull("kind")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return when (kind) {
        "shared" ->
            McpModelAgentUses.Shared(
                accountId = obj.strictStringOrNull("accountId")?.trim()?.takeIf { it.isNotEmpty() },
                isDefault = obj.strictBooleanOrNull("isDefault") ?: true,
                label = obj.strictStringOrNull("label")?.trim()?.takeIf { it.isNotEmpty() },
                legacyPin = obj.strictBooleanOrNull("legacyPin") == true,
            )
        "personal" ->
            McpModelAgentUses.Personal(
                accountId = obj.strictStringOrNull("accountId").orEmpty(),
                ownerUserId = obj.strictStringOrNull("ownerUserId")?.trim()?.takeIf { it.isNotEmpty() },
                ownerDisplayName = obj.strictStringOrNull("ownerDisplayName")?.trim()?.takeIf { it.isNotEmpty() },
            )
        "none" ->
            McpModelAgentUses.None(
                reason = obj.strictStringOrNull("reason").orEmpty(),
                setBy = McpExclusionSetBy.fromWire(obj.strictStringOrNull("setBy")),
            )
        "no_sign_in" -> McpModelAgentUses.NoSignIn
        else -> McpModelAgentUses.Unknown(rawKind = kind)
    }
}

/** Parses `GET /api/mcp/agents/:agentId/apps` (`slock#18162` / `#18150` / `#18275` / `#18281`). */
@RaftCoreInternalApi fun parseMcpModelAgentApps(raw: String): List<McpModelAgentApp>? {
    val arr = runCatching { managedMcpConnectJson.parseToJsonElement(raw) }.getOrNull() as? JsonArray ?: return null
    val out = ArrayList<McpModelAgentApp>(arr.size)
    for (entry in arr) {
        val obj = entry as? JsonObject ?: continue
        val appId = obj.strictStringOrNull("appId")?.trim()?.takeIf { it.isNotEmpty() } ?: continue
        val appObj = obj["app"] as? JsonObject ?: continue
        val appRefId = appObj.strictStringOrNull("id")?.trim()?.takeIf { it.isNotEmpty() } ?: appId
        val appName = appObj.strictStringOrNull("name")?.trim()?.takeIf { it.isNotEmpty() } ?: continue
        val appLogoUrl = appObj.strictStringOrNull("logoUrl")?.trim()?.takeIf { it.isNotEmpty() }
        val uses = parseMcpModelAgentUses(obj["uses"]) ?: continue
        out +=
            McpModelAgentApp(
                appId = appId,
                app = McpModelAgentAppRef(id = appRefId, name = appName, logoUrl = appLogoUrl),
                uses = uses,
                status = McpModelAgentAppStatus.fromWire(obj.strictStringOrNull("status")),
                excluded = obj.strictBooleanOrNull("excluded"),
                setBy = McpExclusionSetBy.fromWire(obj.strictStringOrNull("setBy")),
                creatorOff = obj.strictBooleanOrNull("creatorOff") == true,
                adminExcluded = obj.strictBooleanOrNull("adminExcluded") == true,
                canExclude = obj.strictBooleanOrNull("canExclude") == true,
                canUnexclude = obj.strictBooleanOrNull("canUnexclude") == true,
            )
    }
    return out
}

internal fun parseMcpGiveOutcomeElement(element: JsonElement?): McpGiveOutcome? {
    val obj = element as? JsonObject ?: return null
    val given =
        (obj["given"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.trim()?.takeIf(String::isNotEmpty) }
            .orEmpty()
    val notGiven =
        (obj["notGiven"] as? JsonArray)
            ?.mapNotNull { item ->
                val itemObj = item as? JsonObject ?: return@mapNotNull null
                val agentId = itemObj.strictStringOrNull("agentId")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val reason = itemObj.strictStringOrNull("reason")?.trim()?.takeIf { it.isNotEmpty() } ?: "other"
                McpNotGiven(agentId = agentId, reason = reason)
            }
            .orEmpty()
    val removed =
        (obj["removed"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.trim()?.takeIf(String::isNotEmpty) }
            .orEmpty()
    return McpGiveOutcome(given = given, notGiven = notGiven, removed = removed)
}

/** Parses `McpGiveOutcome` from `PUT /api/mcp/accounts/:accountId/agents` (`slock#18291`). */
@RaftCoreInternalApi fun parseMcpGiveOutcome(raw: String): McpGiveOutcome? =
    parseMcpGiveOutcomeElement(runCatching { managedMcpConnectJson.parseToJsonElement(raw) }.getOrNull())

private fun parseMcpModelUserRef(element: JsonElement?): McpModelUserRef? {
    val obj = element as? JsonObject ?: return null
    val userId = obj.strictStringOrNull("userId")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val displayName = obj.strictStringOrNull("displayName")?.trim()?.takeIf { it.isNotEmpty() }
    return McpModelUserRef(userId = userId, displayName = displayName)
}

private fun parseMcpModelSharedAccount(element: JsonElement?): McpModelSharedAccount? {
    val obj = element as? JsonObject ?: return null
    val accountId = obj.strictStringOrNull("accountId")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return McpModelSharedAccount(
        accountId = accountId,
        isDefault = obj.strictBooleanOrNull("isDefault") ?: true,
        status = McpModelAgentAppStatus.fromWire(obj.strictStringOrNull("status")),
        label = obj.strictStringOrNull("label")?.trim()?.takeIf { it.isNotEmpty() },
    )
}

/** Parses `GET /api/mcp/apps/:appId/accounts` (`slock#18275` / `#18291`). */
@RaftCoreInternalApi fun parseMcpModelAccountsView(raw: String): McpModelAccountsView? {
    val obj = runCatching { managedMcpConnectJson.parseToJsonElement(raw) }.getOrNull() as? JsonObject ?: return null
    val appId = obj.strictStringOrNull("appId")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val authMode = obj.strictStringOrNull("authMode")?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: "none"
    val membersCanConnect = obj.strictBooleanOrNull("membersCanConnect") == true
    val canObj = obj["can"] as? JsonObject
    val can =
        McpModelAccountsCan(
            connectShared = canObj?.strictBooleanOrNull("connectShared") == true,
            connectPersonal = canObj?.strictBooleanOrNull("connectPersonal") == true,
            manageExclusions = canObj?.strictBooleanOrNull("manageExclusions") == true,
            addShared = canObj?.strictBooleanOrNull("addShared") == true,
        )
    val excludedAgentIds =
        (obj["excludedAgentIds"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.trim()?.takeIf(String::isNotEmpty) }
            .orEmpty()
    val shared = parseMcpModelSharedAccount(obj["shared"])
    val sharedAccounts =
        (obj["sharedAccounts"] as? JsonArray)
            ?.mapNotNull(::parseMcpModelSharedAccount)
            ?: listOfNotNull(shared)
    val personal =
        (obj["personal"] as? JsonArray)
            ?.mapNotNull { item ->
                val itemObj = item as? JsonObject ?: return@mapNotNull null
                val accountId = itemObj.strictStringOrNull("accountId")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val owner = parseMcpModelUserRef(itemObj["owner"]) ?: McpModelUserRef(userId = "")
                val givenAgents =
                    (itemObj["agents"] as? JsonArray)
                        ?.mapNotNull { agentEl ->
                            val agentObj = agentEl as? JsonObject ?: return@mapNotNull null
                            val agentId = agentObj.strictStringOrNull("agentId")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                            McpModelGivenAgent(
                                agentId = agentId,
                                canTakeBack = agentObj.strictBooleanOrNull("canTakeBack") == true,
                                status = agentObj.strictStringOrNull("status")?.trim()?.takeIf { it.isNotEmpty() } ?: "active",
                            )
                        }
                        .orEmpty()
                McpModelPersonalAccount(
                    accountId = accountId,
                    isMine = itemObj.strictBooleanOrNull("isMine") == true,
                    owner = owner,
                    label = itemObj.strictStringOrNull("label")?.trim()?.takeIf { it.isNotEmpty() },
                    status = McpModelAgentAppStatus.fromWire(itemObj.strictStringOrNull("status")),
                    agents = givenAgents,
                    canEdit = itemObj.strictBooleanOrNull("canEdit") == true,
                    canSignIn = itemObj.strictBooleanOrNull("canSignIn") == true,
                    canRemove = itemObj.strictBooleanOrNull("canRemove") == true,
                )
            }
            .orEmpty()
    val agents =
        (obj["agents"] as? JsonArray)
            ?.mapNotNull { item ->
                val itemObj = item as? JsonObject ?: return@mapNotNull null
                val agentId = itemObj.strictStringOrNull("agentId")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val uses = parseMcpModelAgentUses(itemObj["uses"]) ?: McpModelAgentUses.NoSignIn
                McpModelAccountAgentRow(
                    agentId = agentId,
                    excluded = itemObj.strictBooleanOrNull("excluded") == true,
                    uses = uses,
                    status = McpModelAgentAppStatus.fromWire(itemObj.strictStringOrNull("status")),
                    creatorOff = itemObj.strictBooleanOrNull("creatorOff") == true,
                    adminExcluded = itemObj.strictBooleanOrNull("adminExcluded") == true,
                )
            }
            .orEmpty()
    return McpModelAccountsView(
        appId = appId,
        authMode = authMode,
        membersCanConnect = membersCanConnect,
        can = can,
        excludedAgentIds = excludedAgentIds,
        shared = shared,
        sharedAccounts = sharedAccounts,
        personal = personal,
        agents = agents,
    )
}

/** Parses `GET /api/mcp/apps/:appId` (`{ profile: { name, logoUrl } }`, `slock#18291`). */
@RaftCoreInternalApi fun parseMcpModelAppProfile(raw: String, fallbackAppId: String): McpModelAppProfile? {
    val obj = runCatching { managedMcpConnectJson.parseToJsonElement(raw) }.getOrNull() as? JsonObject ?: return null
    val profileObj = obj["profile"] as? JsonObject ?: obj
    val id = profileObj.strictStringOrNull("id")?.trim()?.takeIf { it.isNotEmpty() } ?: fallbackAppId
    val name = profileObj.strictStringOrNull("name")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val logoUrl = profileObj.strictStringOrNull("logoUrl")?.trim()?.takeIf { it.isNotEmpty() }
    return McpModelAppProfile(id = id, name = name, logoUrl = logoUrl)
}

/** Parses `POST /api/mcp/apps/:appId/accounts` (`McpModelSignInStart | { accountId }`). */
@RaftCoreInternalApi fun parseMcpModelCreateAccountResult(raw: String): McpModelCreateAccountResult? {
    val obj = runCatching { managedMcpConnectJson.parseToJsonElement(raw) }.getOrNull() as? JsonObject ?: return null
    val attemptId = obj.strictStringOrNull("attemptId")?.trim()?.takeIf { it.isNotEmpty() }
    val authUrl =
        obj.strictStringOrNull("authorizationUrl")?.trim()?.takeIf { it.isNotEmpty() }
            ?: obj.strictStringOrNull("launchUrl")?.trim()?.takeIf { it.isNotEmpty() }
    if (attemptId != null && authUrl != null) {
        return McpModelCreateAccountResult.SignInStart(
            attemptId = attemptId,
            authorizationUrl = authUrl,
            accountId = obj.strictStringOrNull("accountId")?.trim()?.takeIf { it.isNotEmpty() },
            connectionId = obj.strictStringOrNull("connectionId")?.trim()?.takeIf { it.isNotEmpty() },
        )
    }
    val accountId = obj.strictStringOrNull("accountId")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return McpModelCreateAccountResult.Created(accountId = accountId)
}

@RaftCoreInternalApi fun buildMcpModelCreateAccountBody(
    kind: McpAccountKind,
    agentIds: List<String>? = null,
    add: Boolean = false,
): String {
    val fields = linkedMapOf<String, JsonElement>("kind" to JsonPrimitive(kind.wire))
    if (kind == McpAccountKind.Personal && agentIds != null) {
        fields["agentIds"] = JsonArray(agentIds.map(::JsonPrimitive))
    }
    if (kind == McpAccountKind.Shared && add) {
        fields["add"] = JsonPrimitive(true)
    }
    return JsonObject(fields).toString()
}

@RaftCoreInternalApi fun buildMcpModelAccountAgentsBody(agentIds: List<String>): String =
    JsonObject(mapOf("agentIds" to JsonArray(agentIds.map(::JsonPrimitive)))).toString()

private fun encodeMcpPathSegment(raw: String): String {
    val bytes = raw.encodeToByteArray()
    val out = StringBuilder(bytes.size)
    for (byte in bytes) {
        val value = byte.toInt() and 0xFF
        val c = value.toChar()
        val unreserved =
            c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '-' || c == '_' || c == '.' || c == '~'
        if (unreserved) {
            out.append(c)
        } else {
            out.append('%')
            out.append("0123456789ABCDEF"[value ushr 4])
            out.append("0123456789ABCDEF"[value and 0x0F])
        }
    }
    return out.toString()
}
