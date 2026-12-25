@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package build.raft.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.ComparableTimeMark

class AgentProfileRefreshCoalescerTest {
    @Test
    fun aBurstOfAgentUpdatesReadsTheAgentsOncePerServer() = runTest {
        val reads = mutableListOf<String>()
        val coalescer = AgentProfileRefreshCoalescer(backgroundScope, windowMillis = 1_500) { reads += it }

        repeat(12) { coalescer.request("s1") }
        coalescer.request("s2")
        advanceTimeBy(1_000)
        coalescer.request("s1")
        runCurrent()
        assertEquals(emptyList(), reads)

        advanceTimeBy(501)
        runCurrent()
        assertEquals(listOf("s1", "s2"), reads.sorted())
    }

    @Test
    fun anUpdateAfterTheReadStartedSchedulesAnotherRead() = runTest {
        val reads = mutableListOf<String>()
        val coalescer =
            AgentProfileRefreshCoalescer(
                scope = backgroundScope,
                windowMillis = 1_500,
                minRefreshIntervalMillis = 0L,
            ) { reads += it }

        coalescer.request("s1")
        advanceTimeBy(1_501)
        runCurrent()
        coalescer.request("s1")
        advanceTimeBy(1_501)
        runCurrent()

        assertEquals(listOf("s1", "s1"), reads)
    }

    @Test
    fun cancelDropsPendingRefreshForOneServerWithoutAffectingOthers() = runTest {
        val reads = mutableListOf<String>()
        val coalescer = AgentProfileRefreshCoalescer(backgroundScope, windowMillis = 1_500) { reads += it }

        coalescer.request("s1")
        coalescer.request("s2")
        advanceTimeBy(500)
        coalescer.cancel("s1")
        advanceTimeBy(1_100)
        runCurrent()

        assertEquals(listOf("s2"), reads)

        coalescer.request("s1")
        advanceTimeBy(1_501)
        runCurrent()
        assertEquals(listOf("s2", "s1"), reads)
    }

    @Test
    fun cancelAllDropsEveryPendingRefreshAndAllowsSubsequentRequests() = runTest {
        val reads = mutableListOf<String>()
        val coalescer = AgentProfileRefreshCoalescer(backgroundScope, windowMillis = 1_500) { reads += it }

        coalescer.request("s1")
        coalescer.request("s2")
        advanceTimeBy(500)
        coalescer.cancelAll()
        advanceTimeBy(2_000)
        runCurrent()

        assertEquals(emptyList(), reads)

        coalescer.request("s1")
        advanceTimeBy(1_501)
        runCurrent()
        assertEquals(listOf("s1"), reads)
    }

    @Test
    fun requestOnCancelledScopeDoesNotInvokeRefresh() = runTest {
        val reads = mutableListOf<String>()
        val cancelledScope = CoroutineScope(coroutineContext + SupervisorJob())
        cancelledScope.cancel()
        val coalescer = AgentProfileRefreshCoalescer(cancelledScope, windowMillis = 1_500) { reads += it }

        coalescer.request("s1")
        advanceTimeBy(2_000)
        runCurrent()

        assertEquals(emptyList(), reads)
    }

    @Test
    fun cancelCancelsInFlightRefreshForTargetServerWithoutAffectingOthers() = runTest {
        val started = mapOf("s1" to CompletableDeferred<Unit>(), "s2" to CompletableDeferred<Unit>())
        val gates = mutableMapOf("s1" to CompletableDeferred<Unit>(), "s2" to CompletableDeferred<Unit>())
        val cancelled = mutableListOf<String>()
        val completed = mutableListOf<String>()
        val coalescer =
            AgentProfileRefreshCoalescer(backgroundScope, windowMillis = 1_500) { serverId ->
                started[serverId]?.complete(Unit)
                try {
                    gates.getValue(serverId).await()
                    completed += serverId
                } catch (cancellation: CancellationException) {
                    cancelled += serverId
                    throw cancellation
                }
            }

        coalescer.request("s1")
        coalescer.request("s2")
        advanceTimeBy(1_501)
        runCurrent()
        started.getValue("s1").await()
        started.getValue("s2").await()

        // Cancel s1 while both s1 and s2 refreshes are actively in flight.
        coalescer.cancel("s1")
        runCurrent()
        assertEquals(listOf("s1"), cancelled)
        assertEquals(emptyList(), completed)

        // s2 finishes normally unaffected by s1's cancellation.
        gates.getValue("s2").complete(Unit)
        runCurrent()
        assertEquals(listOf("s2"), completed)
        assertEquals(listOf("s1"), cancelled)

        // Subsequent requests for s1 still run cleanly after an in-flight cancel.
        gates["s1"] = CompletableDeferred<Unit>().apply { complete(Unit) }
        coalescer.request("s1")
        advanceTimeBy(1_501)
        runCurrent()
        assertEquals(listOf("s2", "s1"), completed)
    }

    @Test
    fun cancelAllCancelsEveryInFlightAndPendingRefresh() = runTest {
        val started = mapOf("s1" to CompletableDeferred<Unit>(), "s3" to CompletableDeferred<Unit>())
        val gates = mapOf("s1" to CompletableDeferred<Unit>(), "s3" to CompletableDeferred<Unit>())
        val startedReads = mutableListOf<String>()
        val cancelled = mutableListOf<String>()
        val completed = mutableListOf<String>()
        val coalescer =
            AgentProfileRefreshCoalescer(backgroundScope, windowMillis = 1_500) { serverId ->
                startedReads += serverId
                started[serverId]?.complete(Unit)
                try {
                    gates.getValue(serverId).await()
                    completed += serverId
                } catch (cancellation: CancellationException) {
                    cancelled += serverId
                    throw cancellation
                }
            }

        coalescer.request("s1")
        coalescer.request("s3")
        advanceTimeBy(1_501)
        runCurrent()
        started.getValue("s1").await()
        started.getValue("s3").await()

        // Enqueue pending follow-up on s1 plus a pending refresh on s2 while s1 and s3 are active.
        coalescer.request("s1")
        coalescer.request("s2")
        advanceTimeBy(500)
        coalescer.cancelAll()
        runCurrent()

        assertEquals(listOf("s1", "s3"), cancelled.sorted())
        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(listOf("s1", "s3"), startedReads.sorted())
        assertEquals(emptyList(), completed)
    }

    @Test
    fun jitterSpreadsBurstOnTopOfWindowAndSubsequentEventsJoinWithoutPushingBack() = runTest {
        val reads = mutableListOf<String>()
        val jitterValues = ArrayDeque(listOf(3_200L, -500L))
        var jitterDraws = 0
        val coalescer =
            AgentProfileRefreshCoalescer(
                scope = backgroundScope,
                windowMillis = 1_500L,
                minRefreshIntervalMillis = 0L,
                jitterMillis = {
                    jitterDraws += 1
                    jitterValues.removeFirst()
                },
            ) { reads += it }

        coalescer.request("s1")
        assertEquals(1, jitterDraws, "first event draws one jitter wait for the burst")

        // Bare window elapses: jitter keeps the burst spread across clients.
        advanceTimeBy(1_500L)
        runCurrent()
        assertEquals(emptyList(), reads)

        // Additional events during the jitter wait join the scheduled read without drawing again or pushing it back.
        coalescer.request("s1")
        advanceTimeBy(3_199L)
        coalescer.request("s1")
        runCurrent()
        assertEquals(1, jitterDraws)
        assertEquals(emptyList(), reads)

        advanceTimeBy(1L)
        runCurrent()
        assertEquals(listOf("s1"), reads)

        // A new burst after the read started draws fresh jitter; negative values clamp cleanly to 0 ms.
        coalescer.request("s1")
        assertEquals(2, jitterDraws)
        advanceTimeBy(1_499L)
        runCurrent()
        assertEquals(listOf("s1"), reads)

        advanceTimeBy(1L)
        runCurrent()
        assertEquals(listOf("s1", "s1"), reads)
    }

    @Test
    fun burstAdvancesNotStartedBeforeBoundaryToLatestJoinedEvent() = runTest {
        val observed = mutableListOf<Pair<String, ComparableTimeMark>>()
        val coalescer =
            AgentProfileRefreshCoalescer(
                scope = backgroundScope,
                windowMillis = 1_500L,
                jitterMillis = { 2_000L },
                timeSource = testScheduler.timeSource,
            ) { serverId, notStartedBefore ->
                observed += serverId to notStartedBefore
            }

        val beforeFirst = testScheduler.timeSource.markNow()
        coalescer.request("s1")
        advanceTimeBy(1_000L)
        val atSecond = testScheduler.timeSource.markNow()
        coalescer.request("s1")
        advanceTimeBy(2_500L)
        runCurrent()

        assertEquals(1, observed.size)
        assertEquals("s1", observed.single().first)
        assertTrue(observed.single().second >= atSecond, "joined event must advance notStartedBefore")
        assertTrue(observed.single().second > beforeFirst)
    }

    @Test
    fun reconnectBurstRespectsFifteenSecondMinRefreshIntervalPerServer() = runTest {
        val startedAt = mutableListOf<Pair<String, Long>>()
        val coalescer =
            AgentProfileRefreshCoalescer(
                scope = backgroundScope,
                windowMillis = 1_500L,
                minRefreshIntervalMillis = AgentProfileRefreshCoalescer.DEFAULT_MIN_REFRESH_INTERVAL_MILLIS,
                jitterMillis = { 0L },
                timeSource = testScheduler.timeSource,
            ) { serverId, _ ->
                startedAt += serverId to testScheduler.currentTime
            }

        // 4 minutes: an agent:updated broadcast every 6 s (slock#20050 / #triage:#888).
        for (second in 0 until 240) {
            if (second % 6 == 0) coalescer.request("s1")
            advanceTimeBy(1_000L)
            runCurrent()
        }
        advanceTimeBy(20_000L)
        runCurrent()

        val s1Times = startedAt.filter { it.first == "s1" }.map { it.second }
        assertTrue(s1Times.size in 8..17, "4-minute storm must stay <= 17 reads, got ${s1Times.size}: $s1Times")
        s1Times.zipWithNext().forEach { (prev, next) ->
            assertTrue(next - prev >= 15_000L, "reads must be >= 15 s apart: $s1Times")
        }

        // Another server is isolated from s1's cooldown.
        coalescer.request("s2")
        advanceTimeBy(1_500L)
        runCurrent()
        assertEquals(1, startedAt.count { it.first == "s2" })
    }
}
