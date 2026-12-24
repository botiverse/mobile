package build.raft.app.shell

import build.raft.app.ProcessAttachmentAuthScopes
import build.raft.app.data.RaftShellStoreScope
import build.raft.app.data.RaftSharedStoreRegistry
import build.raft.app.data.raftProcessRealtimeSessionDemand
import build.raft.app.has
import build.raft.app.optBoolean
import build.raft.app.optString
import build.raft.app.raftLogWarn
import build.raft.app.data.AuthenticatedRouteOwner
import build.raft.app.data.normalizedOrNull
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.module.RouterModule
import build.raft.app.compat.pager.Pager
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal const val RAFT_SHELL_INSTANCE_ID = "slockShellInstanceId"
const val RAFT_SHELL_SERVER_ID = "slockShellServerId"
private const val LEGACY_RAFT_SHELL_SERVER_ID = "serverId"
internal const val RAFT_DOCUMENT_SHELL = "slockDocumentShell"
const val RAFT_ROUTE_ENVIRONMENT_ID = "slockRouteEnvironmentId"
const val RAFT_ROUTE_ACCOUNT_ID = "slockRouteAccountId"
const val RAFT_ROUTE_SERVER_ID = "slockRouteServerId"

/**
 * Page data: wall-clock epoch millis of the server-switch tap that opened this shell window
 * (Multiple app windows). The host logs its first drawn frame against it
 * (`app_shell_new_window_first_frame ms=`), so a feedback zip shows how long the window was blank.
 */
const val RAFT_SERVER_SWITCH_TAP_EPOCH_MILLIS = "slockServerSwitchTapEpochMillis"

/**
 * Page data of a server switch (Multiple app windows): the shell instance id of the window that
 * shows the picked server now (the launcher window included). The host targets that window
 * instead of opening the server a second window. Identity only.
 */
const val RAFT_SERVER_SWITCH_WINDOW_ID = "slockServerSwitchWindowId"

/**
 * Page data flag, with [RAFT_SERVER_SWITCH_WINDOW_ID]: the switch names no destination, so the
 * host brings that window forward as it is (as Recents does) instead of rebuilding it on a new
 * launch.
 */
const val RAFT_SERVER_SWITCH_KEEP_WINDOW = "slockServerSwitchKeepWindow"

/**
 * Page data flag: the host shows the page without its push transition (Android
 * `FLAG_ACTIVITY_NO_ANIMATION`, iOS `animated:NO`), for a page that takes the place of what the
 * source page shows over itself (a task's first send opens its conversation where the pending task
 * page was).
 */
const val RAFT_OPEN_WITHOUT_ANIMATION = "slockOpenWithoutAnimation"

/** [RAFT_OPEN_WITHOUT_ANIMATION] when [animated] is false; the data unchanged otherwise. */
internal fun JSONObject.withRaftOpenAnimation(animated: Boolean): JSONObject =
    if (animated) this else put(RAFT_OPEN_WITHOUT_ANIMATION, true)

/**
 * Page data flag: pop every page stacked above the app shell root (preserving the live shell
 * instance) before showing this page, or pop back to the live shell root itself when
 * `pageName == RAFT_APP_SHELL_PAGE`. Used for cross-server navigation and Activity-tab
 * notifications so stale pages from the previous server never remain on the back stack.
 */
const val RAFT_CLEAR_TO_SHELL_ROOT = "slockClearToShellRoot"

/** [RAFT_CLEAR_TO_SHELL_ROOT] when [clearToShellRoot] is true; the data unchanged otherwise. */
internal fun JSONObject.withRaftClearToShellRoot(clearToShellRoot: Boolean): JSONObject =
    if (clearToShellRoot) put(RAFT_CLEAR_TO_SHELL_ROOT, true) else this

internal fun appLifecycleEventTargetsShell(
    eventShellInstanceId: String,
    routeShellInstanceId: String
): Boolean =
    if (eventShellInstanceId.isBlank()) {
        routeShellInstanceId == RaftShellStoreScope.Legacy.shellInstanceId
    } else {
        eventShellInstanceId == routeShellInstanceId
    }

/** Identity-only launch contract shared by AppShell and its child routes. */
internal fun JSONObject.raftShellStoreScope(fallbackShellInstanceId: String): RaftShellStoreScope =
    RaftShellStoreScope.create(
        shellInstanceId = optString(RAFT_SHELL_INSTANCE_ID).ifBlank { fallbackShellInstanceId },
        initialServerId = raftShellServerIdOrNull()
    )

/**
 * Page data: the server a conversation page was opened under, when the opener knows it
 * (#proj-mobile:#746). [openRaftPage] refreshes [RAFT_SHELL_SERVER_ID] to the window's selected
 * server, so a conversation of another server needs its own field. For a joint channel this is the
 * server the person opened it from, never the host server the channel names.
 */
const val RAFT_CONVERSATION_SERVER_ID = "slockConversationServerId"

internal fun JSONObject.withRaftConversationServer(serverId: String?): JSONObject {
    val normalized = serverId?.trim()?.takeIf { it.isNotBlank() } ?: return this
    return put(RAFT_CONVERSATION_SERVER_ID, normalized)
}

internal fun JsonObject.raftConversationServerIdOrNull(): String? =
    (this[RAFT_CONVERSATION_SERVER_ID] as? JsonPrimitive)
        ?.takeIf { it.isString }
        ?.content
        ?.trim()
        ?.takeIf { it.isNotBlank() }

/**
 * The scope of a conversation page. It keeps the server the page was opened under for the page's
 * life: the opener's [RAFT_CONVERSATION_SERVER_ID], else the window's selected server at the open.
 */
internal fun JSONObject.raftConversationStoreScope(fallbackShellInstanceId: String): RaftShellStoreScope {
    val windowScope = raftShellStoreScope(fallbackShellInstanceId)
    return windowScope.forConversationServer(
        optString(RAFT_CONVERSATION_SERVER_ID).trim().takeIf { it.isNotBlank() } ?: windowScope.initialServerId
    )
}

internal fun JSONObject.raftShellStoreScopeOrNull(): RaftShellStoreScope? {
    val shellInstanceId = optString(RAFT_SHELL_INSTANCE_ID).trim().takeIf { it.isNotBlank() } ?: return null
    return RaftShellStoreScope.create(
        shellInstanceId = shellInstanceId,
        initialServerId = raftShellServerIdOrNull()
    )
}

private fun JSONObject.raftShellServerIdOrNull(): String? {
    val explicit =
        if (has(RAFT_SHELL_SERVER_ID)) {
            // Presence is significant: a serialized null means the live shell has
            // no selected server and must not fall back to a feature route's
            // legacy `serverId` field.
            optString(RAFT_SHELL_SERVER_ID).trim().takeIf { it.isNotBlank() }
        } else {
            optString(LEGACY_RAFT_SHELL_SERVER_ID).trim().takeIf { it.isNotBlank() }
        }
    if (explicit != null) return explicit
    // A document window is always bound to its route owner's server; never let a blank/missing
    // `slockShellServerId` fall back to the process-global last-selected server on cold start.
    return if (optBoolean(RAFT_DOCUMENT_SHELL, false)) {
        optString(RAFT_ROUTE_SERVER_ID).trim().takeIf { it.isNotBlank() }
    } else {
        null
    }
}

internal fun JSONObject.withRaftShellStoreScope(storeScope: RaftShellStoreScope): JSONObject =
    put(RAFT_SHELL_INSTANCE_ID, storeScope.shellInstanceId)
        .put(RAFT_SHELL_SERVER_ID, storeScope.initialServerId)

internal fun JSONObject.authenticatedRouteOwnerOrNull(): AuthenticatedRouteOwner? =
    AuthenticatedRouteOwner(
        environmentId = optString(RAFT_ROUTE_ENVIRONMENT_ID),
        accountId = optString(RAFT_ROUTE_ACCOUNT_ID),
        serverId = optString(RAFT_ROUTE_SERVER_ID),
    ).normalizedOrNull()

internal fun JSONObject.withAuthenticatedRouteOwner(owner: AuthenticatedRouteOwner): JSONObject =
    put(RAFT_ROUTE_ENVIRONMENT_ID, owner.environmentId)
        .put(RAFT_ROUTE_ACCOUNT_ID, owner.accountId)
        .put(RAFT_ROUTE_SERVER_ID, owner.serverId)

/**
 * The only production boundary for opening shell-owned child pages.
 * Feature page data carries target identity/intent; this facade inherits source ownership.
 */
internal fun Pager.openRaftPage(
    pageName: String,
    pageData: JSONObject,
    storeScopeOverride: RaftShellStoreScope? = null,
    authenticatedRouteAuthorityRequired: Boolean = false,
    onMissingScope: () -> Unit = {}
): Boolean {
    val sourceStoreScope = storeScopeOverride ?: sourcePageDataParams().raftShellStoreScopeOrNull()
    if (sourceStoreScope == null) {
        raftLogWarn(
            tag = "SlockScopedNavigation",
            message = "slock_scoped_navigation_rejected reason=missing_source_scope target=$pageName"
        )
        onMissingScope()
        return false
    }
    // The route's server id is only bootstrap metadata. Refresh it from the
    // live shell selection immediately before serializing the child page so a
    // retained route cannot carry an old server across process death.
    val sharedStores = RaftSharedStoreRegistry.currentOrNull()
    val storeScope = sharedStores?.currentNavigationStoreScope(sourceStoreScope) ?: sourceStoreScope
    var launchPageData = pageData.withRaftShellStoreScope(storeScope)
    if (authenticatedRouteAuthorityRequired) {
        val owner = sharedStores?.currentAuthenticatedRouteOwner(storeScope)
        val targetServerId = pageData.optString("serverId").trim()
        if (owner == null || targetServerId.isBlank() || targetServerId != owner.serverId) {
            raftLogWarn(
                tag = "SlockScopedNavigation",
                message =
                    "slock_scoped_navigation_rejected reason=authenticated_route_authority " +
                        "target=$pageName"
            )
            onMissingScope()
            return false
        }
        launchPageData = launchPageData.withAuthenticatedRouteOwner(owner)
    }
    acquireModule<RouterModule>(RouterModule.MODULE_NAME)
        .openPage(pageName, launchPageData)
    return true
}

private fun Pager.sourcePageDataParams(): JSONObject = pageData.params

/** Android lifecycle bridge; identity-only so platform code never reaches provider internals. */
fun releaseRaftShellStoreScope(shellInstanceId: String, serverId: String? = null) {
    val normalizedShellInstanceId = shellInstanceId.trim()
    if (normalizedShellInstanceId.isBlank()) return
    ProcessAttachmentAuthScopes.retireShell(normalizedShellInstanceId)
    // The window closed: its server stops counting for the realtime sessions (multi-session realtime).
    raftProcessRealtimeSessionDemand.release(normalizedShellInstanceId)
    RaftSharedStoreRegistry.currentOrNull()?.releaseShellStoreScope(
        RaftShellStoreScope.create(
            shellInstanceId = normalizedShellInstanceId,
            initialServerId = serverId?.trim()?.takeIf { it.isNotBlank() },
        )
    )
}
