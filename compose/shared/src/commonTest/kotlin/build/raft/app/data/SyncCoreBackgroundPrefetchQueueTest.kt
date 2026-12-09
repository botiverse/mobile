package build.raft.app.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** #proj-mobile:#604: the P1 background prefetch queue's pacing, pauses and telemetry, on a virtual clock. */
@OptIn(ExperimentalCoroutinesApi::class)
class SyncCoreBackgroundPrefetchQueueTest {
    private class Emitted(val serverId: String, val name: String, val attrs: JsonObject)

    private class FakeFetcher(
        var answer: suspend (SyncCorePrefetchTarget, RaftPrefetchRequestContext?) -> SyncCorePrefetchFetchOutcome = { _, request ->
            request?.noteAnswer(200, null)
            SyncCorePrefetchFetchOutcome(SyncCorePrefetchResult.Fetched)
        },
    ) : SyncCorePrefetchFetcher {
        val fetched = mutableListOf<Pair<String, Long>>()
        val tiers = mutableListOf<RaftPrefetchTier?>()
        var fresh: Set<String> = emptySet()
        var clock: () -> Long = { 0L }

        override suspend fun isFresh(target: SyncCorePrefetchTarget): Boolean = target.channelId in fresh

        override suspend fun fetch(target: SyncCorePrefetchTarget): SyncCorePrefetchFetchOutcome {
            val request = currentCoroutineContext()[RaftPrefetchRequestContext]
            tiers += request?.tier
            fetched += target.channelId to clock()
            return answer(target, request)
        }
    }

    private class Harness(
        testScope: TestScope,
        scope: CoroutineScope,
        enabled: Boolean = true,
        var device: SyncCorePrefetchDeviceState = SyncCorePrefetchDeviceState(SyncCorePrefetchNetwork.Unmetered),
    ) {
        val clock: () -> Long = { testScope.testScheduler.currentTime }
        val gate = SharedForegroundLoadGate(nowMillis = clock)
        val foreground = MutableStateFlow(true)
        val emitted = mutableListOf<Emitted>()
        val fetcher = FakeFetcher().also { it.clock = clock }
        val queue =
            SyncCoreBackgroundPrefetchQueue(
                scope = scope,
                foregroundLoadGate = gate,
                enabled = { enabled },
                deviceConditions = { device },
                appForeground = foreground,
                telemetry = { serverId, name, attrs -> emitted += Emitted(serverId, name, attrs) },
            )

        fun submit(vararg targets: SyncCorePrefetchTarget, owner: String = "owner-a", ownerJob: Job? = null) {
            queue.submitViewport("surface", owner, targets.toList(), fetcher, ownerJob)
        }

        fun fetchedIds(): List<String> = fetcher.fetched.map { it.first }

        fun events(name: String): List<JsonObject> = emitted.filter { it.name == name }.map { it.attrs }
    }

    private fun reply(id: String, unread: Boolean = false, distance: Int = 0) =
        SyncCorePrefetchTarget(
            serverId = "server-1",
            kind = SyncCorePrefetchKind.ReplyThread,
            channelId = id,
            parentChannelId = "channel-1",
            parentMessageId = "parent-$id",
            replyCount = 2,
            unread = unread,
            distanceFromCenter = distance,
        )

    private fun task(id: String) =
        SyncCorePrefetchTarget(serverId = "server-1", kind = SyncCorePrefetchKind.TaskConversation, channelId = id)

    @Test
    fun waitsForTheViewportToSettleAndSendsInsideAP1PrefetchContext() = runTest {
        val h = Harness(this, backgroundScope)
        h.submit(reply("a"))
        advanceTimeBy(299)
        runCurrent()
        assertEquals(emptyList(), h.fetchedIds())
        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf("a"), h.fetchedIds())
        assertEquals(listOf<RaftPrefetchTier?>(RaftPrefetchTier.P1), h.fetcher.tiers)
    }

    @Test
    fun aChangedViewportRestartsTheSettleAndDropsTargetsThatScrolledOut() = runTest {
        val h = Harness(this, backgroundScope)
        h.submit(reply("a"), reply("b"))
        advanceTimeBy(200)
        h.submit(reply("c"))
        assertEquals(listOf("c"), h.queue.pendingTargets.map { it.channelId })
        advanceTimeBy(250)
        runCurrent()
        assertEquals(emptyList(), h.fetchedIds())
        advanceTimeBy(100)
        runCurrent()
        assertEquals(listOf("c"), h.fetchedIds())
    }

    @Test
    fun unreadTargetsGoFirstThenTheClosestToTheCentreCappedAtEight() = runTest {
        val h = Harness(this, backgroundScope)
        val targets = (0 until 10).map { reply("t$it", distance = 10 - it) } + reply("unread", unread = true, distance = 9)
        h.queue.submitViewport("surface", "owner-a", targets, h.fetcher)
        val pending = h.queue.pendingTargets.map { it.channelId }
        assertEquals(8, pending.size)
        assertEquals("unread", pending.first())
        assertEquals(listOf("t9", "t8", "t7"), pending.subList(1, 4))
    }

    @Test
    fun tokenBucketAllowsABurstOfFourThenOneEveryFortySeconds() = runTest {
        val h = Harness(this, backgroundScope)
        h.submit(*(1..6).map { task("task-$it") }.toTypedArray())
        advanceTimeBy(300)
        runCurrent()
        assertEquals(4, h.fetcher.fetched.size)
        assertEquals(0, h.queue.availableTokens)
        advanceTimeBy(39_999)
        runCurrent()
        assertEquals(4, h.fetcher.fetched.size)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(5, h.fetcher.fetched.size)
        assertEquals(40_300L, h.fetcher.fetched[4].second)
        advanceTimeBy(40_000)
        runCurrent()
        assertEquals(6, h.fetcher.fetched.size)
        assertEquals(80_300L, h.fetcher.fetched[5].second)
    }

    @Test
    fun aRecentlyFetchedOrFreshTargetIsSkippedWithoutSpendingAToken() = runTest {
        val h = Harness(this, backgroundScope)
        h.submit(reply("a"))
        advanceTimeBy(300)
        runCurrent()
        assertEquals(listOf("a"), h.fetchedIds())
        h.fetcher.fresh = setOf("b")
        h.submit(reply("a"), reply("b"))
        advanceTimeBy(300)
        runCurrent()
        assertEquals(listOf("a"), h.fetchedIds())
        assertEquals(3, h.queue.availableTokens)
    }

    @Test
    fun retryAfterOnA429IsHonouredAndClampedToFiveSecondsAtLeast() = runTest {
        // Metered: one at a time, so the second target starts only after the first failed.
        val h = Harness(this, backgroundScope, device = SyncCorePrefetchDeviceState(SyncCorePrefetchNetwork.Metered))
        h.fetcher.answer = { target, request ->
            if (target.channelId == "a") {
                request?.noteAnswer(429, 1_000L)
                SyncCorePrefetchFetchOutcome(SyncCorePrefetchResult.Error, "rate_limited")
            } else {
                request?.noteAnswer(200, null)
                SyncCorePrefetchFetchOutcome(SyncCorePrefetchResult.Fetched)
            }
        }
        h.submit(reply("a"), reply("b", distance = 1))
        advanceTimeBy(300)
        runCurrent()
        assertEquals(listOf("a"), h.fetchedIds())
        advanceTimeBy(4_999)
        runCurrent()
        assertEquals(listOf("a"), h.fetchedIds())
        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf("a", "b"), h.fetchedIds())
        val completed = h.events(SyncCorePrefetchCompletedTraceName).first()
        assertEquals(JsonPrimitive(429), completed["http_status"])
        assertEquals(JsonPrimitive("error"), completed["result"])
    }

    @Test
    fun retryAfterOnA429IsClampedToFiveMinutesAtMost() = runTest {
        // Metered: one at a time, so the second target starts only after the first failed.
        val h = Harness(this, backgroundScope, device = SyncCorePrefetchDeviceState(SyncCorePrefetchNetwork.Metered))
        h.fetcher.answer = { target, request ->
            if (target.channelId == "a") {
                request?.noteAnswer(429, 3_600_000L)
                SyncCorePrefetchFetchOutcome(SyncCorePrefetchResult.Error, "rate_limited")
            } else {
                request?.noteAnswer(200, null)
                SyncCorePrefetchFetchOutcome(SyncCorePrefetchResult.Fetched)
            }
        }
        h.submit(reply("a"), reply("b", distance = 1))
        advanceTimeBy(300)
        runCurrent()
        advanceTimeBy(299_999)
        runCurrent()
        assertEquals(listOf("a"), h.fetchedIds())
        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf("a", "b"), h.fetchedIds())
    }

    @Test
    fun serverErrorsBackOffTenThirtyThenPauseUntilAForegroundOpen() = runTest {
        // Metered: one at a time, so the second target starts only after the first failed.
        val h = Harness(this, backgroundScope, device = SyncCorePrefetchDeviceState(SyncCorePrefetchNetwork.Metered))
        h.fetcher.answer = { _, request ->
            request?.noteAnswer(503, null)
            SyncCorePrefetchFetchOutcome(SyncCorePrefetchResult.Error, "server_error")
        }
        h.submit(reply("a"), reply("b", distance = 1), reply("c", distance = 2), reply("d", distance = 3))
        advanceTimeBy(300)
        runCurrent()
        assertEquals(listOf(300L), h.fetcher.fetched.map { it.second })
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(listOf(300L, 10_300L), h.fetcher.fetched.map { it.second })
        advanceTimeBy(30_000)
        runCurrent()
        assertEquals(listOf(300L, 10_300L, 40_300L), h.fetcher.fetched.map { it.second })
        // Three in a row: paused, even after the 120 s backoff and a refilled bucket.
        advanceTimeBy(400_000)
        runCurrent()
        assertEquals(3, h.fetcher.fetched.size)
        h.fetcher.answer = { _, request ->
            request?.noteAnswer(200, null)
            SyncCorePrefetchFetchOutcome(SyncCorePrefetchResult.Fetched)
        }
        h.gate.acquire(SharedForegroundThreadKey(serverId = "server-1", threadId = "elsewhere")).release()
        runCurrent()
        assertEquals(listOf("a", "b", "c", "d"), h.fetchedIds())
    }

    @Test
    fun anotherOwnerClearsTheQueueAndCancelsWhatIsInFlight() = runTest {
        val h = Harness(this, backgroundScope)
        val cancelled = CompletableDeferred<Unit>()
        h.fetcher.answer = { _, _ ->
            try {
                awaitCancellation()
            } finally {
                cancelled.complete(Unit)
            }
        }
        h.submit(reply("a"), reply("b", distance = 1), reply("c", distance = 2), owner = "owner-a")
        advanceTimeBy(300)
        runCurrent()
        assertEquals(2, h.queue.inFlightCount)
        h.submit(owner = "owner-b")
        runCurrent()
        assertTrue(cancelled.isCompleted)
        assertEquals(0, h.queue.inFlightCount)
        assertEquals(emptyList(), h.queue.pendingTargets)
    }

    @Test
    fun thePageEndingDropsItsWaitingTargets() = runTest {
        val h = Harness(this, backgroundScope)
        val page = Job()
        h.submit(reply("a"), ownerJob = page)
        page.cancel()
        runCurrent()
        assertEquals(emptyList(), h.queue.pendingTargets)
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(emptyList(), h.fetchedIds())
    }

    @Test
    fun meteredRunsOnePrefetchAtATimeAndUnmeteredTwo() = runTest {
        val unmetered = Harness(this, backgroundScope)
        unmetered.fetcher.answer = { _, _ -> awaitCancellation() }
        unmetered.submit(reply("a"), reply("b", distance = 1), reply("c", distance = 2))
        advanceTimeBy(300)
        runCurrent()
        assertEquals(2, unmetered.queue.inFlightCount)

        val metered = Harness(this, backgroundScope, device = SyncCorePrefetchDeviceState(SyncCorePrefetchNetwork.Metered))
        metered.fetcher.answer = { _, _ -> awaitCancellation() }
        metered.submit(reply("a"), reply("b", distance = 1), reply("c", distance = 2))
        advanceTimeBy(300)
        runCurrent()
        assertEquals(1, metered.queue.inFlightCount)
    }

    @Test
    fun lowPowerDataSaverOfflineAndTheBackgroundPauseIt() = runTest {
        val h = Harness(this, backgroundScope, device = SyncCorePrefetchDeviceState(SyncCorePrefetchNetwork.Unmetered, lowPowerMode = true))
        h.submit(reply("a"))
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(emptyList(), h.fetchedIds())
        h.device = SyncCorePrefetchDeviceState(SyncCorePrefetchNetwork.Metered, dataSaver = true)
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(emptyList(), h.fetchedIds())
        h.device = SyncCorePrefetchDeviceState.Unknown
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(emptyList(), h.fetchedIds())
        h.foreground.value = false
        h.device = SyncCorePrefetchDeviceState(SyncCorePrefetchNetwork.Unmetered)
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(emptyList(), h.fetchedIds())
        h.foreground.value = true
        runCurrent()
        assertEquals(listOf("a"), h.fetchedIds())
        assertEquals(JsonPrimitive("unmetered"), h.events(SyncCorePrefetchCompletedTraceName).single()["network"])
    }

    @Test
    fun theFlagOffQueuesNothing() = runTest {
        val h = Harness(this, backgroundScope, enabled = false)
        h.submit(reply("a"), task("t"))
        assertEquals(emptyList(), h.queue.pendingTargets)
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(emptyList(), h.fetchedIds())
    }

    @Test
    fun aForegroundLoadPreemptsAndAnOpenOfTheTargetOwnsItsLoad() = runTest {
        val h = Harness(this, backgroundScope)
        val lease = h.gate.acquire(SharedForegroundThreadKey(serverId = "server-1", threadId = "channel-1"))
        h.submit(reply("a"), reply("b", distance = 1))
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(emptyList(), h.fetchedIds())
        // The person opens "a" itself while the queue waits: the open owns that load.
        h.gate.acquire(SharedForegroundThreadKey(serverId = "server-1", threadId = "a")).release()
        lease.release()
        runCurrent()
        assertEquals(listOf("b"), h.fetchedIds())
    }

    @Test
    fun outcomeCountsAnOpenWithinTheWindowAsAHitAndTheRestAsWasted() = runTest {
        val h = Harness(this, backgroundScope)
        h.submit(reply("a", unread = true), task("t"))
        advanceTimeBy(300)
        runCurrent()
        assertEquals(setOf("a", "t"), h.fetchedIds().toSet())
        advanceTimeBy(5_000)
        h.gate.acquire(SharedForegroundThreadKey(serverId = "server-1", threadId = null, parentChannelId = "channel-1", parentMessageId = "parent-a"))
            .release()
        val hit = h.events(SyncCorePrefetchOutcomeTraceName).single()
        assertEquals(JsonPrimitive(true), hit["hit"])
        assertEquals(JsonPrimitive("reply_thread"), hit["kind"])
        assertEquals(JsonPrimitive(true), hit["unread"])
        assertEquals(JsonPrimitive(5_000L), hit["age_ms"])
        assertEquals(JsonPrimitive("p1"), hit["tier"])
        advanceTimeBy(600_000)
        runCurrent()
        val outcomes = h.events(SyncCorePrefetchOutcomeTraceName)
        assertEquals(2, outcomes.size)
        assertEquals(JsonPrimitive(false), outcomes[1]["hit"])
        assertEquals(JsonPrimitive("task_conversation"), outcomes[1]["kind"])
        assertEquals(JsonPrimitive(600_000L), outcomes[1]["window_ms"])
        val completed = h.events(SyncCorePrefetchCompletedTraceName)
        assertEquals(2, completed.size)
        completed.forEach { attrs ->
            assertEquals(JsonPrimitive("fetched"), attrs["result"])
            assertEquals(JsonPrimitive(1), attrs["requests"])
            assertEquals(JsonPrimitive(0), attrs["refused_writes"])
            assertEquals(JsonPrimitive(200), attrs["http_status"])
        }
    }
}
