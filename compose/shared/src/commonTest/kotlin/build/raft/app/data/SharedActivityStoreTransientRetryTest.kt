package build.raft.app.data

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * #raft-architecture:#81: a reset read of the shown All list that fails for a passing reason (no
 * answer, a timeout, a 5xx that is not `rw_overloaded`) is read again on the stale-recovery backoff,
 * so the list owns the badge again without waiting for the next foreground, pull or realtime event.
 * A refusal (403) is not read again.
 *
 * Runs the real [RealInboxRepository] (status → error mapping) under [SharedActivityStore] on
 * virtual time. A failed request is what the HTTP executor hands back: `code = 0` and the transport
 * failure's token.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedActivityStoreTransientRetryTest {
    private val owner =
        ProcessActivityUnreadOwner(environmentId = "https://api.example.test", accountId = "user-1", serverId = "server-1")

    @Test
    fun aTimedOutRefreshOfTheShownListIsReadAgainAndTheListOwnsTheBadgeAgain() = runTest {
        val logs = mutableListOf<String>()
        val network = ScriptedInboxNetwork(this, listOf(freshInboxResponse("general" to 3), timedOut(), freshInboxResponse("general" to 1)))
        val store = store(network, logs)
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        assertTrue(store.ownsBadgeFor(owner))

        store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(listOf("channel:general"), store.state.value.items.map(InboxItem::key), "the shown rows are kept")
        assertFalse(store.ownsBadgeFor(owner), "a failed read gives the badge back to the summary")
        assertFalse(store.state.value.stale, "a timeout is not a stale answer (no new notice)")
        assertTrue(logs.any { it.contains("phase=transient_recovery_armed reason=http_0") }, "logs=$logs")

        advanceTimeBy(RecoveryDelayMillis - 1)
        runCurrent()
        assertEquals(2, network.requestTimes.size, "no read before the backoff")
        advanceTimeBy(1)
        runCurrent()

        val state = store.state.value
        assertEquals(3, network.requestTimes.size, "exactly one recovery read")
        assertTrue(store.ownsBadgeFor(owner), "the fresh answer owns the badge again")
        assertEquals(1, state.totalUnreadCount, "and its counts apply")
        assertNull(state.errorCode)
        advanceTimeBy(10 * RecoveryDelayMillis)
        runCurrent()
        assertEquals(3, network.requestTimes.size, "nothing more is scheduled once fresh")
    }

    @Test
    fun aForbiddenRefreshIsNotReadAgain() = runTest {
        val logs = mutableListOf<String>()
        val forbidden = HomeNetworkResponse(code = 403, bodyText = null, errorBodyText = """{"error":"Forbidden"}""")
        val network = ScriptedInboxNetwork(this, listOf(freshInboxResponse("general" to 3), forbidden, freshInboxResponse("general" to 1)))
        val store = store(network, logs)
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        advanceTimeBy(10 * RaftStaleRecoveryMaxDelayMillis)
        runCurrent()

        assertEquals(2, network.requestTimes.size, "a refusal schedules no read")
        assertFalse(store.ownsBadgeFor(owner))
        assertFalse(logs.any { it.contains("transient_recovery_armed") }, "logs=$logs")
    }

    @Test
    fun eachFurtherFailureWaitsLongerOnTheStaleRecoverySchedule() = runTest {
        val attempts = mutableListOf<Pair<Int, Long?>>()
        val serverError = HomeNetworkResponse(code = 503, bodyText = null, errorBodyText = """{"error":"Service Unavailable"}""")
        val network =
            ScriptedInboxNetwork(
                this,
                listOf(freshInboxResponse("general" to 3), timedOut(), serverError, timedOut(), freshInboxResponse("general" to 1))
            )
        val store =
            store(
                network = network,
                staleRecoveryDelay = { attempt, retryAfterMillis ->
                    attempts += attempt to retryAfterMillis
                    raftStaleRecoveryDelayMillis(attempt, retryAfterMillis, FixedMidRandom)
                },
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        val failedAt = network.requestTimes.last()

        advanceTimeBy(5 * RaftStaleRecoveryMaxDelayMillis)
        runCurrent()

        assertEquals(5, network.requestTimes.size, "three recovery reads: two more failures, then the fresh answer")
        assertEquals(listOf<Pair<Int, Long?>>(0 to null, 1 to null, 2 to null), attempts, "no Retry-After; one attempt per failure")
        val waits = (listOf(failedAt) + network.requestTimes.drop(2)).zipWithNext { a, b -> b - a }
        assertEquals(listOf(5_000L, 5_000L, 10_000L), waits, "the stale-recovery backoff (5 s, 5 s, 10 s, ...)")
        assertTrue(waits.last() > waits.first(), "the wait grows")
        assertTrue(store.ownsBadgeFor(owner))
        assertEquals(1, store.state.value.totalUnreadCount)
    }

    private fun TestScope.store(
        network: ScriptedInboxNetwork,
        diagnostics: MutableList<String>? = null,
        staleRecoveryDelay: (attempt: Int, retryAfterMillis: Long?) -> Long = { _, _ -> RecoveryDelayMillis },
    ): SharedActivityStore {
        val session = InMemoryRaftAuthSessionStore(sampleSession())
        return activityStore(
            scope = backgroundScope,
            inboxRepository = RealInboxRepository(session, network, parseDispatcher = UnconfinedTestDispatcher(testScheduler)),
            authStore = session,
            staleRecoveryDelayMillis = staleRecoveryDelay,
            diagnosticsLogger = { line -> diagnostics?.add(line) },
        )
    }

    /** What `KtorRaftHttpExecutor` answers for a request that timed out. */
    private fun timedOut(): HomeNetworkResponse =
        HomeNetworkResponse(code = 0, bodyText = null, errorBodyText = "network_timeout: Request timeout has expired")

    private companion object {
        const val RecoveryDelayMillis = 15_000L

        val FixedMidRandom =
            object : kotlin.random.Random() {
                override fun nextBits(bitCount: Int): Int = 0
                override fun nextDouble(): Double = 0.5
            }
    }
}
