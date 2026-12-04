package build.raft.app.data

import kotlin.coroutines.CoroutineContext
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest

class RaftStoreThreadingTest {
    private val violations = mutableListOf<RaftStoreThreadingViolation>()

    @BeforeTest
    fun installGuard() {
        RaftStoreThreading.installViolationHandler { violation -> violations += violation }
    }

    @AfterTest
    fun removeGuard() {
        RaftStoreThreading.installViolationHandler(null)
        RaftStoreThreading.installBlockingIoDispatcherForTest(null)
    }

    @Test
    fun writesFromAnyOtherThreadAreReportedWithTheStoreName() = runTest {
        val state = raftStoreState("initial", "SharedHomeStore")
        assertFalse(RaftStoreThreading.isOnStoreDispatcher)

        state.value = "ui-thread write"
        state.update { "$it, again" }

        assertEquals("ui-thread write, again", state.value, "the guard reports; it never drops a write")
        assertEquals(listOf("SharedHomeStore", "SharedHomeStore"), violations.map { it.subject })
    }

    @Test
    fun storeDispatcherAdmitsOneTaskAtATime() {
        // Deterministic: a manual delegate stands in for the thread pool, so the test observes how
        // many workers the store dispatcher hands to it instead of racing real threads.
        val pool = ManualDispatcher()
        val scope = CoroutineScope(raftStoreConfinedDispatcher(pool))
        val order = mutableListOf<String>()
        var workersQueuedWhileFirstTaskRan = -1

        scope.launch {
            order += "first confined=${RaftStoreThreading.isOnStoreDispatcher}"
            scope.launch { order += "third" }
            workersQueuedWhileFirstTaskRan = pool.queued
        }
        scope.launch { order += "second" }

        assertEquals(1, pool.queued, "two pending tasks, but only one worker may reach the pool")
        pool.runNext()

        assertEquals(0, workersQueuedWhileFirstTaskRan, "no second worker while a store task is running")
        assertEquals(listOf("first confined=true", "second", "third"), order)
        assertEquals(0, pool.queued)
        assertFalse(RaftStoreThreading.isOnStoreDispatcher, "confinement ends with the worker")
    }

    @Test
    fun runOffStoreDispatcherOffloadsFromSimulatedMainThreadAndKeepsNestedCallsInPlace() {
        val mainPool = ManualDispatcher()
        val ioPool = ManualDispatcher()
        RaftStoreThreading.installBlockingIoDispatcherForTest(ioPool)

        val mainScope = CoroutineScope(raftSimulatedMainThreadDispatcherForTest(mainPool))
        val trace = mutableListOf<String>()

        mainScope.launch {
            trace += "before main=${RaftStoreThreading.isOnMainThread}"
            val result =
                RaftStoreThreading.runOffStoreDispatcher {
                    trace += "outer main=${RaftStoreThreading.isOnMainThread} store=${RaftStoreThreading.isOnStoreDispatcher}"
                    // A nested call (e.g. a query inside an enclosing SQLite transaction) must stay
                    // on the same background worker without queueing another dispatch.
                    RaftStoreThreading.runOffStoreDispatcher {
                        trace += "nested main=${RaftStoreThreading.isOnMainThread} store=${RaftStoreThreading.isOnStoreDispatcher}"
                        "ok"
                    }
                }
            trace += "after=$result main=${RaftStoreThreading.isOnMainThread}"
        }

        assertEquals(1, mainPool.queued)
        assertEquals(0, ioPool.queued)
        mainPool.runNext()

        // Suspended at runOffStoreDispatcher: work is queued on ioPool, not executed on mainPool.
        assertEquals(listOf("before main=true"), trace)
        assertEquals(0, mainPool.queued)
        assertEquals(1, ioPool.queued)

        ioPool.runNext()

        // Outer + nested ran in place on ioPool (only 1 ioPool dispatch total), then resumed on mainPool.
        assertEquals(1, ioPool.dispatchCount, "nested runOffStoreDispatcher must stay in place")
        assertEquals(0, ioPool.queued)
        assertEquals(1, mainPool.queued)

        mainPool.runNext()

        assertEquals(
            listOf(
                "before main=true",
                "outer main=false store=false",
                "nested main=false store=false",
                "after=ok main=true",
            ),
            trace,
        )
        assertFalse(RaftStoreThreading.isOnMainThread)
    }

    @Test
    fun runOffStoreDispatcherOffloadsFromStoreDispatcherAndKeepsNestedCallsInPlace() {
        val storePool = ManualDispatcher()
        val ioPool = ManualDispatcher()
        RaftStoreThreading.installBlockingIoDispatcherForTest(ioPool)

        val storeScope = CoroutineScope(raftStoreConfinedDispatcher(storePool))
        val trace = mutableListOf<String>()

        storeScope.launch {
            trace += "before store=${RaftStoreThreading.isOnStoreDispatcher}"
            val result =
                RaftStoreThreading.runOffStoreDispatcher {
                    trace += "outer store=${RaftStoreThreading.isOnStoreDispatcher} main=${RaftStoreThreading.isOnMainThread}"
                    RaftStoreThreading.runOffStoreDispatcher {
                        trace += "nested store=${RaftStoreThreading.isOnStoreDispatcher}"
                        42
                    }
                }
            trace += "after=$result store=${RaftStoreThreading.isOnStoreDispatcher}"
        }

        storePool.runNext()
        assertEquals(listOf("before store=true"), trace)
        assertEquals(1, ioPool.queued)

        ioPool.runNext()
        assertEquals(1, ioPool.dispatchCount, "nested runOffStoreDispatcher must stay in place")
        assertEquals(1, storePool.queued)

        storePool.runNext()
        assertEquals(
            listOf(
                "before store=true",
                "outer store=false main=false",
                "nested store=false",
                "after=42 store=true",
            ),
            trace,
        )
        assertFalse(RaftStoreThreading.isOnStoreDispatcher)
    }

    @Test
    fun runOffStoreDispatcherRunsInPlaceOnBackgroundWorker() = runTest {
        val ioPool = ManualDispatcher()
        RaftStoreThreading.installBlockingIoDispatcherForTest(ioPool)

        assertFalse(RaftStoreThreading.isOnMainThread)
        assertFalse(RaftStoreThreading.isOnStoreDispatcher)

        val value = RaftStoreThreading.runOffStoreDispatcher { "inline" }

        assertEquals("inline", value)
        assertEquals(0, ioPool.dispatchCount, "background workers must not hop threads")
        assertTrue(violations.isEmpty())
    }

    private class ManualDispatcher : CoroutineDispatcher() {
        private val tasks = ArrayDeque<Runnable>()

        val queued: Int get() = tasks.size
        var dispatchCount: Int = 0
            private set

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            dispatchCount += 1
            tasks.addLast(block)
        }

        fun runNext() = tasks.removeFirst().run()
    }
}
