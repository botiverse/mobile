package build.raft.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class RaftWebViewViewportRestoreTest {
    private fun sample(
        zoom: Double = 3.0,
        x: Double = 400.0,
        y: Double = 900.0,
        contentWidth: Double = 390.0 * 3.0,
        contentHeight: Double = 844.0 * 3.0,
        insetTop: Double = 0.0,
    ) = RaftWebViewViewportSample(
        zoomScale = zoom,
        offsetX = x,
        offsetY = y,
        contentWidth = contentWidth,
        contentHeight = contentHeight,
        viewportWidth = 390.0,
        viewportHeight = 844.0,
        insetTop = insetTop,
    )

    @Test
    fun restingPageIsNotWorthRestoring() {
        assertFalse(sample(zoom = 1.0, x = 0.0, y = 0.0).isWorthRestoring)
        // The resting offset under a top inset is -inset.
        assertFalse(sample(zoom = 1.0, x = 0.0, y = -47.0, insetTop = 47.0).isWorthRestoring)
        assertTrue(sample(zoom = 2.0, x = 0.0, y = 0.0).isWorthRestoring)
        assertTrue(sample(zoom = 1.0, x = 0.0, y = 300.0).isWorthRestoring)
    }

    @Test
    fun invalidSamplesAreNeverRestored() {
        assertFalse(sample(zoom = Double.NaN).isWorthRestoring)
        assertFalse(sample(zoom = 0.0).isWorthRestoring)
        assertFalse(sample().copy(viewportWidth = 0.0).isWorthRestoring)
    }

    @Test
    fun pickPrefersTheKillSampleUnlessWebKitResetIt() {
        val atKill = sample(zoom = 2.5)
        val polled = sample(zoom = 3.0)
        assertSame(atKill, raftWebViewViewportPickRestoreSample(atKill, polled))
        val reset = sample(zoom = 1.0, x = 0.0, y = 0.0)
        assertSame(polled, raftWebViewViewportPickRestoreSample(reset, polled))
        assertSame(polled, raftWebViewViewportPickRestoreSample(null, polled))
        assertNull(raftWebViewViewportPickRestoreSample(reset, null))
        assertNull(raftWebViewViewportPickRestoreSample(null, sample(zoom = 1.0, x = 0.0, y = 0.0)))
    }

    @Test
    fun planScalesContentWithZoomAndKeepsAReachableOffset() {
        // Freshly reloaded at zoom 1 with the same layout: the zoomed content reaches the offset.
        val plan = raftWebViewViewportRestorePlan(
            wanted = sample(),
            currentZoom = 1.0,
            currentContentWidth = 390.0,
            currentContentHeight = 844.0,
            viewportWidth = 390.0,
            viewportHeight = 844.0,
            minZoom = 1.0,
            maxZoom = 10.0,
        )
        assertNotNull(plan)
        assertEquals(3.0, plan.zoomScale)
        assertEquals(400.0, plan.offsetX)
        assertEquals(900.0, plan.offsetY)
        assertTrue(plan.complete)
    }

    @Test
    fun planClampsOffsetWhileContentIsStillShort() {
        // The React page has not grown yet: half the height it had.
        val plan = raftWebViewViewportRestorePlan(
            wanted = sample(y = 2000.0),
            currentZoom = 1.0,
            currentContentWidth = 390.0,
            currentContentHeight = 422.0,
            viewportWidth = 390.0,
            viewportHeight = 844.0,
            minZoom = 1.0,
            maxZoom = 10.0,
        )
        assertNotNull(plan)
        assertEquals(3.0, plan.zoomScale)
        assertEquals(422.0 * 3.0 - 844.0, plan.offsetY)
        assertFalse(plan.complete)
    }

    @Test
    fun planHonoursTheScrollViewZoomRangeOnly() {
        val wanted = sample(zoom = 12.0, x = 0.0, y = 0.0)
        val capped = raftWebViewViewportRestorePlan(wanted, 1.0, 390.0, 844.0, 390.0, 844.0, minZoom = 1.0, maxZoom = 5.0)
        assertEquals(5.0, capped?.zoomScale)
        val open = raftWebViewViewportRestorePlan(wanted, 1.0, 390.0, 844.0, 390.0, 844.0, minZoom = 1.0, maxZoom = 20.0)
        assertEquals(12.0, open?.zoomScale)
    }

    @Test
    fun planRespectsInsetsAndNeverGoesNegativeRange() {
        val plan = raftWebViewViewportRestorePlan(
            wanted = sample(zoom = 1.0, x = -50.0, y = -200.0),
            currentZoom = 1.0,
            currentContentWidth = 100.0,
            currentContentHeight = 100.0,
            viewportWidth = 390.0,
            viewportHeight = 844.0,
            minZoom = 1.0,
            maxZoom = 1.0,
            insetTop = 47.0,
        )
        assertNotNull(plan)
        assertEquals(0.0, plan.offsetX)
        assertEquals(-47.0, plan.offsetY)
    }

    @Test
    fun planRejectsUnusableState() {
        assertNull(raftWebViewViewportRestorePlan(sample(), 0.0, 390.0, 844.0, 390.0, 844.0, 1.0, 10.0))
        assertNull(raftWebViewViewportRestorePlan(sample(), 1.0, 390.0, 844.0, 0.0, 844.0, 1.0, 10.0))
        assertNull(raftWebViewViewportRestorePlan(sample(zoom = Double.NaN), 1.0, 390.0, 844.0, 390.0, 844.0, 1.0, 10.0))
    }

    @Test
    fun sameDocumentIgnoresQueryAndFragmentOnly() {
        val base = "https://Example.test/artifact/pt_8b020ad6"
        assertTrue(raftWebViewViewportRestoreSameDocument(base, "https://example.test/artifact/pt_8b020ad6?ticket=x#c1"))
        assertTrue(raftWebViewViewportRestoreSameDocument("$base/", base))
        assertFalse(raftWebViewViewportRestoreSameDocument(base, "https://example.test/artifact/pt_other"))
        assertFalse(raftWebViewViewportRestoreSameDocument(base, "https://other.test/artifact/pt_8b020ad6"))
        assertFalse(raftWebViewViewportRestoreSameDocument(base, "about:blank"))
        assertFalse(raftWebViewViewportRestoreSameDocument("", ""))
    }

    @Test
    fun guardAllowsTwoQuickRestoresThenOnePlainReload() {
        val guard = RaftWebViewViewportRestoreGuard(maxConsecutive = 2, windowMs = 60_000L)
        assertTrue(guard.onProcessGone(0L))
        guard.onRestoreApplied(1_000L)
        assertTrue(guard.onProcessGone(15_000L))
        guard.onRestoreApplied(16_000L)
        assertFalse(guard.onProcessGone(30_000L))
        // Nothing restored after the plain reload: the next kill may restore again.
        assertTrue(guard.onProcessGone(40_000L))
    }

    @Test
    fun guardForgetsKillsLongAfterARestore() {
        val guard = RaftWebViewViewportRestoreGuard(maxConsecutive = 2, windowMs = 60_000L)
        assertTrue(guard.onProcessGone(0L))
        guard.onRestoreApplied(1_000L)
        assertTrue(guard.onProcessGone(15_000L))
        guard.onRestoreApplied(16_000L)
        assertTrue(guard.onProcessGone(200_000L))
    }
}
