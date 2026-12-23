package build.raft.app.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** One request of the prefetch went on the wire and was answered [status]. */
private fun RaftPrefetchRequestContext.sendAnswer(status: Int, retryAfterMillis: Long?) {
    beginRequest()?.markSent()
    noteAnswer(status, retryAfterMillis)
}

/** #proj-mobile:#604: the P1 background prefetch queue's pacing, pauses and telemetry, on a virtual clock. */
@OptIn(ExperimentalCoroutinesApi::class)
class SyncCoreBackgroundPrefetchQueueTest {
    private class Emitted(val serverId: String, val name: String, val attrs: JsonObject)

    private class FakeFetcher(
        var answer: suspend (SyncCorePrefetchTarget, RaftPrefetchRequestContext?) -> SyncCorePrefetchFetchOutcome = { _, request ->
            request?.sendAnswer(200, null)
            SyncCorePrefetchFetchOutcome(SyncCorePrefetchResult.Fetched)
        },
    ) : SyncCorePrefetchFetcher {
        val fetched = mutableListOf<Pair<String, Long>>()
        val tiers = mutableListOf<RaftPrefetchTier?>()
        var fresh: Set<String> = emptySet()
        var clock: () -> Long = { 0L }

        val owners = mutableListOf<String>()
        var freshCheck: suspend (SyncCorePrefetchTarget) -> Boolean = { target -> target.channelId in fresh }

        override suspend fun isFresh(target: SyncCorePrefetchTarget): Boolean = freshCheck(target)

        var pausedUntilMillis = 0L

        override suspend fun pausedForMillis(): Long = (pausedUntilMillis - clock()).coerceAtLeast(0L)

        override suspend fun fetch(target: SyncCorePrefetchTarget, submittedOwner: String): SyncCorePrefetchFetchOutcome {
            owners += submittedOwner
            val request = currentCoroutineContext()[RaftPrefetchRequestContext]
            tiers += request?.tier
            fetched += target.channelId to clock()
            return answer(target, request)
        }
    }

    private class Harness(
        testScope: TestScope,
        scope: CoroutineScope,
        var enabled: Boolean = true,
        var device: SyncCorePrefetchDeviceState = SyncCorePrefetchDeviceState(SyncCorePrefetchNetwork.Unmetered),
        deviceChanges: Flow<Any?>? = null,
    ) {
        val clock: () -> Long = { testScope.testScheduler.currentTime }
        val gate = SharedForegroundLoadGate(nowMillis = clock)
        val foreground = MutableStateFlow(true)
        val flagRevision = MutableStateFlow(0L)
        val emitted = mutableListOf<Emitted>()
        val fetcher = FakeFetcher().also { it.clock = clock }
        val queue =
            SyncCoreBackgroundPrefetchQueue(
                scope = scope,
                foregroundLoadGate = gate,
                enabled = { this@Harness.enabled },
                deviceConditions =
                    object : SyncCorePrefetchDeviceConditions {
                        override fun current(): SyncCorePrefetchDeviceState = this@Harness.device

                        override val changes: Flow<Any?>? = deviceChanges
                    },
                appForeground = foreground,
                telemetry = { serverId, name, attrs -> emitted += Emitted(serverId, name, attrs) },
                flagRevision = flagRevision,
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
    fun targetsWaitWhileTheAccountIsHeldByA429OfAnotherEarlyLoad() = runTest {
        // #proj-mobile:#743: an Activity prewarm used up the account's message context limit.
        val h = Harness(this, backgroundScope)
        h.fetcher.pausedUntilMillis = 30_000L
        h.submit(reply("a"))
        advanceTimeBy(29_999)
        runCurrent()
        assertEquals(emptyList(), h.fetchedIds())
        assertEquals(4, h.queue.availableTokens)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf("a" to 30_000L), h.fetcher.fetched)
    }

    @Test
    fun retryAfterOnA429IsHonouredAndClampedToFiveSecondsAtLeast() = runTest {
        // Metered: one at a time, so the second target starts only after the first failed.
        val h = Harness(this, backgroundScope, device = SyncCorePrefetchDeviceState(SyncCorePrefetchNetwork.Metered))
        h.fetcher.answer = { target, request ->
            if (target.channelId == "a") {
                request?.sendAnswer(429, 1_000L)
                SyncCorePrefetchFetchOutcome(SyncCorePrefetchResult.Error, "rate_limited")
            } else {
                request?.sendAnswer(200, null)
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
                request?.sendAnswer(429, 3_600_000L)
                SyncCorePrefetchFetchOutcome(SyncCorePrefetchResult.Error, "rate_limited")
            } else {
                request?.sendAnswer(200, null)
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
            request?.sendAnswer(503, null)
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
            request?.sendAnswer(200, null)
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
    fun anOpenIsAHitOnlyWhenItWasServedFromThePrefetch() = runTest {
        // Review of #6663: any open within the 600 s window counted as hit = true, though the open takes a
        // prefetch as its answer only within the 120 s ready window. Now the open's reuse decides.
        val h = Harness(this, backgroundScope)
        h.submit(reply("a", unread = true), task("t"), task("u"))
        advanceTimeBy(300)
        runCurrent()
        assertEquals(setOf("a", "t", "u"), h.fetchedIds().toSet())
        advanceTimeBy(5_000)
        // The open of "a" starts (it names its parent pair): opening alone is not being served.
        h.gate.acquire(SharedForegroundThreadKey(serverId = "server-1", threadId = null, parentChannelId = "channel-1", parentMessageId = "parent-a"))
            .release()
        assertEquals(emptyList(), h.events(SyncCorePrefetchOutcomeTraceName), "an open that has not taken the prefetch is no hit")
        // It fetched for itself after all.
        h.queue.onOpenReuse("server-1", "a", servedFromPrefetch = false, reuse = "join_timeout")
        val miss = h.events(SyncCorePrefetchOutcomeTraceName).single()
        assertEquals(JsonPrimitive(false), miss["hit"])
        assertEquals(JsonPrimitive(false), miss["served_from_prefetch"])
        assertEquals(JsonPrimitive(true), miss["opened"])
        assertEquals(JsonPrimitive("join_timeout"), miss["reuse"])
        assertEquals(JsonPrimitive("reply_thread"), miss["kind"])
        assertEquals(JsonPrimitive(true), miss["unread"])
        assertEquals(JsonPrimitive(5_000L), miss["age_ms"])
        assertEquals(JsonPrimitive("p1"), miss["tier"])
        // "t" is opened and takes the ready prefetch without a request: the one hit.
        h.queue.onOpenReuse("server-1", "t", servedFromPrefetch = true, reuse = "consumed_ready")
        val hit = h.events(SyncCorePrefetchOutcomeTraceName)[1]
        assertEquals(JsonPrimitive(true), hit["hit"])
        assertEquals(JsonPrimitive(true), hit["served_from_prefetch"])
        assertEquals(JsonPrimitive("task_conversation"), hit["kind"])
        h.queue.onOpenReuse("server-1", "t", servedFromPrefetch = true, reuse = "consumed_ready")
        assertEquals(2, h.events(SyncCorePrefetchOutcomeTraceName).size, "one outcome per prefetch")
        // "u" is opened but its open never reports a reuse: when the window closes it is wasted, opened.
        h.gate.acquire(SharedForegroundThreadKey(serverId = "server-1", threadId = "u")).release()
        advanceTimeBy(600_000)
        runCurrent()
        val outcomes = h.events(SyncCorePrefetchOutcomeTraceName)
        assertEquals(3, outcomes.size)
        assertEquals(JsonPrimitive(false), outcomes[2]["hit"])
        assertEquals(JsonPrimitive(true), outcomes[2]["opened"])
        assertEquals(JsonPrimitive(600_000L), outcomes[2]["window_ms"])
        val completed = h.events(SyncCorePrefetchCompletedTraceName)
        assertEquals(3, completed.size)
        completed.forEach { attrs ->
            assertEquals(JsonPrimitive("fetched"), attrs["result"])
            assertEquals(JsonPrimitive(1), attrs["requests"])
            assertEquals(JsonPrimitive(0), attrs["refused_writes"])
            assertEquals(JsonPrimitive(200), attrs["http_status"])
        }
    }

    @Test
    fun aTargetNobodyOpenedIsWastedWhenTheWindowCloses() = runTest {
        val h = Harness(this, backgroundScope)
        h.submit(task("t"))
        advanceTimeBy(300)
        runCurrent()
        advanceTimeBy(600_000)
        runCurrent()
        val outcome = h.events(SyncCorePrefetchOutcomeTraceName).single()
        assertEquals(JsonPrimitive(false), outcome["hit"])
        assertEquals(JsonPrimitive(false), outcome["opened"])
    }

    @Test
    fun theSameTargetsAgainDoNotRestartTheSettle() = runTest {
        // Review of #6663: every timeline update re-reported the viewport and pushed the 300 ms settle, so a
        // busy channel never settled.
        val h = Harness(this, backgroundScope)
        h.submit(reply("a"))
        advanceTimeBy(200)
        runCurrent()
        h.submit(reply("a"))
        advanceTimeBy(100)
        runCurrent()
        assertEquals(listOf("a"), h.fetchedIds())
    }

    @Test
    fun thePumpRunsOnlyWithAdmittedWorkAndEndsWhenIdle() = runTest {
        // Review of #6663: the first submit started the pump and its foreground collector for good, flag off too.
        val off = Harness(this, backgroundScope, enabled = false)
        off.submit(reply("a"))
        runCurrent()
        assertFalse(off.queue.pumpActive, "flag off: no pump")

        val on = Harness(this, backgroundScope)
        on.submit(reply("a"))
        runCurrent()
        assertTrue(on.queue.pumpActive)
        advanceTimeBy(300)
        runCurrent()
        assertEquals(listOf("a"), on.fetchedIds())
        assertFalse(on.queue.pumpActive, "nothing waits and nothing is in flight")
        on.submit(reply("b"))
        advanceTimeBy(300)
        runCurrent()
        assertEquals(listOf("a", "b"), on.fetchedIds(), "the next viewport starts it again")
    }

    @Test
    fun turningTheFlagOffDropsWhatWaits() = runTest {
        // Review of #6663: the kill switch was read only at submit; a queued viewport still ran.
        val h = Harness(this, backgroundScope)
        h.submit(reply("a"), reply("b", distance = 1))
        h.enabled = false
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(emptyList(), h.fetchedIds())
        assertEquals(emptyList(), h.queue.pendingTargets)
        h.enabled = true
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(emptyList(), h.fetchedIds(), "dropped, not paused")
    }

    @Test
    fun clearAbortsWhatIsInFlightButCountsItUntilItsWorkHasEnded() = runTest {
        // Review of #6663: the fetch runs on the payload store's own scope, so cancelling the queue's job did not
        // stop it, yet clear() forgot it: the next owner's prefetch ran beside it and its 429 was lost.
        val h = Harness(this, backgroundScope, device = SyncCorePrefetchDeviceState(SyncCorePrefetchNetwork.Metered))
        val gate = CompletableDeferred<Unit>()
        var firstRequest: RaftPrefetchRequestContext? = null
        h.fetcher.answer = { target, request ->
            if (target.channelId == "a") {
                firstRequest = request
                // The prewarm slot: another scope, not cancelled with the queue's job.
                val work =
                    backgroundScope.launch {
                        request?.sendAnswer(429, 60_000L)
                        gate.await()
                    }
                request?.track(work)
                work.join()
                SyncCorePrefetchFetchOutcome(SyncCorePrefetchResult.Fetched)
            } else {
                request?.sendAnswer(200, null)
                SyncCorePrefetchFetchOutcome(SyncCorePrefetchResult.Fetched)
            }
        }
        h.submit(reply("a"))
        advanceTimeBy(300)
        runCurrent()
        assertEquals(listOf("a"), h.fetchedIds())

        h.queue.clear()
        runCurrent()
        assertTrue(firstRequest?.aborted == true, "its later requests are refused")
        assertEquals(1, h.queue.inFlightCount, "its work still runs, so it still counts")
        h.submit(reply("b"), owner = "owner-b")
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(listOf("a"), h.fetchedIds(), "metered: one at a time, the aborted one included")

        gate.complete(Unit)
        runCurrent()
        assertEquals(0, h.queue.inFlightCount)
        assertEquals(JsonPrimitive("cancelled"), h.events(SyncCorePrefetchCompletedTraceName).single()["result"])
        advanceTimeBy(58_000)
        runCurrent()
        assertEquals(listOf("a"), h.fetchedIds(), "the 429 it was answered still backs the queue off")
        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(listOf("a", "b"), h.fetchedIds())
        assertEquals(listOf("owner-a", "owner-b"), h.fetcher.owners, "each fetch names the owner it was queued under")
    }

    @Test
    fun a429OnASecondaryRequestIsHonouredEvenWhenThePageCameBack() = runTest {
        // Review of #6663: a Retry-After on a channel detail or reply-count read of a fetched prefetch was ignored.
        val h = Harness(this, backgroundScope, device = SyncCorePrefetchDeviceState(SyncCorePrefetchNetwork.Metered))
        h.fetcher.answer = { target, request ->
            request?.sendAnswer(200, null)
            if (target.channelId == "a") request?.sendAnswer(429, 20_000L)
            SyncCorePrefetchFetchOutcome(SyncCorePrefetchResult.Fetched)
        }
        h.submit(reply("a"), reply("b", distance = 1))
        advanceTimeBy(300)
        runCurrent()
        assertEquals(listOf("a"), h.fetchedIds())
        advanceTimeBy(19_999)
        runCurrent()
        assertEquals(listOf("a"), h.fetchedIds())
        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf("a", "b"), h.fetchedIds())
        val completed = h.events(SyncCorePrefetchCompletedTraceName).first()
        assertEquals(JsonPrimitive("fetched"), completed["result"])
        assertEquals(JsonPrimitive(429), completed["http_status"])
        assertEquals(JsonPrimitive(2), completed["requests"])
    }

    @Test
    fun aReSubmitWhileATargetIsBeingCheckedNeverStartsItTwice() = runTest {
        // Review of #6663: between taking a target and launching it the pump suspends in isFresh; a re-submit
        // then queued the same key again and it was fetched twice at once.
        val h = Harness(this, backgroundScope)
        val freshAnswer = CompletableDeferred<Boolean>()
        val release = CompletableDeferred<Unit>()
        var checks = 0
        h.fetcher.freshCheck = { target -> if (target.channelId == "a" && checks++ == 0) freshAnswer.await() else false }
        h.fetcher.answer = { target, request ->
            if (target.channelId == "a") release.await()
            request?.sendAnswer(200, null)
            SyncCorePrefetchFetchOutcome(SyncCorePrefetchResult.Fetched)
        }
        h.submit(reply("a"))
        advanceTimeBy(300)
        runCurrent()
        // The pump took "a" and is asking whether it is fresh; the viewport changes meanwhile.
        h.submit(reply("a"), reply("b", distance = 1))
        freshAnswer.complete(false)
        advanceTimeBy(300)
        runCurrent()
        assertEquals(listOf("a", "b"), h.fetchedIds())
        release.complete(Unit)
        runCurrent()
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(listOf("a", "b"), h.fetchedIds(), "\"a\" once")
    }

    @Test
    fun anUndeterminedDeviceIsLookedAtAgainWithinASecond() = runTest {
        // Review of #6663: iOS reads Unknown until its first path update, and the queue then waited 30 s.
        val h = Harness(this, backgroundScope, device = SyncCorePrefetchDeviceState.Undetermined)
        h.submit(reply("a"))
        advanceTimeBy(300)
        runCurrent()
        assertEquals(emptyList(), h.fetchedIds())
        h.device = SyncCorePrefetchDeviceState(SyncCorePrefetchNetwork.Unmetered)
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(listOf("a"), h.fetchedIds())
    }

    @Test
    fun aDeviceChangeWakesTheQueueAtOnce() = runTest {
        val changes = MutableStateFlow(0)
        val h = Harness(this, backgroundScope, device = SyncCorePrefetchDeviceState.Unknown, deviceChanges = changes)
        h.submit(reply("a"))
        advanceTimeBy(300)
        runCurrent()
        assertEquals(emptyList(), h.fetchedIds())
        h.device = SyncCorePrefetchDeviceState(SyncCorePrefetchNetwork.Unmetered)
        changes.value = 1
        runCurrent()
        assertEquals(listOf("a"), h.fetchedIds(), "no 30 s poll in between")
    }

    @Test
    fun aPageLifetimeIsWatchedOnceHoweverOftenItSubmits() = runTest {
        // Review of #6663: two pages submitting in turn added a completion handler on every switch.
        val h = Harness(this, backgroundScope)
        val pageA = Job()
        val pageB = Job()
        repeat(5) { i ->
            h.queue.submitViewport("page-a", "owner-a", listOf(reply("x$i")), h.fetcher, pageA)
            h.queue.submitViewport("page-b", "owner-a", listOf(reply("y$i")), h.fetcher, pageB)
        }
        assertEquals(2, h.queue.watchedOwnerJobCount)
        pageA.cancel()
        runCurrent()
        assertEquals(1, h.queue.watchedOwnerJobCount)
        pageB.cancel()
        runCurrent()
        assertEquals(0, h.queue.watchedOwnerJobCount)
        assertEquals(emptyList(), h.queue.pendingTargets)
    }

    @Test
    fun goingToTheBackgroundStopsWhatIsInFlight() = runTest {
        val h = Harness(this, backgroundScope)
        h.fetcher.answer = { _, _ -> awaitCancellation() }
        h.submit(reply("a"))
        advanceTimeBy(300)
        runCurrent()
        assertEquals(1, h.queue.inFlightCount)
        h.foreground.value = false
        runCurrent()
        assertEquals(0, h.queue.inFlightCount)
        assertEquals(JsonPrimitive("cancelled"), h.events(SyncCorePrefetchCompletedTraceName).single()["result"])
    }

    @Test
    fun anOpenThatJoinsThePrefetchInFlightIsAHit() = runTest {
        // Review 2 of #6663: the open that joins a prefetch still in flight reports its reuse before the queue
        // tracked the target as fetched, so it was dropped and the target counted as wasted.
        val h = Harness(this, backgroundScope)
        val release = CompletableDeferred<Unit>()
        h.fetcher.answer = { _, request ->
            request?.sendAnswer(200, null)
            release.await()
            SyncCorePrefetchFetchOutcome(SyncCorePrefetchResult.Fetched)
        }
        h.submit(reply("a"))
        advanceTimeBy(300)
        runCurrent()
        assertEquals(1, h.queue.inFlightCount)
        h.gate.acquire(SharedForegroundThreadKey(serverId = "server-1", threadId = "a")).release()
        h.queue.onOpenReuse("server-1", "a", servedFromPrefetch = true, reuse = "joined_in_flight")
        assertEquals(emptyList(), h.events(SyncCorePrefetchOutcomeTraceName), "reported once it is fetched")
        release.complete(Unit)
        runCurrent()
        val outcome = h.events(SyncCorePrefetchOutcomeTraceName).single()
        assertEquals(JsonPrimitive(true), outcome["hit"])
        assertEquals(JsonPrimitive(true), outcome["opened"])
        assertEquals(JsonPrimitive("joined_in_flight"), outcome["reuse"])
        advanceTimeBy(600_000)
        runCurrent()
        assertEquals(1, h.events(SyncCorePrefetchOutcomeTraceName).size, "no second (wasted) outcome when the window closes")
    }

    @Test
    fun theFlagTurningOffDropsWhatWaitsBeforeTheBackoffAndAbortsWhatRuns() = runTest {
        // Review 2 of #6663: the kill switch was read after the background / settle / backoff / pause gates, and
        // what was in flight kept running.
        val h = Harness(this, backgroundScope, device = SyncCorePrefetchDeviceState(SyncCorePrefetchNetwork.Metered))
        h.fetcher.answer = { target, request ->
            if (target.channelId == "a") {
                request?.sendAnswer(503, null)
                SyncCorePrefetchFetchOutcome(SyncCorePrefetchResult.Error)
            } else {
                awaitCancellation()
            }
        }
        h.submit(reply("a"), reply("b", distance = 1), reply("c", distance = 2))
        advanceTimeBy(300)
        runCurrent()
        assertEquals(listOf("a"), h.fetchedIds())
        // 10 s backoff after the 503; "b" and "c" wait.
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(listOf("a", "b"), h.fetchedIds())
        assertEquals(1, h.queue.inFlightCount)
        h.enabled = false
        h.flagRevision.value += 1
        runCurrent()
        assertEquals(emptyList(), h.queue.pendingTargets, "dropped at once")
        assertEquals(0, h.queue.inFlightCount, "what ran was aborted")
        assertEquals(
            JsonPrimitive("cancelled"),
            h.events(SyncCorePrefetchCompletedTraceName).last()["result"],
        )
    }

    @Test
    fun aKeyClearedWhileItWasCheckedTakesNoToken() = runTest {
        // Review 2 of #6663: the token was taken even when the reserved key was cleared during isFresh.
        val h = Harness(this, backgroundScope)
        val checking = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        h.fetcher.freshCheck = {
            checking.complete(Unit)
            release.await()
            false
        }
        h.submit(reply("a"))
        advanceTimeBy(300)
        runCurrent()
        assertTrue(checking.isCompleted)
        h.queue.clear()
        release.complete(Unit)
        runCurrent()
        assertEquals(emptyList(), h.fetchedIds())
        assertEquals(4, h.queue.availableTokens)
    }

    @Test
    fun clearReportsTheOutcomeOfWhatItDrops() = runTest {
        // Review 2 of #6663: clear() forgot the fetched targets without an outcome event.
        val h = Harness(this, backgroundScope)
        h.submit(task("t"))
        advanceTimeBy(300)
        runCurrent()
        assertEquals(listOf("t"), h.fetchedIds())
        h.queue.clear()
        val outcome = h.events(SyncCorePrefetchOutcomeTraceName).single()
        assertEquals(JsonPrimitive(false), outcome["hit"])
        assertEquals(JsonPrimitive(false), outcome["opened"])
        assertEquals(JsonPrimitive("cleared"), outcome["reuse"])
        advanceTimeBy(600_000)
        runCurrent()
        assertEquals(1, h.events(SyncCorePrefetchOutcomeTraceName).size)
    }

    @Test
    fun aPrefetchThatSentNothingGivesItsTokenBack() = runTest {
        val h = Harness(this, backgroundScope)
        h.fetcher.answer = { _, _ -> SyncCorePrefetchFetchOutcome(SyncCorePrefetchResult.Skipped, errorCode = "fresh") }
        h.submit(reply("a"))
        advanceTimeBy(300)
        runCurrent()
        assertEquals(listOf("a"), h.fetchedIds())
        assertEquals(4, h.queue.availableTokens)
        assertEquals(JsonPrimitive(0), h.events(SyncCorePrefetchCompletedTraceName).single()["requests"])
    }

    @Test
    fun theFlagTurningOffDuringABackoffDropsWhatWaitsAtOnce() = runTest {
        val h = Harness(this, backgroundScope, device = SyncCorePrefetchDeviceState(SyncCorePrefetchNetwork.Metered))
        h.fetcher.answer = { _, request ->
            request?.sendAnswer(503, null)
            SyncCorePrefetchFetchOutcome(SyncCorePrefetchResult.Error)
        }
        h.submit(reply("a"), reply("b", distance = 1))
        advanceTimeBy(300)
        runCurrent()
        assertEquals(listOf("a"), h.fetchedIds())
        advanceTimeBy(1_000)
        assertEquals(listOf("b"), h.queue.pendingTargets.map { it.channelId }, "waits out the 10 s backoff")
        h.enabled = false
        h.flagRevision.value += 1
        runCurrent()
        assertEquals(emptyList(), h.queue.pendingTargets, "the kill switch does not wait for the backoff")
    }

    @Test
    fun aPrefetchTakenOverBeforeAnyReadOfItsOwnIsSkippedAndGivesItsTokenBack() = runTest {
        // Review 3 of #6663: an open took the prefetch over before it sent anything (every read was the open's),
        // yet it was reported fetched and later hit = true.
        val h = Harness(this, backgroundScope)
        h.fetcher.answer = { _, request ->
            assertTrue(request?.tryTakeOverForOpen() == true)
            SyncCorePrefetchFetchOutcome(SyncCorePrefetchResult.Fetched)
        }
        h.submit(reply("a"))
        advanceTimeBy(300)
        runCurrent()
        assertEquals(listOf("a"), h.fetchedIds())
        val completed = h.events(SyncCorePrefetchCompletedTraceName).single()
        assertEquals(JsonPrimitive("skipped"), completed["result"])
        assertEquals(JsonPrimitive("taken_over_by_open"), completed["error_code"])
        assertEquals(JsonPrimitive(0), completed["requests"])
        assertEquals(4, h.queue.availableTokens)
        h.queue.onOpenReuse("server-1", "a", servedFromPrefetch = true, reuse = "joined_in_flight")
        advanceTimeBy(600_000)
        runCurrent()
        assertEquals(emptyList(), h.events(SyncCorePrefetchOutcomeTraceName), "not a prefetched target")
    }

    @Test
    fun aPrefetchTakenOverAfterItsOwnReadStaysFetched() = runTest {
        val h = Harness(this, backgroundScope)
        h.fetcher.answer = { _, request ->
            request?.sendAnswer(200, null)
            assertTrue(request?.tryTakeOverForOpen() == true)
            SyncCorePrefetchFetchOutcome(SyncCorePrefetchResult.Fetched)
        }
        h.submit(reply("a"))
        advanceTimeBy(300)
        runCurrent()
        assertEquals(JsonPrimitive("fetched"), h.events(SyncCorePrefetchCompletedTraceName).single()["result"])
        assertEquals(3, h.queue.availableTokens)
    }

    @Test
    fun theKillSwitchDoesNotWaitForAForegroundLoad() = runTest {
        // Review 3 of #6663: with a foreground load running the pump waited in awaitIdle(), so turning the flag off
        // neither dropped what waited nor aborted what ran until that load ended.
        val h = Harness(this, backgroundScope)
        h.fetcher.answer = { target, request ->
            if (target.channelId == "a") awaitCancellation()
            request?.sendAnswer(200, null)
            SyncCorePrefetchFetchOutcome(SyncCorePrefetchResult.Fetched)
        }
        h.submit(reply("a"))
        advanceTimeBy(300)
        runCurrent()
        assertEquals(listOf("a"), h.fetchedIds())
        val lease = h.gate.acquire(SharedForegroundThreadKey(serverId = "server-1", threadId = "channel-1"))
        h.submit(reply("b"))
        advanceTimeBy(300)
        runCurrent()
        assertEquals(listOf("a"), h.fetchedIds(), "waits for the foreground load")
        assertEquals(listOf("b"), h.queue.pendingTargets.map { it.channelId })

        h.enabled = false
        h.flagRevision.value += 1
        runCurrent()

        assertEquals(emptyList(), h.queue.pendingTargets, "dropped while the foreground load still runs")
        assertEquals(0, h.queue.inFlightCount, "what ran was aborted")
        lease.release()
    }

    @Test
    fun theFlagOffThenOnPrefetchesTheSameViewportAgainWhenOnlyInFlightWorkWasAborted() = runTest {
        // Review 4 of #6663: the kill switch cleared the submitted keys only when something was waiting, so the same
        // viewport re-reported after the flag came back was "unchanged" and never prefetched again.
        val h = Harness(this, backgroundScope)
        var calls = 0
        h.fetcher.answer = { _, request ->
            calls += 1
            if (calls == 1) awaitCancellation()
            request?.sendAnswer(200, null)
            SyncCorePrefetchFetchOutcome(SyncCorePrefetchResult.Fetched)
        }
        h.submit(reply("a"))
        advanceTimeBy(300)
        runCurrent()
        assertEquals(1, h.queue.inFlightCount)
        assertEquals(emptyList(), h.queue.pendingTargets, "only in-flight work")

        h.enabled = false
        h.flagRevision.value += 1
        runCurrent()
        assertEquals(0, h.queue.inFlightCount, "aborted")

        h.enabled = true
        h.submit(reply("a"))
        advanceTimeBy(300)
        runCurrent()
        assertEquals(listOf("a", "a"), h.fetchedIds())
    }

    @Test
    fun goingToTheBackgroundAndBackPrefetchesTheSameViewportAgain() = runTest {
        val h = Harness(this, backgroundScope)
        var calls = 0
        h.fetcher.answer = { _, request ->
            calls += 1
            if (calls == 1) awaitCancellation()
            request?.sendAnswer(200, null)
            SyncCorePrefetchFetchOutcome(SyncCorePrefetchResult.Fetched)
        }
        h.submit(reply("a"))
        advanceTimeBy(300)
        runCurrent()
        assertEquals(1, h.queue.inFlightCount)

        h.foreground.value = false
        runCurrent()
        assertEquals(0, h.queue.inFlightCount)
        h.foreground.value = true
        h.submit(reply("a"))
        advanceTimeBy(300)
        runCurrent()
        assertEquals(listOf("a", "a"), h.fetchedIds())
    }

    @Test
    fun theSameKeysAgainKeepTheSettleButTakeTheLatestTargetDetails() = runTest {
        val h = Harness(this, backgroundScope)
        h.submit(reply("a"))
        advanceTimeBy(200)
        h.submit(reply("a").copy(replyCount = 7, unread = true))
        assertEquals(7, h.queue.pendingTargets.single().replyCount, "the waiting target takes the new reply count")
        assertTrue(h.queue.pendingTargets.single().unread)
        advanceTimeBy(100)
        runCurrent()
        assertEquals(listOf("a"), h.fetchedIds(), "the settle was not restarted")
    }
}
