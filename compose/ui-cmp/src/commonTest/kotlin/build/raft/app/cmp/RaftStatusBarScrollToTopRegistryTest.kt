package build.raft.app.cmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RaftStatusBarScrollToTopRegistryTest {

    @Test
    fun invokesHandlersInLifoOrderAndReportsAvailabilityTransitions() {
        val transitions = mutableListOf<Boolean>()
        val registry = RaftStatusBarScrollToTopRegistry(onAvailabilityChanged = { transitions += it })
        val calls = mutableListOf<String>()

        assertFalse(registry.isAvailable)
        assertFalse(registry.invokeTop())
        assertEquals(emptyList(), transitions)

        val channel = registry.register { calls += "channel" }
        assertTrue(registry.isAvailable)
        assertEquals(1, registry.handlerCount)
        assertEquals(listOf(true), transitions)

        assertTrue(registry.invokeTop())
        assertEquals(listOf("channel"), calls)

        // Opening a side reply thread or task column pushes onto the LIFO stack.
        val sideThread = registry.register { calls += "reply-thread" }
        assertTrue(registry.isAvailable)
        assertEquals(2, registry.handlerCount)
        assertEquals(listOf(true), transitions, "staying available must not emit a duplicate transition")

        assertTrue(registry.invokeTop())
        assertEquals(listOf("channel", "reply-thread"), calls)

        // Closing the side thread falls back to the underlying channel conversation.
        sideThread.unregister()
        assertTrue(registry.isAvailable)
        assertEquals(1, registry.handlerCount)
        assertEquals(listOf(true), transitions)

        assertTrue(registry.invokeTop())
        assertEquals(listOf("channel", "reply-thread", "channel"), calls)

        // Duplicate unregister is a safe no-op.
        sideThread.unregister()
        assertTrue(registry.isAvailable)
        assertEquals(1, registry.handlerCount)

        // Unregistering the last handler transitions availability to false once.
        channel.unregister()
        assertFalse(registry.isAvailable)
        assertEquals(0, registry.handlerCount)
        assertEquals(listOf(true, false), transitions)
        assertFalse(registry.invokeTop())

        channel.unregister()
        assertEquals(listOf(true, false), transitions)
    }

    @Test
    fun reentrantUnregisterInsideInvokeTopIsSafe() {
        val transitions = mutableListOf<Boolean>()
        val registry = RaftStatusBarScrollToTopRegistry(onAvailabilityChanged = { transitions += it })
        var registration: RaftStatusBarScrollToTopRegistration? = null
        var invocations = 0

        registration =
            registry.register {
                invocations += 1
                registration?.unregister()
            }

        assertTrue(registry.invokeTop())
        assertEquals(1, invocations)
        assertFalse(registry.isAvailable)
        assertEquals(listOf(true, false), transitions)
        assertFalse(registry.invokeTop())
    }
}
