package build.raft.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Desktop Mode's iOS fit (1.40.0 iPad Artifact column report): the 1280 layout fills the WebView's own width. */
class RaftWebViewDesktopFitTest {
    private fun near(expected: Double, actual: Double?, tolerance: Double = 1e-6) {
        assertNotNull(actual)
        assertTrue(kotlin.math.abs(expected - actual) <= tolerance, "expected $expected, was $actual")
    }

    @Test
    fun fitZoomIsTheWebViewsOwnWidthOverTheDesktopWidth() {
        // The Artifact column's width (iPad Air 11" landscape, expanded column 730 pt; the first report's 633 pt),
        // never the window's (1180 pt).
        near(730.0 / 1280.0, raftWebViewDesktopFitZoom(730.0))
        near(633.0 / 1280.0, raftWebViewDesktopFitZoom(633.0))
        near(390.0 / 1280.0, raftWebViewDesktopFitZoom(390.0))
        near(1180.0 / 1280.0, raftWebViewDesktopFitZoom(1180.0))
        assertEquals(RaftFilePreviewDesktopViewportWidth, 1280)
    }

    @Test
    fun noFitWithoutAWidthOrWhereTheViewIsAlreadyDesktopWide() {
        assertNull(raftWebViewDesktopFitZoom(0.0))
        assertNull(raftWebViewDesktopFitZoom(-1.0))
        assertNull(raftWebViewDesktopFitZoom(Double.NaN))
        assertNull(raftWebViewDesktopFitZoom(1280.0))
        assertNull(raftWebViewDesktopFitZoom(1366.0))
        assertNull(raftWebViewDesktopFitZoom(730.0, desktopCssWidth = 0))
    }

    @Test
    fun theReportedStateIsBroughtBackToTheFitWithTheLeftEdgeShown() {
        // full.jpg: zoom ~0.64 in a 730 pt view, the page ~819 pt wide, scrolled to its right end (~89 pt).
        val plan = raftWebViewDesktopFitPlan(viewWidthPt = 730.0, currentZoom = 0.64, offsetX = 89.0, insetLeft = 0.0, minZoom = 0.25, maxZoom = 5.0)
        assertNotNull(plan)
        near(730.0 / 1280.0, plan.zoomScale)
        assertEquals(0.0, plan.offsetX)
        assertFalse(plan.lowersMinimumZoom)
        // visualViewport.width (view / zoom) is the layout width again: the page's popovers are not judged hidden.
        near(1280.0, 730.0 / plan.zoomScale, tolerance = 1e-6)
    }

    @Test
    fun alreadyFittedChangesNothing() {
        assertNull(raftWebViewDesktopFitPlan(730.0, currentZoom = 730.0 / 1280.0, offsetX = 0.0, insetLeft = 0.0, minZoom = 0.25, maxZoom = 5.0))
        // Within the shared epsilons.
        assertNull(raftWebViewDesktopFitPlan(730.0, currentZoom = 730.0 / 1280.0 + 0.005, offsetX = 0.5, insetLeft = 0.0, minZoom = 0.25, maxZoom = 5.0))
        // Nothing to fit at a desktop width.
        assertNull(raftWebViewDesktopFitPlan(1366.0, currentZoom = 1.3, offsetX = 40.0, insetLeft = 0.0, minZoom = 0.25, maxZoom = 5.0))
        assertNull(raftWebViewDesktopFitPlan(730.0, currentZoom = Double.NaN, offsetX = 0.0, insetLeft = 0.0, minZoom = 0.25, maxZoom = 5.0))
    }

    @Test
    fun aRightScrolledFittedPageOnlyMovesBackToItsRestingEdge() {
        val plan = raftWebViewDesktopFitPlan(730.0, currentZoom = 730.0 / 1280.0, offsetX = 30.0, insetLeft = 8.0, minZoom = 0.25, maxZoom = 5.0)
        assertNotNull(plan)
        near(730.0 / 1280.0, plan.zoomScale)
        assertEquals(-8.0, plan.offsetX)
        assertFalse(plan.lowersMinimumZoom)
    }

    @Test
    fun aMinimumZoomAboveTheFitIsLoweredAndAMaximumBelowItCaps() {
        val lowered = raftWebViewDesktopFitPlan(730.0, currentZoom = 0.64, offsetX = 89.0, insetLeft = 0.0, minZoom = 0.64, maxZoom = 5.0)
        assertNotNull(lowered)
        assertTrue(lowered.lowersMinimumZoom)
        near(730.0 / 1280.0, lowered.zoomScale)

        val capped = raftWebViewDesktopFitPlan(730.0, currentZoom = 1.0, offsetX = 0.0, insetLeft = 0.0, minZoom = 0.25, maxZoom = 0.5)
        assertNotNull(capped)
        assertEquals(0.5, capped.zoomScale)
    }

    @Test
    fun probeResultIsLoggedOnlyAsNumbers() {
        val line = "clientWidth=1280 innerWidth=1140.6 vvWidth=1140.63 vvHeight=1240 vvLeft=139.37 vvTop=0 vvScale=1"
        assertEquals(line, raftWebViewDesktopProbeForLog(line))
        assertEquals("probe=failed", raftWebViewDesktopProbeForLog("probe=failed"))
        assertEquals("probe=none", raftWebViewDesktopProbeForLog(null))
        assertEquals("probe=none", raftWebViewDesktopProbeForLog("clientWidth=1280 title=secret"))
        assertEquals("probe=none", raftWebViewDesktopProbeForLog(42))
    }
}
