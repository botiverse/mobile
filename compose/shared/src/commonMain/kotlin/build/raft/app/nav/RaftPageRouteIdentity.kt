package build.raft.app.nav

import build.raft.app.RAFT_IN_APP_BROWSER_OUTBOUND_KEY
import build.raft.app.RAFT_IN_APP_BROWSER_PAGE
import build.raft.app.RAFT_IN_APP_BROWSER_TAB_ID_KEY
import build.raft.app.RAFT_IN_APP_BROWSER_URL_KEY
import build.raft.app.shell.RAFT_APP_SHELL_SERVER_PAGE
import build.raft.app.shell.RAFT_APP_SHELL_SERVER_PAGE_TAB
import build.raft.app.shell.appShellServerStackPageTab
import build.raft.app.thread.THREAD_PAGE
import build.raft.app.cmp.host.RaftPageRouteIdentities
import build.raft.app.thread.threadLaunchPayloadOrNull
import build.raft.app.thread.threadTraceSurfaceOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * The route identity of a page open (task #151), installed into :ui-cmp's open guard and used by
 * [RaftPageStack] for "already on top": two opens are the same page when they show the same
 * thread / conversation at the same message anchor, whatever else their pageData carries.
 *
 * - The thread page compares its launch payload's route fields (its payload also carries per-open
 *   clock facts and display settings, which differ tap to tap).
 * - Every other page compares page name plus pageData minus product content
 *   ([RaftPageKeyContentFields]), the replace flag and per-open facts
 *   ([RaftPageRouteIdentities.volatileKeys]).
 */
internal fun raftPageRouteIdentity(pageName: String, pageData: JsonObject): Any {
    if (pageName == THREAD_PAGE) {
        val launch = threadLaunchPayloadOrNull(pageData)
        if (launch != null && launch.hasRouteIdentity()) {
            return RaftThreadRouteIdentity(
                surfaceKind = launch.surfaceKind,
                threadId = launch.threadId.orEmpty(),
                sourceThreadId = launch.sourceThreadId.orEmpty(),
                streamChannelId = launch.streamChannelId.orEmpty(),
                parentChannelId = launch.parentChannelId.orEmpty(),
                parentMessageId = launch.parentMessageId.orEmpty(),
                focusedMessageId = launch.focusedMessageId.orEmpty(),
                selectedTab = launch.selectedTab,
            )
        }
    }
    if (pageName == RAFT_IN_APP_BROWSER_PAGE) {
        val outbound = (pageData[RAFT_IN_APP_BROWSER_OUTBOUND_KEY] as? JsonPrimitive)?.booleanOrNull == true
        val tabId = (pageData[RAFT_IN_APP_BROWSER_TAB_ID_KEY] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val url = (pageData[RAFT_IN_APP_BROWSER_URL_KEY] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        return RaftInAppBrowserRouteIdentity(
            outbound = outbound,
            tabId = tabId,
            url = if (outbound || tabId.isEmpty()) url else "",
        )
    }
    return RaftPageRouteIdentities.default.identityOf(pageName, JsonObject(pageData - RaftPageRouteIgnoredKeys))
}

/**
 * Allowlisted surface name of a stack page for frame-metrics telemetry (`mobile.frames.nav_transition`):
 * - conversation pages (`compose_thread`) resolve to `channel`, `dm`, `reply_thread`,
 *   `task_conversation`, or `other` for other conversation kinds;
 * - pushed server pages (`compose_app_shell_server_page`) resolve to `members` or `more`;
 * - `compose_slock_app_shell` changes tabs dynamically and reports its live surface through
 *   [RaftStackRootTab.traceSurface] / [RaftAppShellTraceSurfaceRegistry], so its static page-key
 *   surface stays null here.
 */
internal fun raftPageTraceSurfaceOf(pageName: String, pageData: JsonObject): String? =
    when (pageName) {
        THREAD_PAGE -> threadTraceSurfaceOrNull(pageData)
        RAFT_APP_SHELL_SERVER_PAGE ->
            appShellServerStackPageTab(
                (pageData[RAFT_APP_SHELL_SERVER_PAGE_TAB] as? JsonPrimitive)?.contentOrNull,
            )
        else -> null
    }

private data class RaftInAppBrowserRouteIdentity(
    val outbound: Boolean,
    val tabId: String,
    val url: String,
)

private data class RaftThreadRouteIdentity(
    val surfaceKind: String,
    val threadId: String,
    val sourceThreadId: String,
    val streamChannelId: String,
    val parentChannelId: String,
    val parentMessageId: String,
    val focusedMessageId: String,
    val selectedTab: String,
)

private val RaftPageRouteIgnoredKeys: Set<String> =
    RaftPageKeyContentFields + RAFT_REPLACE_CURRENT_PAGE + build.raft.app.shell.RAFT_CLEAR_TO_SHELL_ROOT
