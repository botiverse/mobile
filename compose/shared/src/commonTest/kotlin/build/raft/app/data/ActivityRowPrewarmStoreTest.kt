package build.raft.app.data

import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.SharedThreadPayloadStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * #proj-mobile:#743: Activity loads the full message of the rows on screen before a tap, without asking
 * the server for more than it should: two at a time, nothing for a row that scrolls by, nothing twice,
 * nothing while a 429's wait runs. A pressed row goes ahead of them all.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ActivityRowPrewarmStoreTest {
    /** The server's side: what was asked for, each answered when the test says so. */
    private class Server {
        val asked = mutableListOf<ActivityReplyThreadPrewarmMarker>()
        private val answers = mutableMapOf<String, CompletableDeferred<DataResult<Unit>>>()

        val askedThreads: List<String> get() = asked.map { it.key.threadChannelId }

        suspend fun load(marker: ActivityReplyThreadPrewarmMarker): DataResult<Unit> {
            asked += marker
            return answers.getOrPut(marker.key.threadChannelId, ::CompletableDeferred).await()
        }

        fun answer(id: String, result: DataResult<Unit> = DataResult.Content(Unit)) {
            answers.getOrPut(id, ::CompletableDeferred).complete(result)
        }
    }

    private fun marker(id: String) =
        ActivityReplyThreadPrewarmMarker(
            key =
                ActivityReplyThreadPrewarmKey(
                    serverId = "server-1",
                    parentChannelId = "parent-$id",
                    parentMessageId = "message-$id",
                    threadChannelId = id,
                )
        )

    private fun TestScope.activityStoreOn(
        server: Server,
        cached: Set<String> = emptySet(),
        pause: PrewarmRateLimitPause = PrewarmRateLimitPause(activityTestClock(backgroundScope)),
    ) =
        activityStore(
            scope = backgroundScope,
            prewarmReplyThread = server::load,
            replyThreadContentCached = { it.key.threadChannelId in cached },
            prewarmRateLimitPause = pause,
            apiEnvironmentId = { Production },
        )

    /** The account a store shows; the pause is kept per account. */
    private fun SharedActivityStore.account(): String = state.value.ownerUserId.orEmpty()

    private fun TestScope.show(store: SharedActivityStore, vararg ids: String) {
        store.dispatch(SharedActivityIntent.PrewarmVisibleReplyThreads(ids.map(::marker).toSet()))
        runCurrent()
    }

    private fun TestScope.press(store: SharedActivityStore, id: String) {
        store.dispatch(SharedActivityIntent.PrewarmPressedRow(marker(id)))
        runCurrent()
    }

    private fun TestScope.settle() {
        advanceTimeBy(300)
        runCurrent()
    }

    @Test
    fun visibleRowsLoadTwoAtATimeAndEachOnce() = runTest {
        val server = Server()
        val store = activityStoreOn(server)

        show(store, "a", "b", "c", "d")
        settle()
        assertEquals(listOf("a", "b"), server.askedThreads)

        server.answer("a")
        runCurrent()
        assertEquals(listOf("a", "b", "c"), server.askedThreads)

        listOf("b", "c", "d").forEach { server.answer(it) }
        runCurrent()
        show(store, "a", "b", "c", "d")
        settle()
        assertEquals(listOf("a", "b", "c", "d"), server.askedThreads)
    }

    @Test
    fun rowsThatScrollByAskForNothing() = runTest {
        val server = Server()
        val store = activityStoreOn(server)

        show(store, "a", "b")
        advanceTimeBy(100)
        show(store, "c", "d")
        advanceTimeBy(100)
        show(store, "e")
        settle()

        assertEquals(listOf("e"), server.askedThreads)
    }

    @Test
    fun aPressedRowGoesAheadOfTheVisibleOnes() = runTest {
        val server = Server()
        val store = activityStoreOn(server)
        show(store, "a", "b", "c", "d")
        settle()

        press(store, "d")

        assertEquals(listOf("a", "b", "d"), server.askedThreads)
        assertEquals(listOf(false, false, true), server.asked.map { it.pressed })
    }

    @Test
    fun aPressWhileTheRowIsLoadingAsksForNothingMore() = runTest {
        val server = Server()
        val store = activityStoreOn(server)
        show(store, "a")
        settle()

        press(store, "a")
        server.answer("a")
        runCurrent()
        press(store, "a")

        assertEquals(listOf("a"), server.askedThreads)
    }

    @Test
    fun aRowAlreadyHeldIsNotLoadedAgain() = runTest {
        val server = Server()
        val store = activityStoreOn(server, cached = setOf("a"))

        show(store, "a", "b")
        settle()
        press(store, "a")

        assertEquals(listOf("b"), server.askedThreads)
    }

    @Test
    fun a429StopsVisibleAndPressedRowsUntilItsWaitIsOver() = runTest {
        val server = Server()
        val pause = PrewarmRateLimitPause(activityTestClock(backgroundScope))
        val store = activityStoreOn(server, pause = pause)
        show(store, "a", "b", "c")
        settle()

        // Noted as the answer arrives; the loads themselves still succeed.
        pause.noteRateLimited(store.account(), Production, "server-1", retryAfterMillis = 30_000L)
        server.answer("a")
        server.answer("b")
        runCurrent()
        advanceTimeBy(29_000)
        press(store, "d")
        assertEquals(listOf("a", "b"), server.askedThreads)

        advanceTimeBy(1_500)
        runCurrent()
        assertEquals(listOf("a", "b", "c"), server.askedThreads)
    }

    @Test
    fun a429OfAnotherAccountEnvironmentOrServerHoldsNothingBack() = runTest {
        val server = Server()
        val pause = PrewarmRateLimitPause(activityTestClock(backgroundScope))
        val store = activityStoreOn(server, pause = pause)
        pause.noteRateLimited("someone-else", Production, serverId = null, retryAfterMillis = 30_000L)
        pause.noteRateLimited(store.account(), "https://staging.example.test", serverId = null, retryAfterMillis = 30_000L)
        pause.noteRateLimited(store.account(), Production, "server-2", retryAfterMillis = 30_000L)

        show(store, "a")
        settle()
        press(store, "b")

        assertEquals(listOf("a", "b"), server.askedThreads)
    }

    @Test
    fun aMessageContext429HoldsEveryServerUntilTheLatestWaitIsOverOrTheAccountLeaves() = runTest {
        val server = Server()
        val pause = PrewarmRateLimitPause(activityTestClock(backgroundScope))
        val store = activityStoreOn(server, pause = pause)
        // Answered on another server; the environment is the same one with or without the trailing slash.
        pause.noteRateLimited(store.account(), "$Production/", serverId = null, retryAfterMillis = 30_000L)
        pause.noteRateLimited(store.account(), Production, serverId = null, retryAfterMillis = 5_000L)

        show(store, "a")
        advanceTimeBy(29_000)
        runCurrent()
        assertEquals(emptyList(), server.askedThreads)
        advanceTimeBy(1_500)
        runCurrent()
        assertEquals(listOf("a"), server.askedThreads)

        pause.noteRateLimited(store.account(), Production, serverId = null, retryAfterMillis = 30_000L)
        press(store, "b")
        assertEquals(listOf("a"), server.askedThreads)
        pause.clear()
        press(store, "b")
        assertEquals(listOf("a", "b"), server.askedThreads)
    }

    @Test
    fun aSecondPressLeavesTheFirstPressedLoadItsResult() = runTest {
        val server = Server()
        val store = activityStoreOn(server)
        press(store, "a")
        press(store, "b")
        press(store, "c")
        assertEquals(listOf("a", "b"), server.askedThreads, "two pressed loads at most")

        server.answer("a")
        runCurrent()
        press(store, "a")
        assertEquals(listOf("a", "b"), server.askedThreads, "the first press recorded that its row is loaded")

        press(store, "c")
        assertEquals(listOf("a", "b", "c"), server.askedThreads)
    }

    /** The real slot under the store: what counts is what the server gets, not what the list still waits for. */
    private class Slots(private val scope: TestScope) {
        val payloads = SharedThreadPayloadStore(scope.backgroundScope, prewarmStartIntervalMillis = 0L)
        val sent = mutableListOf<String>()
        val release = mutableMapOf<String, CompletableDeferred<Unit>>()
        var running = 0
        var mostRunning = 0

        suspend fun load(marker: ActivityReplyThreadPrewarmMarker): DataResult<Unit> {
            val id = marker.key.threadChannelId
            payloads.prewarm("server-1", id, "owner-1", pooled = !marker.pressed) {
                sent += id
                running += 1
                mostRunning = maxOf(mostRunning, running)
                release.getOrPut(id, ::CompletableDeferred).await()
                running -= 1
                DataResult.Content(RaftThreadScreenPayload(sourceThreadId = id))
            }
            return DataResult.Content(Unit)
        }
    }

    @Test
    fun scrollingPastManyRowsWithPausesKeepsRealRequestsWithinTheCap() = runTest {
        val slots = Slots(this)
        val store = activityStore(scope = backgroundScope, prewarmReplyThread = slots::load)

        repeat(20) { page ->
            show(store, "p$page-1", "p$page-2", "p$page-3")
            advanceTimeBy(2_000)
            runCurrent()
        }
        assertEquals(listOf("p0-1", "p0-2"), slots.sent, "nothing more goes out while two are unanswered")

        slots.release.getValue("p0-1").complete(Unit)
        slots.release.getValue("p0-2").complete(Unit)
        runCurrent()
        assertEquals(listOf("p0-1", "p0-2", "p19-1", "p19-2"), slots.sent, "rows passed meanwhile were dropped")
        assertEquals(2, slots.mostRunning)
    }

    @Test
    fun aRowBackOnScreenBeforeItsLoadEndedIsNotLoadedTwice() = runTest {
        val slots = Slots(this)
        val store = activityStore(scope = backgroundScope, prewarmReplyThread = slots::load)
        show(store, "a")
        settle()
        show(store, "b")
        show(store, "a")
        settle()

        slots.release.getValue("a").complete(Unit)
        runCurrent()
        settle()
        show(store, "a", "c")
        settle()

        assertEquals(listOf("a", "c"), slots.sent)
        assertTrue(slots.payloads.hasFreshReadyPrewarm("server-1", "a", "owner-1"))
    }

    private companion object {
        const val Production = "https://prod.example.test"
    }
}
