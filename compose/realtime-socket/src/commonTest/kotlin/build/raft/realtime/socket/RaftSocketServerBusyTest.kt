package build.raft.realtime.socket

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/**
 * Reconnect admission gate (`botiverse/slock#18100`, `#wg-mobile-sync:#439`) in `:realtime-socket`:
 * HTTP `503` with `Slock-Reason: server_busy` (and `server_draining`) is a non-auth transient
 * refusal that respects `Retry-After` + jitter + growing backoff, never invokes `onConnectError`,
 * never sets `forceRefresh`, and resumes cleanly once admitted.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RaftSocketServerBusyTest {
    @Test
    fun parseSocketRetryAfterMillisHandlesDeltaSecondsDecimalHttpDateAndInvalidValues() {
        assertEquals(5_000L, parseSocketRetryAfterMillis("5"))
        assertEquals(2_500L, parseSocketRetryAfterMillis(" 2.5 "))
        assertEquals(0L, parseSocketRetryAfterMillis("0"))
        assertNull(parseSocketRetryAfterMillis("-3"))
        assertNull(parseSocketRetryAfterMillis(""))
        assertNull(parseSocketRetryAfterMillis("not-a-date"))

        // IMF-fixdate: Thu, 01 Jan 1970 00:01:00 GMT == 60_000 ms
        assertEquals(
            15_000L,
            parseSocketRetryAfterMillis("Thu, 01 Jan 1970 00:01:00 GMT", nowEpochMillis = { 45_000L }),
        )
        assertEquals(
            0L,
            parseSocketRetryAfterMillis("Thu, 01 Jan 1970 00:01:00 GMT", nowEpochMillis = { 90_000L }),
        )
    }

    @Test
    fun reconnectPolicyRespectsRetryAfterFloorWithJitterAndGrowingBackoff() {
        val deterministic = RaftReconnectPolicy(initialDelayMillis = 1_000L, maxDelayMillis = 30_000L, jitter = 0.0)
        // With Retry-After: 5s, early attempts respect 5s floor and then exponential backoff grows past it.
        assertEquals(
            listOf(5_000L, 5_000L, 5_000L, 8_000L, 16_000L, 30_000L, 30_000L),
            (0..6).map { failures -> deterministic.delayMillis(failures, Random(1), retryAfterMillis = 5_000L) },
        )

        val jittered = RaftReconnectPolicy(initialDelayMillis = 1_000L, maxDelayMillis = 30_000L, jitter = 0.5)
        val rng = Random(42)
        val samples = (0 until 200).map { jittered.delayMillis(failures = 0, random = rng, retryAfterMillis = 5_000L) }
        assertTrue(samples.all { it in 5_000L..7_500L }, "Retry-After floor + positive jitter: min=${samples.min()} max=${samples.max()}")
        assertTrue(samples.toSet().size > 50, "Retry-After jitter must spread retries across clients")

        // Oversized Retry-After is capped at maxDelayMillis.
        assertEquals(30_000L, jittered.delayMillis(failures = 0, random = rng, retryAfterMillis = 300_000L))
    }

    @Test
    fun serverBusy503RespectsRetryAfterWithGrowingBackoffNeverRefreshesAuthAndReconnectsWhenAdmitted() = runTest {
        val refusals =
            mutableListOf<Throwable>(
                RaftWebSocketUpgradeRejectedException(
                    statusCode = 503,
                    slockReason = RaftWebSocketUpgradeRejectedException.SLOCK_REASON_SERVER_BUSY,
                    retryAfterMillis = 5_000L,
                ),
                RaftWebSocketUpgradeRejectedException(
                    statusCode = 503,
                    slockReason = RaftWebSocketUpgradeRejectedException.SLOCK_REASON_SERVER_BUSY,
                    retryAfterMillis = 5_000L,
                ),
                RaftWebSocketUpgradeRejectedException(
                    statusCode = 503,
                    slockReason = RaftWebSocketUpgradeRejectedException.SLOCK_REASON_SERVER_BUSY,
                    retryAfterMillis = 5_000L,
                ),
                RaftWebSocketUpgradeRejectedException(
                    statusCode = 503,
                    slockReason = RaftWebSocketUpgradeRejectedException.SLOCK_REASON_SERVER_BUSY,
                    retryAfterMillis = 5_000L,
                ),
            )
        val sessions = mutableListOf<FakeServerSession>()
        val listener = RecordingSocketListener()
        val authRequests = mutableListOf<RaftSocketAuthRequest>()
        val logs = mutableListOf<String>()
        val client =
            RaftSocketIoClient(
                config =
                    RaftSocketIoConfig(
                        baseUrl = "https://api.raft.build",
                        reconnect = RaftReconnectPolicy(initialDelayMillis = 1_000L, maxDelayMillis = 30_000L, jitter = 0.0),
                    ),
                connector =
                    RaftWebSocketConnector { url, _ ->
                        refusals.removeFirstOrNull()?.let { throw it }
                        FakeServerSession(url).also { sessions += it }
                    },
                parentScope = backgroundScope,
                dispatcher = StandardTestDispatcher(testScheduler),
                logger = { logs += it },
                random = Random(7),
            )
        val root =
            client.socket(
                "/",
                RaftSocketNamespaceOptions(
                    authProvider = { request ->
                        authRequests += request
                        raftHandshakeAuth("token-1", "server-1", "mobile", listOf("agent_activity_subscriptions_v1"))
                    },
                    listener = listener,
                ),
            )

        root.connect()
        runCurrent()
        // 4 refused attempts: Retry-After 5s floor for attempts 1-3, then exponential 8s on attempt 4.
        val expectedDelays = listOf(5_000L, 5_000L, 5_000L, 8_000L)
        expectedDelays.forEachIndexed { index, expectedDelay ->
            assertEquals(index + 1, listener.scheduledDelays.size, "calls=${listener.calls}")
            assertEquals(expectedDelay, listener.scheduledDelays.last(), "attempt=${index + 1}")
            assertEquals("scheduled:server_busy", listener.calls.last())
            advanceTimeBy(expectedDelay - 1)
            runCurrent()
            assertEquals(0, sessions.size, "must not retry before Retry-After/backoff expires")
            advanceTimeBy(1)
            runCurrent()
        }

        // Admitted on attempt 5.
        assertEquals(1, sessions.size)
        assertTrue(listener.errors.isEmpty(), "503 server_busy must never fire onConnectError")
        val session = sessions.single()
        session.open()
        runCurrent()
        assertEquals(1, authRequests.size)
        assertFalse(authRequests.single().forceRefresh, "503 server_busy must never trigger forceRefresh")
        assertNull(authRequests.single().lastError, "503 server_busy must not populate handshake lastError")
        session.acceptConnect(sid = "sio-admitted")
        runCurrent()
        assertIs<RaftSocketState.Connected>(root.state.value)
        assertTrue(logs.any { it.contains("reason=server_busy") && it.contains("retryAfterMs=5000") })

        // After connecting, failure counter resets cleanly.
        session.fail()
        runCurrent()
        assertEquals(1_000L, listener.scheduledDelays.last(), "backoff resets after connect")
        client.close()
        runCurrent()
    }

    @Test
    fun serverDraining503MatchesServerBusyAsTransientNonAuthRefusal() = runTest {
        val refusals =
            mutableListOf<Throwable>(
                // Wrapped in another exception (as OkHttp's IOException wrapper does).
                RuntimeException(
                    "wrapped",
                    RaftWebSocketUpgradeRejectedException(
                        statusCode = 503,
                        slockReason = RaftWebSocketUpgradeRejectedException.SLOCK_REASON_SERVER_DRAINING,
                        retryAfterMillis = null,
                    ),
                ),
                RaftWebSocketUpgradeRejectedException(
                    statusCode = 503,
                    slockReason = RaftWebSocketUpgradeRejectedException.SLOCK_REASON_SERVER_DRAINING,
                    retryAfterMillis = 3_000L,
                ),
            )
        val sessions = mutableListOf<FakeServerSession>()
        val listener = RecordingSocketListener()
        val authRequests = mutableListOf<RaftSocketAuthRequest>()
        val client =
            RaftSocketIoClient(
                config =
                    RaftSocketIoConfig(
                        baseUrl = "https://api.raft.build",
                        reconnect = RaftReconnectPolicy(initialDelayMillis = 1_000L, maxDelayMillis = 30_000L, jitter = 0.0),
                    ),
                connector =
                    RaftWebSocketConnector { url, _ ->
                        refusals.removeFirstOrNull()?.let { throw it }
                        FakeServerSession(url).also { sessions += it }
                    },
                parentScope = backgroundScope,
                dispatcher = StandardTestDispatcher(testScheduler),
                random = Random(7),
            )
        val root =
            client.socket(
                "/",
                RaftSocketNamespaceOptions(
                    authProvider = { request ->
                        authRequests += request
                        raftHandshakeAuth("token-1", "server-1", "mobile", listOf("agent_activity_subscriptions_v1"))
                    },
                    listener = listener,
                ),
            )

        root.connect()
        runCurrent()
        assertEquals(listOf(1_000L), listener.scheduledDelays)
        assertEquals("scheduled:server_draining", listener.calls.last())

        advanceTimeBy(1_001L)
        runCurrent()
        assertEquals(listOf(1_000L, 3_000L), listener.scheduledDelays)
        assertEquals("scheduled:server_draining", listener.calls.last())

        advanceTimeBy(3_001L)
        runCurrent()
        val session = sessions.single()
        session.open()
        runCurrent()
        session.acceptConnect(sid = "sio-after-drain")
        runCurrent()

        assertIs<RaftSocketState.Connected>(root.state.value)
        assertTrue(listener.errors.isEmpty(), "503 server_draining must never fire onConnectError")
        assertFalse(authRequests.single().forceRefresh)
        client.close()
        runCurrent()
    }
}
