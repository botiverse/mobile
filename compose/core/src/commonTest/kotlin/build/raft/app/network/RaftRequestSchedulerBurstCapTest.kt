package build.raft.app.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext

/**
 * #proj-mobile:#504 (artin 12-01, 13:48–13:52Z): after the network came back the client sent a burst
 * of catch-up reads, and client-config (17 s) and the feedback list (14 s) waited behind them on the
 * phone while the server answered in ≤1.5 s. For a short window after a reconnect Background reads
 * are capped; Foreground and Visible never wait.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RaftRequestSchedulerBurstCapTest {
    @Test
    fun aReconnectBurstSendsAtMostTheCapOfBackgroundReadsAtOnce() = runTest {
        val scheduler = scheduler()
        val release = CompletableDeferred<Unit>()
        var inFlight = 0
        var maxInFlight = 0
        scheduler.limitBackgroundFor(durationMillis = 15_000L, maxInFlight = 4)

        val burst =
            (1..40).map { index ->
                async {
                    scheduler.run(RaftRequestPriority.Background, key = "channels/inbox#$index") {
                        inFlight += 1
                        maxInFlight = maxOf(maxInFlight, inFlight)
                        release.await()
                        inFlight -= 1
                    }
                }
            }
        runCurrent()
        assertEquals(4, inFlight, "before: all 40 went out at once")
        release.complete(Unit)
        burst.awaitAll()
        assertEquals(4, maxInFlight)
        assertEquals(0, scheduler.backgroundInFlight)
    }

    @Test
    fun foregroundAndVisibleReadsNeverWaitBehindTheBurst() = runTest {
        val scheduler = scheduler()
        val holdBackground = CompletableDeferred<Unit>()
        scheduler.limitBackgroundFor(durationMillis = 15_000L, maxInFlight = 2)
        val background =
            (1..10).map { async { scheduler.run(RaftRequestPriority.Background, key = "bg") { holdBackground.await() } } }
        runCurrent()

        val order = mutableListOf<String>()
        val clientConfig = async { scheduler.run(RaftRequestPriority.Visible, key = "public/client-config") { order += "client-config" } }
        val feedback = async { scheduler.run(RaftRequestPriority.Foreground, key = "product-feedback/tickets") { order += "feedback" } }
        runCurrent()

        assertEquals(listOf("client-config", "feedback"), order, "UI-gating reads went out with the burst still held")
        clientConfig.await()
        feedback.await()
        holdBackground.complete(Unit)
        background.awaitAll()
    }

    @Test
    fun theCapEndsWithItsWindowAndOutsideItNothingWaits() = runTest {
        val scheduler = scheduler()
        val hold = CompletableDeferred<Unit>()
        scheduler.limitBackgroundFor(durationMillis = 1_000L, maxInFlight = 1)
        var started = 0
        val reads = (1..3).map { async { scheduler.run(RaftRequestPriority.Background, key = "bg") { started += 1; hold.await() } } }
        runCurrent()
        assertEquals(1, started)

        advanceTimeBy(1_001L)
        runCurrent()
        assertEquals(3, started, "the window ended: the waiting reads went out")
        hold.complete(Unit)
        reads.awaitAll()

        // No window: the ordinary path, every Background read at once.
        val hold2 = CompletableDeferred<Unit>()
        var started2 = 0
        val more = (1..20).map { async { scheduler.run(RaftRequestPriority.Background, key = "bg") { started2 += 1; hold2.await() } } }
        runCurrent()
        assertEquals(20, started2)
        hold2.complete(Unit)
        more.awaitAll()
    }

    @Test
    fun timeSpentWaitingForASlotDoesNotCountAgainstTheRequestTimeout() = runTest {
        val scheduler = RaftRequestScheduler(requestTimeoutMillis = 1_000L, nowMillis = { testScheduler.currentTime })
        scheduler.limitBackgroundFor(durationMillis = 60_000L, maxInFlight = 1)
        val first = async { scheduler.run(RaftRequestPriority.Background, key = "slow") { kotlinx.coroutines.delay(900L); "first" } }
        val second = async { scheduler.run(RaftRequestPriority.Background, key = "queued") { kotlinx.coroutines.delay(900L); "second" } }
        assertEquals("first", first.await())
        assertEquals("second", second.await(), "waited 900 ms for the slot, then ran 900 ms under a 1 s timeout")
    }

    @Test
    fun aQueuedRequestTellsItsListenerBeforeItIsSent() = runTest {
        val scheduler = scheduler()
        val hold = CompletableDeferred<Unit>()
        scheduler.limitBackgroundFor(durationMillis = 15_000L, maxInFlight = 1)
        val events = mutableListOf<String>()
        val first = async { scheduler.run(RaftRequestPriority.Background, key = "a") { hold.await() } }
        runCurrent()
        val second =
            async {
                withContext(RaftRequestQueueListener(onQueued = { events += "queued" }, onSent = { events += "sent" })) {
                    scheduler.run(RaftRequestPriority.Background, key = "b") { events += "running" }
                }
            }
        runCurrent()
        assertEquals(listOf("queued"), events)
        hold.complete(Unit)
        first.await()
        second.await()
        assertEquals(listOf("queued", "sent", "running"), events)
        assertTrue(scheduler.backgroundInFlight == 0)
    }

    @Test
    fun aRequestCancelledWhileQueuedTakesNoSlotAndTheNextOneGoesOut() = runTest {
        val scheduler = scheduler()
        val hold = CompletableDeferred<Unit>()
        scheduler.limitBackgroundFor(durationMillis = 15_000L, maxInFlight = 1)
        val first = async { scheduler.run(RaftRequestPriority.Background, key = "a") { hold.await() } }
        runCurrent()
        var cancelledRan = false
        val cancelled = async { scheduler.run(RaftRequestPriority.Background, key = "b") { cancelledRan = true } }
        var thirdRan = false
        val third = async { scheduler.run(RaftRequestPriority.Background, key = "c") { thirdRan = true } }
        runCurrent()
        assertEquals(1, scheduler.backgroundInFlight)

        // The page that asked goes away while its read waits for a slot.
        cancelled.cancel()
        runCurrent()
        assertEquals(1, scheduler.backgroundInFlight, "a cancelled wait never took a slot")
        assertFalse(cancelledRan)

        hold.complete(Unit)
        first.await()
        third.await()
        assertTrue(thirdRan, "the freed slot went to the next waiter, not to the cancelled one")
        assertEquals(0, scheduler.backgroundInFlight)
    }

    @Test
    fun aSlotIsReleasedWhenTheRequestOrItsListenerThrows() = runTest {
        val scheduler = scheduler()
        scheduler.limitBackgroundFor(durationMillis = 15_000L, maxInFlight = 1)

        assertFailsWith<IllegalStateException> {
            scheduler.run(RaftRequestPriority.Background, key = "boom") { error("transport") }
        }
        assertEquals(0, scheduler.backgroundInFlight)

        // Review of #6296: onSent / logStart ran outside the try, so a throw there kept the slot.
        assertFailsWith<IllegalStateException> {
            withContext(RaftRequestQueueListener(onQueued = {}, onSent = { error("listener") })) {
                scheduler.run(RaftRequestPriority.Background, key = "listener") { "unreached" }
            }
        }
        assertEquals(0, scheduler.backgroundInFlight)
        val throwingLog = RaftRequestScheduler(logger = { error("log") }, nowMillis = { testScheduler.currentTime })
        assertFailsWith<IllegalStateException> { throwingLog.run(RaftRequestPriority.Background, key = "log") { "unreached" } }
        assertEquals(0, throwingLog.backgroundInFlight)

        // With the cap at one, a leaked slot would hold this read until the window ends.
        var ran = false
        scheduler.run(RaftRequestPriority.Background, key = "after") { ran = true }
        assertTrue(ran)
        assertEquals(0L, testScheduler.currentTime, "it went out at once")
    }

    @Test
    fun aBackgroundWriteIsNeverHeldByTheCap() = runTest {
        val scheduler = scheduler()
        val hold = CompletableDeferred<Unit>()
        scheduler.limitBackgroundFor(durationMillis = 15_000L, maxInFlight = 1)
        val read = async { scheduler.run(RaftRequestPriority.Background, key = "channels/inbox") { hold.await() } }
        runCurrent()

        var telemetrySent = false
        val telemetry =
            async {
                scheduler.run(RaftRequestPriority.Background, key = "product-events", reason = "POST", burstCapped = false) {
                    telemetrySent = true
                }
            }
        runCurrent()
        assertTrue(telemetrySent, "telemetry and receipts are not the catch-up burst")
        assertEquals(1, scheduler.backgroundInFlight, "and it does not use a read's slot")
        telemetry.await()
        hold.complete(Unit)
        read.await()
    }

    private fun TestScope.scheduler() = RaftRequestScheduler(nowMillis = { testScheduler.currentTime })
}
