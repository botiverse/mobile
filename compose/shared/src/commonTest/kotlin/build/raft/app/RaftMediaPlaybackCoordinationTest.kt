package build.raft.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RaftMediaPlaybackCoordinationTest {
    @Test
    fun activeMediaCoordinatorPausesPreviousPlayerAndAllowsReentrantRelease() {
        val coordinator = RaftActiveMediaPlaybackCoordinator()
        val events = mutableListOf<String>()
        val tokenA = coordinator.newToken()
        val tokenB = coordinator.newToken()

        coordinator.acquire(tokenA) {
            events += "pauseA"
            // Native pause listeners call release() synchronously during pause().
            coordinator.release(tokenA)
        }
        assertEquals(tokenA, coordinator.activeTokenForTest())
        assertEquals(emptyList(), events)

        // Re-acquiring with the same token is idempotent and does not pause itself.
        coordinator.acquire(tokenA) {
            events += "pauseA2"
            coordinator.release(tokenA)
        }
        assertEquals(emptyList(), events)
        assertEquals(tokenA, coordinator.activeTokenForTest())

        // Acquiring for B pauses A once and keeps B active even after A releases re-entrantly.
        coordinator.acquire(tokenB) {
            events += "pauseB"
            coordinator.release(tokenB)
        }
        assertEquals(listOf("pauseA2"), events)
        assertEquals(tokenB, coordinator.activeTokenForTest())

        // Releasing an already-displaced token does not clear B.
        coordinator.release(tokenA)
        assertEquals(tokenB, coordinator.activeTokenForTest())

        // Releasing the active token clears ownership.
        coordinator.release(tokenB)
        assertNull(coordinator.activeTokenForTest())

        // A throwing displaced callback does not stop the incoming player from claiming ownership.
        coordinator.acquire(tokenA) { error("boom") }
        coordinator.acquire(tokenB) { events += "pauseB2" }
        assertEquals(tokenB, coordinator.activeTokenForTest())
    }

    @Test
    fun videoHandoffConsumesOncePreservesDoubleTapAutoplayAndDropsOnlyMatchingId() {
        val coordinator = RaftInlineVideoHandoffCoordinator()

        coordinator.handOff("att-1", positionMs = 42_000, wasPlaying = true)
        // Second tap after inline player already paused keeps wasPlaying = true and non-zero position.
        coordinator.handOff("att-1", positionMs = 0, wasPlaying = false)

        // Unrelated attachment never consumes att-1's handoff.
        assertNull(coordinator.takeHandoff("att-other"))

        val taken = coordinator.takeHandoff("att-1")
        assertEquals(RaftInlineVideoHandoffState("att-1", 42_000, wasPlaying = true), taken)
        // Consumed once.
        assertNull(coordinator.takeHandoff("att-1"))

        // dropHandoff clears only the matching attachment.
        coordinator.handOff("att-2", positionMs = 9_000, wasPlaying = false)
        coordinator.dropHandoff("att-other")
        assertEquals(RaftInlineVideoHandoffState("att-2", 9_000, wasPlaying = false), coordinator.takeHandoff("att-2"))

        coordinator.handOff("att-3", positionMs = 15_000, wasPlaying = true)
        coordinator.dropHandoff("att-3")
        assertNull(coordinator.takeHandoff("att-3"))
    }

    @Test
    fun videoHandoffReturnsDirectlyToMountedListenerOrBuffersAcrossRemountWithBound() {
        val coordinator = RaftInlineVideoHandoffCoordinator(maxPendingReturns = 2)
        val liveDelivered = mutableListOf<Int>()

        val unregister = coordinator.registerInlineReturnListener("att-live") { liveDelivered += it }
        coordinator.returnToInline("att-live", 27_500)
        assertEquals(listOf(27_500), liveDelivered)
        // Direct delivery leaves no stale pending return behind.
        assertNull(coordinator.takeReturnPosition("att-live"))
        unregister()

        // Unmounted inline card buffers return position until it remounts.
        coordinator.returnToInline("att-remount", 51_200)
        val remountDelivered = mutableListOf<Int>()
        val unregisterRemount = coordinator.registerInlineReturnListener("att-remount") { remountDelivered += it }
        assertEquals(listOf(51_200), remountDelivered)
        assertNull(coordinator.takeReturnPosition("att-remount"))
        unregisterRemount()

        // Starting a new handoff clears any unconsumed stale return for the same attachment.
        coordinator.returnToInline("att-stale", 11_000)
        coordinator.handOff("att-stale", positionMs = 14_000, wasPlaying = true)
        assertNull(coordinator.takeReturnPosition("att-stale"))

        // Pending returns are bounded by LRU capacity.
        coordinator.returnToInline("a", 1_000)
        coordinator.returnToInline("b", 2_000)
        coordinator.returnToInline("c", 3_000)
        assertNull(coordinator.takeReturnPosition("a"))
        assertEquals(2_000, coordinator.takeReturnPosition("b"))
        assertEquals(3_000, coordinator.takeReturnPosition("c"))
        assertTrue(liveDelivered.size == 1)
    }
}
