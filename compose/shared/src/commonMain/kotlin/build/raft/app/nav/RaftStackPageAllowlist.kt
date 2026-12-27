package build.raft.app.nav

import build.raft.app.AUTH_ABOUT_PAGE
import build.raft.app.AUTH_PROFILE_SETUP_PAGE
import build.raft.app.LOGIN_PAGE
import build.raft.app.settings.AUTH_CHOOSE_SERVER_FROM_SHELL
import build.raft.app.settings.AUTH_CHOOSE_SERVER_PAGE
import build.raft.app.settings.HOME_ACTIVITY_PAGE
import build.raft.app.settings.RAFT_APP_SHELL_PAGE
import build.raft.app.settings.SETTINGS_WEB_VIEW_PAGE
import build.raft.app.settings.SETTINGS_WEB_VIEW_SURFACE
import build.raft.app.settings.SettingsWebViewSurface
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * Predicate defining the minimal set of pages that a mobile host must keep on its platform
 * Activity / window host path instead of pushing onto the app shell's Navigation 3
 * [RaftPageStack]. Every other authenticated in-app page routes onto the stack by default.
 */
class RaftStackHostOnlyPages(
    private val predicate: (pageName: String, pageData: JsonObject) -> Boolean,
) {
    fun isHostOnly(pageName: String, pageData: JsonObject): Boolean = predicate(pageName, pageData)
}

/** Where a page a mobile host is asked to open goes. */
enum class RaftStackOpenRoute {
    /** Onto the window's page stack ([RaftPageStack.open]). */
    Stack,

    /** The host's own way, unchanged (Android: a new Activity, or the app shell / login paths). */
    Host,
}

/**
 * The open routing of a mobile host with the shared stack: with the stack off ([stackEnabled]
 * false) everything keeps the host's way. With it on, every authenticated in-app page opens onto
 * the stack by default EXCEPT:
 * - [RAFT_APP_SHELL_PAGE] when `slockClearToShellRoot` is not `true` (a shell launch keeps the
 *   host's launch / window-switch path; `slockClearToShellRoot = true` pops the stack back to the
 *   live root);
 * - `slockReplaceCurrentPage` opened from the root page (`fromRoot == true`, replacing the shell
 *   window itself, e.g. sign-out to Login);
 * - blank page names or pages matched by [hostOnlyPages] (pre-auth / standalone host-only pages).
 */
fun raftStackOpenRoute(
    stackEnabled: Boolean,
    pageName: String,
    pageData: JsonObject,
    fromRoot: Boolean,
    hostOnlyPages: RaftStackHostOnlyPages = RaftHostActivityOnlyPages,
): RaftStackOpenRoute {
    if (!stackEnabled) return RaftStackOpenRoute.Host
    if (pageName.isBlank()) return RaftStackOpenRoute.Host
    val clearToShellRoot =
        (pageData[build.raft.app.shell.RAFT_CLEAR_TO_SHELL_ROOT] as? JsonPrimitive)?.booleanOrNull == true
    if (pageName == RAFT_APP_SHELL_PAGE) {
        return if (clearToShellRoot) RaftStackOpenRoute.Stack else RaftStackOpenRoute.Host
    }
    val replace = (pageData[RAFT_REPLACE_CURRENT_PAGE] as? JsonPrimitive)?.booleanOrNull == true
    if (replace && fromRoot) return RaftStackOpenRoute.Host
    return if (hostOnlyPages.isHostOnly(pageName, pageData)) RaftStackOpenRoute.Host else RaftStackOpenRoute.Stack
}

internal const val RAFT_REPLACE_CURRENT_PAGE = "slockReplaceCurrentPage"

/**
 * Explicit host-Activity-only exclusion predicate on Android (#proj-mobile:#774):
 * - Pre-auth / standalone auth pages: [LOGIN_PAGE], [AUTH_PROFILE_SETUP_PAGE], [AUTH_ABOUT_PAGE],
 *   and [AUTH_CHOOSE_SERVER_PAGE] when [AUTH_CHOOSE_SERVER_FROM_SHELL] is not `true` (when opened
 *   from the live shell with `slockChooseServerFromShell = true`, it pushes onto the stack);
 * - Onboarding WebView surface ([SETTINGS_WEB_VIEW_PAGE] with `settingsWebViewSurface == "onboarding"`);
 * - Legacy [HOME_ACTIVITY_PAGE] (`compose_home_activity`), so `RaftCmpActivity.start` still
 *   redirects launches onto the app shell's Activity tab via `raftLegacyAppShellTabRedirect`.
 *
 * Every other authenticated in-app page (chats, files, artifacts, in-app browser, Settings detail
 * and non-onboarding WebView surfaces including AccountDeletion / ReleaseNotes / Computers /
 * DataPrivacy, AppUpdate, ExternalInvite, ServerJoin, MessageLinkNotFound,
 * MessageLinkPublicPreview, server panel tabs, etc.) routes onto the shell's Navigation 3 stack by
 * default.
 */
val RaftHostActivityOnlyPages: RaftStackHostOnlyPages =
    RaftStackHostOnlyPages { pageName, pageData ->
        when (pageName) {
            LOGIN_PAGE,
            AUTH_PROFILE_SETUP_PAGE,
            AUTH_ABOUT_PAGE,
            HOME_ACTIVITY_PAGE,
            -> true
            AUTH_CHOOSE_SERVER_PAGE ->
                (pageData[AUTH_CHOOSE_SERVER_FROM_SHELL] as? JsonPrimitive)?.booleanOrNull != true
            SETTINGS_WEB_VIEW_PAGE ->
                (pageData[SETTINGS_WEB_VIEW_SURFACE] as? JsonPrimitive)?.contentOrNull?.trim() ==
                    SettingsWebViewSurface.Onboarding.diagnosticsName
            else -> false
        }
    }

/**
 * Pages that keep the window size while covered on the mobile stack (measured, not placed) rather
 * than 0x0: the chat (list viewport intents, scroll restore, read position) and the file pages
 * (image pager page, PDF / text scroll), whose viewports must not collapse and regrow.
 */
internal val RaftStackCoveredKeepsSizePages: Set<String> =
    setOf(
        build.raft.app.thread.THREAD_PAGE,
        build.raft.app.RAFT_FILE_PREVIEW_PAGE,
        build.raft.app.RAFT_ARTIFACT_VIEWER_PAGE,
        build.raft.app.RAFT_IN_APP_BROWSER_PAGE,
    )

/**
 * Pages that intentionally request text focus (and keep or open the software keyboard) immediately
 * on push. All other pushed pages inherit `0px` host IME insets while sliding in so the departing
 * page's keyboard hide animation never re-lays out the incoming page on every slide frame.
 */
internal val RaftStackAutoFocusImeOnPushPages: Set<String> =
    setOf(
        build.raft.app.settings.HOME_SEARCH_PAGE,
    )
