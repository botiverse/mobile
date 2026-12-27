package build.raft.app.shell

import build.raft.app.HomeDestinationActivity
import build.raft.app.HomeDestinationDrafts
import build.raft.app.HomeDestinationSaved
import build.raft.app.HomeDestinationSearch
import build.raft.app.MemberDetailIdentity
import build.raft.app.RaftAdaptiveDetailIdentity
import build.raft.app.WireThreadLaunchPayload
import build.raft.app.data.ArtifactLinkTarget
import build.raft.app.data.RaftCollapsibleColumn
import build.raft.app.raftAppShellLaunchTab
import build.raft.app.settings.AppShellForegroundResumePlan
import build.raft.app.settings.AppShellRailAppsKey
import build.raft.app.settings.AppShellRailArtifactsKey
import build.raft.app.settings.AppShellRailAssistantKey
import build.raft.app.settings.AppShellRailComputersKey
import build.raft.app.settings.AppShellRailDraftsKey
import build.raft.app.settings.AppShellRailSavedKey
import build.raft.app.settings.AppShellRailSearchKey
import build.raft.app.settings.appShellDmsTabShowsDetail

/**
 * Retained top-level app-shell tab identities (`selectedTab` keys in `retainedAppShellTabKeys`).
 *
 * Each entry owns a stable wire key ([tabKey]) shared with launch params (`slockInitialTab`),
 * `RaftAppDestination.id`, and wide-screen history entries.
 */
internal enum class RaftShellTab(val tabKey: String) {
    Home("home"),
    Activity("activity"),
    Tasks("tasks"),
    Search(AppShellSearchTabKey),
    Members("members"),
    Settings("settings"),
    More(AppShellServerTabKey),
    Dms("dms"),
    Artifacts(RaftAppDestination.Artifacts.id),
    Computers(RaftAppDestination.Computers.id),
    Apps(RaftAppDestination.Apps.id),
    ;

    fun toDestination(conversationId: String? = null): RaftShellDestination.Tab =
        when (this) {
            Home -> RaftShellDestination.Home(conversationId = conversationId?.trim()?.takeIf(String::isNotBlank))
            Activity -> RaftShellDestination.Activity
            Tasks -> RaftShellDestination.Tasks
            Search -> RaftShellDestination.SearchTab
            Members -> RaftShellDestination.Members
            Settings -> RaftShellDestination.Settings
            More -> RaftShellDestination.More
            Dms -> RaftShellDestination.Dms
            Artifacts -> RaftShellDestination.PromotedArtifacts
            Computers -> RaftShellDestination.PromotedComputers
            Apps -> RaftShellDestination.PromotedApps
        }

    companion object {
        fun fromTabKeyOrNull(raw: String?): RaftShellTab? {
            val clean = raw?.trim().orEmpty()
            return entries.firstOrNull { it.tabKey == clean }
        }

        fun fromRetainedTabKey(raw: String?): RaftShellTab =
            fromTabKeyOrNull(raw) ?: Home

        /** Resolves `slockInitialTab` / deep-link tab keys including legacy Activity aliases. */
        fun fromLaunchTab(raw: String?): RaftShellTab =
            fromRetainedTabKey(raftAppShellLaunchTab(raw))
    }
}

/**
 * Secondary destinations scoped under the Home tab (`SharedHomeShellState.destination` /
 * `HomeSecondaryRouter`).
 */
internal enum class RaftShellHomeSecondary(val destinationKey: String) {
    Search(HomeDestinationSearch),
    Activity(HomeDestinationActivity),
    Saved(HomeDestinationSaved),
    Drafts(HomeDestinationDrafts),
    ;

    companion object {
        fun fromKeyOrNull(raw: String?): RaftShellHomeSecondary? {
            val clean = raw?.trim().orEmpty()
            return entries.firstOrNull { it.destinationKey == clean }
        }
    }
}

/**
 * Wide-screen rail inline destinations (`railInlineSecondaryDestination` keys).
 *
 * - List panes ([isListPane] == true): Search, Saved, Drafts — render an inline list column beside
 *   the shared adaptive conversation detail slot (`adaptiveSplitListDetail`).
 * - Content pages ([isContentPage] == true): Computers, Apps, Artifacts, Assistant — render their
 *   own content area beside the wide rail and highlight [railDestinationId].
 */
internal enum class RaftShellRailInline(
    val inlineKey: String,
    val isListPane: Boolean,
    val railDestinationId: String?,
    val listHomeSecondary: RaftShellHomeSecondary? = null,
) {
    Search(
        inlineKey = AppShellRailSearchKey,
        isListPane = true,
        railDestinationId = null,
        listHomeSecondary = RaftShellHomeSecondary.Search,
    ),
    Saved(
        inlineKey = AppShellRailSavedKey,
        isListPane = true,
        railDestinationId = null,
        listHomeSecondary = RaftShellHomeSecondary.Saved,
    ),
    Drafts(
        inlineKey = AppShellRailDraftsKey,
        isListPane = true,
        railDestinationId = null,
        listHomeSecondary = RaftShellHomeSecondary.Drafts,
    ),
    Computers(
        inlineKey = AppShellRailComputersKey,
        isListPane = false,
        railDestinationId = RaftAppDestination.Computers.id,
    ),
    Apps(
        inlineKey = AppShellRailAppsKey,
        isListPane = false,
        railDestinationId = RaftAppDestination.Apps.id,
    ),
    Artifacts(
        inlineKey = AppShellRailArtifactsKey,
        isListPane = false,
        railDestinationId = RaftAppDestination.Artifacts.id,
    ),
    Assistant(
        inlineKey = AppShellRailAssistantKey,
        isListPane = false,
        railDestinationId = RaftAppDestination.Assistant.id,
    ),
    ;

    val isContentPage: Boolean
        get() = !isListPane

    fun toDestination(hostTab: RaftShellTab = RaftShellTab.Home): RaftShellDestination.RailInline =
        when (this) {
            Search -> RaftShellDestination.RailSearch(hostTab)
            Saved -> RaftShellDestination.RailSaved(hostTab)
            Drafts -> RaftShellDestination.RailDrafts(hostTab)
            Computers -> RaftShellDestination.RailComputers(hostTab)
            Apps -> RaftShellDestination.RailApps(hostTab)
            Artifacts -> RaftShellDestination.RailArtifacts(hostTab)
            Assistant -> RaftShellDestination.RailAssistant(hostTab)
        }

    companion object {
        fun fromInlineKeyOrNull(raw: String?): RaftShellRailInline? {
            val clean = raw?.trim().orEmpty()
            return entries.firstOrNull { it.inlineKey == clean }
        }

        fun fromRailAppDestinationOrNull(destination: RaftAppDestination?): RaftShellRailInline? =
            when (destination) {
                RaftAppDestination.Computers -> Computers
                RaftAppDestination.Apps -> Apps
                RaftAppDestination.Artifacts -> Artifacts
                RaftAppDestination.Assistant -> Assistant
                else -> null
            }

        /** Phone tab that moves onto an inline rail destination when the window widens to the rail. */
        fun fromNarrowTabOnWidenOrNull(tab: RaftShellTab): RaftShellRailInline? =
            when (tab) {
                RaftShellTab.Search -> Search
                RaftShellTab.Artifacts -> Artifacts
                RaftShellTab.Computers -> Computers
                RaftShellTab.Apps -> Apps
                else -> null
            }
    }
}

/**
 * Single typed destination model for the Raft App Shell (`#proj-mobile:#774` PR 3).
 *
 * Converges the previously split `selectedTab`, `selectedHomeDestination`, and
 * `railInlineSecondaryDestination` states into one sealed hierarchy so contradictory dual-state
 * combinations cannot arise, state transitions are pure and unit-testable, and PR 4
 * (`RaftPaneNavDisplay` for Settings and Computers) can mount per-destination right-pane Nav3
 * sub-stacks without string bypass state.
 */
internal sealed interface RaftShellDestination {
    /** Underlying retained shell tab (`selectedTab` projection). */
    val activeTab: RaftShellTab

    /** Stable wire key of [activeTab] (`selectedTab`). */
    val activeTabKey: String
        get() = activeTab.tabKey

    /** Home-scoped secondary destination key (`selectedHomeDestination`), non-null only for [HomeSecondary]. */
    val homeDestination: String?
        get() = null

    /** Typed Home secondary destination when [HomeSecondary] matches a known route, else null. */
    val homeSecondary: RaftShellHomeSecondary?
        get() = null

    /** Active wide-rail inline destination, non-null only for [RailInline]. */
    val railInline: RaftShellRailInline?
        get() = null

    /** Wire key of [railInline] (`railInlineSecondaryDestination`), or null. */
    val railSecondaryDestination: String?
        get() = railInline?.inlineKey

    /** True while a wide-rail inline list pane (Search, Saved, Drafts) owns the middle column. */
    val isRailInlineListPane: Boolean
        get() = railInline?.isListPane == true

    /** True while a wide-rail inline content page (Computers, Apps, Artifacts, Assistant) owns the content area. */
    val isRailInlineContentPage: Boolean
        get() = railInline?.isContentPage == true

    /** Home secondary router key for a rail inline list pane (`search` / `saved` / `drafts`), or null. */
    val railInlineListHomeDestination: String?
        get() = railInline?.listHomeSecondary?.destinationKey

    /** Rail entry id highlighted by an inline content page (`computers` / `apps` / `artifacts` / `assistant`), or null. */
    val railInlinePageRailId: String?
        get() = railInline?.railDestinationId

    /** Surface key recorded in wide-screen navigation history (`RaftWideNavEntry.surface`), or null if unrecordable. */
    val wideHistorySurface: String?
        get() = railSecondaryDestination ?: activeTabKey

    /** True only when Chat/Home root itself is showing (no Home secondary page and no rail inline cover). */
    val isChatDetailShown: Boolean
        get() = this is Home

    /** Active conversation id tracked on [Home], or null on other destinations. */
    val activeConversationId: String?
        get() = (this as? Home)?.conversationId

    /** Refresh target key consumed by `AppShellVisibleRefreshGate`. */
    val refreshTarget: String
        get() = "$activeTabKey:${homeDestination.orEmpty()}"

    /** True when the shell is on Settings/More or an inline Settings-family rail page (Computers/Apps). */
    val isOnSettingsSurface: Boolean
        get() =
            activeTab == RaftShellTab.Settings ||
                activeTab == RaftShellTab.More ||
                railInline == RaftShellRailInline.Computers ||
                railInline == RaftShellRailInline.Apps

    /** Primary top-level shell tab destination (no Home secondary route and no rail inline cover). */
    sealed interface Tab : RaftShellDestination

    /** Chat / Home tab, optionally tracking the active Home conversation id. */
    data class Home(val conversationId: String? = null) : Tab {
        override val activeTab: RaftShellTab = RaftShellTab.Home
    }

    data object Activity : Tab {
        override val activeTab: RaftShellTab = RaftShellTab.Activity
    }

    data object Tasks : Tab {
        override val activeTab: RaftShellTab = RaftShellTab.Tasks
    }

    /** Phone bottom-bar Search tab (widens to [RailSearch]). */
    data object SearchTab : Tab {
        override val activeTab: RaftShellTab = RaftShellTab.Search
    }

    data object Members : Tab {
        override val activeTab: RaftShellTab = RaftShellTab.Members
    }

    /** Wide-rail Settings root (narrows to [More]). */
    data object Settings : Tab {
        override val activeTab: RaftShellTab = RaftShellTab.Settings
    }

    /** Compact phone Settings / More root (widens to [Settings]). */
    data object More : Tab {
        override val activeTab: RaftShellTab = RaftShellTab.More
    }

    /** Legacy retained DMs tab. */
    data object Dms : Tab {
        override val activeTab: RaftShellTab = RaftShellTab.Dms
    }

    /** Promoted phone bottom-bar Artifacts tab (widens to [RailArtifacts]). */
    data object PromotedArtifacts : Tab {
        override val activeTab: RaftShellTab = RaftShellTab.Artifacts
    }

    /** Promoted phone bottom-bar Computers tab (widens to [RailComputers]). */
    data object PromotedComputers : Tab {
        override val activeTab: RaftShellTab = RaftShellTab.Computers
    }

    /** Promoted phone bottom-bar Apps tab (widens to [RailApps]). */
    data object PromotedApps : Tab {
        override val activeTab: RaftShellTab = RaftShellTab.Apps
    }

    /**
     * Secondary destination hosted over [Home] (`SharedHomeShellState.destination`).
     * Mutually exclusive with [RailInline] and non-Home tabs.
     */
    data class HomeSecondary(
        override val homeSecondary: RaftShellHomeSecondary?,
        val rawDestinationKey: String = homeSecondary?.destinationKey.orEmpty(),
    ) : RaftShellDestination {
        override val activeTab: RaftShellTab = RaftShellTab.Home
        override val homeDestination: String = rawDestinationKey
        override val wideHistorySurface: String? = null
    }

    /**
     * Wide-rail inline destination covering the shell's middle/content area while retaining
     * [hostTab] so closing it returns to the tab underneath (e.g. Activity -> RailSearch -> Back -> Activity).
     */
    sealed interface RailInline : RaftShellDestination {
        val hostTab: RaftShellTab
        override val activeTab: RaftShellTab
            get() = hostTab
        override val railInline: RaftShellRailInline
    }

    data class RailSearch(override val hostTab: RaftShellTab = RaftShellTab.Home) : RailInline {
        override val railInline: RaftShellRailInline = RaftShellRailInline.Search
    }

    data class RailSaved(override val hostTab: RaftShellTab = RaftShellTab.Home) : RailInline {
        override val railInline: RaftShellRailInline = RaftShellRailInline.Saved
    }

    data class RailDrafts(override val hostTab: RaftShellTab = RaftShellTab.Home) : RailInline {
        override val railInline: RaftShellRailInline = RaftShellRailInline.Drafts
    }

    data class RailComputers(override val hostTab: RaftShellTab = RaftShellTab.Home) : RailInline {
        override val railInline: RaftShellRailInline = RaftShellRailInline.Computers
    }

    data class RailApps(override val hostTab: RaftShellTab = RaftShellTab.Home) : RailInline {
        override val railInline: RaftShellRailInline = RaftShellRailInline.Apps
    }

    data class RailArtifacts(override val hostTab: RaftShellTab = RaftShellTab.Home) : RailInline {
        override val railInline: RaftShellRailInline = RaftShellRailInline.Artifacts
    }

    data class RailAssistant(override val hostTab: RaftShellTab = RaftShellTab.Home) : RailInline {
        override val railInline: RaftShellRailInline = RaftShellRailInline.Assistant
    }

    // -------------------------------------------------------------------------
    // Pure state transitions
    // -------------------------------------------------------------------------

    /** Selects a top-level shell tab, clearing any active rail inline or Home secondary destination. */
    fun selectTab(tab: RaftShellTab): Tab = tab.toDestination()

    /** Selects a top-level shell tab by wire key (clamping unknown keys to [Home]). */
    fun selectTabKey(rawTabKey: String): Tab = selectTab(RaftShellTab.fromRetainedTabKey(rawTabKey))

    /** Updates the active conversation id when on [Home]; leaves all other destinations unchanged. */
    fun selectConversation(conversationId: String?): RaftShellDestination =
        when (this) {
            is Home -> copy(conversationId = conversationId?.trim()?.takeIf(String::isNotBlank))
            else -> this
        }

    /**
     * Opens a Home secondary destination: Activity promotes directly to the top-level [Activity]
     * tab, while Search/Saved/Drafts enter [HomeSecondary].
     */
    fun openHomeSecondary(secondary: RaftShellHomeSecondary): RaftShellDestination =
        when (secondary) {
            RaftShellHomeSecondary.Activity -> Activity
            else -> HomeSecondary(homeSecondary = secondary, rawDestinationKey = secondary.destinationKey)
        }

    /** Closes an active [HomeSecondary] destination back to [Home]; no-op elsewhere. */
    fun closeHomeSecondary(): RaftShellDestination =
        when (this) {
            is HomeSecondary -> Home()
            else -> this
        }

    /** Opens a wide-rail inline destination over the current [activeTab] as its return host. */
    fun openRailInline(inline: RaftShellRailInline): RailInline =
        inline.toDestination(hostTab = activeTab)

    /** Opens a wide-rail inline destination by wire key, or returns null when unrecognized. */
    fun openRailInlineKey(rawInlineKey: String): RailInline? =
        RaftShellRailInline.fromInlineKeyOrNull(rawInlineKey)?.let(::openRailInline)

    /** Closes any active [RailInline] destination, returning to its underlying [RailInline.hostTab]. */
    fun closeRailInline(): RaftShellDestination =
        when (this) {
            is RailInline -> hostTab.toDestination()
            else -> this
        }

    /** Closes an active [RailInline] only when it matches [inline] (e.g. feature flag turned off). */
    fun closeRailInlineIf(inline: RaftShellRailInline): RaftShellDestination =
        if (railInline == inline) closeRailInline() else this

    /**
     * Projects `SharedHomeShellState` (`homeDestination`, `conversationId`) onto this shell
     * destination. Non-Home tabs and active [RailInline] covers ignore stale Home store state.
     */
    fun withHomeState(
        homeDestination: String?,
        conversationId: String? = null,
    ): RaftShellDestination {
        val cleanHomeDest = homeDestination?.trim()?.takeIf(String::isNotEmpty)
        val cleanConversationId = conversationId?.trim()?.takeIf(String::isNotBlank)
        return when (this) {
            is Home ->
                if (cleanHomeDest != null) {
                    HomeSecondary(
                        homeSecondary = RaftShellHomeSecondary.fromKeyOrNull(cleanHomeDest),
                        rawDestinationKey = cleanHomeDest,
                    )
                } else {
                    if (this.conversationId == cleanConversationId) this else copy(conversationId = cleanConversationId)
                }
            is HomeSecondary ->
                if (cleanHomeDest == null) {
                    Home(conversationId = cleanConversationId)
                } else if (rawDestinationKey == cleanHomeDest) {
                    this
                } else {
                    HomeSecondary(
                        homeSecondary = RaftShellHomeSecondary.fromKeyOrNull(cleanHomeDest),
                        rawDestinationKey = cleanHomeDest,
                    )
                }
            else -> this
        }
    }

    /**
     * Narrow ↔ wide layout continuity transition:
     * - Phone Search or promoted phone page tabs (`artifacts`, `computers`, `apps`) move to their
     *   wide-rail inline equivalents over [RaftShellTab.Home] when [leftRailDrawn] is true.
     * - Settings root adapts between wide [Settings] and compact [More] according to [navRailActive].
     * - Active [RailInline] destinations stay intact across transient width resizes (they are
     *   cleared explicitly via [closeRailInline] when desktop mode turns off).
     */
    fun adaptForLayout(
        navRailActive: Boolean,
        leftRailDrawn: Boolean = navRailActive,
    ): RaftShellDestination {
        if (this is RailInline) return this
        if (leftRailDrawn) {
            RaftShellRailInline.fromNarrowTabOnWidenOrNull(activeTab)?.let { inline ->
                return inline.toDestination(hostTab = RaftShellTab.Home)
            }
        }
        return when {
            !navRailActive && this is Settings -> More
            navRailActive && this is More -> Settings
            else -> this
        }
    }

    /**
     * Clamps disallowed tab selections back to [Home] while leaving active [RailInline] covers
     * untouched so dismissing an inline cover (e.g. Activity + Search) never strands its host tab.
     */
    fun clampToAllowedTabs(allowedTabKeys: Collection<String>): RaftShellDestination =
        when {
            this is RailInline -> this
            activeTabKey in allowedTabKeys -> this
            else -> Home()
        }

    /**
     * Restores a wide-screen history entry's [surface]: rail inline keys reopen over the current
     * [activeTab], while tab surfaces switch to that tab (clearing any inline cover or Home
     * secondary destination).
     */
    fun restoreWideHistorySurface(surface: String): RaftShellDestination =
        RaftShellRailInline.fromInlineKeyOrNull(surface)?.let(::openRailInline) ?: selectTabKey(surface)

    /** Resets shell navigation state on auth/session reset. */
    fun resetForSession(): Tab = Home()

    // -------------------------------------------------------------------------
    // Pure projections & policy queries
    // -------------------------------------------------------------------------

    /**
     * Inline rail selection id passed into `appShellRailTabs` (`""` while a mobile App tab overlay
     * is visible so no built-in rail entry wears selection, `rail_search` while inline Search is
     * open, or the inline page's rail id for Computers / Apps / Artifacts / Assistant).
     */
    fun effectiveRailInlinePageId(mobileAppTabOverlayVisible: Boolean = false): String? =
        when {
            mobileAppTabOverlayVisible -> ""
            this is RailSearch -> AppShellRailSearchKey
            else -> railInlinePageRailId
        }

    /** Effective selected key highlighted by the wide navigation rail. */
    fun effectiveRailSelectedKey(mobileAppTabOverlayVisible: Boolean = false): String =
        effectiveRailInlinePageId(mobileAppTabOverlayVisible) ?: activeTabKey

    /** Whether the shared adaptive conversation detail slot is hosted and visible for this destination. */
    fun sharedDetailSurfaceVisible(
        pageVisible: Boolean,
        tasksDetailColumnOpen: Boolean = false,
    ): Boolean =
        pageVisible &&
            when (this) {
                is Home, Activity, Dms -> true
                Tasks -> tasksDetailColumnOpen
                is RailInline -> railInline.isListPane
                else -> false
            }

    /**
     * Two-step Back contract: while a rail surface (Activity, DMs, open Tasks column, or inline
     * list pane such as Search/Saved/Drafts) displays a shared detail selection, Back dismisses the
     * detail first before exiting the destination.
     */
    fun backDismissesDetailFirst(
        selectionPresent: Boolean,
        tasksDetailColumnOpen: Boolean = false,
    ): Boolean =
        selectionPresent &&
            when (this) {
                Activity, Dms -> true
                Tasks -> tasksDetailColumnOpen
                is RailInline -> railInline.isListPane
                else -> false
            }

    /** Whether the wide Tasks tab may host a pending-task right column. */
    fun tasksPendingColumnAllowed(
        desktopModeOnLargeScreen: Boolean,
        dualPane: Boolean,
    ): Boolean =
        desktopModeOnLargeScreen &&
            dualPane &&
            this is Tasks

    /** Whether the phone bottom tab bar should be mounted for this destination. */
    fun bottomTabsVisible(
        navRailActive: Boolean = false,
        phoneTabKeys: List<String> = AppShellPhoneBottomBarKeys,
    ): Boolean =
        when (this) {
            is Home -> true
            is HomeSecondary -> homeSecondary != null
            else -> appShellMoreChildBackTarget(activeTabKey, navRailActive, phoneTabKeys = phoneTabKeys) == null
        }

    /** Which sidebar/list column the rail collapse toggle operates on, or null when none applies. */
    fun collapsibleColumn(navRailActive: Boolean): RaftCollapsibleColumn? {
        if (!navRailActive || this is RailInline) return null
        return when (this) {
            is Home -> RaftCollapsibleColumn.Sidebar
            Settings, More -> RaftCollapsibleColumn.Sidebar
            Activity -> RaftCollapsibleColumn.ActivityList
            else -> null
        }
    }

    /** Allowlisted nav-transition trace surface (`mobile.frames.nav_transition`). */
    fun traceSurface(mobileAppTabVisible: Boolean = false): String {
        if (mobileAppTabVisible) return "app_tab"
        return when (this) {
            is Home -> "home"
            Activity -> "activity"
            Tasks -> "tasks"
            SearchTab, is RailSearch -> "search"
            Members -> "members"
            Settings -> "settings"
            More -> "more"
            Dms -> "other"
            PromotedArtifacts, is RailArtifacts -> "artifacts"
            PromotedComputers, is RailComputers -> "computers"
            PromotedApps, is RailApps -> "apps"
            is RailSaved -> "saved"
            is RailDrafts -> "drafts"
            is RailAssistant -> "assistant"
            is HomeSecondary ->
                when (homeSecondary) {
                    RaftShellHomeSecondary.Activity -> "activity"
                    RaftShellHomeSecondary.Saved -> "saved"
                    RaftShellHomeSecondary.Search -> "search"
                    RaftShellHomeSecondary.Drafts -> "drafts"
                    null -> "other"
                }
        }
    }

    /** Foreground-resume refresh plan for this destination. */
    fun foregroundResumePlan(pageVisible: Boolean): AppShellForegroundResumePlan? {
        if (!pageVisible) return null
        return when (this) {
            is Home ->
                AppShellForegroundResumePlan(
                    refreshVisibleRoute = true,
                    refreshActivityUnreadSummary = true,
                    refreshServerMembers = true,
                )
            is HomeSecondary ->
                when (homeSecondary) {
                    RaftShellHomeSecondary.Activity ->
                        AppShellForegroundResumePlan(
                            refreshVisibleRoute = true,
                            refreshActivityUnreadSummary = false,
                            refreshServerMembers = false,
                        )
                    else -> null
                }
            is RailInline ->
                // Preserves historical behavior where foregroundResumePlan inspects underlying activeTab.
                activeTab.toDestination().foregroundResumePlan(pageVisible = true)
            else ->
                AppShellForegroundResumePlan(
                    refreshVisibleRoute = true,
                    refreshActivityUnreadSummary = false,
                    refreshServerMembers = false,
                )
        }
    }

    /** Foreground-banner suppression conversation key (only active when [Home] itself is visible). */
    fun visibleForegroundConversationKey(selectedConversationId: String?): String? =
        selectedConversationId
            ?.takeIf { it.isNotBlank() }
            ?.takeIf { this is Home }

    /**
     * Maps this destination plus live detail panes to a [RaftWideNavEntry] for wide-screen
     * Back/Forward history, or null when unrecordable (no server yet, or a [HomeSecondary] cover).
     */
    fun toWideNavEntry(
        serverId: String?,
        tasksDetailColumnOpen: Boolean,
        conversation: RaftAdaptiveDetailIdentity?,
        conversationRoute: WireThreadLaunchPayload?,
        member: MemberDetailIdentity?,
        activityArtifact: ArtifactLinkTarget? = null,
    ): RaftWideNavEntry? {
        val server = serverId?.trim()?.takeIf(String::isNotBlank) ?: return null
        val surface = wideHistorySurface ?: return null
        val sharedDetailShows =
            sharedDetailSurfaceVisible(
                pageVisible = true,
                tasksDetailColumnOpen = tasksDetailColumnOpen,
            ) &&
                (surface != "dms" || appShellDmsTabShowsDetail(conversation?.surfaceKind, conversationRoute?.parentSurfaceKind))
        val detail =
            when {
                surface == "members" -> member?.let(RaftWideNavDetail::Member)
                surface == "activity" && activityArtifact != null -> RaftWideNavDetail.Artifact(activityArtifact)
                sharedDetailShows && conversation != null && conversation.serverId == server && conversationRoute != null ->
                    RaftWideNavDetail.Conversation(conversation, conversationRoute.toRaftWideNavRoute())
                else -> null
            }
        return RaftWideNavEntry(serverId = server, surface = surface, detail = detail)
    }

    companion object {
        /** Resolves `slockInitialTab` launch selection into a typed [Tab]. */
        fun fromLaunchTab(rawTab: String?): Tab =
            RaftShellTab.fromLaunchTab(rawTab).toDestination()

        /**
         * Resolves a deep-link or `slockClearToShellRoot` target tab into a typed [Tab]:
         * - Explicit non-blank [rawTab]: switches cleanly to that launch tab (including Activity aliases).
         * - Blank [rawTab] with [clearToShellRoot] == true: lands cleanly on [Home].
         * - Blank [rawTab] with [clearToShellRoot] == false: stays on [current]'s underlying tab
         *   while clearing any rail inline or Home secondary cover.
         */
        fun fromDeepLinkTab(
            rawTab: String?,
            current: RaftShellDestination = Home(),
            clearToShellRoot: Boolean = false,
        ): Tab =
            when {
                !rawTab.isNullOrBlank() -> fromLaunchTab(rawTab)
                clearToShellRoot -> Home()
                else -> current.activeTab.toDestination()
            }

        /**
         * Projects legacy split string states (`selectedTab`, `selectedHomeDestination`,
         * `railInlineSecondaryDestination`) into a single [RaftShellDestination] with exact
         * historical precedence:
         * 1. Recognized [railInlineSecondaryDestination] wins over both Home secondary and tab,
         *    keeping the underlying retained tab as `hostTab`.
         * 2. Non-blank [selectedHomeDestination] applies only when the retained tab is `"home"`.
         * 3. Otherwise resolves to the retained primary [Tab].
         */
        fun fromLegacy(
            selectedTab: String?,
            selectedHomeDestination: String? = null,
            railInlineSecondaryDestination: String? = null,
            conversationId: String? = null,
        ): RaftShellDestination {
            val hostTab = RaftShellTab.fromRetainedTabKey(selectedTab)
            RaftShellRailInline.fromInlineKeyOrNull(railInlineSecondaryDestination)?.let { inline ->
                return inline.toDestination(hostTab = hostTab)
            }
            val base: RaftShellDestination = hostTab.toDestination(conversationId = conversationId)
            return base.withHomeState(
                homeDestination = selectedHomeDestination,
                conversationId = conversationId,
            )
        }
    }
}
