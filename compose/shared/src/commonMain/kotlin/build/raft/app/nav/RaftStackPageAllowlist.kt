package build.raft.app.nav

import build.raft.app.settings.RAFT_APP_SHELL_PAGE
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * One kind of page a mobile host opens on its window's [RaftPageStack] instead of in a platform page
 * of its own (an Android Activity): [pageName], and when set, the pageData string [field] equal to
 * [value] (the settings detail pages share one page name, `settingsPage` tells them apart).
 */
data class RaftStackPageRule(
    val pageName: String,
    val field: String? = null,
    val value: String? = null,
) {
    fun matches(pageName: String, pageData: JsonObject): Boolean =
        pageName == this.pageName &&
            (field == null || (pageData[field] as? JsonPrimitive)?.contentOrNull?.trim() == value)
}

/** The pages moved onto the stack so far (Navigation 3 plan, step 2 adds them in batches). */
class RaftStackPageAllowlist(val rules: List<RaftStackPageRule>) {
    fun allows(pageName: String, pageData: JsonObject): Boolean = rules.any { it.matches(pageName, pageData) }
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
 * false) everything keeps the host's way. With it on only [allowlist] pages go onto the stack; the
 * app shell never does (it is the root, a shell launch keeps the host's launch path), and neither
 * does a `slockReplaceCurrentPage` open from the root page (that replaces the shell window itself).
 */
fun raftStackOpenRoute(
    stackEnabled: Boolean,
    allowlist: RaftStackPageAllowlist,
    pageName: String,
    pageData: JsonObject,
    fromRoot: Boolean,
): RaftStackOpenRoute {
    if (!stackEnabled) return RaftStackOpenRoute.Host
    val clearToShellRoot =
        (pageData[build.raft.app.shell.RAFT_CLEAR_TO_SHELL_ROOT] as? JsonPrimitive)?.booleanOrNull == true
    if (pageName == RAFT_APP_SHELL_PAGE) {
        return if (clearToShellRoot) RaftStackOpenRoute.Stack else RaftStackOpenRoute.Host
    }
    val replace = (pageData[RAFT_REPLACE_CURRENT_PAGE] as? JsonPrimitive)?.booleanOrNull == true
    if (replace && fromRoot) return RaftStackOpenRoute.Host
    return if (allowlist.allows(pageName, pageData)) RaftStackOpenRoute.Stack else RaftStackOpenRoute.Host
}

internal const val RAFT_REPLACE_CURRENT_PAGE = "slockReplaceCurrentPage"

/** Batch 3: the chat, its pages, the file pages, in-app Raft Apps, and Search (any pageData). */
internal val RaftStackChatFilesBrowsePages: List<String> =
    listOf(
        build.raft.app.thread.THREAD_PAGE,
        build.raft.app.thread.THREAD_MEMBERS_PAGE,
        build.raft.app.CHANNEL_SETTINGS_PAGE,
        build.raft.app.thread.THREAD_SETTINGS_PAGE,
        build.raft.app.thread.THREAD_FORWARD_BUNDLE_PAGE,
        build.raft.app.TASK_PENDING_CONVERSATION_PAGE,
        build.raft.app.RAFT_FILE_PREVIEW_PAGE,
        build.raft.app.RAFT_ARTIFACT_VIEWER_PAGE,
        build.raft.app.RAFT_IN_APP_BROWSER_PAGE,
        build.raft.app.settings.HOME_SEARCH_PAGE,
    )

/** The shell tabs the phone server panel opens as stack pages (RAFT_APP_SHELL_SERVER_PAGE): Members, Settings. */
internal val RaftStackServerPanelTabs: List<String> = listOf("members", build.raft.app.shell.AppShellServerTabKey)

/** The Settings web page surfaces on the stack (the others keep the host's way). */
internal val RaftStackSettingsWebSurfaces: List<build.raft.app.settings.SettingsWebViewSurface> =
    listOf(
        build.raft.app.settings.SettingsWebViewSurface.Billing,
        build.raft.app.settings.SettingsWebViewSurface.Administration,
        build.raft.app.settings.SettingsWebViewSurface.ImBridges,
        build.raft.app.settings.SettingsWebViewSurface.AppAuthorizations,
        build.raft.app.settings.SettingsWebViewSurface.Marketplace,
        build.raft.app.settings.SettingsWebViewSurface.DataPrivacy,
        build.raft.app.settings.SettingsWebViewSurface.WebPage,
    )

/**
 * The pages a mobile host opens on its stack (Android with [RaftNav3StackFlag] on). Step 1 had one
 * trivial test page, Settings > About; step 2 adds the simple pages in batches.
 *
 * Batch 1: every Settings detail page (each `settingsPage` value), Saved, Drafts and member detail.
 * Their host calls (share, permission prompt, system settings) answer through the shell Activity's
 * bridge callback, and a page they open that is not listed here (a chat) still opens an Activity
 * over the shell window.
 *
 * Batch 2: the pages that need an Activity result or replace the window. Account (avatar picker;
 * sign-out replaces the window: the host clears the stack, then today's login replacement),
 * Feedback (attachment picker, camera), the Settings web pages (one rule per surface: Billing,
 * Administration, IM Bridges, Connected apps; WebView file chooser), Storage,
 * Release notes and Computers (list and one machine). The picker, camera and file chooser results
 * reach the page that asked through the host's result routing, keyed by the page's content key.
 *
 * Batch 3: the chat, files and browse pages. The conversation page (channel, DM, thread, task
 * conversation; its Chat / Tasks / Files tabs are the files list), what it opens over itself
 * (conversation members, channel settings, joint channel connections, a forwarded bundle), the
 * file page (preview or file detail of an attachment), the artifact viewer and Search. The
 * composer's picker and camera are `threadAttachmentUpload` (batch 2 routing); a notification,
 * share or deep link reaches the shell (new Intent) and the shell opens the chat on the stack.
 * Covered, the chat, file pages, and in-app Raft Apps keep the window size ([RaftStackCoveredKeepsSizePages]).
 * Still Activities: message link pages, login / auth, onboarding web pages.
 *
 * Server panel pages (artin 2026-11-02): the phone server panel's Members and Settings
 * ([RaftStackServerPanelTabs], the shell's own tab content on a page of its own) slide in like
 * the rest; Computers was already a stack page (batch 2).
 */
val RaftMobileStackPages: RaftStackPageAllowlist =
    RaftStackPageAllowlist(
        build.raft.app.settings.SettingsNativeDetailPage.entries.map { page ->
            RaftStackPageRule(
                pageName = build.raft.app.settings.SETTINGS_NATIVE_DETAIL_PAGE,
                field = build.raft.app.settings.SETTINGS_NATIVE_DETAIL_PAGE_KEY,
                value = page.key,
            )
        } +
            listOf(
                RaftStackPageRule(pageName = build.raft.app.settings.HOME_SAVED_PAGE),
                RaftStackPageRule(pageName = build.raft.app.settings.HOME_DRAFTS_PAGE),
                RaftStackPageRule(pageName = build.raft.app.members.MEMBER_DETAIL_PAGE),
                // Batch 2.
                RaftStackPageRule(pageName = build.raft.app.settings.SETTINGS_ACCOUNT_PAGE),
                RaftStackPageRule(pageName = build.raft.app.settings.SETTINGS_HANDS_FEEDBACK_PAGE),
                // The native ticket list (1.23); it opens the submit form above over itself.
                RaftStackPageRule(pageName = build.raft.app.settings.SETTINGS_FEEDBACK_TICKETS_PAGE),
                RaftStackPageRule(pageName = build.raft.app.settings.SETTINGS_STORAGE_PAGE),
                RaftStackPageRule(pageName = build.raft.app.settings.RELEASE_NOTES_PAGE),
                RaftStackPageRule(pageName = build.raft.app.SETTINGS_COMPUTERS_PAGE),
                // Settings > Labs (server_labs_ui_v0).
                RaftStackPageRule(pageName = build.raft.app.settings.SETTINGS_LABS_PAGE),
                // The Artifacts home, from the server panel (task #proj-mobile:#62).
                RaftStackPageRule(pageName = build.raft.app.ARTIFACTS_HOME_PAGE),
                // The agent migration log, from an agent's or a computer's page.
                RaftStackPageRule(pageName = build.raft.app.AGENT_MIGRATION_LOG_PAGE),
                // The personal assistant's page, from the phone Home's Assistant row (1.27).
                RaftStackPageRule(pageName = build.raft.app.ASSISTANT_PAGE),
            ) +
            RaftStackChatFilesBrowsePages.map { RaftStackPageRule(pageName = it) } +
            RaftStackServerPanelTabs.map { tab ->
                RaftStackPageRule(
                    pageName = build.raft.app.shell.RAFT_APP_SHELL_SERVER_PAGE,
                    field = build.raft.app.shell.RAFT_APP_SHELL_SERVER_PAGE_TAB,
                    value = tab,
                )
            } +
            RaftStackSettingsWebSurfaces.map { surface ->
                RaftStackPageRule(
                    pageName = build.raft.app.settings.SETTINGS_WEB_VIEW_PAGE,
                    field = build.raft.app.settings.SETTINGS_WEB_VIEW_SURFACE,
                    value = surface.diagnosticsName,
                )
            }
    )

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
