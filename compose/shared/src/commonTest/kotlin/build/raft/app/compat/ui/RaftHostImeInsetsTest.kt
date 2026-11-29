package build.raft.app.compat.ui

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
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
}
