package build.raft.app.compat.ui

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RaftHostImeInsetsTest {
    private data class Case(
        val name: String,
        val composeImePx: Int,
        val hostImePx: Int?,
        val hostAnimating: Boolean,
        val expectedPx: Int,
    )

    private class CountingWindowInsets(private val bottomPx: Int) : WindowInsets {
        var bottomReads: Int = 0

        override fun getLeft(density: Density, layoutDirection: LayoutDirection): Int = 0
        override fun getTop(density: Density): Int = 0
        override fun getRight(density: Density, layoutDirection: LayoutDirection): Int = 0
        override fun getBottom(density: Density): Int {
            bottomReads += 1
            return bottomPx
        }
    }

    @Test
    fun keyboardInsetPrefersTheHostReportUnlessAnAnimationDrivesCompose() {
        listOf(
            // iOS / tests: no host report, WindowInsets.ime alone.
            Case("no host report", composeImePx = 640, hostImePx = null, hostAnimating = false, expectedPx = 640),
            // Hands 1af517cc: the keyboard opened without an animation; Compose still reads 0.
            Case("stale compose on open", composeImePx = 0, hostImePx = 1006, hostAnimating = false, expectedPx = 1006),
            // ...and a keyboard that closed the same way must not leave the composer floating.
            Case("stale compose on close", composeImePx = 1006, hostImePx = 0, hostAnimating = false, expectedPx = 0),
            // A platform animation: follow Compose's frame-by-frame value, not the end state.
            Case("animating open", composeImePx = 310, hostImePx = 1006, hostAnimating = true, expectedPx = 310),
            Case("animating close", composeImePx = 420, hostImePx = 0, hostAnimating = true, expectedPx = 420),
            Case("settled", composeImePx = 1006, hostImePx = 1006, hostAnimating = false, expectedPx = 1006),
        ).forEach { case ->
            assertEquals(
                case.expectedPx,
                resolveRaftImeBottomPx(case.composeImePx, case.hostImePx, case.hostAnimating),
                case.name,
            )
        }
    }

    @Test
    fun raftImeBottomPxShortCircuitsComposeWindowInsetsWhenHostOwnsInset() {
        val density = Density(2f)
        val ime = CountingWindowInsets(bottomPx = 777)
        val host = RaftHostImeInsets().apply {
            imeBottomPx = 960
            imeAnimationRunning = false
        }

        // When host owns the inset, WindowInsets.ime.getBottom must NOT be read (zero dual subscription).
        assertEquals(960, raftImeBottomPx(ime, host, density))
        assertEquals(0, ime.bottomReads)

        // When host reports imeAnimationRunning=true, fall back to WindowInsets.ime.
        host.imeAnimationRunning = true
        assertEquals(777, raftImeBottomPx(ime, host, density))
        assertEquals(1, ime.bottomReads)

        // When host is null, read WindowInsets.ime directly.
        assertEquals(777, raftImeBottomPx(ime, null, density))
        assertEquals(2, ime.bottomReads)
    }

    @Test
    fun inactiveDelegateProxyReturnsZeroWithoutReadingParentSnapshotState() {
        val density = Density(2f)
        val ime = CountingWindowInsets(bottomPx = 500)
        val windowHost = RaftHostImeInsets().apply { imeBottomPx = 1158 }
        val proxy = RaftHostImeInsets(delegate = windowHost)

        // Active proxy reads windowHost synchronously.
        assertEquals(1158, raftImeBottomPx(ime, proxy, density))
        assertEquals(0, ime.bottomReads)

        // Inactive proxy short-circuits to 0 and must NOT observe windowHost's snapshot reads.
        proxy.active = false
        val observedObjects = mutableSetOf<Any>()
        val result =
            Snapshot.observe(readObserver = { observedObjects += it }) {
                raftImeBottomPx(ime, proxy, density)
            }
        assertEquals(0, result)
        assertEquals(0, ime.bottomReads)
        assertEquals(1, observedObjects.size)

        // Compare against active proxy which reads additional snapshot state from windowHost.
        proxy.active = true
        val activeObservedObjects = mutableSetOf<Any>()
        val activeResult =
            Snapshot.observe(readObserver = { activeObservedObjects += it }) {
                raftImeBottomPx(ime, proxy, density)
            }
        assertEquals(1158, activeResult)
        assertTrue(activeObservedObjects.size > observedObjects.size)
        assertFalse(proxy.effectiveImeAnimationRunning)
    }

    @Test
    fun resolveRaftImeAwareBottomPaddingPxPrefersImeOverSafeAreaWithoutDoubleCounting() {
        // Keyboard closed: exact base + bottom safe area parity.
        assertEquals(
            138,
            resolveRaftImeAwareBottomPaddingPx(basePaddingPx = 36, bottomSafeAreaPx = 102, imeBottomPx = 0),
        )
        // Keyboard open taller than safe area: base + imeBottomPx (never base + safeArea + ime).
        assertEquals(
            1044,
            resolveRaftImeAwareBottomPaddingPx(basePaddingPx = 36, bottomSafeAreaPx = 102, imeBottomPx = 1008),
        )
        // Keyboard animating below safe area: floor stays at safe area.
        assertEquals(
            138,
            resolveRaftImeAwareBottomPaddingPx(basePaddingPx = 36, bottomSafeAreaPx = 102, imeBottomPx = 48),
        )
        // Zero safe area / negative inputs clamped cleanly to 0.
        assertEquals(
            300,
            resolveRaftImeAwareBottomPaddingPx(basePaddingPx = -4, bottomSafeAreaPx = -10, imeBottomPx = 300),
        )
        assertEquals(
            0,
            resolveRaftImeAwareBottomPaddingPx(basePaddingPx = 0, bottomSafeAreaPx = 0, imeBottomPx = -20),
        )
    }

    @Test
    fun resolveRaftImeExtraAboveSafeAreaPxAvoidsDoubleSafeArea() {
        assertEquals(0, resolveRaftImeExtraAboveSafeAreaPx(bottomSafeAreaPx = 102, imeBottomPx = 0))
        assertEquals(0, resolveRaftImeExtraAboveSafeAreaPx(bottomSafeAreaPx = 102, imeBottomPx = 80))
        assertEquals(906, resolveRaftImeExtraAboveSafeAreaPx(bottomSafeAreaPx = 102, imeBottomPx = 1008))
        assertEquals(300, resolveRaftImeExtraAboveSafeAreaPx(bottomSafeAreaPx = -10, imeBottomPx = 300))
    }

    @Test
    fun resolveRaftImeAwareSheetHeightPxKeepsClosedParityAndExpandsAboveOpenKeyboard() {
        // Keyboard closed: exact 50% of 780px viewport.
        assertEquals(390, resolveRaftImeAwareSheetHeightPx(maxHeightPx = 780, fraction = 0.5f, imeBottomPx = 0))
        // Keyboard open (336px on 780px viewport): expands to 726px so visible area above keyboard stays 390px.
        assertEquals(726, resolveRaftImeAwareSheetHeightPx(maxHeightPx = 780, fraction = 0.5f, imeBottomPx = 336))
        // Compact viewport (667px SE): clamps cleanly to maxHeightPx (never exceeds parent).
        assertEquals(667, resolveRaftImeAwareSheetHeightPx(maxHeightPx = 667, fraction = 0.5f, imeBottomPx = 336))
        // Negative inputs clamped cleanly.
        assertEquals(0, resolveRaftImeAwareSheetHeightPx(maxHeightPx = -10, fraction = 0.5f, imeBottomPx = 336))
    }

    @Test
    fun shouldYieldSecondaryChromeForImeYieldsOnlyWhenImeOpenAndNotPinned() {
        assertFalse(shouldYieldSecondaryChromeForIme(imeVisible = false))
        assertFalse(shouldYieldSecondaryChromeForIme(imeVisible = false, keepSecondaryVisible = true))
        assertTrue(shouldYieldSecondaryChromeForIme(imeVisible = true))
        assertFalse(shouldYieldSecondaryChromeForIme(imeVisible = true, keepSecondaryVisible = true))
    }

    @Test
    fun raftImeViewportCoordinatorTracksMultipleClaimantsAndPaddingValuesTracksLiveIme() {
        val coordinator = RaftImeViewportCoordinator()
        val tokenA = Any()
        val tokenB = Any()
        assertFalse(coordinator.isContentPaddingClaimed)

        coordinator.claim(tokenA)
        assertTrue(coordinator.isContentPaddingClaimed)

        coordinator.claim(tokenB)
        coordinator.release(tokenA)
        assertTrue(coordinator.isContentPaddingClaimed)

        coordinator.release(tokenB)
        assertFalse(coordinator.isContentPaddingClaimed)

        val density = Density(2f)
        val ime = CountingWindowInsets(bottomPx = 0)
        val host = RaftHostImeInsets().apply { imeBottomPx = 0 }
        val padding =
            RaftImeAwarePaddingValues(
                start = 12.dp,
                top = 16.dp,
                end = 14.dp,
                baseBottom = 48.dp,
                ime = ime,
                hostIme = host,
                density = density,
            )
        assertEquals(12.dp, padding.calculateLeftPadding(LayoutDirection.Ltr))
        assertEquals(14.dp, padding.calculateRightPadding(LayoutDirection.Ltr))
        assertEquals(14.dp, padding.calculateLeftPadding(LayoutDirection.Rtl))
        assertEquals(12.dp, padding.calculateRightPadding(LayoutDirection.Rtl))
        assertEquals(16.dp, padding.calculateTopPadding())
        assertEquals(48.dp, padding.calculateBottomPadding())

        // Keyboard shorter than baseBottom keeps baseBottom; taller keyboard expands without double-counting.
        host.imeBottomPx = 60 // 30dp
        assertEquals(48.dp, padding.calculateBottomPadding())

        host.imeBottomPx = 560 // 280dp
        assertEquals(280.dp, padding.calculateBottomPadding())
    }
}
