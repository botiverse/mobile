package build.raft.app.nav

import build.raft.app.AGENT_MIGRATION_LOG_PAGE
import build.raft.app.ARTIFACTS_HOME_PAGE
import build.raft.app.ASSISTANT_PAGE
import build.raft.app.AUTH_ABOUT_PAGE
import build.raft.app.AUTH_PROFILE_SETUP_PAGE
import build.raft.app.CHANNEL_SETTINGS_PAGE
import build.raft.app.EXTERNAL_INVITE_PAGE
import build.raft.app.LOGIN_PAGE
import build.raft.app.RAFT_ARTIFACT_VIEWER_PAGE
import build.raft.app.RAFT_FILE_PREVIEW_PAGE
import build.raft.app.RAFT_HOME_PAGE
import build.raft.app.RAFT_IN_APP_BROWSER_OUTBOUND_KEY
import build.raft.app.RAFT_IN_APP_BROWSER_PAGE
import build.raft.app.RAFT_LUCIDE_ICON_GALLERY_PAGE
import build.raft.app.RAFT_PAGER_SCROLL_PROBE_PAGE
import build.raft.app.RAFT_TYPOGRAPHY_PROBE_PAGE
import build.raft.app.SERVER_JOIN_PAGE
import build.raft.app.SETTINGS_COMPUTERS_PAGE
import build.raft.app.TASK_PENDING_CONVERSATION_PAGE
import build.raft.app.members.MEMBERS_PAGE
import build.raft.app.members.MEMBERS_SMOKE_PAGE
import build.raft.app.members.MEMBER_DETAIL_PAGE
import build.raft.app.settings.APP_UPDATE_PAGE
import build.raft.app.settings.AUTH_CHOOSE_SERVER_PAGE
import build.raft.app.settings.BOTTOM_TAB_BAR_SMOKE_PAGE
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
import build.raft.app.settings.SETTINGS_TAB_BAR_SMOKE_PAGE
import build.raft.app.settings.SETTINGS_WEB_VIEW_PAGE
import build.raft.app.settings.SETTINGS_WEB_VIEW_SURFACE
import build.raft.app.settings.SettingsWebViewSurface
import build.raft.app.shell.RAFT_APP_SHELL_SERVER_PAGE
import build.raft.app.shell.RAFT_CHILD_PAGE_HOST_SMOKE_PAGE
import build.raft.app.shell.RAFT_CHILD_PAGE_VISIBILITY_ACTIVE_PAGE
import build.raft.app.shell.RAFT_CHILD_PAGE_VISIBILITY_PROBE_PAGE
import build.raft.app.shell.RAFT_TAB_PAGER_PROBE_PAGE
import build.raft.app.thread.RAFT_MESSAGE_LINK_NOT_FOUND_PAGE
import build.raft.app.thread.RAFT_MESSAGE_LINK_PUBLIC_PREVIEW_PAGE
import build.raft.app.thread.THREAD_FORWARD_BUNDLE_PAGE
import build.raft.app.thread.THREAD_MEMBERS_PAGE
import build.raft.app.thread.THREAD_PAGE
import build.raft.app.thread.THREAD_SETTINGS_PAGE
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * Where a page is currently hosted in the adaptive layout (#proj-mobile:#774).
 *
 * Pages read [LocalRaftPaneContext] (never ad-hoc `inColumn` flags) to inherit top-bar navigation
 * chrome and top safe-area behavior consistently across phones, tablets, and desktop windows.
 */
enum class RaftPanePlacement {
    /** Full-window stack page (phone stack, pre-auth, or cross-server full-window destination). */
    FullWindow,

    /** Main section detail pane with a local sub-stack (Settings, Computers, etc.); not closable. */
    DetailSubStack,

    /** Closable supporting side column beside the active conversation or detail pane. */
    Supporting,

    /** Lightweight lightbox overlay above the current workspace without collapsing panes. */
    DialogLightbox,
}

/**
 * Target column/cell slot in `RaftPaneGrid` for a [RaftPagePresentation.Supporting] page.
 */
enum class RaftSupportingPaneSlot {
    /** Member / Agent profile cell in the trailing profile column (`profile`). */
    Profile,

    /** Channel details, member roster, or forwarded-bundle cell in the trailing column (`details`). */
    Details,

    /** Artifact viewer / in-app Raft App browser column (`artifact`). */
    Artifact,
}

/**
 * Typed wide-screen presentation contract for a registered page (#proj-mobile:#774).
 *
 * Every production page declares an explicit [RaftPagePresentation] in [raftPagePresentations] so
 * new pages cannot silently fall back to covering the wide navigation rail by accident.
 */
sealed interface RaftPagePresentation {
    val placement: RaftPanePlacement

    /** Opens in the active section's main detail area and pushes onto its local sub-stack. */
    data object DetailSubStack : RaftPagePresentation {
        override val placement: RaftPanePlacement = RaftPanePlacement.DetailSubStack
    }

    /** Opens in a closable supporting side column ([slot]) beside the main conversation/detail pane. */
    data class Supporting(val slot: RaftSupportingPaneSlot) : RaftPagePresentation {
        override val placement: RaftPanePlacement = RaftPanePlacement.Supporting
    }

    /** Opens as a lightweight lightbox overlay over the current workspace without folding panes. */
    data object DialogLightbox : RaftPagePresentation {
        override val placement: RaftPanePlacement = RaftPanePlacement.DialogLightbox
    }

    /** Opens as a full-window page (single-Activity Navigation 3 stack or pre-auth host Activity). */
    data object FullWindow : RaftPagePresentation {
        override val placement: RaftPanePlacement = RaftPanePlacement.FullWindow
    }
}

/**
 * Complete explicit [RaftPagePresentation] registry for all production `@Page` registrations
 * (43 production pages; smoke/probe fixtures live in [raftSmokeAndProbePageNames]).
 */
internal val raftPagePresentations: Map<String, RaftPagePresentation> =
    mapOf(
        // A. Shell root, pre-auth, and legacy standalone entries
        RAFT_APP_SHELL_PAGE to RaftPagePresentation.FullWindow,
        LOGIN_PAGE to RaftPagePresentation.FullWindow,
        AUTH_PROFILE_SETUP_PAGE to RaftPagePresentation.FullWindow,
        AUTH_CHOOSE_SERVER_PAGE to RaftPagePresentation.FullWindow,
        AUTH_ABOUT_PAGE to RaftPagePresentation.FullWindow,
        RAFT_APP_SHELL_CHILD_TAB_PAGE to RaftPagePresentation.FullWindow,
        RAFT_APP_SHELL_SERVER_PAGE to RaftPagePresentation.DetailSubStack,
        RAFT_HOME_PAGE to RaftPagePresentation.FullWindow,
        MEMBERS_PAGE to RaftPagePresentation.FullWindow,
        SETTINGS_HOME_PAGE to RaftPagePresentation.FullWindow,
        HOME_ACTIVITY_PAGE to RaftPagePresentation.FullWindow,
        // B. Conversations, tasks, files, and embedded Web/Artifact surfaces
        THREAD_PAGE to RaftPagePresentation.DetailSubStack,
        TASK_PENDING_CONVERSATION_PAGE to RaftPagePresentation.DetailSubStack,
        CHANNEL_SETTINGS_PAGE to RaftPagePresentation.Supporting(RaftSupportingPaneSlot.Details),
        THREAD_MEMBERS_PAGE to RaftPagePresentation.Supporting(RaftSupportingPaneSlot.Details),
        MEMBER_DETAIL_PAGE to RaftPagePresentation.Supporting(RaftSupportingPaneSlot.Profile),
        THREAD_SETTINGS_PAGE to RaftPagePresentation.DetailSubStack,
        THREAD_FORWARD_BUNDLE_PAGE to RaftPagePresentation.Supporting(RaftSupportingPaneSlot.Details),
        RAFT_FILE_PREVIEW_PAGE to RaftPagePresentation.DialogLightbox,
        RAFT_ARTIFACT_VIEWER_PAGE to RaftPagePresentation.Supporting(RaftSupportingPaneSlot.Artifact),
        RAFT_IN_APP_BROWSER_PAGE to RaftPagePresentation.Supporting(RaftSupportingPaneSlot.Artifact),
        RAFT_MESSAGE_LINK_NOT_FOUND_PAGE to RaftPagePresentation.FullWindow,
        RAFT_MESSAGE_LINK_PUBLIC_PREVIEW_PAGE to RaftPagePresentation.FullWindow,
        // C. Workspace destinations and cross-server flows
        HOME_SEARCH_PAGE to RaftPagePresentation.DetailSubStack,
        HOME_SAVED_PAGE to RaftPagePresentation.DetailSubStack,
        HOME_DRAFTS_PAGE to RaftPagePresentation.DetailSubStack,
        ARTIFACTS_HOME_PAGE to RaftPagePresentation.DetailSubStack,
        ASSISTANT_PAGE to RaftPagePresentation.DetailSubStack,
        AGENT_MIGRATION_LOG_PAGE to RaftPagePresentation.DetailSubStack,
        EXTERNAL_INVITE_PAGE to RaftPagePresentation.FullWindow,
        SERVER_JOIN_PAGE to RaftPagePresentation.FullWindow,
        // D. Settings, system, and developer tools
        SETTINGS_ACCOUNT_PAGE to RaftPagePresentation.DetailSubStack,
        SETTINGS_COMPUTERS_PAGE to RaftPagePresentation.DetailSubStack,
        SETTINGS_STORAGE_PAGE to RaftPagePresentation.DetailSubStack,
        SETTINGS_LABS_PAGE to RaftPagePresentation.DetailSubStack,
        SETTINGS_NATIVE_DETAIL_PAGE to RaftPagePresentation.DetailSubStack,
        SETTINGS_WEB_VIEW_PAGE to RaftPagePresentation.DetailSubStack,
        SETTINGS_FEEDBACK_TICKETS_PAGE to RaftPagePresentation.DetailSubStack,
        SETTINGS_HANDS_FEEDBACK_PAGE to RaftPagePresentation.DetailSubStack,
        RELEASE_NOTES_PAGE to RaftPagePresentation.DetailSubStack,
        APP_UPDATE_PAGE to RaftPagePresentation.DetailSubStack,
        RAFT_LUCIDE_ICON_GALLERY_PAGE to RaftPagePresentation.FullWindow,
        "router" to RaftPagePresentation.FullWindow,
    )

/**
 * Smoke and probe `@Page` registrations excluded from [raftPagePresentations]; every other entry
 * in `raftProductPageFactories` must declare an explicit [RaftPagePresentation].
 */
internal val raftSmokeAndProbePageNames: Set<String> =
    setOf(
        BOTTOM_TAB_BAR_SMOKE_PAGE,
        RAFT_CHILD_PAGE_HOST_SMOKE_PAGE,
        "compose_child_page_smoke_one",
        "compose_child_page_smoke_two",
        RAFT_CHILD_PAGE_VISIBILITY_ACTIVE_PAGE,
        "compose_child_page_visibility_inactive",
        RAFT_CHILD_PAGE_VISIBILITY_PROBE_PAGE,
        MEMBERS_SMOKE_PAGE,
        RAFT_PAGER_SCROLL_PROBE_PAGE,
        SETTINGS_TAB_BAR_SMOKE_PAGE,
        RAFT_TAB_PAGER_PROBE_PAGE,
        RAFT_TYPOGRAPHY_PROBE_PAGE,
    )

/**
 * Resolves the wide-screen [RaftPagePresentation] for [pageName] and optional launch [pageData].
 *
 * Handles the two route-parameter-dependent presentations called out in `#proj-mobile:#774`:
 * - [SETTINGS_WEB_VIEW_PAGE] with `settingsWebViewSurface == "onboarding"` is always [RaftPagePresentation.FullWindow].
 * - [RAFT_IN_APP_BROWSER_PAGE] opened for an outbound external link (`raftInAppBrowserOutbound == true`)
 *   is [RaftPagePresentation.FullWindow], whereas in-app Raft Apps present in [RaftSupportingPaneSlot.Artifact].
 */
fun raftPagePresentation(
    pageName: String,
    pageData: JsonObject = JsonObject(emptyMap()),
): RaftPagePresentation {
    if (pageName == SETTINGS_WEB_VIEW_PAGE) {
        val surface = (pageData[SETTINGS_WEB_VIEW_SURFACE] as? JsonPrimitive)?.contentOrNull?.trim()
        if (surface == SettingsWebViewSurface.Onboarding.diagnosticsName) {
            return RaftPagePresentation.FullWindow
        }
    }
    if (pageName == RAFT_IN_APP_BROWSER_PAGE) {
        val outbound = (pageData[RAFT_IN_APP_BROWSER_OUTBOUND_KEY] as? JsonPrimitive)?.booleanOrNull == true
        if (outbound) {
            return RaftPagePresentation.FullWindow
        }
    }
    return raftPagePresentations[pageName] ?: RaftPagePresentation.FullWindow
}
