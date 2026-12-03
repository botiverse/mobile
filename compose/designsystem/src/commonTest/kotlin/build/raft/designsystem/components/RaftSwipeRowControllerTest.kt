package build.raft.designsystem.components

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext

/**
 * RaftSwipeRow's controller, moved from the Activity list's tests (#proj-mobile:#540). #proj-mobile:#68 items 3 & 4: serialized Activity swipe reset state machine (no same-frame stuck
 * offset or snapTo vs animateTo MutatorMutex race, try/finally cleanup, tab-switch dismissal) and
 * coordinated Done full-width expansion + height-collapse exit without snap-back flash.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RaftSwipeRowControllerTest {

    /** Controller jobs run in `backgroundScope`, which `advanceUntilIdle()` skips in coroutines-test 1.11. */
    private fun TestScope.settle(millis: Long = 10_000L) {
        advanceTimeBy(millis)
        runCurrent()
    }

    private enum class OpKind {
        SnapReveal,
        AnimateReveal,
        SnapFullDone,
        AnimateFullDone,
        SnapCollapse,
        AnimateCollapse,
    }

    private data class Op(val kind: OpKind, val target: Float, val animKind: RaftSwipeRowAnimationKind? = null)

    private class FakeRevealDriver(
        initialRevealPx: Float = 0f,
        initialFullSwipe: Float = 0f,
        initialCollapse: Float = 1f,
    ) : RaftSwipeRowRevealDriver {
        override var revealPx: Float = initialRevealPx
        override var fullSwipeProgress: Float = initialFullSwipe
        override var collapseProgress: Float = initialCollapse

        val ops = mutableListOf<Op>()
        var snapRevealGate: CompletableDeferred<Unit>? = null
        var animateRevealGate: CompletableDeferred<Unit>? = null
        var animateCollapseStarted: CompletableDeferred<Unit>? = null
        var fullDoneAtCollapseStart: Float? = null
        var revealAtCollapseStart: Float? = null
        var settleDurationMillis: Long = 120L
        var activeRevealDrivers: Int = 0
        var maxConcurrentRevealDrivers: Int = 0

        override suspend fun snapRevealTo(targetPx: Float) {
            activeRevealDrivers += 1
            if (activeRevealDrivers > maxConcurrentRevealDrivers) {
                maxConcurrentRevealDrivers = activeRevealDrivers
            }
            try {
                ops += Op(OpKind.SnapReveal, targetPx)
                val gate = snapRevealGate
                if (gate != null) {
                    // Hold the in-flight snap across cancellation to simulate a snapTo mid-critical-section.
                    withContext(NonCancellable) { gate.await() }
                }
                revealPx = targetPx
            } finally {
                activeRevealDrivers -= 1
            }
        }

        /** The velocity the last reveal animation started from (null: the reveal's own). */
        var lastRevealVelocity: Float? = null

        override suspend fun animateRevealTo(targetPx: Float, kind: RaftSwipeRowAnimationKind, initialVelocity: Float?) {
            lastRevealVelocity = initialVelocity
            activeRevealDrivers += 1
            if (activeRevealDrivers > maxConcurrentRevealDrivers) {
                maxConcurrentRevealDrivers = activeRevealDrivers
            }
            try {
                ops += Op(OpKind.AnimateReveal, targetPx, kind)
                val gate = animateRevealGate
                if (gate != null) {
                    // Hold the in-flight animate across cancellation to simulate an Animatable mid-mutex.
                    withContext(NonCancellable) { gate.await() }
                }
                val duration =
                    when (kind) {
                        RaftSwipeRowAnimationKind.SlideOut -> RaftSwipeRowSlideOutMillis.toLong()
                        else -> settleDurationMillis
                    }
                val start = revealPx
                if (duration > 0L) {
                    delay(duration / 2)
                    revealPx = (start + targetPx) / 2f
                    delay(duration - duration / 2)
                }
                revealPx = targetPx
            } finally {
                activeRevealDrivers -= 1
            }
        }

        override suspend fun snapFullSwipeTo(target: Float) {
            ops += Op(OpKind.SnapFullDone, target)
            fullSwipeProgress = target
        }

        override suspend fun animateFullSwipeTo(target: Float) {
            ops += Op(OpKind.AnimateFullDone, target)
            val start = fullSwipeProgress
            val duration = RaftSwipeRowFullSwipeExpandMillis.toLong()
            delay(duration / 2)
            fullSwipeProgress = (start + target) / 2f
            delay(duration - duration / 2)
            fullSwipeProgress = target
        }

        override suspend fun snapCollapseTo(target: Float) {
            ops += Op(OpKind.SnapCollapse, target)
            collapseProgress = target
        }

        override suspend fun animateCollapseTo(target: Float, kind: RaftSwipeRowAnimationKind) {
            ops += Op(OpKind.AnimateCollapse, target, kind)
            if (kind == RaftSwipeRowAnimationKind.Collapse) {
                fullDoneAtCollapseStart = fullSwipeProgress
                revealAtCollapseStart = revealPx
            }
            animateCollapseStarted?.complete(Unit)
            val start = collapseProgress
            val duration = RaftSwipeRowCollapseMillis.toLong()
            delay(duration / 2)
            collapseProgress = (start + target) / 2f
            delay(duration - duration / 2)
            collapseProgress = target
        }
    }

    @Test
    fun sameFrameDragAndEndDragBeforeSnapDispatchResetsCleanlyToZero() = runTest {
        val driver = FakeRevealDriver()
        val controller = RaftSwipeRowController(driver = driver, scope = backgroundScope)

        assertTrue(controller.beginDrag())
        assertEquals(RaftSwipeRowPhase.Dragging, controller.phase)
        controller.dragTo(48f)
        controller.endDrag(0f)

        assertEquals(RaftSwipeRowPhase.Idle, controller.phase)
        assertEquals(1, controller.settleVersion)
        settle()

        assertEquals(0f, controller.revealPx)
        assertTrue(
            driver.ops.none { it.kind == OpKind.SnapReveal },
            "cancelled same-frame drag snap must be fenced before touching driver, ops=${driver.ops}",
        )
    }

    @Test
    fun releaseVelocityCarriesIntoTheSettleButASyncKeepsTheRevealsOwn() = runTest {
        val driver = FakeRevealDriver()
        val controller = RaftSwipeRowController(driver = driver, scope = backgroundScope)

        assertTrue(controller.beginDrag())
        controller.dragTo(120f)
        settle(0L)
        controller.endDrag(144f, velocityPxPerSec = 900f)
        settle()
        assertEquals(144f, controller.revealPx)
        assertEquals(900f, driver.lastRevealVelocity, "the settle starts from the finger's release velocity")

        controller.syncRest(0f)
        settle()
        assertEquals(0f, controller.revealPx)
        assertEquals(null, driver.lastRevealVelocity, "a settle the finger did not release keeps the reveal's own velocity")
    }

    @Test
    fun stuckNonZeroOffsetWithClosedOpenRowRecoversOnSyncRest() = runTest {
        val driver = FakeRevealDriver(initialRevealPx = 54f, initialCollapse = 0.5f)
        val controller = RaftSwipeRowController(driver = driver, scope = backgroundScope)

        controller.syncRest(0f)
        settle()

        assertEquals(0f, controller.revealPx)
        assertEquals(1f, controller.collapseProgress)
        assertEquals(RaftSwipeRowPhase.Idle, controller.phase)
    }

    @Test
    fun tabSwitchDeactivationAnimatesTheRowBackToZeroButNeverAbortsACommittedFullSwipe() = runTest {
        val driver = FakeRevealDriver(initialRevealPx = 144f)
        val controller = RaftSwipeRowController(driver = driver, scope = backgroundScope)

        // Switching to another bottom tab (active = false) closes the list's open row: the row syncs to 0.
        controller.syncRest(0f)
        settle()
        assertEquals(0f, controller.revealPx)

        // An already-committed Done animation must NOT be aborted by a concurrent syncRest(0f).
        val doneDriver = FakeRevealDriver(initialRevealPx = 144f)
        val doneController = RaftSwipeRowController(driver = doneDriver, scope = backgroundScope)
        var doneCalls = 0
        doneController.completeFullSwipe(widthPx = 390f, onBeforeFullSwipe = {}, onFullSwipe = { doneCalls += 1 })
        advanceTimeBy(100L)
        runCurrent()
        doneController.syncRest(0f)
        advanceTimeBy(RaftSwipeRowSlideOutMillis.toLong() + RaftSwipeRowCollapseMillis.toLong())
        runCurrent()
        assertEquals(1, doneCalls, "tab deactivation syncRest(0f) must not cancel an already-committed Done")
    }

    @Test
    fun completeDoneRestoresClosedCleanlyIfRowRemainsInCompositionPastHoldWindow() = runTest {
        val driver = FakeRevealDriver(initialRevealPx = 144f)
        val controller = RaftSwipeRowController(driver = driver, scope = backgroundScope)

        controller.completeFullSwipe(widthPx = 390f, onBeforeFullSwipe = {}, onFullSwipe = {})
        advanceTimeBy(RaftSwipeRowSlideOutMillis.toLong() + RaftSwipeRowCollapseMillis.toLong())
        runCurrent()
        assertEquals(RaftSwipeRowPhase.Exited, controller.phase)

        // Still held at 0 height before the grace window expires.
        advanceTimeBy(RaftSwipeRowExitHoldMillis - 10L)
        runCurrent()
        assertEquals(RaftSwipeRowPhase.Exited, controller.phase)
        assertEquals(0f, controller.collapseProgress)

        // Past the hold window, a row that was not removed restores cleanly to closed rest.
        settle()
        assertEquals(RaftSwipeRowPhase.Idle, controller.phase)
        assertEquals(0f, controller.revealPx)
        assertEquals(0f, controller.fullSwipeProgress)
        assertEquals(1f, controller.collapseProgress)
    }

    @Test
    fun beginDragDuringCompletingToggleDoesNotDropToggleRead() = runTest {
        val driver = FakeRevealDriver(initialRevealPx = -260f)
        val snapGate = CompletableDeferred<Unit>()
        driver.snapRevealGate = snapGate
        val controller = RaftSwipeRowController(driver = driver, scope = backgroundScope)

        // Hold a drag snap in flight when completeLeading commits.
        assertTrue(controller.beginDrag())
        controller.dragTo(-260f)
        runCurrent()

        var toggles = 0
        controller.completeLeading(
            onBeforeLeading = {},
            onLeadingAction = { toggles += 1 },
        )
        assertEquals(1, toggles, "onLeadingAction must commit synchronously so spring-back cancellation cannot drop it")
        assertEquals(RaftSwipeRowPhase.CompletingLeading, controller.phase)
        assertFalse(controller.beginDrag(), "beginDrag must be rejected while CompletingLeading is active")

        driver.snapRevealGate = null
        snapGate.complete(Unit)
        advanceTimeBy(40L)
        runCurrent()
        assertEquals(RaftSwipeRowPhase.CompletingLeading, controller.phase)
        assertFalse(controller.beginDrag(), "beginDrag must stay rejected while toggle springs back")

        settle()
        assertEquals(RaftSwipeRowPhase.Idle, controller.phase)
        assertEquals(0f, controller.revealPx)
        assertEquals(1, toggles)
        assertTrue(controller.beginDrag(), "row becomes draggable again once toggle finishes")

        // Even cancelling mid-spring-back never drops a committed toggle write.
        val cancelDriver = FakeRevealDriver(initialRevealPx = -260f)
        val cancelController = RaftSwipeRowController(driver = cancelDriver, scope = backgroundScope)
        var cancelledToggles = 0
        cancelController.completeLeading(onBeforeLeading = {}, onLeadingAction = { cancelledToggles += 1 })
        advanceTimeBy(30L)
        runCurrent()
        cancelController.cancel()
        settle()
        assertEquals(1, cancelledToggles, "cancelling spring-back must never drop onLeadingAction")
        assertEquals(RaftSwipeRowPhase.Idle, cancelController.phase)
    }

    @Test
    fun reentrantDragAndButtonActionsAreIgnoredWhileExiting() = runTest {
        val driver = FakeRevealDriver(initialRevealPx = 144f)
        val controller = RaftSwipeRowController(driver = driver, scope = backgroundScope)

        var doneCalls = 0
        var exitCalls = 0
        var toggleCalls = 0
        controller.completeFullSwipe(widthPx = 390f, onBeforeFullSwipe = {}, onFullSwipe = { doneCalls += 1 })
        assertFalse(controller.beginDrag(), "cannot drag a row while Done is completing")
        controller.completeFullSwipe(widthPx = 390f, onBeforeFullSwipe = {}, onFullSwipe = { doneCalls += 1 })
        controller.completeCollapseExit(onBeforeExit = {}, onExit = { exitCalls += 1 })
        controller.completeLeading(onBeforeLeading = {}, onLeadingAction = { toggleCalls += 1 })

        advanceTimeBy(RaftSwipeRowSlideOutMillis.toLong() + RaftSwipeRowCollapseMillis.toLong())
        runCurrent()

        assertEquals(RaftSwipeRowPhase.Exited, controller.phase)
        assertFalse(controller.beginDrag(), "cannot drag a row while Exited")
        assertEquals(1, doneCalls)
        assertEquals(0, exitCalls)
        assertEquals(0, toggleCalls)
    }

    @Test
    fun raftSwipeRowCollapsedHeightPxHandlesNonFiniteAndOutOfRangeValuesSafely() {
        assertEquals(80, raftSwipeRowCollapsedHeightPx(80, Float.NaN))
        assertEquals(80, raftSwipeRowCollapsedHeightPx(80, Float.POSITIVE_INFINITY))
        assertEquals(80, raftSwipeRowCollapsedHeightPx(80, Float.NEGATIVE_INFINITY))
        assertEquals(0, raftSwipeRowCollapsedHeightPx(0, Float.NaN))
        assertEquals(0, raftSwipeRowCollapsedHeightPx(-10, 1f))
        assertEquals(0, raftSwipeRowCollapsedHeightPx(80, -0.5f))
        assertEquals(0, raftSwipeRowCollapsedHeightPx(80, 0f))
        assertEquals(40, raftSwipeRowCollapsedHeightPx(80, 0.5f))
        assertEquals(80, raftSwipeRowCollapsedHeightPx(80, 1f))
        assertEquals(80, raftSwipeRowCollapsedHeightPx(80, 1.5f))
    }
}
