package build.raft.app

import build.raft.app.cmp.host.RaftCmpNavigator
import build.raft.app.compat.pager.RaftPageRegistry
import build.raft.app.members.MEMBER_DETAIL_PAGE
import build.raft.app.nav.RaftBackArbiterAction
import build.raft.app.nav.RaftBackArbiterState
import build.raft.app.nav.RaftPagePresentation
import build.raft.app.nav.RaftSupportingPaneSlot
import build.raft.app.nav.raftArbitrateWideBack
import build.raft.app.shell.RAFT_ARTIFACT_COLUMN_CELL
import build.raft.app.shell.RaftArtifactColumnPane
import build.raft.app.shell.RaftPaneGridColumnBounds
import build.raft.app.shell.RaftPaneNavigator
import build.raft.app.shell.RaftProfileColumnCell
import build.raft.app.shell.RaftProfileColumnPanes
import build.raft.app.shell.RaftSidePaneHeadButton
import build.raft.app.shell.RaftSupportingCellOpenTarget
import build.raft.app.shell.RaftWideSideColumns
import build.raft.app.shell.raftPaneRoute
import build.raft.app.shell.raftProfileColumnOpenTarget
import build.raft.app.shell.raftSidePaneHeadButtons
import build.raft.app.thread.THREAD_FORWARD_BUNDLE_PAGE
import build.raft.app.thread.THREAD_PAGE
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Wide pane presentation routing, profile column cells, and Back arbitration order (#proj-mobile:#774 PR 5). */
class RaftWidePanesTest {
    private val data = JsonObject(mapOf("serverId" to JsonPrimitive("s1"), "channelId" to JsonPrimitive("c1")))

    private class RecordingNavigator : RaftCmpNavigator {
        val opened = mutableListOf<Pair<String, JsonObject>>()
        var closes = 0

        override fun openPage(pageName: String, pageData: JsonObject) {
            opened += pageName to pageData
        }

        override fun closePage() {
            closes++
        }
    }

    @Test
    fun compactNavigatorPassesEveryCallThroughUnchanged() {
        val platform = RecordingNavigator()
        val navigator = RaftPaneNavigator(platform, wide = { false }, openInPane = { _, _, _ -> fail("pane on compact") })
        RaftPageRegistry.pageNames.forEach { navigator.openPage(it, data) }
        navigator.closePage()
        assertEquals(RaftPageRegistry.pageNames.map { it to data }, platform.opened)
        assertEquals(1, platform.closes)
    }

    @Test
    fun wideNavigatorSendsSupportingPagesToThePaneAndEscapesOtherPresentations() {
        val platform = RecordingNavigator()
        val panes = mutableListOf<Triple<RaftSupportingPaneSlot, String, JsonObject>>()
        var paneCloses = 0
        val navigator =
            RaftPaneNavigator(
                platform = platform,
                wide = { true },
                openInPane = { supporting, name, pageData -> panes += Triple(supporting.slot, name, pageData) },
                close = { paneCloses++ },
                presentationOf = { name, _ ->
                    when (name) {
                        "settings" -> RaftPagePresentation.Supporting(RaftSupportingPaneSlot.Details)
                        "lightbox" -> RaftPagePresentation.DialogLightbox
                        else -> RaftPagePresentation.FullWindow
                    }
                },
            )
        navigator.openPage("settings", data)
        navigator.openPage("lightbox", data)
        navigator.openPage("profile", data)
        navigator.closePage()
        assertEquals(listOf(Triple(RaftSupportingPaneSlot.Details, "settings", data)), panes)
        assertEquals(listOf("lightbox" to data, "profile" to data), platform.opened)
        assertEquals(1, paneCloses)
        assertEquals(0, platform.closes)
    }

    @Test
    fun artifactAndInAppBrowserRouteByPresentationWhileOutboundBrowserEscapesToWindow() {
        val outboundData = JsonObject(data + (RAFT_IN_APP_BROWSER_OUTBOUND_KEY to JsonPrimitive(true)))
        val inAppData = JsonObject(data + (RAFT_IN_APP_BROWSER_OUTBOUND_KEY to JsonPrimitive(false)))

        assertEquals(
            RaftPagePresentation.Supporting(RaftSupportingPaneSlot.Artifact),
            RaftPageRegistry.presentation(RAFT_ARTIFACT_VIEWER_PAGE),
        )
        assertEquals(
            RaftPagePresentation.Supporting(RaftSupportingPaneSlot.Artifact),
            RaftPageRegistry.presentation(RAFT_IN_APP_BROWSER_PAGE, inAppData),
        )
        assertEquals(
            RaftPagePresentation.FullWindow,
            RaftPageRegistry.presentation(RAFT_IN_APP_BROWSER_PAGE, outboundData),
        )
        assertEquals(
            setOf(RAFT_ARTIFACT_VIEWER_PAGE, RAFT_IN_APP_BROWSER_PAGE),
            RaftPageRegistry.pageNames
                .filter { RaftPageRegistry.presentation(it) == RaftPagePresentation.Supporting(RaftSupportingPaneSlot.Artifact) }
                .toSet(),
        )
        // Compact layout always opens as FullWindow.
        assertEquals(RaftPagePresentation.FullWindow, raftPaneRoute(wide = false, pageName = RAFT_ARTIFACT_VIEWER_PAGE))
        assertEquals(
            RaftPagePresentation.Supporting(RaftSupportingPaneSlot.Artifact),
            raftPaneRoute(wide = true, pageName = RAFT_ARTIFACT_VIEWER_PAGE),
        )
        assertEquals(RaftPagePresentation.FullWindow, raftPaneRoute(wide = false, pageName = RAFT_IN_APP_BROWSER_PAGE))
        assertEquals(
            RaftPagePresentation.Supporting(RaftSupportingPaneSlot.Artifact),
            raftPaneRoute(wide = true, pageName = RAFT_IN_APP_BROWSER_PAGE, pageData = inAppData),
        )
        assertEquals(
            RaftPagePresentation.FullWindow,
            raftPaneRoute(wide = true, pageName = RAFT_IN_APP_BROWSER_PAGE, pageData = outboundData),
        )
        // Supporting cell routing: Artifact stays in Artifact column, outbound escapes, forward bundle enters Details, THREAD_PAGE routes to main detail.
        assertEquals(RaftSupportingCellOpenTarget.Artifact, raftProfileColumnOpenTarget(RAFT_ARTIFACT_VIEWER_PAGE))
        assertEquals(RaftSupportingCellOpenTarget.Artifact, raftProfileColumnOpenTarget(RAFT_IN_APP_BROWSER_PAGE, inAppData))
        assertEquals(RaftSupportingCellOpenTarget.OuterWindow, raftProfileColumnOpenTarget(RAFT_IN_APP_BROWSER_PAGE, outboundData))
        assertEquals(
            RaftSupportingCellOpenTarget.ProfileColumn(RaftProfileColumnCell.Details),
            raftProfileColumnOpenTarget(THREAD_FORWARD_BUNDLE_PAGE),
        )
        assertEquals(RaftSupportingCellOpenTarget.MainDetail, raftProfileColumnOpenTarget(THREAD_PAGE))
        assertEquals(RaftSupportingCellOpenTarget.OuterWindow, raftProfileColumnOpenTarget(RAFT_FILE_PREVIEW_PAGE))
        assertEquals(RaftPaneGridColumnBounds(id = "artifact", defaultWidthDp = 480f, minWidthDp = 480f), RaftPaneGridColumns.Artifact)
        assertEquals(RaftChannelSideSection.Artifact.wire, RAFT_ARTIFACT_COLUMN_CELL, "the cell is the side layout's section")
    }

    @Test
    fun aSidePaneHeadHasCloseAndBackOnlyOverAPageOfItsStack() {
        assertEquals(setOf(RaftSidePaneHeadButton.Close), raftSidePaneHeadButtons(depth = 1), "the pane's only page: Close alone")
        assertEquals(
            setOf(RaftSidePaneHeadButton.Back, RaftSidePaneHeadButton.Close),
            raftSidePaneHeadButtons(depth = 2),
            "a page pushed in the pane: Back and Close",
        )
    }

    @Test
    fun backClosesInTheOrderThingsWereOpenedAcrossBothColumns() {
        val p1 = RaftProfileColumnPanes().open(MEMBER_DETAIL_PAGE, data)
        val artifact = RaftArtifactColumnPane().open(RAFT_ARTIFACT_VIEWER_PAGE, data, p1)
        // P1, then the Artifact: the Artifact first.
        assertTrue(artifact.isOnTopOf(p1))
        assertEquals(
            RaftBackArbiterAction.PopArtifactColumn,
            raftArbitrateWideBack(RaftBackArbiterState(profile = p1, profileShown = true, artifact = artifact, artifactShown = true)),
        )
        // P1, the Artifact, then P2 (the details): P2, then the Artifact, then P1.
        val p2 = p1.open(CHANNEL_SETTINGS_PAGE, data)
        assertFalse(artifact.isOnTopOf(p2))
        assertEquals(
            RaftBackArbiterAction.PopProfileColumn,
            raftArbitrateWideBack(RaftBackArbiterState(profile = p2, profileShown = true, artifact = artifact, artifactShown = true)),
        )
        val afterP2 = p2.back()
        assertEquals(listOf(RaftProfileColumnCell.Profile), afterP2.cells, "P2 closed, P1 left")
        assertEquals(
            RaftBackArbiterAction.PopArtifactColumn,
            raftArbitrateWideBack(RaftBackArbiterState(profile = afterP2, profileShown = true, artifact = artifact, artifactShown = true)),
        )
        assertEquals(
            RaftBackArbiterAction.PopProfileColumn,
            raftArbitrateWideBack(RaftBackArbiterState(profile = afterP2, profileShown = true, artifact = artifact.cleared(), artifactShown = true)),
        )
        // A profile replacing P1 after the Artifact (another avatar) is above it too.
        val replaced = p1.open(MEMBER_DETAIL_PAGE, data)
        assertFalse(artifact.isOnTopOf(replaced))
        // Opened with no profile page: any profile page is above it; with none left, Back is the Artifact's.
        val alone = RaftArtifactColumnPane().open(RAFT_ARTIFACT_VIEWER_PAGE, data)
        assertEquals(
            RaftBackArbiterAction.PopProfileColumn,
            raftArbitrateWideBack(RaftBackArbiterState(profile = p1, profileShown = true, artifact = alone, artifactShown = true)),
        )
        assertEquals(
            RaftBackArbiterAction.PopArtifactColumn,
            raftArbitrateWideBack(RaftBackArbiterState(profile = RaftProfileColumnPanes(), profileShown = true, artifact = alone, artifactShown = true)),
        )
        // Out of sight (hidden row tab or under the task overlay) it is not Back's.
        assertEquals(
            RaftBackArbiterAction.PopProfileColumn,
            raftArbitrateWideBack(RaftBackArbiterState(profile = p1, profileShown = true, artifact = artifact, artifactShown = false)),
        )
        assertEquals(
            RaftBackArbiterAction.Existing,
            raftArbitrateWideBack(
                RaftBackArbiterState(
                    overlayOpen = true,
                    profile = p1,
                    profileShown = true,
                    artifact = artifact,
                    artifactShown = true,
                ),
            ),
        )
        assertEquals(
            RaftBackArbiterAction.Existing,
            raftArbitrateWideBack(RaftBackArbiterState(profile = RaftProfileColumnPanes(), profileShown = false)),
        )
    }

    @Test
    fun narrowingReopensThePagesInBacksOrder() {
        val p1 = RaftProfileColumnPanes().open(MEMBER_DETAIL_PAGE, data)
        val columns = RaftWideSideColumns()
        columns.profile = p1
        columns.artifact = RaftArtifactColumnPane().open(RAFT_ARTIFACT_VIEWER_PAGE, data, p1)
        columns.profile = p1.open(CHANNEL_SETTINGS_PAGE, data)
        val navigator = RecordingNavigator()
        columns.reopenOn(navigator)
        assertEquals(listOf(MEMBER_DETAIL_PAGE, RAFT_ARTIFACT_VIEWER_PAGE, CHANNEL_SETTINGS_PAGE), navigator.opened.map { it.first }, "the one opened last on top")
        assertFalse(columns.profile.isOpen)
        assertFalse(columns.artifact.isOpen)
    }
}
