package build.raft.app.nav

import build.raft.app.shell.RaftSidePaneHeadButton
import build.raft.app.shell.raftSidePaneHeadButtons
import build.raft.designsystem.components.raftPaneGridHeadFit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Exhaustive unit tests for [RaftPaneContext], [raftPaneHeadChrome], and [raftPaneColumnHeadSpec]
 * covering every `(placement, depth, hasCollapseButton)` combination (#proj-mobile:#774 PR 2).
 */
class RaftPaneContextTest {
    @Test
    fun supportingPaneChromeDerivationAcrossDepthAndCollapse() {
        // depth <= 1: close only, no back
        for (depth in listOf(0, 1)) {
            assertEquals(
                RaftPaneHeadChrome(showBack = false, showClose = true, leadButtons = 0),
                raftPaneHeadChrome(RaftPanePlacement.Supporting, depth = depth, hasCollapseButton = false),
            )
            assertEquals(
                RaftPaneHeadChrome(showBack = false, showClose = true, leadButtons = 1),
                raftPaneHeadChrome(RaftPanePlacement.Supporting, depth = depth, hasCollapseButton = true),
            )
        }
        // depth > 1: back + close; leadButtons = 2 when collapse chevron is also present
        for (depth in listOf(2, 3)) {
            assertEquals(
                RaftPaneHeadChrome(showBack = true, showClose = true, leadButtons = 1),
                raftPaneHeadChrome(RaftPanePlacement.Supporting, depth = depth, hasCollapseButton = false),
            )
            assertEquals(
                RaftPaneHeadChrome(showBack = true, showClose = true, leadButtons = 2),
                raftPaneHeadChrome(RaftPanePlacement.Supporting, depth = depth, hasCollapseButton = true),
            )
        }
    }

    @Test
    fun detailSubStackPaneChromeNeverShowsCloseAndShowsBackOnlyPastRoot() {
        // depth <= 1: neither back nor close
        for (depth in listOf(0, 1)) {
            assertEquals(
                RaftPaneHeadChrome(showBack = false, showClose = false, leadButtons = 0),
                raftPaneHeadChrome(RaftPanePlacement.DetailSubStack, depth = depth, hasCollapseButton = false),
            )
            assertEquals(
                RaftPaneHeadChrome(showBack = false, showClose = false, leadButtons = 1),
                raftPaneHeadChrome(RaftPanePlacement.DetailSubStack, depth = depth, hasCollapseButton = true),
            )
        }
        // depth > 1: back only, never close
        for (depth in listOf(2, 3)) {
            assertEquals(
                RaftPaneHeadChrome(showBack = true, showClose = false, leadButtons = 1),
                raftPaneHeadChrome(RaftPanePlacement.DetailSubStack, depth = depth, hasCollapseButton = false),
            )
            assertEquals(
                RaftPaneHeadChrome(showBack = true, showClose = false, leadButtons = 2),
                raftPaneHeadChrome(RaftPanePlacement.DetailSubStack, depth = depth, hasCollapseButton = true),
            )
        }
    }

    @Test
    fun fullWindowChromeShowsStandardBackAndNeverClose() {
        for (depth in listOf(1, 2)) {
            assertEquals(
                RaftPaneHeadChrome(showBack = true, showClose = false, leadButtons = 1),
                raftPaneHeadChrome(RaftPanePlacement.FullWindow, depth = depth, hasCollapseButton = false),
            )
            assertEquals(
                RaftPaneHeadChrome(showBack = true, showClose = false, leadButtons = 2),
                raftPaneHeadChrome(RaftPanePlacement.FullWindow, depth = depth, hasCollapseButton = true),
            )
        }
    }

    @Test
    fun dialogLightboxChromeShowsCloseAndShowsBackOnlyPastRoot() {
        assertEquals(
            RaftPaneHeadChrome(showBack = false, showClose = true, leadButtons = 0),
            raftPaneHeadChrome(RaftPanePlacement.DialogLightbox, depth = 1, hasCollapseButton = false),
        )
        assertEquals(
            RaftPaneHeadChrome(showBack = false, showClose = true, leadButtons = 1),
            raftPaneHeadChrome(RaftPanePlacement.DialogLightbox, depth = 1, hasCollapseButton = true),
        )
        assertEquals(
            RaftPaneHeadChrome(showBack = true, showClose = true, leadButtons = 1),
            raftPaneHeadChrome(RaftPanePlacement.DialogLightbox, depth = 2, hasCollapseButton = false),
        )
        assertEquals(
            RaftPaneHeadChrome(showBack = true, showClose = true, leadButtons = 2),
            raftPaneHeadChrome(RaftPanePlacement.DialogLightbox, depth = 2, hasCollapseButton = true),
        )
    }

    @Test
    fun actionResolutionAndColumnHeadSpecHonorPlacementAndCallbackAvailability() {
        val pageBack: () -> Unit = {}
        val paneBack: () -> Unit = {}
        val paneClose: () -> Unit = {}
        val fallbackClose: () -> Unit = {}

        // DetailSubStack depth 1: suppresses both back and close even if callbacks are passed.
        val detailRoot =
            RaftPaneContext(
                placement = RaftPanePlacement.DetailSubStack,
                depth = 1,
                topBarCleared = true,
                onNavigateBack = paneBack,
                onClosePane = paneClose,
            )
        assertNull(detailRoot.resolveBackAction(pageBack))
        assertNull(detailRoot.resolveCloseAction(fallbackClose))
        assertEquals(
            RaftPaneColumnHeadSpec(showBack = false, showClose = false, leadButtons = 0, onBack = null, onClose = null),
            raftPaneColumnHeadSpec(detailRoot, hasCollapseButton = false, pageOnBack = pageBack, fallbackOnClose = fallbackClose),
        )

        // DetailSubStack depth 2: shows back (preferring pageBack, else paneBack), never shows close.
        val detailChild = detailRoot.withPushedDepth(onNavigateBack = paneBack)
        assertEquals(2, detailChild.depth)
        assertSame(pageBack, detailChild.resolveBackAction(pageBack))
        assertSame(paneBack, detailChild.resolveBackAction(null))
        assertNull(detailChild.resolveCloseAction(fallbackClose))
        val detailChildSpec =
            raftPaneColumnHeadSpec(detailChild, hasCollapseButton = true, pageOnBack = null, fallbackOnClose = fallbackClose)
        assertTrue(detailChildSpec.showBack)
        assertFalse(detailChildSpec.showClose)
        assertEquals(2, detailChildSpec.leadButtons)
        assertSame(paneBack, detailChildSpec.onBack)
        assertNull(detailChildSpec.onClose)

        // Supporting depth 1 with collapse chevron: leadButtons = 1 (collapse only), close = paneClose.
        val supportingRoot =
            RaftPaneContext(
                placement = RaftPanePlacement.Supporting,
                depth = 1,
                topBarCleared = true,
                onNavigateBack = paneBack,
                onClosePane = paneClose,
            )
        val supportingRootSpec = raftPaneColumnHeadSpec(supportingRoot, hasCollapseButton = true, pageOnBack = pageBack)
        assertFalse(supportingRootSpec.showBack)
        assertTrue(supportingRootSpec.showClose)
        assertEquals(1, supportingRootSpec.leadButtons)
        assertNull(supportingRootSpec.onBack)
        assertSame(paneClose, supportingRootSpec.onClose)

        // Supporting depth 2 with collapse chevron: leadButtons = 2 (collapse + back), close = paneClose.
        val supportingChild = supportingRoot.withPushedDepth(onNavigateBack = paneBack)
        val supportingChildSpec = raftPaneColumnHeadSpec(supportingChild, hasCollapseButton = true)
        assertTrue(supportingChildSpec.showBack)
        assertTrue(supportingChildSpec.showClose)
        assertEquals(2, supportingChildSpec.leadButtons)
        assertSame(paneBack, supportingChildSpec.onBack)
        assertSame(paneClose, supportingChildSpec.onClose)

        // Supporting depth 2 with no back callback at all: leadButtons drops back to 1 (collapse only)
        // so RaftPaneGridColumnHead never reserves space for an unrendered button.
        val supportingNoBack =
            RaftPaneContext(
                placement = RaftPanePlacement.Supporting,
                depth = 2,
                onNavigateBack = null,
                onClosePane = paneClose,
            )
        val noBackSpec = raftPaneColumnHeadSpec(supportingNoBack, hasCollapseButton = true, pageOnBack = null)
        assertFalse(noBackSpec.showBack)
        assertTrue(noBackSpec.showClose)
        assertEquals(1, noBackSpec.leadButtons)
    }

    @Test
    fun legacySidePaneHeadButtonsMatchesSupportingChromeRule() {
        assertEquals(setOf(RaftSidePaneHeadButton.Close), raftSidePaneHeadButtons(depth = 0))
        assertEquals(setOf(RaftSidePaneHeadButton.Close), raftSidePaneHeadButtons(depth = 1))
        assertEquals(setOf(RaftSidePaneHeadButton.Back, RaftSidePaneHeadButton.Close), raftSidePaneHeadButtons(depth = 2))
    }

    @Test
    fun leadButtonsTwoAccountsForBothCollapseAndBackInNarrowHeadFit() {
        // In a 220dp touch column (44dp buttons, 4dp gap), one leading button leaves room for one own
        // action beside Close, whereas two leading buttons (collapse + back) fold that own action into overflow.
        val fitWithOneLead =
            raftPaneGridHeadFit(
                widthDp = 240f,
                leadButtons = raftPaneHeadChrome(RaftPanePlacement.Supporting, depth = 1, hasCollapseButton = true).leadButtons,
                own = 1,
                expand = false,
                close = true,
                menuItems = 0,
                tabs = false,
                buttonDp = 44f,
                startDp = 5f,
                endDp = 5f,
            )
        val fitWithTwoLeads =
            raftPaneGridHeadFit(
                widthDp = 240f,
                leadButtons = raftPaneHeadChrome(RaftPanePlacement.Supporting, depth = 2, hasCollapseButton = true).leadButtons,
                own = 1,
                expand = false,
                close = true,
                menuItems = 0,
                tabs = false,
                buttonDp = 44f,
                startDp = 5f,
                endDp = 5f,
            )
        assertEquals(1, fitWithOneLead.shownOwn)
        assertEquals(0, fitWithTwoLeads.shownOwn)
    }

    @Test
    fun embeddedWidePaneHelperDistinguishesPanePlacements() {
        assertFalse(RaftPaneContext(placement = RaftPanePlacement.FullWindow).isEmbeddedInWidePane)
        assertFalse(RaftPaneContext(placement = RaftPanePlacement.DialogLightbox).isEmbeddedInWidePane)
        assertTrue(RaftPaneContext(placement = RaftPanePlacement.DetailSubStack).isEmbeddedInWidePane)
        assertTrue(RaftPaneContext(placement = RaftPanePlacement.Supporting).isEmbeddedInWidePane)
    }
}
