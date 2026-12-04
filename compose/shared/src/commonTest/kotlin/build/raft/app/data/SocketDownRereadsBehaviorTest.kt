package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.data.realtime.RaftSocketDowntimeTracker
import build.raft.app.data.realtime.SOCKET_DOWN_REREAD_AFTER_MILLIS
import build.raft.app.data.realtime.shouldRereadWithSocketDown
import build.raft.app.model.ServerId
import build.raft.app.settings.AppShellVisibleRefreshGate
import build.raft.app.settings.AppShellVisibleRefreshSignal
import build.raft.app.thread.ThreadVisibleResumeGate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TestTimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/**
 * Mirrors web `packages/web/tests/socketDownRereads.behavior.test.tsx` (`botiverse/slock#18100`,
 * `#wg-mobile-sync:#439`):
 *
 * While a server's realtime socket is not connected AND down `< 3 min` (`180_000 ms`), foreground
 * resume / focus / network-online triggers skip redundant HTTP rereads (unread counts / activity
 * unread summary, versioned badge reconcile, sync pull / agents / machines, sidebar / Home shell,
 * visible conversation catch-up) so the reconnect's `rooms:joined` owns them. Past the 3-minute
 * safety valve (`>= 180_000 ms`), or when connected (`null`), rereads run as before. Explicit user
 * pull-to-refresh and open-channel mark-read remain unaffected.
 */
@OptIn(RaftCoreInternalApi::class, ExperimentalCoroutinesApi::class)
class SocketDownRereadsBehaviorTest {
    private class FakeAuthStore(private var session: StoredAuthSession?) : RaftAuthSessionStore {
        override suspend fun readSession(): StoredAuthSession? = session

        override suspend fun saveSession(session: StoredAuthSession) {
            this.session = session
        }

        override suspend fun updateTokens(accessToken: String, refreshToken: String) = Unit

        override suspend fun updateSelectedServer(serverId: String?, serverSlug: String?) {
            session = session?.copy(selectedServerId = serverId, selectedServerSlug = serverSlug)
        }

        override suspend fun clearSession(reason: String, source: String) {
            session = null
        }
    }

    private fun testSession(serverId: String = "server-1"): StoredAuthSession =
        StoredAuthSession(
            user = StoredAuthUser(id = "user-1", email = "user@example.com"),
            accessToken = "token-1",
            refreshToken = "refresh-1",
            selectedServerId = serverId,
        )

    @Test
    fun shouldRereadWithSocketDownMatchesThreeMinuteSafetyValveContract() {
        assertEquals(180_000L, SOCKET_DOWN_REREAD_AFTER_MILLIS)
        assertTrue(shouldRereadWithSocketDown(null), "connected or never connecting always reads")
        assertFalse(shouldRereadWithSocketDown(0L), "just disconnected skips")
        assertFalse(shouldRereadWithSocketDown(20_000L), "short outage skips")
        assertFalse(shouldRereadWithSocketDown(SOCKET_DOWN_REREAD_AFTER_MILLIS - 1L), "1 ms under valve skips")
        assertTrue(shouldRereadWithSocketDown(SOCKET_DOWN_REREAD_AFTER_MILLIS), "at 3 min safety valve reads")
        assertTrue(shouldRereadWithSocketDown(SOCKET_DOWN_REREAD_AFTER_MILLIS + 60_000L), "past safety valve reads")
    }

    @Test
    fun freshnessGateSkipsForegroundAndNetworkRestoredWhileDownUnderThreeMinutesButStillAllowsReconnectAndSilentPull() {
        var now = 1_000L
        var downForMs: Long? = 20_000L
        val gate =
            RaftFreshnessGate(
                nowMillis = { now },
                liveConnectionToken = { null },
                socketDownForMillis = { downForMs },
            )

        // Socket down < 3 min: Foreground and NetworkRestored skip HTTP rereads.
        assertNull(
            gate.onEvent(RaftFreshnessEvent(RaftFreshnessTrigger.Foreground), serverId = "server-1", visible = true),
            "Foreground skips while socket is down < 3 min",
        )
        assertNull(
            gate.onEvent(RaftFreshnessEvent(RaftFreshnessTrigger.NetworkRestored), serverId = "server-1", visible = true),
            "NetworkRestored skips while socket is down < 3 min",
        )

        // Explicit user pull-to-refresh is never blocked by the socket-down valve.
        assertTrue(gate.tryStartSilentPull(serverId = "server-1"), "explicit pull still runs")

        // Past the 3-minute safety valve: Foreground & NetworkRestored run again.
        now += RAFT_FRESHNESS_COALESCE_MILLIS + 1L
        downForMs = SOCKET_DOWN_REREAD_AFTER_MILLIS
        assertEquals(
            RaftFreshnessTrigger.Foreground,
            gate.onEvent(RaftFreshnessEvent(RaftFreshnessTrigger.Foreground), serverId = "server-1", visible = true),
            "at 3 min safety valve Foreground runs normally",
        )

        // Reconnect (rooms:joined) always fires regardless of socket downtime.
        downForMs = 1_000L
        assertEquals(
            RaftFreshnessTrigger.Reconnect,
            gate.onEvent(
                RaftFreshnessEvent(RaftFreshnessTrigger.Reconnect, serverId = "server-1", transportEpoch = 2L),
                serverId = "server-1",
                visible = true,
            ),
            "Reconnect (rooms:joined) always refreshes",
        )

        // Connected (null downtime): Foreground and NetworkRestored run normally.
        now += RAFT_FRESHNESS_COALESCE_MILLIS + 1L
        downForMs = null
        assertEquals(
            RaftFreshnessTrigger.NetworkRestored,
            gate.onEvent(RaftFreshnessEvent(RaftFreshnessTrigger.NetworkRestored), serverId = "server-1", visible = true),
            "connected socket reads normally",
        )
    }

    @Test
    fun foregroundReconcilerSkipsSyncAgentsMachinesWhileSocketDownUnderValveAndRunsPastValveOrConnected() = runTest {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val authStore = FakeAuthStore(testSession("server-1"))
            val timeSource = TestTimeSource()
            var now = 1_000_000L
            val downtime = RaftSocketDowntimeTracker(nowMillis = { now })
            val refreshed = mutableListOf<String>()
            val logs = mutableListOf<String>()
            val reconciler =
                SharedForegroundReconciler(
                    authStore = authStore,
                    refreshMembers = { serverId -> refreshed += serverId.value },
                    scope = scope,
                    coalesceWindowMs = 10_000L,
                    timeSource = timeSource,
                    diagnosticsLogger = { logs += it },
                    socketDownForMillis = { serverId -> downtime.downForMillis(serverId) },
                )

            // Socket down for 20s (< 3 min): skips sync pull / agents / machines without consuming coalesce window.
            downtime.noteNotConnected("server-1", now = now)
            now += 20_000L
            reconciler.onForeground("app_shell_resume")
            assertEquals(emptyList(), refreshed)
            assertTrue(logs.any { it.contains("cause=socket_down") })

            // Past 3 minutes: safety valve opens immediately without being blocked by the earlier skipped attempt.
            now += SOCKET_DOWN_REREAD_AFTER_MILLIS - 20_000L
            reconciler.onForeground("app_shell_resume")
            assertEquals(listOf("server-1"), refreshed)

            // Reconnect resets downtime: connected foreground return runs normally after coalesce window.
            downtime.noteConnected("server-1")
            timeSource += 11_000.milliseconds
            reconciler.onForeground("app_shell_resume")
            assertEquals(listOf("server-1", "server-1"), refreshed)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun appShellVisibleRefreshGateSkipsHomeAndSidebarLifecycleRereadsWhileDownUnderValve() {
        var now = 1_000_000L
        var downForMs: Long? = 15_000L
        val gate =
            AppShellVisibleRefreshGate(
                nowEpochMillis = { now },
                liveConnectionToken = { null },
                socketDownForMillis = { downForMs },
            )

        // Socket down < 3 min: lifecycle resume skips Home / sidebar / unread refresh.
        assertFalse(
            gate.shouldRefresh(
                signal = AppShellVisibleRefreshSignal.Lifecycle,
                appearanceGeneration = 1,
                target = "home:",
                foregroundEpoch = 1L,
                serverId = "server-1",
            ),
        )
        assertEquals("socket_down", gate.lastDecisionCause)

        // Past 3-minute safety valve: lifecycle resume refreshes normally.
        downForMs = SOCKET_DOWN_REREAD_AFTER_MILLIS
        assertTrue(
            gate.shouldRefresh(
                signal = AppShellVisibleRefreshSignal.Lifecycle,
                appearanceGeneration = 1,
                target = "home:",
                foregroundEpoch = 2L,
                serverId = "server-1",
            ),
        )

        // Connected: lifecycle resume refreshes normally on a new foreground epoch.
        downForMs = null
        now += 70_000L
        assertTrue(
            gate.shouldRefresh(
                signal = AppShellVisibleRefreshSignal.Lifecycle,
                appearanceGeneration = 2,
                target = "home:",
                foregroundEpoch = 3L,
                serverId = "server-1",
            ),
        )
    }

    @Test
    fun threadVisibleResumeGateSkipsConversationRereadsWhileDownUnderValveAndRunsPastValve() {
        var now = 1_000_000L
        var downForMs: Long? = 30_000L
        val gate =
            ThreadVisibleResumeGate(
                nowMillis = { now },
                liveConnectionToken = { null },
                socketDownForMillis = { downForMs },
            )

        // Socket down < 3 min: conversation reread is skipped (mark-read runs independently in ThreadRouteReadEffects).
        assertNull(gate.onLifecycleVisibleResume(routeActive = true, serverId = "server-1"))

        // Past 3-minute safety valve: conversation reread runs.
        downForMs = SOCKET_DOWN_REREAD_AFTER_MILLIS
        val valvePlan = gate.onLifecycleVisibleResume(routeActive = true, serverId = "server-1")
        assertNotNull(valvePlan)
        assertTrue(valvePlan.refreshVisibleConversation)

        // Connected: conversation reread runs normally.
        downForMs = null
        now += 70_000L
        val connectedPlan = gate.onLifecycleVisibleResume(routeActive = true, serverId = "server-1")
        assertNotNull(connectedPlan)
        assertTrue(connectedPlan.refreshVisibleConversation)
    }

    @Test
    fun processActivityUnreadStoreSkipsForegroundWhileSocketDownAndCatchesUpOnReconnectOrPastValve() = runTest {
        val foreground = MutableStateFlow(true)
        var now = 1_000_000L
        var downForMs: Long? = 10_000L
        var fetchCount = 0
        val owner = ProcessActivityUnreadOwner("env-1", "user-1", "server-1")
        val store =
            ProcessActivityUnreadStore(
                fetchSummary = { _, _ ->
                    fetchCount += 1
                    DataResult.Content(ActivityUnreadSummarySnapshot(totalUnreadCount = fetchCount, totalCount = fetchCount))
                },
                ownerResolver = { if (it == "server-1") owner else null },
                scope = backgroundScope,
                throttleMillis = 0L,
                nowMillis = { now },
                appForeground = foreground,
                socketDownForMillis = { downForMs },
            )
        val lifecycleJob = store.followAppLifecycle()
        runCurrent()

        // Socket down < 3 min: shell onForeground and lifecycle foreground return both skip HTTP reads.
        store.onForeground(ServerId("server-1"), epoch = 1L, reason = "app_shell_resume")
        runCurrent()
        assertEquals(0, fetchCount, "onForeground skips while socket is down < 3 min")

        foreground.value = false
        runCurrent()
        foreground.value = true
        runCurrent()
        assertEquals(0, fetchCount, "followAppLifecycle foreground return skips while socket is down < 3 min")

        // When socket reconnects (rooms:joined), the deferred foreground check catches up once.
        downForMs = null
        store.onRealtimeReconnected(ServerId("server-1"))
        runCurrent()
        assertEquals(1, fetchCount, "onRealtimeReconnected catches up skipped foreground read")

        // Socket drops again, then stays down past 3 minutes: safety valve lets foreground read run.
        downForMs = SOCKET_DOWN_REREAD_AFTER_MILLIS
        store.onForeground(ServerId("server-1"), epoch = 2L, reason = "app_shell_resume")
        runCurrent()
        assertEquals(2, fetchCount, "past 3 min safety valve foreground read runs normally")

        lifecycleJob.cancel()
    }

    @Test
    fun versionedBadgeSyncSkipsForegroundReconcileWhileDownWithinValveAndRunsPastValveOrOnReconnect() = runTest {
        val foreground = MutableStateFlow(true)
        var now = 1_000_000L
        val downtime = RaftSocketDowntimeTracker(nowMillis = { now })
        var apiCalls = 0
        val prefs =
            object : SharedPreferenceStore {
                private val values = mutableMapOf<String, String>()
                override fun getString(key: String): String? = values[key]
                override fun putString(key: String, value: String?) {
                    if (value == null) values.remove(key) else values[key] = value
                }
            }
        val target = EngineRaftVersionedBadgeTarget(VersionedBadgeEngine(preferenceStore = prefs, nowEpochMillis = { now }))
        val controller =
            RaftVersionedBadgeSyncController(
                api =
                    object : RaftVersionedBadgeApi {
                        override suspend fun fetchVersionedBadgeSnapshot(priority: DataRequestPriority): VersionedBadgeFetchResult {
                            apiCalls += 1
                            return VersionedBadgeFetchResult.Snapshot(
                                RaftVersionedBadgeSnapshot(
                                    computedAt = now + apiCalls,
                                    total = 0,
                                    byServer = emptyList(),
                                ),
                            )
                        }
                    },
                target = target,
                scope = backgroundScope,
                foreground = foreground,
                nowEpochMillis = { now },
                shouldSkipForegroundReconcile = { downtime.anySocketDownWithinValve() },
            )
        val job = controller.followAppLifecycle()
        controller.onSessionChanged(userId = "user-1", environmentKey = "env-1")
        runCurrent()
        assertEquals(1, apiCalls, "initial cold-start sign-in reconcile runs")

        // Socket down < 3 min: background -> foreground return skips /api/me/badge reread.
        downtime.noteNotConnected("server-1", now = now)
        now += 30_000L
        foreground.value = false
        runCurrent()
        foreground.value = true
        runCurrent()
        assertEquals(1, apiCalls, "foreground badge reconcile skips while socket is down < 3 min")

        // Socket reconnects: rooms:joined triggers onReconnected().
        downtime.noteConnected("server-1")
        controller.onReconnected()
        runCurrent()
        assertEquals(2, apiCalls, "reconnect reconciles badge")

        // Socket drops and stays down >= 3 min: safety valve lets foreground reconcile run.
        downtime.noteNotConnected("server-1", now = now)
        now += SOCKET_DOWN_REREAD_AFTER_MILLIS
        foreground.value = false
        runCurrent()
        foreground.value = true
        runCurrent()
        assertEquals(3, apiCalls, "past 3 min safety valve foreground badge reconcile runs")

        job.cancel()
    }

    @Test
    fun computersLiveRefreshCoordinatorSkipsForegroundAndOnlineWhileDownUnderValveAndRefreshesOnReconnect() = runTest {
        var now = 1_000_000L
        val downtime = RaftSocketDowntimeTracker(nowMillis = { now })
        val prevDowntime = ::defaultNowMillis
        // Use ProcessRaftSocketDowntime with controlled clock for ComputersLiveRefreshCoordinator's internal RaftFreshnessGate.
        build.raft.app.data.realtime.ProcessRaftSocketDowntime.resetForTests(nowMillis = { now })
        try {
            var machineReads = 0
            val coordinator =
                ComputersLiveRefreshCoordinator(
                    scope = CoroutineScope(backgroundScope.coroutineContext + StandardTestDispatcher(testScheduler)),
                    loadedOrObservedServerIds = { setOf("server-1") },
                    hasLoadedOrObservedServer = { it == "server-1" },
                    hasActiveObservers = { it == "server-1" },
                    refreshMachines = { _, _, _, _ ->
                        machineReads += 1
                        true
                    },
                    syncChangesPullAllowed = { false },
                    nowMillis = { now },
                    reconnectJitterMillis = { 0L },
                )

            // Socket down < 3 min: Foreground and NetworkRestored skip /machines rereads.
            build.raft.app.data.realtime.ProcessRaftSocketDowntime.noteNotConnected("server-1", nowMillis = now)
            now += 15_000L
            coordinator.onFreshnessEvent(RaftFreshnessEvent(RaftFreshnessTrigger.Foreground))
            coordinator.onFreshnessEvent(RaftFreshnessEvent(RaftFreshnessTrigger.NetworkRestored))
            runCurrent()
            assertEquals(0, machineReads, "machines reread skips while socket is down < 3 min")

            // Past 3-minute safety valve: Foreground refreshes /machines.
            now += SOCKET_DOWN_REREAD_AFTER_MILLIS - 15_000L
            coordinator.onFreshnessEvent(RaftFreshnessEvent(RaftFreshnessTrigger.Foreground))
            runCurrent()
            assertEquals(1, machineReads, "past 3 min safety valve machines reread runs")

            // Reconnect refreshes /machines cleanly.
            build.raft.app.data.realtime.ProcessRaftSocketDowntime.noteConnected("server-1")
            coordinator.onFreshnessEvent(
                RaftFreshnessEvent(RaftFreshnessTrigger.Reconnect, serverId = "server-1", transportEpoch = 2L),
            )
            runCurrent()
            assertEquals(2, machineReads, "rooms:joined reconnect refreshes machines")

            coordinator.cancelAll()
        } finally {
            build.raft.app.data.realtime.ProcessRaftSocketDowntime.resetForTests(nowMillis = prevDowntime)
        }
    }
}
