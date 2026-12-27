package build.raft.app.shell

import build.raft.app.HomeDestinationActivity
import build.raft.app.HomeDestinationDrafts
import build.raft.app.HomeDestinationSaved
import build.raft.app.HomeDestinationSearch
import build.raft.app.MemberDetailIdentity
import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.WireThreadLaunchPayload
import build.raft.app.data.ArtifactLinkTarget
import build.raft.app.data.RaftCollapsibleColumn
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.nav.appShellTraceSurfaceOf
import build.raft.app.settings.AppShellForegroundResumePlan
import build.raft.app.settings.AppShellRailAppsKey
import build.raft.app.settings.AppShellRailArtifactsKey
import build.raft.app.settings.AppShellRailAssistantKey
import build.raft.app.settings.AppShellRailComputersKey
import build.raft.app.settings.AppShellRailDraftsKey
import build.raft.app.settings.AppShellRailSavedKey
import build.raft.app.settings.AppShellRailSearchKey
import build.raft.app.settings.HOME_ACTIVITY_PAGE
import build.raft.app.settings.appShellBottomTabsVisible
import build.raft.app.settings.appShellForegroundResumePlan
import build.raft.app.settings.appShellRailInlinePageKey
import build.raft.app.settings.appShellRailInlinePageRailId
import build.raft.app.settings.appShellRailSurfaceBackDismissesDetailFirst
import build.raft.app.settings.appShellSharedDetailSurfaceVisible
import build.raft.app.settings.appShellTasksPendingColumnAllowed
import build.raft.app.settings.retainedAppShellTabKeys
import build.raft.app.toRaftAdaptiveDetailIdentity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RaftShellDestinationTest {
    private fun conversationRoute(
        id: String,
        kind: String = RaftThreadSurfaceKind.Channel,
        parentKind: String? = null,
    ): WireThreadLaunchPayload =
        WireThreadLaunchPayload(
            surfaceKind = kind,
            parentSurfaceKind = parentKind,
            threadId = id,
            sourceThreadId = id,
        )

    @Test
    fun allRetainedTabKeysRoundTripThroughRaftShellTabAndDestination() {
        val expectedKeys = retainedAppShellTabKeys.distinct()
        assertEquals(expectedKeys.toSet(), RaftShellTab.entries.map { it.tabKey }.toSet())
        expectedKeys.forEach { key ->
            val tab = assertNotNull(RaftShellTab.fromTabKeyOrNull(key), "Expected tab for $key")
            val destination = tab.toDestination()
            assertEquals(tab, destination.activeTab)
            assertEquals(key, destination.activeTabKey)
            assertNull(destination.homeDestination)
            assertNull(destination.railInline)
            assertNull(destination.railSecondaryDestination)
            assertEquals(key, destination.wideHistorySurface)
        }
        assertEquals(RaftShellTab.Home, RaftShellTab.fromRetainedTabKey("unknown"))
        assertEquals(RaftShellTab.Home, RaftShellTab.fromRetainedTabKey(null))
    }

    @Test
    fun launchTabAndDeepLinkResolutionHandlesActivityAliasesAndClearToShellRoot() {
        assertEquals(RaftShellDestination.Home(), RaftShellDestination.fromLaunchTab(null))
        assertEquals(RaftShellDestination.Home(), RaftShellDestination.fromLaunchTab(""))
        assertEquals(RaftShellDestination.Home(), RaftShellDestination.fromLaunchTab("unknown"))
        assertEquals(RaftShellDestination.Activity, RaftShellDestination.fromLaunchTab("activity"))
        assertEquals(RaftShellDestination.Activity, RaftShellDestination.fromLaunchTab("inbox"))
        assertEquals(RaftShellDestination.Activity, RaftShellDestination.fromLaunchTab("home_activity"))
        assertEquals(RaftShellDestination.Activity, RaftShellDestination.fromLaunchTab(HOME_ACTIVITY_PAGE))
        assertEquals(RaftShellDestination.Tasks, RaftShellDestination.fromLaunchTab("tasks"))
        assertEquals(RaftShellDestination.Settings, RaftShellDestination.fromLaunchTab("settings"))
        assertEquals(RaftShellDestination.More, RaftShellDestination.fromLaunchTab("more"))
        assertEquals(RaftShellDestination.SearchTab, RaftShellDestination.fromLaunchTab("search"))
        assertEquals(RaftShellDestination.Members, RaftShellDestination.fromLaunchTab("members"))
        assertEquals(RaftShellDestination.PromotedArtifacts, RaftShellDestination.fromLaunchTab("artifacts"))
        assertEquals(RaftShellDestination.PromotedComputers, RaftShellDestination.fromLaunchTab("computers"))
        assertEquals(RaftShellDestination.PromotedApps, RaftShellDestination.fromLaunchTab("apps"))

        assertEquals(
            RaftShellDestination.Home(),
            RaftShellDestination.fromDeepLinkTab(
                rawTab = null,
                current = RaftShellDestination.Tasks,
                clearToShellRoot = true,
            ),
        )
        assertEquals(
            RaftShellDestination.Tasks,
            RaftShellDestination.fromDeepLinkTab(
                rawTab = null,
                current = RaftShellDestination.RailSearch(hostTab = RaftShellTab.Tasks),
                clearToShellRoot = false,
            ),
        )
        assertEquals(
            RaftShellDestination.Activity,
            RaftShellDestination.fromDeepLinkTab(rawTab = "inbox", clearToShellRoot = true),
        )
        assertEquals(
            RaftShellDestination.Settings,
            RaftShellDestination.fromDeepLinkTab(rawTab = "settings", clearToShellRoot = true),
        )
    }

    @Test
    fun tabAndSecondaryMutualExclusionPreventsContradictoryState() {
        // Opening a rail inline over Activity preserves Activity as hostTab and closes back to Activity.
        val railSearchOverActivity = RaftShellDestination.Activity.openRailInline(RaftShellRailInline.Search)
        assertEquals(RaftShellDestination.RailSearch(hostTab = RaftShellTab.Activity), railSearchOverActivity)
        assertEquals(RaftShellTab.Activity, railSearchOverActivity.activeTab)
        assertEquals(AppShellRailSearchKey, railSearchOverActivity.railSecondaryDestination)
        assertNull(railSearchOverActivity.homeDestination)
        assertEquals(RaftShellDestination.Activity, railSearchOverActivity.closeRailInline())

        // Opening another inline destination while already on a rail inline keeps the original hostTab.
        val railComputersOverActivity = railSearchOverActivity.openRailInline(RaftShellRailInline.Computers)
        assertEquals(RaftShellDestination.RailComputers(hostTab = RaftShellTab.Activity), railComputersOverActivity)
        assertEquals(RaftShellDestination.Activity, railComputersOverActivity.closeRailInline())

        // Switching to a primary tab clears any active rail inline cover atomically.
        val switchedToTasks = railComputersOverActivity.selectTab(RaftShellTab.Tasks)
        assertEquals(RaftShellDestination.Tasks, switchedToTasks)
        assertNull(switchedToTasks.railSecondaryDestination)
        assertNull(switchedToTasks.homeDestination)

        // Switching tab from HomeSecondary clears Home secondary state.
        val homeSaved = RaftShellDestination.Home().openHomeSecondary(RaftShellHomeSecondary.Saved)
        assertEquals(RaftShellDestination.HomeSecondary(RaftShellHomeSecondary.Saved, HomeDestinationSaved), homeSaved)
        assertEquals(RaftShellTab.Home, homeSaved.activeTab)
        assertEquals(HomeDestinationSaved, homeSaved.homeDestination)
        assertNull(homeSaved.railSecondaryDestination)
        assertEquals(RaftShellDestination.Members, homeSaved.selectTab(RaftShellTab.Members))
        assertEquals(RaftShellDestination.Home(), homeSaved.closeHomeSecondary())

        // Home secondary Activity promotes directly to the top-level Activity tab.
        assertEquals(
            RaftShellDestination.Activity,
            RaftShellDestination.Home().openHomeSecondary(RaftShellHomeSecondary.Activity),
        )
    }

    @Test
    fun closeRailInlineIfOnlyClosesMatchingInlineDestination() {
        val artifacts = RaftShellDestination.Tasks.openRailInline(RaftShellRailInline.Artifacts)
        assertEquals(artifacts, artifacts.closeRailInlineIf(RaftShellRailInline.Assistant))
        assertEquals(RaftShellDestination.Tasks, artifacts.closeRailInlineIf(RaftShellRailInline.Artifacts))

        val assistant = RaftShellDestination.Members.openRailInline(RaftShellRailInline.Assistant)
        assertEquals(assistant, assistant.closeRailInlineIf(RaftShellRailInline.Artifacts))
        assertEquals(RaftShellDestination.Members, assistant.closeRailInlineIf(RaftShellRailInline.Assistant))
    }

    @Test
    fun homeConversationSelectionAndWithHomeStateSynchronization() {
        val withConv = RaftShellDestination.Home().selectConversation("  ch-1  ")
        assertEquals(RaftShellDestination.Home(conversationId = "ch-1"), withConv)
        assertEquals("ch-1", withConv.activeConversationId)
        assertEquals(RaftShellDestination.Home(conversationId = null), withConv.selectConversation("   "))
        assertEquals(RaftShellDestination.Tasks, RaftShellDestination.Tasks.selectConversation("ch-1"))

        // Home store secondary route projects onto Home, and clears back to Home with conversationId.
        val projectedSecondary = RaftShellDestination.Home().withHomeState(homeDestination = HomeDestinationSaved, conversationId = "ch-1")
        assertEquals(
            RaftShellDestination.HomeSecondary(RaftShellHomeSecondary.Saved, HomeDestinationSaved),
            projectedSecondary,
        )
        assertEquals(
            RaftShellDestination.Home(conversationId = "ch-1"),
            projectedSecondary.withHomeState(homeDestination = null, conversationId = "ch-1"),
        )

        // Stale Home store destination never leaks onto non-Home tabs or active RailInline covers.
        assertEquals(
            RaftShellDestination.Tasks,
            RaftShellDestination.Tasks.withHomeState(homeDestination = HomeDestinationSaved, conversationId = "ch-1"),
        )
        val railSearch = RaftShellDestination.Home().openRailInline(RaftShellRailInline.Search)
        assertEquals(
            railSearch,
            railSearch.withHomeState(homeDestination = HomeDestinationSaved, conversationId = "ch-1"),
        )
    }

    @Test
    fun legacyProjectionPrecedenceMatchesRailOverHomeSecondaryOverTab() {
        val railWins =
            RaftShellDestination.fromLegacy(
                selectedTab = "home",
                selectedHomeDestination = HomeDestinationSaved,
                railInlineSecondaryDestination = AppShellRailSearchKey,
            )
        assertEquals(RaftShellDestination.RailSearch(hostTab = RaftShellTab.Home), railWins)
        assertNull(railWins.homeDestination)

        val homeSecondaryAppliesOnlyOnHome =
            RaftShellDestination.fromLegacy(
                selectedTab = "tasks",
                selectedHomeDestination = HomeDestinationSaved,
                railInlineSecondaryDestination = null,
            )
        assertEquals(RaftShellDestination.Tasks, homeSecondaryAppliesOnlyOnHome)
        assertNull(homeSecondaryAppliesOnlyOnHome.homeDestination)

        val unrecognizedHomeSecondaryStillBlocksHomeRoot =
            RaftShellDestination.fromLegacy(
                selectedTab = "home",
                selectedHomeDestination = "x",
                railInlineSecondaryDestination = null,
            )
        assertEquals(RaftShellDestination.HomeSecondary(homeSecondary = null, rawDestinationKey = "x"), unrecognizedHomeSecondaryStillBlocksHomeRoot)
        assertFalse(unrecognizedHomeSecondaryStillBlocksHomeRoot.isChatDetailShown)
        assertFalse(unrecognizedHomeSecondaryStillBlocksHomeRoot.bottomTabsVisible())
    }

    @Test
    fun narrowWideLayoutContinuityAdaptsTabsAndPreservesRailInlineAcrossResize() {
        // Phone Search and promoted page tabs move to wide-rail inline equivalents over Home.
        assertEquals(
            RaftShellDestination.RailSearch(hostTab = RaftShellTab.Home),
            RaftShellDestination.SearchTab.adaptForLayout(navRailActive = true, leftRailDrawn = true),
        )
        assertEquals(
            RaftShellDestination.RailArtifacts(hostTab = RaftShellTab.Home),
            RaftShellDestination.PromotedArtifacts.adaptForLayout(navRailActive = true, leftRailDrawn = true),
        )
        assertEquals(
            RaftShellDestination.RailComputers(hostTab = RaftShellTab.Home),
            RaftShellDestination.PromotedComputers.adaptForLayout(navRailActive = true, leftRailDrawn = true),
        )
        assertEquals(
            RaftShellDestination.RailApps(hostTab = RaftShellTab.Home),
            RaftShellDestination.PromotedApps.adaptForLayout(navRailActive = true, leftRailDrawn = true),
        )

        // Duo vertical tab bar (navRailActive = true, leftRailDrawn = false) keeps SearchTab/Promoted tabs intact.
        assertEquals(
            RaftShellDestination.SearchTab,
            RaftShellDestination.SearchTab.adaptForLayout(navRailActive = true, leftRailDrawn = false),
        )
        assertEquals(
            RaftShellDestination.PromotedComputers,
            RaftShellDestination.PromotedComputers.adaptForLayout(navRailActive = true, leftRailDrawn = false),
        )

        // Settings root adapts symmetrically between Settings (wide) and More (compact).
        assertEquals(
            RaftShellDestination.Settings,
            RaftShellDestination.More.adaptForLayout(navRailActive = true, leftRailDrawn = true),
        )
        assertEquals(
            RaftShellDestination.More,
            RaftShellDestination.Settings.adaptForLayout(navRailActive = false, leftRailDrawn = false),
        )

        // Active RailInline survives transient resize (cleared explicitly on desktop-mode OFF via closeRailInline).
        val inlineComputers = RaftShellDestination.Activity.openRailInline(RaftShellRailInline.Computers)
        assertEquals(
            inlineComputers,
            inlineComputers.adaptForLayout(navRailActive = false, leftRailDrawn = false),
        )
        assertEquals(RaftShellDestination.Activity, inlineComputers.closeRailInline())
    }

    @Test
    fun clampToAllowedTabsProtectsRailInlineHostTabAndClampsDisallowedTabs() {
        val allowed = listOf("home", "activity", "tasks")
        assertEquals(RaftShellDestination.Activity, RaftShellDestination.Activity.clampToAllowedTabs(allowed))
        assertEquals(RaftShellDestination.Home(), RaftShellDestination.Dms.clampToAllowedTabs(allowed))

        // RailInline cover over a tab outside allowed keys must NOT be clobbered while cover is active.
        val railSearchOverDms = RaftShellDestination.Dms.openRailInline(RaftShellRailInline.Search)
        assertEquals(railSearchOverDms, railSearchOverDms.clampToAllowedTabs(allowed))
    }

    @Test
    fun wideScreenHistoryEntryMappingAndRestoreRoundTrip() {
        val channelRoute = conversationRoute("ch-1")
        val channelIdentity = channelRoute.toRaftAdaptiveDetailIdentity("s1")!!
        val dmRoute = conversationRoute("dm-1", kind = RaftThreadSurfaceKind.DirectMessage)
        val dmIdentity = dmRoute.toRaftAdaptiveDetailIdentity("s1")!!
        val member = MemberDetailIdentity(memberId = MemberId("u-1"), kind = MemberKind.Human)
        val artifact = ArtifactLinkTarget(id = "art-1", version = 2)

        // Home records conversation detail.
        val homeEntry =
            RaftShellDestination.Home().toWideNavEntry(
                serverId = "s1",
                tasksDetailColumnOpen = false,
                conversation = channelIdentity,
                conversationRoute = channelRoute,
                member = member,
                activityArtifact = artifact,
            )
        assertEquals(
            RaftWideNavEntry("s1", "home", RaftWideNavDetail.Conversation(channelIdentity, channelRoute.toRaftWideNavRoute())),
            homeEntry,
        )

        // Activity prefers open Artifact over conversation detail.
        val activityArtifactEntry =
            RaftShellDestination.Activity.toWideNavEntry(
                serverId = "s1",
                tasksDetailColumnOpen = false,
                conversation = channelIdentity,
                conversationRoute = channelRoute,
                member = member,
                activityArtifact = artifact,
            )
        assertEquals(RaftWideNavEntry("s1", "activity", RaftWideNavDetail.Artifact(artifact)), activityArtifactEntry)

        // Members records Member detail, never shared conversation detail.
        val membersEntry =
            RaftShellDestination.Members.toWideNavEntry(
                serverId = "s1",
                tasksDetailColumnOpen = false,
                conversation = channelIdentity,
                conversationRoute = channelRoute,
                member = member,
            )
        assertEquals(RaftWideNavEntry("s1", "members", RaftWideNavDetail.Member(member)), membersEntry)

        // Tasks records conversation only while its task detail column is open.
        val tasksClosed =
            RaftShellDestination.Tasks.toWideNavEntry(
                serverId = "s1",
                tasksDetailColumnOpen = false,
                conversation = channelIdentity,
                conversationRoute = channelRoute,
                member = null,
            )
        assertEquals(RaftWideNavEntry("s1", "tasks", detail = null), tasksClosed)
        val tasksOpen =
            RaftShellDestination.Tasks.toWideNavEntry(
                serverId = "s1",
                tasksDetailColumnOpen = true,
                conversation = channelIdentity,
                conversationRoute = channelRoute,
                member = null,
            )
        assertEquals(
            RaftWideNavEntry("s1", "tasks", RaftWideNavDetail.Conversation(channelIdentity, channelRoute.toRaftWideNavRoute())),
            tasksOpen,
        )

        // DMs tab only records DM conversations, not channel conversations.
        assertEquals(
            RaftWideNavEntry("s1", "dms", detail = null),
            RaftShellDestination.Dms.toWideNavEntry(
                serverId = "s1",
                tasksDetailColumnOpen = false,
                conversation = channelIdentity,
                conversationRoute = channelRoute,
                member = null,
            ),
        )
        assertEquals(
            RaftWideNavEntry("s1", "dms", RaftWideNavDetail.Conversation(dmIdentity, dmRoute.toRaftWideNavRoute())),
            RaftShellDestination.Dms.toWideNavEntry(
                serverId = "s1",
                tasksDetailColumnOpen = false,
                conversation = dmIdentity,
                conversationRoute = dmRoute,
                member = null,
            ),
        )

        // Rail list panes (Search/Saved/Drafts) record shared conversation; rail content pages (Computers/Apps/Artifacts/Assistant) never do.
        val searchEntry =
            RaftShellDestination.RailSearch(RaftShellTab.Home).toWideNavEntry(
                serverId = "s1",
                tasksDetailColumnOpen = false,
                conversation = channelIdentity,
                conversationRoute = channelRoute,
                member = null,
            )
        assertEquals(
            RaftWideNavEntry("s1", AppShellRailSearchKey, RaftWideNavDetail.Conversation(channelIdentity, channelRoute.toRaftWideNavRoute())),
            searchEntry,
        )
        listOf(
            RaftShellRailInline.Computers,
            RaftShellRailInline.Apps,
            RaftShellRailInline.Artifacts,
            RaftShellRailInline.Assistant,
        ).forEach { inline ->
            val pageEntry =
                RaftShellDestination.Home().openRailInline(inline).toWideNavEntry(
                    serverId = "s1",
                    tasksDetailColumnOpen = false,
                    conversation = channelIdentity,
                    conversationRoute = channelRoute,
                    member = member,
                    activityArtifact = artifact,
                )
            assertEquals(RaftWideNavEntry("s1", inline.inlineKey, detail = null), pageEntry)
        }

        // HomeSecondary and missing serverId are never recorded in wide history.
        assertNull(
            RaftShellDestination.HomeSecondary(RaftShellHomeSecondary.Saved).toWideNavEntry(
                serverId = "s1",
                tasksDetailColumnOpen = false,
                conversation = channelIdentity,
                conversationRoute = channelRoute,
                member = null,
            ),
        )
        assertNull(
            RaftShellDestination.Home().toWideNavEntry(
                serverId = "  ",
                tasksDetailColumnOpen = false,
                conversation = channelIdentity,
                conversationRoute = channelRoute,
                member = null,
            ),
        )

        // Full Back/Forward restore round-trip across primary tabs and rail inline destinations.
        val history =
            RaftWideNavHistory()
                .record(homeEntry!!)
                .record(activityArtifactEntry!!)
                .record(searchEntry!!)
                .record(RaftWideNavEntry("s1", AppShellRailComputersKey))
        val backToSearch = history.go(RaftWideNavDirection.Back)
        var current: RaftShellDestination = RaftShellDestination.RailComputers(RaftShellTab.Activity)
        current = current.restoreWideHistorySurface(backToSearch.current!!.surface)
        assertEquals(RaftShellDestination.RailSearch(RaftShellTab.Activity), current)

        val backToActivity = backToSearch.record(backToSearch.current!!).go(RaftWideNavDirection.Back)
        current = current.restoreWideHistorySurface(backToActivity.current!!.surface)
        assertEquals(RaftShellDestination.Activity, current)

        val backToHome = backToActivity.record(backToActivity.current!!).go(RaftWideNavDirection.Back)
        current = current.restoreWideHistorySurface(backToHome.current!!.surface)
        assertEquals(RaftShellDestination.Home(), current)
    }

    @Test
    fun railProjectionsTraceSurfacesAndPolicyParity() {
        // Rail inline page ids and list pane mappings.
        assertEquals(AppShellRailComputersKey, appShellRailInlinePageKey(RaftAppDestination.Computers))
        assertEquals(AppShellRailAppsKey, appShellRailInlinePageKey(RaftAppDestination.Apps))
        assertEquals(AppShellRailArtifactsKey, appShellRailInlinePageKey(RaftAppDestination.Artifacts))
        assertEquals(AppShellRailAssistantKey, appShellRailInlinePageKey(RaftAppDestination.Assistant))
        assertEquals("computers", appShellRailInlinePageRailId(AppShellRailComputersKey))
        assertNull(appShellRailInlinePageRailId(AppShellRailSearchKey))

        val railSearch = RaftShellDestination.Activity.openRailInline(RaftShellRailInline.Search)
        assertTrue(railSearch.isRailInlineListPane)
        assertFalse(railSearch.isRailInlineContentPage)
        assertEquals(HomeDestinationSearch, railSearch.railInlineListHomeDestination)
        assertEquals(AppShellRailSearchKey, railSearch.effectiveRailInlinePageId(mobileAppTabOverlayVisible = false))
        assertEquals("", railSearch.effectiveRailInlinePageId(mobileAppTabOverlayVisible = true))
        assertEquals(AppShellRailSearchKey, railSearch.effectiveRailSelectedKey(mobileAppTabOverlayVisible = false))
        assertEquals("", railSearch.effectiveRailSelectedKey(mobileAppTabOverlayVisible = true))

        val railSaved = RaftShellDestination.Home().openRailInline(RaftShellRailInline.Saved)
        assertEquals(HomeDestinationSaved, railSaved.railInlineListHomeDestination)
        assertNull(railSaved.effectiveRailInlinePageId(mobileAppTabOverlayVisible = false))
        assertEquals("home", railSaved.effectiveRailSelectedKey(mobileAppTabOverlayVisible = false))

        val railDrafts = RaftShellDestination.Home().openRailInline(RaftShellRailInline.Drafts)
        assertEquals(HomeDestinationDrafts, railDrafts.railInlineListHomeDestination)

        val railComputers = RaftShellDestination.Home().openRailInline(RaftShellRailInline.Computers)
        assertFalse(railComputers.isRailInlineListPane)
        assertTrue(railComputers.isRailInlineContentPage)
        assertEquals("computers", railComputers.effectiveRailSelectedKey())
        assertTrue(railComputers.isOnSettingsSurface)
        assertFalse(railComputers.sharedDetailSurfaceVisible(pageVisible = true))
        assertFalse(railComputers.backDismissesDetailFirst(selectionPresent = true))
        assertNull(railComputers.visibleForegroundConversationKey("ch-1"))

        // Collapsible columns.
        assertEquals(RaftCollapsibleColumn.Sidebar, RaftShellDestination.Home().collapsibleColumn(navRailActive = true))
        assertEquals(RaftCollapsibleColumn.Sidebar, RaftShellDestination.Settings.collapsibleColumn(navRailActive = true))
        assertEquals(RaftCollapsibleColumn.Sidebar, RaftShellDestination.More.collapsibleColumn(navRailActive = true))
        assertEquals(RaftCollapsibleColumn.ActivityList, RaftShellDestination.Activity.collapsibleColumn(navRailActive = true))
        assertNull(RaftShellDestination.Tasks.collapsibleColumn(navRailActive = true))
        assertNull(RaftShellDestination.Members.collapsibleColumn(navRailActive = true))
        assertNull(RaftShellDestination.Home().collapsibleColumn(navRailActive = false))
        assertNull(railSearch.collapsibleColumn(navRailActive = true))
        assertNull(RaftShellDestination.HomeSecondary(RaftShellHomeSecondary.Saved).collapsibleColumn(navRailActive = true))

        // Trace surfaces match legacy appShellTraceSurfaceOf across every destination.
        assertEquals("home", appShellTraceSurfaceOf(RaftShellDestination.Home()))
        assertEquals("activity", appShellTraceSurfaceOf(RaftShellDestination.Activity))
        assertEquals("tasks", appShellTraceSurfaceOf(RaftShellDestination.Tasks))
        assertEquals("search", appShellTraceSurfaceOf(RaftShellDestination.SearchTab))
        assertEquals("members", appShellTraceSurfaceOf(RaftShellDestination.Members))
        assertEquals("settings", appShellTraceSurfaceOf(RaftShellDestination.Settings))
        assertEquals("more", appShellTraceSurfaceOf(RaftShellDestination.More))
        assertEquals("other", appShellTraceSurfaceOf(RaftShellDestination.Dms))
        assertEquals("artifacts", appShellTraceSurfaceOf(RaftShellDestination.PromotedArtifacts))
        assertEquals("computers", appShellTraceSurfaceOf(RaftShellDestination.PromotedComputers))
        assertEquals("apps", appShellTraceSurfaceOf(RaftShellDestination.PromotedApps))
        assertEquals("search", appShellTraceSurfaceOf(RaftShellDestination.RailSearch()))
        assertEquals("saved", appShellTraceSurfaceOf(RaftShellDestination.RailSaved()))
        assertEquals("drafts", appShellTraceSurfaceOf(RaftShellDestination.RailDrafts()))
        assertEquals("computers", appShellTraceSurfaceOf(RaftShellDestination.RailComputers()))
        assertEquals("apps", appShellTraceSurfaceOf(RaftShellDestination.RailApps()))
        assertEquals("artifacts", appShellTraceSurfaceOf(RaftShellDestination.RailArtifacts()))
        assertEquals("assistant", appShellTraceSurfaceOf(RaftShellDestination.RailAssistant()))
        assertEquals("app_tab", appShellTraceSurfaceOf(RaftShellDestination.Home(), mobileAppTabVisible = true))

        // Foreground resume plan parity.
        assertEquals(
            AppShellForegroundResumePlan(
                refreshVisibleRoute = true,
                refreshActivityUnreadSummary = true,
                refreshServerMembers = true,
            ),
            appShellForegroundResumePlan(pageVisible = true, selectedTab = "home", selectedHomeDestination = null),
        )
        assertEquals(
            AppShellForegroundResumePlan(
                refreshVisibleRoute = true,
                refreshActivityUnreadSummary = false,
                refreshServerMembers = false,
            ),
            appShellForegroundResumePlan(pageVisible = true, selectedTab = "home", selectedHomeDestination = HomeDestinationActivity),
        )
        assertNull(appShellForegroundResumePlan(pageVisible = true, selectedTab = "home", selectedHomeDestination = HomeDestinationSaved))
        assertNull(appShellForegroundResumePlan(pageVisible = false, selectedTab = "home", selectedHomeDestination = null))

        // Legacy wrapper parity for detail visibility, tasks pending column, and bottom tabs.
        assertTrue(appShellSharedDetailSurfaceVisible(true, "home", null, null))
        assertFalse(appShellSharedDetailSurfaceVisible(true, "home", null, AppShellRailComputersKey))
        assertTrue(appShellSharedDetailSurfaceVisible(true, "home", HomeDestinationSaved, AppShellRailSearchKey))
        assertFalse(appShellRailSurfaceBackDismissesDetailFirst("activity", AppShellRailComputersKey, selectionPresent = true))
        assertTrue(appShellRailSurfaceBackDismissesDetailFirst("activity", AppShellRailSearchKey, selectionPresent = true))
        assertTrue(appShellTasksPendingColumnAllowed(desktopModeOnLargeScreen = true, dualPane = true, selectedTab = "tasks"))
        assertFalse(
            appShellTasksPendingColumnAllowed(
                desktopModeOnLargeScreen = true,
                dualPane = true,
                selectedTab = "tasks",
                railInlineSecondaryDestination = AppShellRailComputersKey,
            ),
        )
        assertTrue(appShellBottomTabsVisible("home", HomeDestinationSaved))
        assertFalse(appShellBottomTabsVisible("home", "unrecognized"))

        // Session reset always lands cleanly on Home with no inline or secondary state.
        assertEquals(RaftShellDestination.Home(), railComputers.resetForSession())
    }
}
