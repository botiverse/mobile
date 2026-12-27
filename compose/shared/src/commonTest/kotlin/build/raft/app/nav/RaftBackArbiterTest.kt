package build.raft.app.nav

import build.raft.app.CHANNEL_SETTINGS_PAGE
import build.raft.app.RAFT_ARTIFACT_VIEWER_PAGE
import build.raft.app.RAFT_FILE_PREVIEW_PAGE
import build.raft.app.RAFT_IN_APP_BROWSER_OUTBOUND_KEY
import build.raft.app.RAFT_IN_APP_BROWSER_PAGE
import build.raft.app.cmp.host.RaftCmpNavigator
import build.raft.app.members.MEMBER_DETAIL_PAGE
import build.raft.app.shell.RaftArtifactColumnPane
import build.raft.app.shell.RaftProfileColumnCell
import build.raft.app.shell.RaftProfileColumnPanes
import build.raft.app.shell.RaftSupportingCellOpenTarget
import build.raft.app.shell.RaftWideSideColumns
import build.raft.app.shell.raftPaneRoute
import build.raft.app.shell.raftProfileColumnCellOf
import build.raft.app.shell.raftProfileColumnOpenTarget
import build.raft.app.thread.THREAD_FORWARD_BUNDLE_PAGE
import build.raft.app.thread.THREAD_MEMBERS_PAGE
import build.raft.app.thread.THREAD_PAGE
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Pure unit tests for [raftArbitrateWideBack] / [raftArbitrateWideOverlayBack] and
 * presentation-driven supporting-pane routing (#proj-mobile:#774 PR 5).
 */
class RaftBackArbiterTest {
    private val data = JsonObject(mapOf("serverId" to JsonPrimitive("s1"), "channelId" to JsonPrimitive("c1")))

    private class RecordingNavigator : RaftCmpNavigator {
        val opened = mutableListOf<Pair<String, JsonObject>>()

        override fun openPage(pageName: String, pageData: JsonObject) {
            opened += pageName to pageData
        }

        override fun closePage() = Unit
    }

    @Test
    fun enforcesStrictFiveStepPrecedenceOrder() {
        val profile = RaftProfileColumnPanes().open(CHANNEL_SETTINGS_PAGE, data).openFrom(RaftProfileColumnCell.Details, THREAD_MEMBERS_PAGE, data)
        val artifact = RaftArtifactColumnPane().open(RAFT_ARTIFACT_VIEWER_PAGE, data, profile)

        // 1. Artifact fullscreen wins over row expand, supporting panes, and detail sub-stack.
        val fullscreenState =
            RaftBackArbiterState(
                artifactFullscreenActive = true,
                rowExpanded = true,
                profile = profile,
                profileShown = true,
                artifact = artifact,
                artifactShown = true,
                detailSubStackDepth = 3,
                detailSubStackShown = true,
            )
        assertEquals(RaftBackArbiterAction.ExitArtifactFullscreen, raftArbitrateWideBack(fullscreenState))
        assertEquals(RaftBackArbiterAction.ExitArtifactFullscreen, raftArbitrateWideOverlayBack(fullscreenState))

        // 2. Row expand wins over supporting panes and detail sub-stack once fullscreen is off.
        val expandState =
            RaftBackArbiterState(
                artifactFullscreenActive = false,
                rowExpanded = true,
                profile = profile,
                profileShown = true,
                artifact = artifact,
                artifactShown = true,
                detailSubStackDepth = 3,
                detailSubStackShown = true,
            )
        assertEquals(RaftBackArbiterAction.RestoreRowExpand, raftArbitrateWideBack(expandState))
        assertEquals(RaftBackArbiterAction.RestoreRowExpand, raftArbitrateWideOverlayBack(expandState))

        // 3. Top visible supporting pane wins over detail sub-stack (Artifact opened after profile);
        //    overlay arbiter returns null so supporting cell handlers stay ordered below in-page steps.
        val artifactSupportingState =
            RaftBackArbiterState(
                profile = profile,
                profileShown = true,
                artifact = artifact,
                artifactShown = true,
                detailSubStackDepth = 3,
                detailSubStackShown = true,
            )
        assertEquals(RaftBackArbiterAction.PopArtifactColumn, raftArbitrateWideBack(artifactSupportingState))
        assertEquals(null, raftArbitrateWideOverlayBack(artifactSupportingState))

        // 3b. Once Artifact is closed, visible profile/details supporting column pops next.
        assertEquals(
            RaftBackArbiterAction.PopProfileColumn,
            raftArbitrateWideBack(
                RaftBackArbiterState(
                    profile = profile,
                    profileShown = true,
                    artifact = artifact.cleared(),
                    artifactShown = false,
                    detailSubStackDepth = 3,
                    detailSubStackShown = true,
                ),
            ),
        )

        // 4. Once supporting panes are closed, visible detail sub-stack (depth > 1) pops next.
        assertEquals(
            RaftBackArbiterAction.PopDetailSubStack,
            raftArbitrateWideBack(
                RaftBackArbiterState(
                    detailSubStackDepth = 2,
                    detailSubStackShown = true,
                ),
            ),
        )

        // 5. At depth 1 with nothing else open, falls through to Existing (shell history / platform).
        assertEquals(
            RaftBackArbiterAction.Existing,
            raftArbitrateWideBack(
                RaftBackArbiterState(
                    detailSubStackDepth = 1,
                    detailSubStackShown = true,
                ),
            ),
        )
    }

    @Test
    fun skipsHiddenRowTabColumnsAndInactiveOrOverlayStates() {
        val profile = RaftProfileColumnPanes().open(CHANNEL_SETTINGS_PAGE, data).openFrom(RaftProfileColumnCell.Details, THREAD_MEMBERS_PAGE, data)
        val artifact = RaftArtifactColumnPane().open(RAFT_ARTIFACT_VIEWER_PAGE, data, profile)

        // Artifact is on top of profile, but hidden behind a row tab -> falls back to visible profile.
        assertEquals(
            RaftBackArbiterAction.PopProfileColumn,
            raftArbitrateWideBack(
                RaftBackArbiterState(
                    profile = profile,
                    profileShown = true,
                    artifact = artifact,
                    artifactShown = false,
                ),
            ),
        )

        // Both supporting columns hidden behind row tabs -> skips them and falls through to detail sub-stack / Existing.
        assertEquals(
            RaftBackArbiterAction.PopDetailSubStack,
            raftArbitrateWideBack(
                RaftBackArbiterState(
                    profile = profile,
                    profileShown = false,
                    artifact = artifact,
                    artifactShown = false,
                    detailSubStackDepth = 2,
                    detailSubStackShown = true,
                ),
            ),
        )
        assertEquals(
            RaftBackArbiterAction.Existing,
            raftArbitrateWideBack(
                RaftBackArbiterState(
                    profile = profile,
                    profileShown = false,
                    artifact = artifact,
                    artifactShown = false,
                    detailSubStackDepth = 2,
                    detailSubStackShown = false,
                ),
            ),
        )

        // Inactive pane or Tasks overlay open always yields Existing (never steals Back unseen).
        assertEquals(
            RaftBackArbiterAction.Existing,
            raftArbitrateWideBack(
                RaftBackArbiterState(
                    active = false,
                    artifactFullscreenActive = true,
                    rowExpanded = true,
                    profile = profile,
                    profileShown = true,
                    artifact = artifact,
                    artifactShown = true,
                ),
            ),
        )
        assertEquals(
            RaftBackArbiterAction.Existing,
            raftArbitrateWideBack(
                RaftBackArbiterState(
                    overlayOpen = true,
                    artifactFullscreenActive = true,
                    rowExpanded = true,
                    profile = profile,
                    profileShown = true,
                    artifact = artifact,
                    artifactShown = true,
                ),
            ),
        )
    }

    @Test
    fun wideSideColumnsBackFollowsExactArbiterOrderAcrossFullscreenExpandArtifactAndMultiDepthDetails() {
        val columns = RaftWideSideColumns()
        val logs = mutableListOf<String>()
        val fullscreenToken = Any()

        // Open Profile (depth 1), then Artifact, then Details (depth 1 -> depth 2), then expand + fullscreen.
        val p1 = RaftProfileColumnPanes().open(MEMBER_DETAIL_PAGE, data)
        columns.profile = p1
        columns.artifact = RaftArtifactColumnPane().open(RAFT_ARTIFACT_VIEWER_PAGE, data, p1)
        columns.profile = p1.open(CHANNEL_SETTINGS_PAGE, data).openFrom(RaftProfileColumnCell.Details, THREAD_MEMBERS_PAGE, data)
        columns.profileShown = true
        columns.artifactShown = true
        columns.expand.expand("details")
        columns.artifactFullscreen.enter(fullscreenToken)

        // Overlay open blocks every step.
        assertFalse(columns.back(overlayOpen = true, source = "cmd_bracket", log = logs::add))
        assertTrue(columns.artifactFullscreen.isActive)

        // Step 1: exit Artifact fullscreen.
        assertTrue(columns.back(overlayOpen = false, source = "cmd_bracket", log = logs::add))
        assertFalse(columns.artifactFullscreen.isActive)
        assertEquals("details", columns.expand.region)

        // Step 2: restore row expand.
        assertTrue(columns.back(overlayOpen = false, source = "cmd_bracket", log = logs::add))
        assertEquals(null, columns.expand.region)
        assertEquals(2, columns.profile.details.entries.size)

        // Step 3: pop Details depth 2 -> 1 (opened after Artifact).
        assertTrue(columns.back(overlayOpen = false, source = "cmd_bracket", log = logs::add))
        assertEquals(listOf(CHANNEL_SETTINGS_PAGE), columns.profile.details.entries.map { it.pageName })
        assertTrue(columns.artifact.isOpen)

        // Step 4: close Details depth 1 -> 0.
        assertTrue(columns.back(overlayOpen = false, source = "cmd_bracket", log = logs::add))
        assertFalse(columns.profile.details.isOpen)
        assertTrue(columns.artifact.isOpen)

        // Step 5: close Artifact (now on top of remaining Profile p1).
        assertTrue(columns.back(overlayOpen = false, source = "cmd_bracket", log = logs::add))
        assertFalse(columns.artifact.isOpen)
        assertTrue(columns.profile.profile.isOpen)

        // Step 6: close Profile p1.
        assertTrue(columns.back(overlayOpen = false, source = "cmd_bracket", log = logs::add))
        assertFalse(columns.profile.isOpen)

        // Step 7: nothing left -> returns false so shell history steps.
        assertFalse(columns.back(overlayOpen = false, source = "cmd_bracket", log = logs::add))
        assertEquals(
            listOf(
                "wide_history_back source=cmd_bracket pops=artifact_fullscreen",
                "wide_history_back source=cmd_bracket pops=row_expand",
                "wide_history_back source=cmd_bracket pops=profile_column cell=details",
                "wide_history_back source=cmd_bracket pops=profile_column cell=details",
                "wide_history_back source=cmd_bracket pops=artifact_column",
                "wide_history_back source=cmd_bracket pops=profile_column cell=profile",
            ),
            logs,
        )
    }

    @Test
    fun reopenOnPreservesMultiDepthOrderAndRoutesForwardBundleAndOutboundBrowserCleanly() {
        val columns = RaftWideSideColumns()
        val p1 = RaftProfileColumnPanes().open(MEMBER_DETAIL_PAGE, data)
        columns.profile = p1
        columns.artifact = RaftArtifactColumnPane().open(RAFT_ARTIFACT_VIEWER_PAGE, data, p1)
        columns.profile =
            p1.open(CHANNEL_SETTINGS_PAGE, data)
                .openFrom(RaftProfileColumnCell.Details, THREAD_FORWARD_BUNDLE_PAGE, data)

        val navigator = RecordingNavigator()
        columns.reopenOn(navigator)
        assertEquals(
            listOf(MEMBER_DETAIL_PAGE, RAFT_ARTIFACT_VIEWER_PAGE, CHANNEL_SETTINGS_PAGE, THREAD_FORWARD_BUNDLE_PAGE),
            navigator.opened.map { it.first },
        )
        assertFalse(columns.profile.isOpen)
        assertFalse(columns.artifact.isOpen)

        // Forward bundle routes to Details cell; outbound InAppBrowser escapes to FullWindow.
        assertEquals(RaftProfileColumnCell.Details, raftProfileColumnCellOf(THREAD_FORWARD_BUNDLE_PAGE))
        assertEquals(
            RaftPagePresentation.Supporting(RaftSupportingPaneSlot.Details),
            raftPaneRoute(wide = true, pageName = THREAD_FORWARD_BUNDLE_PAGE, pageData = data),
        )
        val outboundData = JsonObject(data + (RAFT_IN_APP_BROWSER_OUTBOUND_KEY to JsonPrimitive(true)))
        assertEquals(
            RaftPagePresentation.FullWindow,
            raftPaneRoute(wide = true, pageName = RAFT_IN_APP_BROWSER_PAGE, pageData = outboundData),
        )
        assertEquals(
            RaftSupportingCellOpenTarget.OuterWindow,
            raftProfileColumnOpenTarget(RAFT_IN_APP_BROWSER_PAGE, outboundData),
        )
        assertEquals(
            RaftSupportingCellOpenTarget.OuterWindow,
            raftProfileColumnOpenTarget(RAFT_FILE_PREVIEW_PAGE, data),
        )
        assertEquals(
            RaftSupportingCellOpenTarget.MainDetail,
            raftProfileColumnOpenTarget(THREAD_PAGE, data),
        )
    }
}
