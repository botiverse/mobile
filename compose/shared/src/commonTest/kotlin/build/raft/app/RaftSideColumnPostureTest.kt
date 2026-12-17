package build.raft.app

import androidx.compose.ui.unit.dp
import build.raft.app.compat.json.JSONArray
import build.raft.app.compat.json.JSONObject
import build.raft.app.data.RaftCollapsibleColumn
import build.raft.app.shell.RaftDuoSidebarToggleDisplay
import build.raft.app.shell.RaftServerMenuAnchor
import build.raft.app.shell.RaftServerMenuSideColumnWidth
import build.raft.app.shell.RaftServerMenuTopBarWidth
import build.raft.app.shell.RaftSideColumnControls
import build.raft.app.shell.RaftSideColumnHostState
import build.raft.app.shell.RaftSideColumnPosture
import build.raft.app.shell.appShellSidebarCanCollapse
import build.raft.app.shell.raftDuoSidebarToggleDisplay
import build.raft.app.shell.raftDuoWideUsesVerticalTabBar
import build.raft.app.shell.raftServerMenuAnchorMaxWidth
import build.raft.app.shell.raftServerMenuAnchorMinWidth
import build.raft.app.shell.raftSideColumnSystemSymbol
import build.raft.app.shell.toRaftAdaptivePaneEventOrNull
import build.raft.app.shell.toRaftSideColumnPosture
import build.raft.designsystem.components.RaftSideAction
import build.raft.designsystem.components.RaftSideActionColumnSide
import build.raft.designsystem.components.RaftSideColumnKeepOut
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * iPhone Duo (raft-design #859): the side column mapped from the host's [RaftAdaptivePaneEvent].
 * Values are what the iOS host (#3891) reports on the iPhone Duo simulator, iOS 27.2: folded and
 * unfolded-landscape `sideColumn=1, stripEdge=right, stripWidthPt=84` with an 84x124pt camera
 * region at the strip's top; an ordinary iPhone `sideColumn=0, stripEdge=none, stripWidthPt=0`.
 */
class RaftSideColumnPostureTest {
    private fun event(
        widthPt: Int,
        heightPt: Int,
        sideColumn: Boolean,
        stripEdge: RaftAdaptiveSideColumn,
        stripWidthPt: Float,
        nativeTabBarHeightPt: Float = 0f,
        reservedRegions: List<RaftAdaptiveReservedRegion> = emptyList(),
        display: RaftAdaptiveDisplay = RaftAdaptiveDisplay.Other,
    ) = RaftAdaptivePaneEvent(
        widthPx = widthPt * 3,
        heightPx = heightPt * 3,
        density = 3f,
        posture = RaftAdaptivePanePosture.Flat,
        sideColumn = sideColumn,
        stripEdge = stripEdge,
        stripWidthPt = stripWidthPt,
        nativeTabBarHeightPt = nativeTabBarHeightPt,
        reservedRegions = reservedRegions,
        display = display,
    )

    @Test
    fun `a regular iPhone has no side column`() {
        assertEquals(
            RaftSideColumnPosture.None,
            event(402, 874, sideColumn = false, stripEdge = RaftAdaptiveSideColumn.None, stripWidthPt = 0f).toRaftSideColumnPosture(),
        )
    }

    @Test
    fun `the folded Duo keeps an 84pt column on the right with the camera band at its top`() {
        val posture =
            event(
                466,
                678,
                sideColumn = true,
                stripEdge = RaftAdaptiveSideColumn.Right,
                stripWidthPt = 84f,
                nativeTabBarHeightPt = 260f,
                reservedRegions = listOf(RaftAdaptiveReservedRegion(leftPt = 382f, topPt = 0f, widthPt = 84f, heightPt = 124f)),
            ).toRaftSideColumnPosture()
        assertEquals(
            RaftSideColumnPosture(
                sideColumn = true,
                stripEdge = RaftSideActionColumnSide.Right,
                stripWidth = 84.dp,
                nativeTabBarHeight = 260.dp,
                keepOut = listOf(RaftSideColumnKeepOut(top = 0.dp, bottom = 124.dp)),
            ),
            posture,
        )
    }

    @Test
    fun `the posture follows the host physical edge whatever the reading direction`() {
        // The host already turned the system's logical edge into a physical one (in right-to-left
        // the trailing edge is "left"): the mapping takes it as is, and a region on the right of
        // the window does not cross a left column.
        val camera = RaftAdaptiveReservedRegion(leftPt = 382f, topPt = 0f, widthPt = 84f, heightPt = 124f)
        val left =
            event(466, 678, sideColumn = true, stripEdge = RaftAdaptiveSideColumn.Left, stripWidthPt = 84f, reservedRegions = listOf(camera))
                .toRaftSideColumnPosture()
        assertEquals(RaftSideActionColumnSide.Left, left.stripEdge)
        assertEquals(emptyList(), left.keepOut)
        val mirroredCamera = camera.copy(leftPt = 0f)
        assertEquals(
            listOf(RaftSideColumnKeepOut(top = 0.dp, bottom = 124.dp)),
            event(466, 678, sideColumn = true, stripEdge = RaftAdaptiveSideColumn.Left, stripWidthPt = 84f, reservedRegions = listOf(mirroredCamera))
                .toRaftSideColumnPosture()
                .keepOut,
        )
    }

    @Test
    fun `the host payload keys reach the posture through the pane event`() {
        val payload =
            JSONObject().apply {
                put("widthPx", 1398)
                put("heightPx", 2034)
                put("density", 3.0)
                put("posture", "flat")
                put("sideColumn", true)
                put("stripEdge", "right")
                put("stripWidthPt", 84.0)
                put("nativeTabBarHeightPt", 260.0)
                put(
                    "reservedRegions",
                    JSONArray().apply {
                        put(JSONObject().apply { put("leftPt", 382.0); put("topPt", 0.0); put("widthPt", 84.0); put("heightPt", 124.0) })
                    },
                )
            }
        val event = assertNotNull(payload.toRaftAdaptivePaneEventOrNull())
        assertEquals(
            RaftSideColumnPosture(
                sideColumn = true,
                stripEdge = RaftSideActionColumnSide.Right,
                stripWidth = 84.dp,
                nativeTabBarHeight = 260.dp,
                keepOut = listOf(RaftSideColumnKeepOut(top = 0.dp, bottom = 124.dp)),
            ),
            event.toRaftSideColumnPosture(),
        )
    }

    @Test
    fun `inner landscape Duo wide layout reuses the native vertical tab bar only when all three conditions hold`() {
        assertTrue(raftDuoWideUsesVerticalTabBar(navRailActive = true, sideColumn = true, hasNativeTabBar = true))
        // Inner portrait / iPad / desktop (no side column): keep normal layout.
        assertFalse(raftDuoWideUsesVerticalTabBar(navRailActive = true, sideColumn = false, hasNativeTabBar = true))
        // Outer folded screen (not wide): phone layout already uses the vertical tab bar.
        assertFalse(raftDuoWideUsesVerticalTabBar(navRailActive = false, sideColumn = true, hasNativeTabBar = true))
        // Non-iOS hosts without a native tab bar bridge keep the Compose rail.
        assertFalse(raftDuoWideUsesVerticalTabBar(navRailActive = true, sideColumn = true, hasNativeTabBar = false))
    }

    @Test
    fun `side column host orders Back then leading shell actions then active pane actions then trailing shell actions`() {
        fun stubAction(id: String) = RaftSideAction(id = id, label = id, onClick = {}, icon = { _ -> })
        val host = RaftSideColumnHostState()
        val paneEntry = RaftSideColumnHostState.Entry().apply {
            controls = RaftSideColumnControls(actions = listOf(stubAction("thread-search"), stubAction("thread-settings")))
        }
        host.add(paneEntry)
        host.fallbackBack = stubAction("back")
        host.leadingActions = listOf(stubAction("duo-sidebar-toggle"))
        host.trailingActions = listOf(stubAction("home-bell"))

        val resolved = host.controls
        assertEquals(listOf("back"), resolved.primary.map { it.id })
        assertEquals(
            listOf("duo-sidebar-toggle", "thread-search", "thread-settings", "home-bell"),
            resolved.actions.map { it.id },
        )
    }

    @Test
    fun `sidebar collapse and expand icons map to the sidebar SF Symbol for native iOS vertical bar rendering`() {
        assertEquals("sidebar.left", RaftLucideIconName.PanelLeftClose.raftSideColumnSystemSymbol())
        assertEquals("sidebar.left", RaftLucideIconName.PanelLeftOpen.raftSideColumnSystemSymbol())
    }

    @Test
    fun `duo outer Home header keeps 56dp height while regular short phones keep 48dp`() {
        val duoOuterHead = homeTitlebarHeadHeight(controlsHeadHeight = 48.dp, bellInColumn = true)
        assertEquals(56.dp, duoOuterHead)
        assertEquals(56.dp, homeShellHeaderHeight(topSafeArea = 12.dp, topInsetOverlap = 12.dp, headerHeight = duoOuterHead))
        // Regular short phone (iPhone SE) and standard phone stay unchanged.
        assertEquals(48.dp, homeTitlebarHeadHeight(controlsHeadHeight = 48.dp, bellInColumn = false))
        assertEquals(56.dp, homeTitlebarHeadHeight(controlsHeadHeight = 56.dp, bellInColumn = false))
    }

    @Test
    fun `duo inner landscape sidebar toggle stays fixed but disabled until a detail pane is open`() {
        assertFalse(
            appShellSidebarCanCollapse(
                collapsibleColumn = RaftCollapsibleColumn.Sidebar,
                selectedTab = "home",
                hasAdaptiveSelection = false,
                activityArtifactOpen = false,
            )
        )
        assertTrue(
            appShellSidebarCanCollapse(
                collapsibleColumn = RaftCollapsibleColumn.Sidebar,
                selectedTab = "home",
                hasAdaptiveSelection = true,
                activityArtifactOpen = false,
            )
        )
        assertFalse(
            appShellSidebarCanCollapse(
                collapsibleColumn = RaftCollapsibleColumn.ActivityList,
                selectedTab = "activity",
                hasAdaptiveSelection = false,
                activityArtifactOpen = false,
            )
        )
        assertTrue(
            appShellSidebarCanCollapse(
                collapsibleColumn = RaftCollapsibleColumn.ActivityList,
                selectedTab = "activity",
                hasAdaptiveSelection = false,
                activityArtifactOpen = true,
            )
        )
        assertTrue(
            appShellSidebarCanCollapse(
                collapsibleColumn = RaftCollapsibleColumn.Sidebar,
                selectedTab = "settings",
                hasAdaptiveSelection = false,
                activityArtifactOpen = false,
            )
        )
        assertFalse(
            appShellSidebarCanCollapse(
                collapsibleColumn = RaftCollapsibleColumn.Sidebar,
                selectedTab = "home",
                hasAdaptiveSelection = true,
                activityArtifactOpen = false,
                mobileAppTabOverlayVisible = true,
            )
        )

        // With nothing selected, button stays in slot 2 disabled and never flips to the expand glyph.
        assertEquals(
            RaftDuoSidebarToggleDisplay(enabled = false, showExpandedIcon = false),
            raftDuoSidebarToggleDisplay(sidebarCollapsible = true, sidebarCanCollapse = false, sidebarHidden = true),
        )
        assertEquals(
            RaftDuoSidebarToggleDisplay(enabled = true, showExpandedIcon = true),
            raftDuoSidebarToggleDisplay(sidebarCollapsible = true, sidebarCanCollapse = true, sidebarHidden = true),
        )
        assertEquals(
            RaftDuoSidebarToggleDisplay(enabled = true, showExpandedIcon = false),
            raftDuoSidebarToggleDisplay(sidebarCollapsible = true, sidebarCanCollapse = true, sidebarHidden = false),
        )
        assertNull(raftDuoSidebarToggleDisplay(sidebarCollapsible = false, sidebarCanCollapse = false, sidebarHidden = false))
    }

    @Test
    fun `side column server popover uses 256dp min and 360dp max width while top bar and rail keep 256dp`() {
        assertEquals(RaftServerMenuTopBarWidth, raftServerMenuAnchorMinWidth(RaftServerMenuAnchor.SideColumn))
        assertEquals(256.dp, RaftServerMenuTopBarWidth)
        assertEquals(RaftServerMenuSideColumnWidth, raftServerMenuAnchorMaxWidth(RaftServerMenuAnchor.SideColumn))
        assertEquals(360.dp, RaftServerMenuSideColumnWidth)
        assertEquals(RaftServerMenuTopBarWidth, raftServerMenuAnchorMinWidth(RaftServerMenuAnchor.TopBar))
        assertEquals(RaftServerMenuTopBarWidth, raftServerMenuAnchorMaxWidth(RaftServerMenuAnchor.TopBar))
        assertEquals(RaftServerMenuTopBarWidth, raftServerMenuAnchorMinWidth(RaftServerMenuAnchor.RailHeader))
        assertEquals(RaftServerMenuTopBarWidth, raftServerMenuAnchorMaxWidth(RaftServerMenuAnchor.RailHeader))
        assertNull(raftServerMenuAnchorMinWidth(RaftServerMenuAnchor.BottomBar))
        assertNull(raftServerMenuAnchorMaxWidth(RaftServerMenuAnchor.BottomBar))
    }

    @Test
    fun `duo inner landscape omits the redundant standalone Home sidebar header`() {
        assertFalse(homeSidebarShowsStandaloneHeader(duoWideVerticalTabs = true))
        assertTrue(homeSidebarShowsStandaloneHeader(duoWideVerticalTabs = false))
    }
}
