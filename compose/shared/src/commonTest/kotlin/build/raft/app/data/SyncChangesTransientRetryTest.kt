package build.raft.app.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The one retry pull after a first transient failure (CTO, #proj-mobile:#112). */
class SyncChangesTransientRetryTest {
    private val preferences = SyncTestPreferences()
    private val cursors = RaftSyncCursorStore(preferences)
    private val fallbacks = mutableListOf<String>()

    /** What RaftSharedStoreProvider.requestSyncChangesPull does around a pull. */
    private fun CoroutineScope.request(
        engine: RaftSyncChangesEngine,
        retry: RaftSyncTransientRetry,
        trigger: String,
        transientRetry: Boolean = false,
        startedOnForegroundReturn: Boolean = false,
    ) {
        if (!transientRetry) retry.onTriggerPull(syncTestScope)
        // The provider's long-lived scope (threadSendScope), not the finished pull's.
        val pulls = this
        pulls.launch {
            val result = engine.pull(syncTestScope, trigger)
            if (result is RaftSyncPullResult.Failed && result.needsFullRefetchFallback) fallbacks += trigger
            retry.onPullFinished(syncTestScope, result, wasRetry = transientRetry, startedOnForegroundReturn = startedOnForegroundReturn) {
                pulls.request(engine, retry, "transient_retry", transientRetry = true)
            }
        }
    }

    private fun engine(api: RaftSyncChangesApi) =
        RaftSyncChangesEngine(api = api, cursors = cursors, sink = RecordingSyncChangesSink())

    @Test
    fun `a first transient failure schedules one retry and its second failure forgets the cursor and falls back`() = runTest {
        cursors.write(syncTestScope, "c1.1.1")
        val api = ScriptedSyncChangesApi(RaftSyncChangesFetch.Failed("http_503"), RaftSyncChangesFetch.Failed("timeout"))
        val retry = RaftSyncTransientRetry(scope = backgroundScope, delayMillis = { 45_000L })

        request(engine(api), retry, "reconnect")
        runCurrent()
        assertEquals("c1.1.1", cursors.read(syncTestScope))
        assertTrue(fallbacks.isEmpty())
        assertTrue(retry.isPending(syncTestScope))

        advanceTimeBy(44_999L)
        runCurrent()
        assertEquals(1, api.sinces.size)

        advanceTimeBy(1L)
        runCurrent()
        advanceTimeBy(SYNC_CHANGES_REQUEST_TIMEOUT_MILLIS)
        runCurrent()
        assertEquals(listOf<String?>("c1.1.1", "c1.1.1"), api.sinces)
        assertNull(cursors.read(syncTestScope))
        assertEquals(listOf("transient_retry"), fallbacks)

        // One retry only: nothing else is asked (the scripted API would fail on a third request).
        advanceTimeBy(SYNC_CHANGES_TRANSIENT_RETRY_MAX_MILLIS + 1L)
        runCurrent()
        assertFalse(retry.isPending(syncTestScope))
        assertEquals(2, api.sinces.size)
    }

    @Test
    fun `the retry waits a random 30 to 60 seconds`() {
        val random = Random(11)
        val delays = List(500) { syncTransientRetryDelayMillis(random) }
        assertTrue(delays.all { it in 30_000L..60_000L })
        assertTrue(delays.any { it < 35_000L } && delays.any { it > 55_000L })
    }

    // #proj-mobile:#602 (review of #6655): a client-side failure asks for no fallback, so with no
    // cursor (a first sync after sign-in or server select) the one retry is what pulls again.
    @Test
    fun `a client side failure schedules exactly one retry with or without a cursor`() = runTest {
        for (withCursor in listOf(true, false)) {
            for (code in listOf(SYNC_CHANGES_FAILURE_CANCELLED, SYNC_CHANGES_FAILURE_GATE_BLOCKED, SYNC_CHANGES_FAILURE_AUTH_REFRESH_FAILED)) {
                val label = "$code withCursor=$withCursor"
                if (withCursor) cursors.write(syncTestScope, "c1.1.1") else cursors.clear(syncTestScope)
                val api = ScriptedSyncChangesApi(RaftSyncChangesFetch.Failed(code), RaftSyncChangesFetch.Failed(code))
                val retry = RaftSyncTransientRetry(scope = backgroundScope, delayMillis = { 45_000L })

                request(engine(api), retry, "server_selected")
                runCurrent()
                assertTrue(retry.isPending(syncTestScope), label)
                assertEquals(1, api.sinces.size, label)

                advanceTimeBy(45_000L)
                runCurrent()
                assertEquals(2, api.sinces.size, label)
                val since = if (withCursor) "c1.1.1" else null
                assertEquals(listOf(since, since), api.sinces, label)

                // The retry failed client-side again: nothing more is scheduled.
                assertFalse(retry.isPending(syncTestScope), label)
                advanceTimeBy(SYNC_CHANGES_TRANSIENT_RETRY_MAX_MILLIS + 1L)
                runCurrent()
                assertEquals(2, api.sinces.size, label)
                assertTrue(fallbacks.isEmpty(), label)
            }
        }
    }

    @Test
    fun `a non client side failure with no cursor schedules nothing and falls back`() = runTest {
        cursors.clear(syncTestScope)
        val api = ScriptedSyncChangesApi(RaftSyncChangesFetch.Failed("http_0"))
        val retry = RaftSyncTransientRetry(scope = backgroundScope, delayMillis = { 45_000L })

        request(engine(api), retry, "server_selected")
        runCurrent()

        assertFalse(retry.isPending(syncTestScope))
        assertEquals(listOf("server_selected"), fallbacks)
    }

    // #proj-mobile:#602 / #wg-mobile-feedback:#373: no retry pull in the background.
    @Test
    fun `a failure that lands in the background schedules no retry`() = runTest {
        cursors.write(syncTestScope, "c1.1.1")
        val api = ScriptedSyncChangesApi(RaftSyncChangesFetch.Failed(SYNC_CHANGES_FAILURE_CANCELLED))
        val retry = RaftSyncTransientRetry(scope = backgroundScope, delayMillis = { 45_000L }, isForeground = { false })

        request(engine(api), retry, "foreground")
        runCurrent()
        assertFalse(retry.isPending(syncTestScope))

        advanceTimeBy(SYNC_CHANGES_TRANSIENT_RETRY_MAX_MILLIS + 1L)
        runCurrent()
        assertEquals(1, api.sinces.size)
        assertEquals("c1.1.1", cursors.read(syncTestScope))
    }

    @Test
    fun `a retry whose time comes in the background is dropped`() = runTest {
        cursors.write(syncTestScope, "c1.1.1")
        var foreground = true
        val api = ScriptedSyncChangesApi(RaftSyncChangesFetch.Failed("http_503"))
        val retry = RaftSyncTransientRetry(scope = backgroundScope, delayMillis = { 45_000L }, isForeground = { foreground })

        request(engine(api), retry, "reconnect")
        runCurrent()
        assertTrue(retry.isPending(syncTestScope))

        foreground = false
        advanceTimeBy(45_000L)
        runCurrent()
        assertFalse(retry.isPending(syncTestScope))
        // The scripted API would fail on a second request: none was made.
        assertEquals(1, api.sinces.size)
    }

    // #proj-mobile:#602: the scoped exception to #112 for a no-answer pull of this device's own return.
    private fun kotlinx.coroutines.test.TestScope.firstRetryAtMillis(
        failure: String,
        startedOnForegroundReturn: Boolean,
    ): Long {
        cursors.write(syncTestScope, "c1.1.1")
        val api = ScriptedSyncChangesApi(RaftSyncChangesFetch.Failed(failure), RaftSyncChangesFetch.Failed(failure))
        // The production delays: random in their windows.
        val retry = RaftSyncTransientRetry(scope = backgroundScope)
        request(engine(api), retry, "foreground", startedOnForegroundReturn = startedOnForegroundReturn)
        runCurrent()
        assertEquals(1, api.sinces.size)
        var elapsed = 0L
        while (api.sinces.size == 1 && elapsed <= SYNC_CHANGES_TRANSIENT_RETRY_MAX_MILLIS) {
            advanceTimeBy(100L)
            runCurrent()
            elapsed += 100L
        }
        assertEquals(2, api.sinces.size, "the retry pulled")
        return elapsed
    }

    @Test
    fun `a foreground return pull that timed out retries in 2 to 5 seconds`() = runTest {
        val at = firstRetryAtMillis("timeout", startedOnForegroundReturn = true)
        assertTrue(at in SYNC_CHANGES_FOREGROUND_RETURN_RETRY_MIN_MILLIS..SYNC_CHANGES_FOREGROUND_RETURN_RETRY_MAX_MILLIS + 100L, "$at")
    }

    @Test
    fun `a foreground return pull with no status retries in 2 to 5 seconds`() = runTest {
        val at = firstRetryAtMillis("http_0", startedOnForegroundReturn = true)
        assertTrue(at in SYNC_CHANGES_FOREGROUND_RETURN_RETRY_MIN_MILLIS..SYNC_CHANGES_FOREGROUND_RETURN_RETRY_MAX_MILLIS + 100L, "$at")
    }

    @Test
    fun `a reconnect pull outside a foreground return that timed out keeps 30 to 60 seconds`() = runTest {
        val at = firstRetryAtMillis("timeout", startedOnForegroundReturn = false)
        assertTrue(at in SYNC_CHANGES_TRANSIENT_RETRY_MIN_MILLIS..SYNC_CHANGES_TRANSIENT_RETRY_MAX_MILLIS + 100L, "$at")
    }

    @Test
    fun `a 5xx after a foreground return keeps 30 to 60 seconds`() = runTest {
        val at = firstRetryAtMillis("http_503", startedOnForegroundReturn = true)
        assertTrue(at in SYNC_CHANGES_TRANSIENT_RETRY_MIN_MILLIS..SYNC_CHANGES_TRANSIENT_RETRY_MAX_MILLIS + 100L, "$at")
    }

    @Test
    fun `the foreground return retry waits a random 2 to 5 seconds`() {
        val random = Random(7)
        val delays = List(500) { syncForegroundReturnRetryDelayMillis(random) }
        assertTrue(delays.all { it in 2_000L..5_000L })
        assertTrue(delays.any { it < 2_500L } && delays.any { it > 4_500L })
    }

    @Test
    fun `a foreground return pull that timed out schedules no short retry once the app is in the background`() = runTest {
        cursors.write(syncTestScope, "c1.1.1")
        val api = ScriptedSyncChangesApi(RaftSyncChangesFetch.Failed("timeout"))
        val retry = RaftSyncTransientRetry(scope = backgroundScope, isForeground = { false })

        request(engine(api), retry, "foreground", startedOnForegroundReturn = true)
        runCurrent()
        assertFalse(retry.isPending(syncTestScope))

        advanceTimeBy(SYNC_CHANGES_TRANSIENT_RETRY_MAX_MILLIS + 1L)
        runCurrent()
        assertEquals(1, api.sinces.size)
    }
}
