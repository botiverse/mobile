package build.raft.app

import build.raft.app.resources.*
import build.raft.app.settings.HOME_ACTIVITY_PAGE
import build.raft.app.settings.HOME_DRAFTS_PAGE
import build.raft.app.settings.HOME_SAVED_PAGE
import build.raft.app.settings.HOME_SEARCH_PAGE
import build.raft.app.settings.RAFT_APP_SHELL_CHILD_TAB_PAGE
import build.raft.app.settings.RAFT_APP_SHELL_PAGE
import build.raft.app.settings.RELEASE_NOTES_PAGE
import build.raft.app.settings.SETTINGS_ACCOUNT_PAGE
import build.raft.app.settings.SETTINGS_FEEDBACK_TICKETS_PAGE
import build.raft.app.settings.SETTINGS_HANDS_FEEDBACK_PAGE
import build.raft.app.settings.SETTINGS_HOME_PAGE
import build.raft.app.settings.SETTINGS_LABS_PAGE
import build.raft.app.settings.SETTINGS_NATIVE_DETAIL_PAGE
import build.raft.app.settings.SETTINGS_STORAGE_PAGE
import build.raft.app.settings.SETTINGS_WEB_VIEW_PAGE
import build.raft.app.settings.openLoginReplacingCurrentPage
import build.raft.app.shell.authenticatedProductPageView
import build.raft.app.shell.productPageView
import build.raft.app.shell.raftShellStoreScope
import build.raft.app.shell.raftShellStoreScopeOrNull
import build.raft.app.thread.THREAD_FORWARD_BUNDLE_PAGE
import build.raft.app.thread.THREAD_MEMBERS_PAGE
import build.raft.app.thread.THREAD_PAGE
import build.raft.app.thread.THREAD_SETTINGS_PAGE
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import build.raft.app.base.Utils
import build.raft.app.data.AuthSessionClearReason
import build.raft.app.data.RaftProductEvents
import build.raft.app.data.RaftProductPageView
import build.raft.app.data.RaftSharedStoreRegistry
import build.raft.app.data.RaftShellStoreScope
import build.raft.app.members.MEMBERS_PAGE
import build.raft.app.members.MEMBER_DETAIL_PAGE
import build.raft.app.compat.module.RouterModule
import build.raft.app.compat.pager.Pager

/** Executable inventory of independently mounted authenticated production routes. */
internal enum class AuthenticatedProductRoute(val pageName: String) {
    Thread(THREAD_PAGE),
    ThreadMembers(THREAD_MEMBERS_PAGE),
    ChannelSettings(CHANNEL_SETTINGS_PAGE),
    ThreadSettings(THREAD_SETTINGS_PAGE),
    ThreadForwardBundle(THREAD_FORWARD_BUNDLE_PAGE),
    TaskPending(TASK_PENDING_CONVERSATION_PAGE),
    HomeSearch(HOME_SEARCH_PAGE),
    HomeSaved(HOME_SAVED_PAGE),
    HomeDrafts(HOME_DRAFTS_PAGE),
    HomeActivity(HOME_ACTIVITY_PAGE),
    Members(MEMBERS_PAGE),
    MemberDetail(MEMBER_DETAIL_PAGE),
    FilePreview(RAFT_FILE_PREVIEW_PAGE),
    SettingsAccount(SETTINGS_ACCOUNT_PAGE),
    SettingsHandsFeedback(SETTINGS_HANDS_FEEDBACK_PAGE),
    SettingsFeedbackTickets(SETTINGS_FEEDBACK_TICKETS_PAGE),
    SettingsNativeDetail(SETTINGS_NATIVE_DETAIL_PAGE),
    SettingsWebView(SETTINGS_WEB_VIEW_PAGE),
    SettingsStorage(SETTINGS_STORAGE_PAGE),
    SettingsComputers(SETTINGS_COMPUTERS_PAGE),
    SettingsLabs(SETTINGS_LABS_PAGE),
    ReleaseNotes(RELEASE_NOTES_PAGE),
    ArtifactViewer(RAFT_ARTIFACT_VIEWER_PAGE),
    ArtifactsHome(ARTIFACTS_HOME_PAGE),
    AgentMigrationLog(AGENT_MIGRATION_LOG_PAGE),
    Assistant(ASSISTANT_PAGE),
    ExternalInvite(EXTERNAL_INVITE_PAGE),
    ServerJoin(SERVER_JOIN_PAGE),
}

internal val authenticatedProductRoutePageNames: Set<String> =
    AuthenticatedProductRoute.entries.mapTo(linkedSetOf()) { it.pageName }

internal enum class AuthenticatedRouteExemption(val pageName: String, val authorityOwner: String) {
    AppShell(RAFT_APP_SHELL_PAGE, "app-shell-auth-gate"),
    AppShellChild(RAFT_APP_SHELL_CHILD_TAB_PAGE, "parent-app-shell-auth-gate"),
    HomeChild(RAFT_HOME_PAGE, "parent-app-shell-auth-gate"),
    SettingsChild(SETTINGS_HOME_PAGE, "parent-app-shell-auth-gate"),
}

internal abstract class AuthenticatedProductPager(
    private val authenticatedRoute: AuthenticatedProductRoute,
) : build.raft.app.base.BasePager() {
    override fun productPageView(): RaftProductPageView? =
        authenticatedProductPageView(
            route = authenticatedRoute,
            params = pageData.params,
            consumeTaskThread = RaftProductEvents.recorder::consumeTaskThreadOpening,
        )

    protected fun setAuthenticatedContent(content: @Composable () -> Unit) {
        setContent {
            AuthenticatedProductRouteEffect(this@AuthenticatedProductPager, authenticatedRoute)
            RaftTimestampDisplayScope(
                state = retainedRaftTimestampDisplayState(this@AuthenticatedProductPager.pagerId),
                content = content
            )
        }
    }
}

@Composable
internal fun AuthenticatedProductRouteEffect(
    pager: Pager,
    route: AuthenticatedProductRoute,
) {
    val bridge = remember(pager.pagerId) { Utils.bridgeModule(pager.pagerId) }
    val params = pager.pageData.params
    val storeScope = remember(params.toString(), pager.pagerId) {
        params.raftShellStoreScope(RaftShellStoreScope.Legacy.shellInstanceId)
    }
    val hasExplicitShellScope = remember(params.toString()) {
        params.raftShellStoreScopeOrNull() != null
    }
    val isStandaloneArtifactWindow = remember(params.toString()) {
        route == AuthenticatedProductRoute.ArtifactViewer && params.raftArtifactViewerIsStandaloneWindow()
    }
    val sharedStores = remember(bridge) { RaftSharedStoreRegistry.get(bridge) }
    val authStore = remember(sharedStores, storeScope) { sharedStores.authStore(storeScope) }
    val sessionExpiredMessage = stringResource(Res.string.auth_error_session_expired)
    AuthSessionTerminalRouteEffect(
        enabled = hasExplicitShellScope,
        authStore = authStore,
    ) { signal ->
        if (isStandaloneArtifactWindow) {
            bridge.logWarn(
                "authenticated_route_terminal page=${route.pageName} " +
                    "generation=${signal.generation ?: 0L} " +
                    "reason=${signal.reason.name.lowercase()} action=close_standalone_window"
            )
            pager.acquireModule<RouterModule>(RouterModule.MODULE_NAME).closePage()
        } else {
            bridge.logWarn(
                "authenticated_route_terminal page=${route.pageName} " +
                    "generation=${signal.generation ?: 0L} " +
                    "reason=${signal.reason.name.lowercase()} action=replace_login"
            )
            pager.openLoginReplacingCurrentPage(
                authenticatedRouteTerminalLoginMessage(signal, sessionExpiredMessage)
            )
        }
    }
}

/**
 * The sign-in page's message after a route is terminalized: "Session expired" only for a real auth
 * loss. A deliberate sign-out (or account switch) clears the session with [AuthSessionClearReason.Logout];
 * its Cleared event reaches this route before the sign-out flow opens the sign-in page itself, so it
 * must not be worded as an expiry.
 */
internal fun authenticatedRouteTerminalLoginMessage(
    signal: AuthSessionTerminalRouteSignal,
    sessionExpiredMessage: String,
): String? =
    when (signal.reason) {
        AuthSessionClearReason.AuthLoss -> sessionExpiredMessage
        AuthSessionClearReason.Logout -> null
    }
