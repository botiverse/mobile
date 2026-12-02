package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.network.HEADER_AUTHORIZATION
import build.raft.app.network.HEADER_SERVER_ID
import build.raft.app.network.MultipartFile
import build.raft.app.network.RaftHttpExecutor
import build.raft.app.network.RaftHttpExecutorResponse
import build.raft.app.network.RaftRequestPriority
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(RaftCoreInternalApi::class, ExperimentalCoroutinesApi::class)
class RaftVersionedBadgeReconcilerTest {
    private class FakePreferenceStore : SharedPreferenceStore {
        private val values = mutableMapOf<String, String>()

        override fun getString(key: String): String? = values[key]

        override fun putString(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
    }

    private data class RecordedHttpCall(
        val url: String,
        val method: String,
        val headers: Map<String, String>,
    )

    private class CapturingExecutor(
        private val respond: (RecordedHttpCall) -> RaftHttpExecutorResponse,
    ) : RaftHttpExecutor {
        val calls = mutableListOf<RecordedHttpCall>()

        override suspend fun execute(
            priority: RaftRequestPriority,
            url: String,
            method: String,
            headers: Map<String, String>,
            bodyText: String?,
            jsonBody: Boolean,
        ): RaftHttpExecutorResponse {
            val call = RecordedHttpCall(url = url, method = method, headers = headers)
            calls += call
            return respond(call)
        }

        override suspend fun executeMultipart(
            priority: RaftRequestPriority,
            url: String,
            fields: Map<String, String>,
            files: List<MultipartFile>,
            headers: Map<String, String>,
            onUploadProgress: ((build.raft.app.network.RaftWireTransferProgress) -> Unit)?,
        ): RaftHttpExecutorResponse = RaftHttpExecutorResponse(code = 501, bodyText = null, errorBodyText = null)
    }

    private class ScriptedBadgeApi(
        private val handler: suspend (DataRequestPriority) -> VersionedBadgeFetchResult,
    ) : RaftVersionedBadgeApi {
        var callCount = 0

        override suspend fun fetchVersionedBadgeSnapshot(
            priority: DataRequestPriority,
        ): VersionedBadgeFetchResult {
            callCount += 1
            return handler(priority)
        }
    }

    @Test
    fun getMeBadgeUsesAccountScopedRequestWithoutServerIdHeaderAndParsesStatuses() = runTest {
        var nextResponse =
            RaftHttpExecutorResponse(
                code = 200,
                bodyText =
                    """{"computedAt":1700000001000,"total":5,"byServer":[{"serverId":"s1","count":2,"readSeq":4},{"serverId":"s2","count":3,"readSeq":9}]}""",
                errorBodyText = null,
            )
        val executor = CapturingExecutor { nextResponse }
        val client =
            SharedRaftNetworkClient(
                sessionStore =
                    InMemoryRaftAuthSessionStore(
                        StoredAuthSession(
                            user = StoredAuthUser(id = "user-1", email = "user@raft.build"),
                            accessToken = "person-token",
                            refreshToken = "refresh-token",
                            // Explicitly no selected server: GET /api/me/badge is account-scoped.
                            selectedServerId = null,
                            servers = emptyList(),
                        )
                    ),
                baseUrlProvider = { SharedApiEnvironmentStore.Production.apiBaseUrl },
                executor = executor,
                onBaselineHistoryRequestSent = {},
            )
        val api = NetworkRaftVersionedBadgeApi(client, nowEpochMillis = { 1_700_000_000_000L })

        val ok = assertIs<VersionedBadgeFetchResult.Snapshot>(api.fetchVersionedBadgeSnapshot())
        assertEquals(1_700_000_001_000L, ok.snapshot.computedAt)
        assertEquals(5, ok.snapshot.total)
        assertEquals(2, ok.snapshot.byServer.size)
        assertEquals(1, executor.calls.size)
        assertTrue(executor.calls[0].url.endsWith("/me/badge"))
        assertEquals("GET", executor.calls[0].method)
        assertEquals("Bearer person-token", executor.calls[0].headers[HEADER_AUTHORIZATION])
        assertNull(
            executor.calls[0].headers.entries.firstOrNull { it.key.equals(HEADER_SERVER_ID, ignoreCase = true) },
            "GET /api/me/badge must never send X-Server-Id",
        )

        // Malformed 200 body fails closed.
        nextResponse = RaftHttpExecutorResponse(code = 200, bodyText = """{"computedAt":"bad","total":1,"byServer":[]}""", errorBodyText = null)
        val malformed = assertIs<VersionedBadgeFetchResult.Failed>(api.fetchVersionedBadgeSnapshot())
        assertEquals(200, malformed.code)
        assertEquals("malformed_snapshot", malformed.reason)

        // 503 badge_unavailable -> Unavailable.
        nextResponse = RaftHttpExecutorResponse(code = 503, bodyText = null, errorBodyText = """{"code":"badge_unavailable"}""")
        assertIs<VersionedBadgeFetchResult.Unavailable>(api.fetchVersionedBadgeSnapshot())

        // 429 badge_rate_limited with Retry-After -> RateLimited(retryAfterSeconds).
        nextResponse =
            RaftHttpExecutorResponse(
                code = 429,
                bodyText = null,
                errorBodyText = """{"code":"badge_rate_limited"}""",
                responseHeaders = mapOf("Retry-After" to listOf("45")),
            )
        val limited = assertIs<VersionedBadgeFetchResult.RateLimited>(api.fetchVersionedBadgeSnapshot())
        assertEquals(45L, limited.retryAfterSeconds)

        // 429 without Retry-After uses safe fallback floor.
        nextResponse = RaftHttpExecutorResponse(code = 429, bodyText = null, errorBodyText = """{"code":"badge_rate_limited"}""")
        val limitedFallback = assertIs<VersionedBadgeFetchResult.RateLimited>(api.fetchVersionedBadgeSnapshot())
        assertEquals(RAFT_BADGE_RATE_LIMIT_FALLBACK_SECONDS, limitedFallback.retryAfterSeconds)

        // 403 person_session_required -> Forbidden.
        nextResponse = RaftHttpExecutorResponse(code = 403, bodyText = null, errorBodyText = """{"code":"person_session_required"}""")
        assertIs<VersionedBadgeFetchResult.Forbidden>(api.fetchVersionedBadgeSnapshot())

        // 404 / 405 / 501 -> Unsupported (older server legacy fallback).
        for (status in listOf(404, 405, 501)) {
            nextResponse = RaftHttpExecutorResponse(code = status, bodyText = null, errorBodyText = null)
            assertIs<VersionedBadgeFetchResult.Unsupported>(api.fetchVersionedBadgeSnapshot())
        }
    }

    @Test
    fun controllerHandles503And429RetryAfterBackoffAnd403WithoutClobberingBadge() = runTest {
        var now = 1_700_000_000_000L
        val engine = VersionedBadgeEngine(FakePreferenceStore(), nowEpochMillis = { now })
        val target = EngineRaftVersionedBadgeTarget(engine)
        val foreground = MutableStateFlow(true)
        val settlements = mutableListOf<VersionedBadgeReconcileSettlement>()
        var nextResult: VersionedBadgeFetchResult =
            VersionedBadgeFetchResult.Snapshot(
                RaftVersionedBadgeSnapshot(
                    computedAt = 1_700_000_000_500L,
                    total = 7,
                    byServer = listOf(RaftServerBadgeTerm("s1", 7, 3L)),
                )
            )
        val api = ScriptedBadgeApi { nextResult }
        val controller =
            RaftVersionedBadgeSyncController(
                api = api,
                target = target,
                scope = backgroundScope,
                foreground = foreground,
                nowEpochMillis = { now },
                onReconcileSettled = { settlements += it },
            )

        // Initial session start fetches and sets badge = 7.
        controller.onSessionChanged("user-1", "https://api.raft.build/api")
        runCurrent()
        assertEquals(1, api.callCount)
        assertEquals(7, engine.state.value.effectiveTotal)
        assertEquals(RaftBadgeSource.Http, engine.state.value.lastSource)
        assertIs<VersionedBadgeReconcileSettlement.Applied>(settlements.last())

        // 503 badge_unavailable keeps current badge = 7 and reports transient failure.
        nextResult = VersionedBadgeFetchResult.Unavailable
        controller.requestReconcile("foreground")
        runCurrent()
        assertEquals(2, api.callCount)
        assertEquals(7, engine.state.value.effectiveTotal)
        val unavailable = assertIs<VersionedBadgeReconcileSettlement.TransientFailure>(settlements.last())
        assertEquals("unavailable", unavailable.kind)

        // 403 person_session_required keeps current badge = 7.
        nextResult = VersionedBadgeFetchResult.Forbidden
        controller.requestReconcile("foreground")
        runCurrent()
        assertEquals(3, api.callCount)
        assertEquals(7, engine.state.value.effectiveTotal)
        assertEquals("forbidden", assertIs<VersionedBadgeReconcileSettlement.TransientFailure>(settlements.last()).kind)

        // 429 badge_rate_limited with Retry-After: 45s suppresses subsequent calls for 45s.
        nextResult = VersionedBadgeFetchResult.RateLimited(retryAfterSeconds = 45L)
        controller.requestReconcile("foreground")
        runCurrent()
        assertEquals(4, api.callCount)
        assertEquals(7, engine.state.value.effectiveTotal)
        assertEquals(45_000L, controller.remainingRateLimitBackoffMillis())

        // Reconnect and foreground triggers during backoff MUST NOT hit the network.
        now += 20_000L
        controller.onReconnected()
        controller.requestReconcile("foreground")
        runCurrent()
        assertEquals(4, api.callCount, "Retry-After backoff must suppress network calls")
        val suppressed = assertIs<VersionedBadgeReconcileSettlement.TransientFailure>(settlements.last())
        assertEquals("rate_limited_backoff", suppressed.kind)
        assertEquals(25L, suppressed.retryAfterSeconds)

        // Once backoff window expires, reconcile resumes normally.
        now += 25_000L
        nextResult =
            VersionedBadgeFetchResult.Snapshot(
                RaftVersionedBadgeSnapshot(
                    computedAt = 1_700_000_050_000L,
                    total = 2,
                    byServer = listOf(RaftServerBadgeTerm("s1", 2, 5L)),
                )
            )
        controller.requestReconcile("foreground")
        runCurrent()
        assertEquals(5, api.callCount)
        assertEquals(2, engine.state.value.effectiveTotal)
        assertEquals(0L, controller.remainingRateLimitBackoffMillis())
    }

    @Test
    fun controller404FallsBackToLegacyUntilAccountOrEnvironmentChanges() = runTest {
        val now = 1_700_000_000_000L
        val engine = VersionedBadgeEngine(FakePreferenceStore(), nowEpochMillis = { now })
        val foreground = MutableStateFlow(true)
        val settlements = mutableListOf<VersionedBadgeReconcileSettlement>()
        var nextResult: VersionedBadgeFetchResult = VersionedBadgeFetchResult.Unsupported
        val api = ScriptedBadgeApi { nextResult }
        val controller =
            RaftVersionedBadgeSyncController(
                api = api,
                target = EngineRaftVersionedBadgeTarget(engine),
                scope = backgroundScope,
                foreground = foreground,
                nowEpochMillis = { now },
                onReconcileSettled = { settlements += it },
            )

        controller.onSessionChanged("user-1", "https://legacy.raft.build/api")
        runCurrent()
        assertEquals(1, api.callCount)
        assertTrue(controller.isLegacyFallbackActive())
        assertFalse(controller.ownsForegroundReconcile())
        assertFalse(engine.state.value.hasFullSnapshot)
        assertIs<VersionedBadgeReconcileSettlement.FallbackToLegacy>(settlements.last())

        // Subsequent reconnect/foreground calls skip GET /api/me/badge while on the same unsupported server.
        controller.onReconnected()
        controller.requestReconcile("foreground")
        runCurrent()
        assertEquals(1, api.callCount)

        // Switching to a newer environment resets the unsupported flag and fetches cleanly.
        nextResult =
            VersionedBadgeFetchResult.Snapshot(
                RaftVersionedBadgeSnapshot(
                    computedAt = 1_700_000_010_000L,
                    total = 3,
                    byServer = listOf(RaftServerBadgeTerm("s1", 3, 1L)),
                )
            )
        controller.onSessionChanged("user-1", "https://api.raft.build/api")
        runCurrent()
        assertEquals(2, api.callCount)
        assertFalse(controller.isLegacyFallbackActive())
        assertTrue(controller.ownsForegroundReconcile())
        assertEquals(3, engine.state.value.effectiveTotal)
    }

    @Test
    fun realtimeNotificationBadgeUpdatesRemovesDepartedServerAndDropsStaleWithoutRegression() = runTest {
        val now = 1_700_000_000_000L
        val engine = VersionedBadgeEngine(FakePreferenceStore(), nowEpochMillis = { now })
        val api = ScriptedBadgeApi { VersionedBadgeFetchResult.Unavailable }
        val controller =
            RaftVersionedBadgeSyncController(
                api = api,
                target = EngineRaftVersionedBadgeTarget(engine),
                scope = backgroundScope,
                foreground = MutableStateFlow(false),
                nowEpochMillis = { now },
            )
        controller.onSessionChanged("user-1", "https://api.raft.build/api")

        // Mismatched principal is ignored.
        assertNull(
            controller.applyRealtimeSnapshot(
                principalId = "other-user",
                snapshot =
                    RaftVersionedBadgeSnapshot(
                        computedAt = 1_700_000_001_000L,
                        total = 9,
                        byServer = listOf(RaftServerBadgeTerm("s1", 9, 1L)),
                    ),
            )
        )
        assertFalse(engine.state.value.hasFullSnapshot)

        // Newer realtime snapshot for owner applies both servers.
        val first =
            assertNotNull(
                controller.applyRealtimeSnapshot(
                    principalId = "user-1",
                    snapshot =
                        RaftVersionedBadgeSnapshot(
                            computedAt = 1_700_000_002_000L,
                            total = 6,
                            byServer =
                                listOf(
                                    RaftServerBadgeTerm("s1", 4, 2L),
                                    RaftServerBadgeTerm("s2", 2, 1L),
                                ),
                        ),
                )
            )
        assertTrue(first.applied)
        assertEquals(6, engine.state.value.effectiveTotal)
        assertEquals(RaftBadgeSource.Realtime, engine.state.value.lastSource)

        // Out-of-order older realtime snapshot is dropped without regressing effectiveTotal.
        val stale =
            assertNotNull(
                controller.applyRealtimeSnapshot(
                    principalId = "user-1",
                    snapshot =
                        RaftVersionedBadgeSnapshot(
                            computedAt = 1_700_000_001_000L,
                            total = 1,
                            byServer = listOf(RaftServerBadgeTerm("s1", 1, 1L)),
                        ),
                )
            )
        assertFalse(stale.applied)
        assertTrue(stale.staleDropped)
        assertEquals(6, engine.state.value.effectiveTotal)
        assertEquals(mapOf("s1" to 4, "s2" to 2), engine.state.value.effectiveByServer)

        // Newer full snapshot omitting s2 removes departed/muted s2 cleanly.
        val pruned =
            assertNotNull(
                controller.applyRealtimeSnapshot(
                    principalId = "user-1",
                    snapshot =
                        RaftVersionedBadgeSnapshot(
                            computedAt = 1_700_000_003_000L,
                            total = 3,
                            byServer = listOf(RaftServerBadgeTerm("s1", 3, 3L)),
                        ),
                )
            )
        assertTrue(pruned.applied)
        assertEquals(3, engine.state.value.effectiveTotal)
        assertEquals(mapOf("s1" to 3), engine.state.value.effectiveByServer)

        val diag = engine.diagnosticsSnapshot(activeServerId = "s1", nowMs = now, resetCounters = true)
        assertEquals(1, diag.staleDroppedRealtime)
    }

    @Test
    fun holdExpiryReconcileTriggersGetMeBadgeAt30sAndRecordsHoldExpiredMetrics() = runTest {
        val baseTime = 1_700_000_000_000L
        val clock = { baseTime + testScheduler.currentTime }
        val engine = VersionedBadgeEngine(FakePreferenceStore(), nowEpochMillis = clock)
        val target = EngineRaftVersionedBadgeTarget(engine)
        val foreground = MutableStateFlow(true)
        val settlements = mutableListOf<VersionedBadgeReconcileSettlement>()
        val api =
            ScriptedBadgeApi {
                VersionedBadgeFetchResult.Snapshot(
                    RaftVersionedBadgeSnapshot(
                        computedAt = clock() + 100L,
                        total = 4,
                        byServer = listOf(RaftServerBadgeTerm("s1", 4, 8L)),
                    )
                )
            }
        val controller =
            RaftVersionedBadgeSyncController(
                api = api,
                target = target,
                scope = backgroundScope,
                foreground = foreground,
                nowEpochMillis = clock,
                onReconcileSettled = { settlements += it },
            )
        controller.followHoldExpiry()
        controller.followAppLifecycle()

        // Sign in and seed initial snapshot (total = 4, readSeq = 8).
        controller.onSessionChanged("user-1", "https://api.raft.build/api")
        runCurrent()
        assertEquals(1, api.callCount)
        assertEquals(4, engine.state.value.effectiveTotal)

        // Local read-all lowers s1 -> 0 with readSeq = 12 (arms T = 30s ReadSeq hold).
        engine.recordLocalLoweringWrite(
            serverId = "s1",
            newLocalCount = 0,
            readSeq = 12L,
            isTimeOnlyAction = false,
            nowMs = clock(),
        )
        runCurrent()
        assertEquals(0, engine.state.value.effectiveTotal)
        assertEquals(baseTime + RAFT_BADGE_HOLD_TIMEOUT_MILLIS, engine.earliestHoldExpiryMillis())

        // 1 ms before expiry: still held, no reconcile fired yet.
        advanceTimeBy(RAFT_BADGE_HOLD_TIMEOUT_MILLIS - 1L)
        runCurrent()
        assertEquals(1, api.callCount)
        assertEquals(0, engine.state.value.effectiveTotal)
        assertEquals(1, engine.state.value.heldServerCount)

        // At exact T = 30s: hold expires and triggers GET /api/me/badge reconcile!
        advanceTimeBy(1L)
        runCurrent()
        assertEquals(2, api.callCount)
        val applied = assertIs<VersionedBadgeReconcileSettlement.Applied>(settlements.last())
        assertEquals("hold_expired", applied.reason)
        assertEquals(4, engine.state.value.effectiveTotal, "stale local clear must reconcile back to authoritative server count")
        assertEquals(0, engine.state.value.heldServerCount)
        assertNull(engine.earliestHoldExpiryMillis())

        val diag = engine.diagnosticsSnapshot(activeServerId = "s1", nowMs = clock(), resetCounters = true)
        assertEquals(1, diag.holdExpired)
        assertEquals(RAFT_BADGE_HOLD_TIMEOUT_MILLIS, diag.holdExpiredAgeMs)
    }

    @Test
    fun warmForegroundReturnAndReconnectTriggerReconcileAndBackgroundCancelsHoldTimer() = runTest {
        val baseTime = 1_700_000_000_000L
        val clock = { baseTime + testScheduler.currentTime }
        val engine = VersionedBadgeEngine(FakePreferenceStore(), nowEpochMillis = clock)
        val foreground = MutableStateFlow(true)
        val settlements = mutableListOf<VersionedBadgeReconcileSettlement>()
        val api =
            ScriptedBadgeApi {
                VersionedBadgeFetchResult.Snapshot(
                    RaftVersionedBadgeSnapshot(
                        computedAt = clock() + 50L,
                        total = 2,
                        byServer = listOf(RaftServerBadgeTerm("s1", 2, 1L)),
                    )
                )
            }
        val controller =
            RaftVersionedBadgeSyncController(
                api = api,
                target = EngineRaftVersionedBadgeTarget(engine),
                scope = backgroundScope,
                foreground = foreground,
                nowEpochMillis = clock,
                onReconcileSettled = { settlements += it },
            )
        controller.followHoldExpiry()
        controller.followAppLifecycle()
        controller.onSessionChanged("user-1", "https://api.raft.build/api")
        runCurrent()
        assertEquals(1, api.callCount)

        // Arm TimeOnly hold, then immediately background: timer MUST NOT fire while backgrounded.
        engine.recordLocalLoweringWrite("s1", newLocalCount = 1, readSeq = null, isTimeOnlyAction = true, nowMs = clock())
        runCurrent()
        foreground.value = false
        runCurrent()
        advanceTimeBy(RAFT_BADGE_HOLD_TIMEOUT_MILLIS + 5_000L)
        runCurrent()
        assertEquals(1, api.callCount, "no HTTP hold-expiry poll while backgrounded")

        // Warm foreground return expires overdue hold and reconciles immediately.
        foreground.value = true
        runCurrent()
        assertEquals(2, api.callCount)
        assertEquals("foreground", assertIs<VersionedBadgeReconcileSettlement.Applied>(settlements.last()).reason)
        assertEquals(2, engine.state.value.effectiveTotal)
        val diag = engine.diagnosticsSnapshot(activeServerId = "s1", nowMs = clock(), resetCounters = true)
        assertEquals(1, diag.holdExpired)
        assertEquals(RAFT_BADGE_HOLD_TIMEOUT_MILLIS + 5_000L, diag.holdExpiredAgeMs)

        // Reconnect while foreground triggers a reconcile.
        controller.onReconnected()
        runCurrent()
        assertEquals(3, api.callCount)
        assertEquals("reconnect", assertIs<VersionedBadgeReconcileSettlement.Applied>(settlements.last()).reason)
    }

    @Test
    fun appliedSettlementCarriesPreSnapshotHoldStateAndReleasedHoldCount() = runTest {
        val baseTime = 1_700_000_000_000L
        val clock = { baseTime + testScheduler.currentTime }
        val engine = VersionedBadgeEngine(FakePreferenceStore(), nowEpochMillis = clock)
        val settlements = mutableListOf<VersionedBadgeReconcileSettlement>()
        var serverReadSeq = 1L
        var serverCount = 3
        val api =
            ScriptedBadgeApi {
                VersionedBadgeFetchResult.Snapshot(
                    RaftVersionedBadgeSnapshot(
                        computedAt = clock() + 50L,
                        total = serverCount,
                        byServer = listOf(RaftServerBadgeTerm("s1", serverCount, serverReadSeq)),
                    )
                )
            }
        val controller =
            RaftVersionedBadgeSyncController(
                api = api,
                target = EngineRaftVersionedBadgeTarget(engine),
                scope = backgroundScope,
                foreground = MutableStateFlow(true),
                nowEpochMillis = clock,
                onReconcileSettled = { settlements += it },
            )
        controller.onSessionChanged("user-1", "https://api.raft.build/api")
        runCurrent()
        val seeded = assertIs<VersionedBadgeReconcileSettlement.Applied>(settlements.last())
        assertEquals(0, assertNotNull(seeded.preSnapshot).heldServers)
        assertEquals(0, seeded.holdsReleasedBySnapshot)

        // Local read-all with X-Raft-Read-Seq = 6 arms a ReadSeq hold; the server then catches up.
        engine.recordLocalLoweringWrite("s1", newLocalCount = 0, readSeq = 6L, isTimeOnlyAction = false, nowMs = clock())
        serverReadSeq = 6L
        serverCount = 0
        controller.onReconnected()
        runCurrent()

        val applied = assertIs<VersionedBadgeReconcileSettlement.Applied>(settlements.last())
        val pre = assertNotNull(applied.preSnapshot)
        assertEquals(1, pre.heldServers)
        assertEquals(1, pre.readSeqBehindServers)
        assertEquals(6L, pre.localReadSeqByServer["s1"])
        assertEquals(1L, pre.snapshotReadSeqByServer["s1"])
        assertEquals(1, applied.holdsReleasedBySnapshot)
        assertEquals(0, engine.state.value.heldServerCount, "the applied snapshot released the hold")

        val diag =
            engine.diagnosticsSnapshot(activeServerId = "s1", nowMs = clock(), resetCounters = true)
                .withPreSnapshot(applied.preSnapshot, activeServerId = "s1", holdsReleasedBySnapshot = applied.holdsReleasedBySnapshot)
        assertEquals(1, diag.heldServers)
        assertEquals(6L, diag.localReadSeq)
        assertEquals(1L, diag.snapshotReadSeq)
        assertEquals(1, diag.readSeqBehindServers)
        assertEquals(1, diag.holdsReleasedBySnapshot)
        assertEquals(1, diag.readSeqHeadersSeen)

        val wire = diag.withReconcilingSnapshot(applied.snapshot, activeServerId = "s1")
        assertEquals(6L, wire.snapshotReadSeqMax)
        assertEquals(true, wire.activeInSnapshot)
        assertEquals(false, diag.withReconcilingSnapshot(applied.snapshot, activeServerId = "other").activeInSnapshot)
        assertNull(diag.withReconcilingSnapshot(applied.snapshot, activeServerId = null).activeInSnapshot)
        assertNull(diag.withReconcilingSnapshot(null, activeServerId = "s1").snapshotReadSeqMax)
    }
}
