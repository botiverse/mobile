package build.raft.app.data.realtime

import build.raft.realtime.socket.RaftSocketDisconnectReason
import build.raft.realtime.socket.RaftWebSocketConnector
import build.raft.realtime.socket.RaftWebSocketUpgradeRejectedException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/**
 * Mirrors web `packages/web/tests/socketBusyRefusalSession.test.ts` (`botiverse/slock#18100`,
 * `#wg-mobile-sync:#439`):
 *
 * While a busy or draining server task refuses the Socket.IO WebSocket upgrade (`503 Slock-Reason:
 * server_busy` + `Retry-After` or `server_draining`), the mobile socket keeps the signed-in
 * session intact (zero token refreshes, zero sign-outs, zero `onConnectError` calls), respects
 * `Retry-After` + jitter with growing backoff, tracks socket downtime from the first not-connected
 * transition without resetting on retries, and clears downtime cleanly once connected.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SocketBusyRefusalSessionTest {
    private class SessionRecorder : RaftKmpRealtimeSocketListener {
        val scheduled = mutableListOf<Triple<Int, Long, String>>()
        var connectErrorCalls = 0
        var refreshRequests = 0
        var logoutCalls = 0
        var connectedCalls = 0

        override fun onConnected(socketId: String, reconnect: Boolean) {
            connectedCalls += 1
        }

        override fun onDisconnected(reason: String) = Unit

        override fun onEvent(eventName: String, rawPayload: String, ackId: Long) = Unit

        override fun onConnectError(kind: String, message: String, terminal: Boolean, requiresTokenRefresh: Boolean) {
            connectErrorCalls += 1
            if (requiresTokenRefresh) refreshRequests += 1
            if (terminal) logoutCalls += 1
        }

        override fun onReconnectScheduled(attempt: Int, delayMillis: Long, reason: String) {
            scheduled += Triple(attempt, delayMillis, reason)
        }

        override fun onLog(message: String) = Unit
    }

    @Test
    fun refusedServerBusyHandshakeKeepsSessionRespectsRetryAfterAndTracksDowntime() = runTest {
        var now = 1_000_000L
        val downtime = RaftSocketDowntimeTracker(nowMillis = { now })
        val recorder = SessionRecorder()
        val sessions = mutableListOf<RaftScriptedWebSocketSession>()
        val failures =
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
                    slockReason = RaftWebSocketUpgradeRejectedException.SLOCK_REASON_SERVER_DRAINING,
                    retryAfterMillis = 4_000L,
                ),
            )
        val socket =
            RaftKmpRealtimeSocket(
                socketUrl = "https://api.raft.build",
                serverId = "server-busy-1",
                token = "fresh-access-token",
                clientKind = "mobile",
                capabilities = listOf("agent_activity_subscriptions_v1"),
                allowedEvents = listOf("rooms:joined"),
                listener = recorder,
                connector =
                    RaftWebSocketConnector { _, _ ->
                        failures.removeFirstOrNull()?.let { throw it }
                        RaftScriptedWebSocketSession().also { sessions += it }
                    },
                parentScope = backgroundScope,
                dispatcher = StandardTestDispatcher(testScheduler),
                refreshWaitMillis = 10_000L,
                health = RaftRealtimeSessionHealthCollector(nowMillis = { now }, nowEpochMillis = { now }, emit = { _, _ -> }),
                downtime = downtime,
            )

        assertNull(downtime.downForMillis("server-busy-1"), "never asked to connect")
        socket.connect()
        runCurrent()

        // First refusal: 503 server_busy with Retry-After: 5s.
        assertEquals(1, recorder.scheduled.size)
        assertEquals(RaftSocketDisconnectReason.ServerBusy.token, recorder.scheduled[0].third)
        assertTrue(recorder.scheduled[0].second in 5_000L..7_500L, "delay=${recorder.scheduled[0].second}")
        assertEquals(0L, downtime.downForMillis("server-busy-1"))

        // Advance past first retry wait -> second refusal (Retry-After: 5s); downtime keeps earliest timestamp.
        val firstDelay = recorder.scheduled[0].second
        now += firstDelay
        advanceTimeBy(firstDelay + 1L)
        runCurrent()
        assertEquals(2, recorder.scheduled.size)
        assertEquals(RaftSocketDisconnectReason.ServerBusy.token, recorder.scheduled[1].third)
        assertTrue(recorder.scheduled[1].second in 5_000L..7_500L, "delay=${recorder.scheduled[1].second}")
        assertEquals(firstDelay, downtime.downForMillis("server-busy-1"), "retries must not restart downtime")

        // Advance past second retry wait -> third refusal (503 server_draining, Retry-After: 4s).
        val secondDelay = recorder.scheduled[1].second
        now += secondDelay
        advanceTimeBy(secondDelay + 1L)
        runCurrent()
        assertEquals(3, recorder.scheduled.size)
        assertEquals(RaftSocketDisconnectReason.ServerDraining.token, recorder.scheduled[2].third)
        assertTrue(recorder.scheduled[2].second in 4_000L..6_000L, "delay=${recorder.scheduled[2].second}")
        assertEquals(firstDelay + secondDelay, downtime.downForMillis("server-busy-1"))

        // Hard rule: never refresh JWT, never sign out, never emit connect_error on 503 server_busy / server_draining.
        assertEquals(0, recorder.connectErrorCalls, "503 server_busy/draining must never invoke onConnectError")
        assertEquals(0, recorder.refreshRequests, "503 server_busy/draining must never trigger token refresh")
        assertEquals(0, recorder.logoutCalls, "503 server_busy/draining must never sign the user out")

        // Admitted on attempt 4 -> downtime clears cleanly!
        val thirdDelay = recorder.scheduled[2].second
        now += thirdDelay
        advanceTimeBy(thirdDelay + 1L)
        runCurrent()
        val session = sessions.single()
        session.push("0{\"sid\":\"e\",\"upgrades\":[],\"pingInterval\":60000,\"pingTimeout\":60000,\"maxPayload\":1000000}")
        runCurrent()
        session.push("40{\"sid\":\"s-admitted\"}")
        runCurrent()

        assertEquals(1, recorder.connectedCalls)
        assertNull(downtime.downForMillis("server-busy-1"), "reconnecting must reset downtime tracker cleanly")
        socket.close()
        runCurrent()
    }

    @Test
    fun socketDowntimeCountsFromFirstNotConnectedRetriesDoNotRestartItAndConnectClearsIt() {
        var now = 5_000L
        val tracker = RaftSocketDowntimeTracker(nowMillis = { now })

        assertNull(tracker.downForMillis("server-1"), "never asked to connect")
        assertTrue(tracker.shouldReread("server-1"))
        assertFalse(tracker.anySocketDownWithinValve())

        tracker.noteNotConnected("server-1", now = 1_000L)
        tracker.noteNotConnected("server-1", now = 3_000L)
        assertEquals(4_000L, tracker.downForMillis("server-1", now = 5_000L))
        assertFalse(tracker.shouldReread("server-1", now = 5_000L))
        assertTrue(tracker.anySocketDownWithinValve(now = 5_000L))

        // Just before 3-minute safety valve (180_000 ms).
        assertFalse(tracker.shouldReread("server-1", now = 1_000L + SOCKET_DOWN_REREAD_AFTER_MILLIS - 1L))
        // At and past 3-minute safety valve.
        assertTrue(tracker.shouldReread("server-1", now = 1_000L + SOCKET_DOWN_REREAD_AFTER_MILLIS))
        assertFalse(tracker.anySocketDownWithinValve(now = 1_000L + SOCKET_DOWN_REREAD_AFTER_MILLIS))

        // Reconnect clears it.
        tracker.noteConnected("server-1")
        assertNull(tracker.downForMillis("server-1", now = 9_000L))
        assertTrue(tracker.shouldReread("server-1", now = 9_000L))
        assertFalse(tracker.anySocketDownWithinValve(now = 9_000L))
    }
}
