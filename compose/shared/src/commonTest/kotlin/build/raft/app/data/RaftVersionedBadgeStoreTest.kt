package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.ChannelId
import build.raft.app.model.ServerId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

@OptIn(RaftCoreInternalApi::class)
class RaftVersionedBadgeStoreTest {
    private class MapPreferenceStore : SharedPreferenceStore {
        val values = mutableMapOf<String, String>()

        override fun getString(key: String): String? = values[key]

        override fun putString(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
    }

    private fun newEngine(
        store: MapPreferenceStore = MapPreferenceStore(),
        nowProvider: () -> Long,
        holdTimeoutMillis: Long = RAFT_BADGE_HOLD_TIMEOUT_MILLIS,
    ): VersionedBadgeEngine =
        VersionedBadgeEngine(
            preferenceStore = store,
            nowEpochMillis = nowProvider,
            holdTimeoutMillis = holdTimeoutMillis,
        )

    @Test
    fun parseVersionedBadgeSnapshotAcceptsCanonicalJsonAndRejectsMalformedShapes() {
        val valid =
            parseRaftVersionedBadgeSnapshot(
                """
                {
                  "computedAt": 1764339310000,
                  "total": 7,
                  "byServer": [
                    { "serverId": "s1", "count": 5, "readSeq": 42 },
                    { "serverId": "s2", "count": 2, "readSeq": 0 }
                  ]
                }
                """.trimIndent()
            )
        assertNotNull(valid)
        assertEquals(1_764_339_310_000L, valid.computedAt)
        assertEquals(7, valid.total)
        assertEquals(
            listOf(
                RaftServerBadgeTerm("s1", count = 5, readSeq = 42L),
                RaftServerBadgeTerm("s2", count = 2, readSeq = 0L),
            ),
            valid.byServer,
        )

        val emptyServers = parseRaftVersionedBadgeSnapshot("""{"computedAt":1000,"total":0,"byServer":[]}""")
        assertNotNull(emptyServers)
        assertEquals(0, emptyServers.total)
        assertTrue(emptyServers.byServer.isEmpty())

        // Reject ISO string computedAt, quoted integer, 0/negative/float/bool computedAt,
        // negative readSeq/count/total, blank serverId, missing fields, and invalid JSON.
        val invalidPayloads =
            listOf(
                "",
                "not json",
                "[]",
                """{"computedAt":"2026-11-28T14:15:10Z","total":1,"byServer":[]}""",
                """{"computedAt":"1764339310000","total":1,"byServer":[]}""",
                """{"computedAt":0,"total":0,"byServer":[]}""",
                """{"computedAt":-5,"total":0,"byServer":[]}""",
                """{"computedAt":1764339310000.5,"total":0,"byServer":[]}""",
                """{"computedAt":true,"total":0,"byServer":[]}""",
                """{"computedAt":1000,"total":-1,"byServer":[]}""",
                """{"computedAt":1000,"total":"1","byServer":[]}""",
                """{"computedAt":1000,"total":0}""",
                """{"computedAt":1000,"total":1,"byServer":[{"serverId":"","count":1,"readSeq":0}]}""",
                """{"computedAt":1000,"total":1,"byServer":[{"serverId":"s1","count":-1,"readSeq":0}]}""",
                """{"computedAt":1000,"total":1,"byServer":[{"serverId":"s1","count":1,"readSeq":-1}]}""",
                """{"computedAt":1000,"total":1,"byServer":[{"serverId":"s1","count":1,"readSeq":"5"}]}""",
                """{"computedAt":1000,"total":1,"byServer":[{"serverId":"s1","count":1}]}""",
            )
        for (payload in invalidPayloads) {
            assertNull(parseRaftVersionedBadgeSnapshot(payload), "expected null for: $payload")
        }
    }

    @Test
    fun perServerComputedAtWatermarkIsolatesServersAndCountsStaleDropsBySource() {
        var now = 10_000L
        val engine = newEngine(nowProvider = { now })

        // Seed with a single-server alert push on S1 at computedAt = 5000.
        val pushS1 =
            engine.applySingleServerTerm(
                RaftSingleServerBadgeTerm(
                    serverId = "s1",
                    serverBadge = 4,
                    computedAt = 5_000L,
                    readSeq = 3L,
                    legacyTotalBadge = 9,
                ),
                source = RaftVersionedBadgeSource.Alert,
                nowMs = now,
            )
        assertTrue(pushS1.applied)
        assertFalse(pushS1.staleDropped)
        // Before first full snapshot, effectiveTotal falls back to legacyTotalBadge (§6).
        assertEquals(9, pushS1.effectiveTotal)
        assertEquals(4, pushS1.effectiveServerCount)

        // Full snapshot at computedAt = 4000: S1 is older than 5000 -> dropped for S1 ONLY,
        // while S2 is newer than 0 -> applied for S2!
        now += 100L
        val snap =
            engine.applyFullSnapshot(
                RaftVersionedBadgeSnapshot(
                    computedAt = 4_000L,
                    total = 10,
                    byServer =
                        listOf(
                            RaftServerBadgeTerm("s1", count = 7, readSeq = 2L),
                            RaftServerBadgeTerm("s2", count = 3, readSeq = 1L),
                        ),
                ),
                source = RaftVersionedBadgeSource.Http,
                nowMs = now,
            )
        assertTrue(snap.applied)
        assertTrue(snap.staleDropped)
        assertEquals(mapOf("s1" to 4, "s2" to 3), snap.effectiveByServer)
        assertEquals(7, snap.effectiveTotal)

        // Equal computedAt on S1 (5000 >= 5000) is accepted.
        val equalTerm =
            engine.applySingleServerTerm(
                RaftSingleServerBadgeTerm("s1", serverBadge = 2, computedAt = 5_000L, readSeq = 4L),
                source = RaftVersionedBadgeSource.Sync,
                nowMs = now,
            )
        assertTrue(equalTerm.applied)
        assertFalse(equalTerm.staleDropped)
        assertEquals(5, equalTerm.effectiveTotal)

        // Stale pushes across sources are dropped and tracked per source.
        val staleAlert =
            engine.applySingleServerTerm(
                RaftSingleServerBadgeTerm("s1", serverBadge = 9, computedAt = 4_999L, readSeq = 1L),
                source = RaftVersionedBadgeSource.Alert,
                nowMs = now,
            )
        assertFalse(staleAlert.applied)
        assertTrue(staleAlert.staleDropped)
        assertEquals(2, staleAlert.effectiveServerCount)
        assertEquals(5, staleAlert.effectiveTotal)

        val staleRetract =
            engine.applySingleServerTerm(
                RaftSingleServerBadgeTerm("s1", serverBadge = 0, computedAt = 4_998L, readSeq = 1L),
                source = RaftVersionedBadgeSource.Retract,
                nowMs = now,
            )
        assertFalse(staleRetract.applied)
        assertTrue(staleRetract.staleDropped)

        val staleRealtime =
            engine.applyFullSnapshot(
                RaftVersionedBadgeSnapshot(
                    computedAt = 3_000L,
                    total = 1,
                    byServer = listOf(RaftServerBadgeTerm("s2", count = 99, readSeq = 1L)),
                ),
                source = RaftVersionedBadgeSource.Realtime,
                nowMs = now,
            )
        assertFalse(staleRealtime.applied)
        assertTrue(staleRealtime.staleDropped)
        assertEquals(mapOf("s1" to 2, "s2" to 3), staleRealtime.effectiveByServer)

        val diag = engine.diagnosticsSnapshot(activeServerId = "s1", nowMs = now, resetCounters = true)
        assertEquals(1, diag.staleDroppedHttp)
        assertEquals(1, diag.staleDroppedAlert)
        assertEquals(1, diag.staleDroppedRetract)
        assertEquals(1, diag.staleDroppedRealtime)
        assertEquals(0, diag.staleDroppedSync)
        assertEquals(5_000L, diag.appliedComputedAt)
        assertEquals(5_000L, diag.serverComputedAt)
        assertEquals(100L, diag.versionGapMs(5_100L))
        assertEquals(-4_999L, diag.versionGapMs(1L))
        assertEquals(RAFT_BADGE_VERSION_GAP_MAX_MILLIS, diag.versionGapMs(100_000_000L))

        // Counters reset after resetCounters = true.
        val afterReset = engine.diagnosticsSnapshot(activeServerId = "s1", nowMs = now)
        assertEquals(0, afterReset.staleDroppedHttp)
        assertEquals(0, afterReset.staleDroppedAlert)
        assertEquals(0, afterReset.staleDroppedRetract)
        assertEquals(0, afterReset.staleDroppedRealtime)
    }

    @Test
    fun membershipPruningAppliesOnlyOnNewerFullSnapshotsAndNeverOnSingleServerPush() {
        val now = 20_000L
        val engine = newEngine(nowProvider = { now })

        engine.applyFullSnapshot(
            RaftVersionedBadgeSnapshot(
                computedAt = 1_000L,
                total = 5,
                byServer =
                    listOf(
                        RaftServerBadgeTerm("s1", count = 2, readSeq = 1L),
                        RaftServerBadgeTerm("s2", count = 3, readSeq = 1L),
                    ),
            ),
            source = RaftVersionedBadgeSource.Http,
            nowMs = now,
        )
        assertEquals(1_000L, engine.lastMembershipComputedAt())

        // Single-server push on S3 adds S3 without pruning S1/S2 or advancing lastMembershipComputedAt.
        val pushS3 =
            engine.applySingleServerTerm(
                RaftSingleServerBadgeTerm("s3", serverBadge = 4, computedAt = 2_000L, readSeq = 0L),
                source = RaftVersionedBadgeSource.Alert,
                nowMs = now,
            )
        assertTrue(pushS3.applied)
        assertEquals(1_000L, engine.lastMembershipComputedAt())
        assertEquals(mapOf("s1" to 2, "s2" to 3, "s3" to 4), pushS3.effectiveByServer)
        assertEquals(9, pushS3.effectiveTotal)

        // Newer full snapshot drops S2 (left / removed / push mode none) and keeps S1 + S3.
        val newerFull =
            engine.applyFullSnapshot(
                RaftVersionedBadgeSnapshot(
                    computedAt = 2_500L,
                    total = 6,
                    byServer =
                        listOf(
                            RaftServerBadgeTerm("s1", count = 2, readSeq = 2L),
                            RaftServerBadgeTerm("s3", count = 4, readSeq = 1L),
                        ),
                ),
                source = RaftVersionedBadgeSource.Realtime,
                nowMs = now,
            )
        assertEquals(2_500L, engine.lastMembershipComputedAt())
        assertEquals(mapOf("s1" to 2, "s3" to 4), newerFull.effectiveByServer)
        assertEquals(6, newerFull.effectiveTotal)

        // Older full snapshot (computedAt = 1500 < 2500) must NEVER drop S3.
        val olderFull =
            engine.applyFullSnapshot(
                RaftVersionedBadgeSnapshot(
                    computedAt = 1_500L,
                    total = 2,
                    byServer = listOf(RaftServerBadgeTerm("s1", count = 2, readSeq = 1L)),
                ),
                source = RaftVersionedBadgeSource.Http,
                nowMs = now,
            )
        assertFalse(olderFull.applied)
        assertEquals(2_500L, engine.lastMembershipComputedAt())
        assertEquals(mapOf("s1" to 2, "s3" to 4), olderFull.effectiveByServer)

        // Full snapshot with empty byServer at newer computedAt clears all servers to 0.
        val emptyAll =
            engine.applyFullSnapshot(
                RaftVersionedBadgeSnapshot(computedAt = 3_000L, total = 0, byServer = emptyList()),
                source = RaftVersionedBadgeSource.Realtime,
                nowMs = now,
            )
        assertTrue(emptyAll.applied)
        assertEquals(emptyMap(), emptyAll.effectiveByServer)
        assertEquals(0, emptyAll.effectiveTotal)
    }

    @Test
    fun readSeqHoldProtectsZeroAndPartialCountsWhileAcceptingOtherServers() {
        var now = 100_000L
        val engine = newEngine(nowProvider = { now })

        engine.applyFullSnapshot(
            RaftVersionedBadgeSnapshot(
                computedAt = 1_000L,
                total = 8,
                byServer =
                    listOf(
                        RaftServerBadgeTerm("s1", count = 5, readSeq = 4L),
                        RaftServerBadgeTerm("s2", count = 3, readSeq = 2L),
                    ),
            ),
            source = RaftVersionedBadgeSource.Http,
            nowMs = now,
        )

        // Partial read on S1 lowers count from 5 -> 2 with X-Raft-Read-Seq = 10.
        engine.recordLocalLoweringWrite(
            serverId = "s1",
            newLocalCount = 2,
            readSeq = 10L,
            isTimeOnlyAction = false,
            nowMs = now,
        )
        assertIs<ActiveBadgeHold.ReadSeq>(engine.serverState("s1")?.hold)
        assertEquals(5, engine.state.value.effectiveTotal) // 2 + 3

        // Lagging snapshot arrives with S1 readSeq = 9 (< 10) and S2 count increased 3 -> 6.
        now += 2_000L
        val lagging =
            engine.applyFullSnapshot(
                RaftVersionedBadgeSnapshot(
                    computedAt = 2_000L,
                    total = 11,
                    byServer =
                        listOf(
                            RaftServerBadgeTerm("s1", count = 5, readSeq = 9L),
                            RaftServerBadgeTerm("s2", count = 6, readSeq = 2L),
                        ),
                ),
                source = RaftVersionedBadgeSource.Realtime,
                nowMs = now,
            )
        // S1 stays held at partial count 2, while S2 accepts 6 -> effectiveTotal = 8 (never raw 11).
        assertEquals(mapOf("s1" to 2, "s2" to 6), lagging.effectiveByServer)
        assertEquals(8, lagging.effectiveTotal)
        assertEquals(1, lagging.heldServerCount)
        assertEquals(1, engine.diagnosticsSnapshot("s1", nowMs = now).readSeqBehindServers)

        // Caught-up snapshot with S1 readSeq = 10 releases hold immediately.
        now += 1_000L
        val caughtUp =
            engine.applyFullSnapshot(
                RaftVersionedBadgeSnapshot(
                    computedAt = 3_000L,
                    total = 8,
                    byServer =
                        listOf(
                            RaftServerBadgeTerm("s1", count = 2, readSeq = 10L),
                            RaftServerBadgeTerm("s2", count = 6, readSeq = 2L),
                        ),
                ),
                source = RaftVersionedBadgeSource.Realtime,
                nowMs = now,
            )
        assertEquals(0, caughtUp.heldServerCount)
        assertNull(engine.serverState("s1")?.hold)
        assertEquals(8, caughtUp.effectiveTotal)

        // Full read to 0 with X-Raft-Read-Seq = 15 holds 0 against lagging readSeq = 12, then releases on 15.
        engine.recordLocalLoweringWrite("s1", newLocalCount = 0, readSeq = 15L, isTimeOnlyAction = false, nowMs = now)
        val laggingZero =
            engine.applySingleServerTerm(
                RaftSingleServerBadgeTerm("s1", serverBadge = 2, computedAt = 4_000L, readSeq = 12L),
                source = RaftVersionedBadgeSource.Sync,
                nowMs = now,
            )
        assertEquals(0, laggingZero.effectiveServerCount)
        assertEquals(6, laggingZero.effectiveTotal)
        assertEquals(1, laggingZero.heldServerCount)

        // Writing with readSeq <= already-seen lastSnapshotReadSeq arms no hold.
        val caughtUpZero =
            engine.applySingleServerTerm(
                RaftSingleServerBadgeTerm("s1", serverBadge = 0, computedAt = 5_000L, readSeq = 15L),
                source = RaftVersionedBadgeSource.Sync,
                nowMs = now,
            )
        assertEquals(0, caughtUpZero.heldServerCount)
        engine.recordLocalLoweringWrite("s1", newLocalCount = 0, readSeq = 15L, isTimeOnlyAction = false, nowMs = now)
        assertNull(engine.serverState("s1")?.hold)
    }

    @Test
    fun timeOnlyHoldRestartsOnSubsequentLoweringNeverFlickersUpAndExpiresAtTimeout() {
        var now = 10_000L
        val engine = newEngine(nowProvider = { now }, holdTimeoutMillis = 30_000L)

        engine.applyFullSnapshot(
            RaftVersionedBadgeSnapshot(
                computedAt = 1_000L,
                total = 5,
                byServer = listOf(RaftServerBadgeTerm("s1", count = 5, readSeq = 1L)),
            ),
            source = RaftVersionedBadgeSource.Http,
            nowMs = now,
        )

        // Done action lowers S1 to 3 (time-only hold: expires at 40_000).
        engine.recordLocalLoweringWrite("s1", newLocalCount = 3, readSeq = null, isTimeOnlyAction = true, nowMs = now)
        assertIs<ActiveBadgeHold.TimeOnly>(engine.serverState("s1")?.hold)

        // Higher lagging count (5) does NOT flicker upward.
        now = 15_000L
        val lagging =
            engine.applyFullSnapshot(
                RaftVersionedBadgeSnapshot(
                    computedAt = 2_000L,
                    total = 5,
                    byServer = listOf(RaftServerBadgeTerm("s1", count = 5, readSeq = 1L)),
                ),
                source = RaftVersionedBadgeSource.Realtime,
                nowMs = now,
            )
        assertEquals(3, lagging.effectiveTotal)
        assertEquals(1, lagging.heldServerCount)

        // Lower incoming count (2 <= 3) lowers monotonically without releasing the hold early.
        now = 20_000L
        val lower =
            engine.applySingleServerTerm(
                RaftSingleServerBadgeTerm("s1", serverBadge = 2, computedAt = 3_000L, readSeq = 1L),
                source = RaftVersionedBadgeSource.Sync,
                nowMs = now,
            )
        assertEquals(2, lower.effectiveServerCount)
        assertEquals(1, lower.heldServerCount)

        // A second lowering write (mute) restarts the 30s deadline -> expires at 50_000.
        engine.recordLocalLoweringWrite("s1", newLocalCount = 1, readSeq = null, isTimeOnlyAction = true, nowMs = now)
        assertEquals(50_000L, engine.serverState("s1")?.hold?.expiresAtMs)

        // Still held at 49_999 (past the original 40_000 deadline).
        now = 49_999L
        assertTrue(engine.expireHoldsIfDue(nowMs = now).isEmpty())
        assertEquals(1, engine.state.value.heldServerCount)

        // At 50_000, hold expires and increments holdExpired + holdExpiredAgeMs.
        now = 50_000L
        val expired = engine.expireHoldsIfDue(nowMs = now)
        assertEquals(listOf(ExpiredBadgeHold(serverId = "s1", ageMs = 30_000L)), expired)
        assertNull(engine.serverState("s1")?.hold)

        val diag = engine.diagnosticsSnapshot("s1", nowMs = now)
        assertEquals(1, diag.holdExpired)
        assertEquals(30_000L, diag.holdExpiredAgeMs)
        assertEquals(0, diag.heldServers)
    }

    @Test
    fun untilNextSnapshotHoldReleasesOnNewerFullSnapshotOrTimeoutNeverForever() {
        var now = 50_000L
        val engine = newEngine(nowProvider = { now }, holdTimeoutMillis = 30_000L)

        engine.applyFullSnapshot(
            RaftVersionedBadgeSnapshot(
                computedAt = 1_000L,
                total = 4,
                byServer = listOf(RaftServerBadgeTerm("s1", count = 4, readSeq = 2L)),
            ),
            source = RaftVersionedBadgeSource.Http,
            nowMs = now,
        )

        // Read without X-Raft-Read-Seq (older server / no cursor row / stripped header).
        engine.recordLocalLoweringWrite("s1", newLocalCount = 0, readSeq = null, isTimeOnlyAction = false, nowMs = now)
        val hold = assertIs<ActiveBadgeHold.UntilNextSnapshot>(engine.serverState("s1")?.hold)
        assertEquals(1_000L, hold.minSnapshotComputedAt)

        // Single-server push does NOT release UntilNextSnapshot.
        now += 2_000L
        val singlePush =
            engine.applySingleServerTerm(
                RaftSingleServerBadgeTerm("s1", serverBadge = 4, computedAt = 1_500L, readSeq = 2L),
                source = RaftVersionedBadgeSource.Sync,
                nowMs = now,
            )
        assertEquals(0, singlePush.effectiveServerCount)
        assertEquals(1, singlePush.heldServerCount)

        // Next strictly newer full snapshot (computedAt = 2000 > minSnapshotComputedAt 1000) releases it.
        now += 2_000L
        val nextFull =
            engine.applyFullSnapshot(
                RaftVersionedBadgeSnapshot(
                    computedAt = 2_000L,
                    total = 1,
                    byServer = listOf(RaftServerBadgeTerm("s1", count = 1, readSeq = 2L)),
                ),
                source = RaftVersionedBadgeSource.Http,
                nowMs = now,
            )
        assertEquals(1, nextFull.effectiveTotal)
        assertEquals(0, nextFull.heldServerCount)
        assertNull(engine.serverState("s1")?.hold)

        // If no full snapshot arrives within T = 30 s, hold expires cleanly — never holds forever.
        engine.recordLocalLoweringWrite("s1", newLocalCount = 0, readSeq = null, isTimeOnlyAction = false, nowMs = now)
        now += 30_000L
        val expiredPush =
            engine.applySingleServerTerm(
                RaftSingleServerBadgeTerm("s1", serverBadge = 3, computedAt = 3_000L, readSeq = 2L),
                source = RaftVersionedBadgeSource.Sync,
                nowMs = now,
            )
        assertEquals(3, expiredPush.effectiveServerCount)
        assertEquals(0, expiredPush.heldServerCount)
        assertEquals(1, expiredPush.expiredHolds.size)
        assertEquals(1, engine.diagnosticsSnapshot("s1", nowMs = now).holdExpired)
    }

    @Test
    fun readSeqRegressionIsCountedOnNewerComputedAt() {
        val now = 10_000L
        val engine = newEngine(nowProvider = { now })

        engine.applyFullSnapshot(
            RaftVersionedBadgeSnapshot(
                computedAt = 1_000L,
                total = 2,
                byServer = listOf(RaftServerBadgeTerm("s1", count = 2, readSeq = 20L)),
            ),
            source = RaftVersionedBadgeSource.Http,
            nowMs = now,
        )

        val regressedFull =
            engine.applyFullSnapshot(
                RaftVersionedBadgeSnapshot(
                    computedAt = 2_000L,
                    total = 1,
                    byServer = listOf(RaftServerBadgeTerm("s1", count = 1, readSeq = 15L)),
                ),
                source = RaftVersionedBadgeSource.Realtime,
                nowMs = now,
            )
        assertTrue(regressedFull.readSeqRegressed)

        val regressedPush =
            engine.applySingleServerTerm(
                RaftSingleServerBadgeTerm("s1", serverBadge = 0, computedAt = 3_000L, readSeq = 10L),
                source = RaftVersionedBadgeSource.Retract,
                nowMs = now,
            )
        assertTrue(regressedPush.readSeqRegressed)

        val diag = engine.diagnosticsSnapshot("s1", nowMs = now)
        assertEquals(2, diag.readSeqRegressed)
        assertEquals(10L, diag.snapshotReadSeq)
    }

    @Test
    fun persistenceRoundTripAndAccountBoundaryWipeStateCleanly() {
        val prefs = MapPreferenceStore()
        val now = 50_000L
        val first = newEngine(store = prefs, nowProvider = { now })
        first.onSignedIn("account-A")

        first.applyFullSnapshot(
            RaftVersionedBadgeSnapshot(
                computedAt = 2_000L,
                total = 7,
                byServer =
                    listOf(
                        RaftServerBadgeTerm("s1", count = 4, readSeq = 5L),
                        RaftServerBadgeTerm("s2", count = 3, readSeq = 2L),
                    ),
            ),
            source = RaftVersionedBadgeSource.Http,
            nowMs = now,
        )
        first.recordLocalLoweringWrite("s1", newLocalCount = 1, readSeq = 9L, isTimeOnlyAction = false, nowMs = now)
        assertNotNull(prefs.values[RAFT_VERSIONED_BADGE_PREF_KEY])

        // Cold restart restores persisted terms, watermarks, membership watermark, and active holds.
        val restored = newEngine(store = prefs, nowProvider = { now + 5_000L })
        assertTrue(restored.state.value.hasFullSnapshot)
        assertEquals(mapOf("s1" to 1, "s2" to 3), restored.state.value.effectiveByServer)
        assertEquals(4, restored.state.value.effectiveTotal)
        assertEquals(2_000L, restored.lastMembershipComputedAt())
        assertIs<ActiveBadgeHold.ReadSeq>(restored.serverState("s1")?.hold)

        // Same account sign-in preserves state.
        restored.onSignedIn("account-A")
        assertEquals(4, restored.state.value.effectiveTotal)

        // Switching to account-B wipes all persisted and in-memory terms, watermarks, holds, and counters.
        restored.onSignedIn("account-B")
        assertFalse(restored.state.value.hasFullSnapshot)
        assertEquals(0, restored.state.value.effectiveTotal)
        assertTrue(restored.state.value.effectiveByServer.isEmpty())
        assertEquals(0L, restored.lastMembershipComputedAt())
        assertNull(restored.serverState("s1"))

        // Sign-out wipes state and deletes the persisted preference key.
        restored.applyFullSnapshot(
            RaftVersionedBadgeSnapshot(
                computedAt = 3_000L,
                total = 2,
                byServer = listOf(RaftServerBadgeTerm("s9", count = 2, readSeq = 1L)),
            ),
            source = RaftVersionedBadgeSource.Http,
            nowMs = now + 6_000L,
        )
        restored.onSignedOut()
        assertFalse(restored.state.value.hasFullSnapshot)
        assertEquals(0, restored.state.value.effectiveTotal)
        assertNull(prefs.values[RAFT_VERSIONED_BADGE_PREF_KEY])
    }

    @Test
    fun xRaftReadSeqHeaderParsingAndRepositoryForwarding() = runTest {
        assertEquals(
            0L,
            HomeNetworkResponse(200, """{"ok":true}""", responseHeaders = mapOf("X-Raft-Read-Seq" to listOf("0"))).raftReadSeq(),
        )
        assertEquals(
            42L,
            HomeNetworkResponse(200, """{"ok":true}""", responseHeaders = mapOf("x-raft-read-seq" to listOf(" 42 "))).raftReadSeq(),
        )
        assertNull(HomeNetworkResponse(200, """{"ok":true}""").raftReadSeq())
        assertNull(HomeNetworkResponse(200, """{"ok":true}""", responseHeaders = mapOf("X-Raft-Read-Seq" to listOf("-1"))).raftReadSeq())
        assertNull(HomeNetworkResponse(200, """{"ok":true}""", responseHeaders = mapOf("X-Raft-Read-Seq" to listOf("abc"))).raftReadSeq())
        assertNull(HomeNetworkResponse(500, """{"error":"boom"}""", responseHeaders = mapOf("X-Raft-Read-Seq" to listOf("42"))).raftReadSeq())

        val session =
            StoredAuthSession(
                user = StoredAuthUser(id = "u1", email = "u1@raft.local", displayName = "U1"),
                accessToken = "tok",
                refreshToken = "ref",
                selectedServerId = "s1",
                servers = listOf(StoredAuthServer(id = "s1", name = "S1")),
            )
        val network =
            object : RaftNetworkClient {
                override suspend fun request(
                    priority: DataRequestPriority,
                    path: String,
                    method: String,
                    query: List<Pair<String, String>>,
                    serverIdOverride: ServerId?,
                    bodyText: String?,
                ): HomeNetworkResponse =
                    when {
                        path.endsWith("/read") ->
                            HomeNetworkResponse(
                                code = 200,
                                bodyText = """{"ok":true,"maxReadSeq":10,"readStateVersion":1}""",
                                responseHeaders = mapOf("X-Raft-Read-Seq" to listOf("101")),
                            )
                        path.endsWith("/read-all") && !path.contains("inbox") && !path.contains("conversation") ->
                            HomeNetworkResponse(
                                code = 200,
                                bodyText = """{"ok":true,"seq":12,"readStateVersion":2}""",
                                responseHeaders = mapOf("x-raft-read-seq" to listOf("102")),
                            )
                        path.endsWith("conversation-read-all") ->
                            HomeNetworkResponse(
                                code = 200,
                                bodyText = """{"ok":true,"markedCount":1,"scopes":[]}""",
                                responseHeaders = mapOf("X-Raft-Read-Seq" to listOf("103")),
                            )
                        path == "channels/inbox/read-all" ->
                            HomeNetworkResponse(
                                code = 200,
                                bodyText = """{"ok":true,"markedCount":2}""",
                                responseHeaders = mapOf("X-Raft-Read-Seq" to listOf("104")),
                            )
                        path.endsWith("/unread") ->
                            HomeNetworkResponse(
                                code = 200,
                                bodyText = """{"ok":true,"unreadCount":1,"maxReadSeq":9,"readStateVersion":3}""",
                                responseHeaders = mapOf("X-Raft-Read-Seq" to listOf("999")),
                            )
                        else -> error("Unexpected path: $path")
                    }
            }
        val repo = RealReadReceiptRepository(InMemoryRaftAuthSessionStore(session), network)

        val seqRes = assertIs<DataResult.Content<ReadReceiptResult>>(repo.markChannelReadToSeq(ChannelId("c1"), 10L))
        assertEquals(101L, seqRes.data.readSeq)

        val allRes = assertIs<DataResult.Content<ReadReceiptResult>>(repo.markChannelReadAll(ChannelId("c1")))
        assertEquals(102L, allRes.data.readSeq)

        val convRes = assertIs<DataResult.Content<ReadReceiptResult>>(repo.markConversationReadAll(ChannelId("c1")))
        assertEquals(103L, convRes.data.readSeq)

        val inboxRes = assertIs<DataResult.Content<ReadReceiptResult>>(repo.markInboxReadAll(ServerId("s1")))
        assertEquals(104L, inboxRes.data.readSeq)

        // markChannelUnread never populates readSeq.
        val unreadRes = assertIs<DataResult.Content<ReadReceiptResult>>(repo.markChannelUnread(ChannelId("c1")))
        assertNull(unreadRes.data.readSeq)

        // End-to-end: ReadReceiptCoordinator forwards observed X-Raft-Read-Seq into RaftVersionedBadgeStore
        // without fabricating an effectiveCount=0 hold when post-write server count is unknown.
        val prefs = MapPreferenceStore()
        val now = 25_000L
        val engine = newEngine(store = prefs, nowProvider = { now })
        RaftVersionedBadgeStore.installEngineForTest(engine)
        try {
            val coordinator = ReadReceiptCoordinator(scope = this, repository = repo)
            val owner = ReadReceiptOwner(environmentId = "https://raft.local", accountId = "u1", serverId = "s1")
            val result = coordinator.awaitReadToSeq(owner, ChannelId("c1"), 10L)
            assertIs<DataResult.Content<ReadReceiptResult>>(result)
            assertEquals(101L, result.data.readSeq)
            assertEquals(101L, engine.serverState("s1")?.localReadSeq)
            assertNull(engine.serverState("s1")?.hold)
            // Because no fake hold was armed, an incoming push for s1 with serverBadge=4 is NOT clamped to 0.
            val pushRes =
                engine.applySingleServerTerm(
                    RaftSingleServerBadgeTerm("s1", serverBadge = 4, computedAt = 1_000L, readSeq = 100L, legacyTotalBadge = 4),
                    source = RaftVersionedBadgeSource.Sync,
                    nowMs = now,
                )
            assertEquals(4, pushRes.effectiveServerCount)
            // When a real lowering hold IS active, recordObservedReadSeq refreshes its targetReadSeq.
            engine.recordLocalLoweringWrite("s1", newLocalCount = 0, readSeq = 105L, nowMs = now)
            engine.recordObservedReadSeq("s1", readSeq = 110L, nowMs = now + 500L)
            val refreshedHold = assertIs<ActiveBadgeHold.ReadSeq>(engine.serverState("s1")?.hold)
            assertEquals(110L, refreshedHold.targetReadSeq)
            coordinator.clear()
        } finally {
            RaftVersionedBadgeStore.installEngineForTest(null)
        }
    }

    @Test
    fun staleEmptyFullSnapshotAndPreSeedHeldSingleServerPush() {
        val prefs = MapPreferenceStore()
        val now = 50_000L
        val engine = newEngine(store = prefs, nowProvider = { now })

        // Pre-seed local lowering clear on s1 with readSeq=10 before any full snapshot has arrived.
        engine.recordLocalLoweringWrite("s1", newLocalCount = 0, readSeq = 10L, nowMs = now)
        val heldPush =
            engine.applySingleServerTerm(
                RaftSingleServerBadgeTerm("s1", serverBadge = 5, computedAt = 1_000L, readSeq = 8L, legacyTotalBadge = 8),
                source = RaftVersionedBadgeSource.Sync,
                nowMs = now + 100L,
            )
        assertTrue(heldPush.applied)
        assertEquals(0, heldPush.effectiveServerCount)
        // Honors s1's local clear (5 -> 0) while preserving other unknown servers' 3 from legacyTotalBadge=8.
        assertEquals(3, heldPush.effectiveTotal)

        // Seed full snapshot at computedAt=2000, then send a stale empty full snapshot at computedAt=1500.
        engine.applyFullSnapshot(
            RaftVersionedBadgeSnapshot(
                computedAt = 2_000L,
                total = 2,
                byServer = listOf(RaftServerBadgeTerm("s2", count = 2, readSeq = 1L)),
            ),
            source = RaftVersionedBadgeSource.Http,
            nowMs = now + 200L,
        )
        val staleEmpty =
            engine.applyFullSnapshot(
                RaftVersionedBadgeSnapshot(computedAt = 1_500L, total = 0, byServer = emptyList()),
                source = RaftVersionedBadgeSource.Http,
                nowMs = now + 300L,
            )
        assertFalse(staleEmpty.applied)
        assertTrue(staleEmpty.staleDropped)
        assertEquals(2, staleEmpty.effectiveTotal)
        assertEquals(1, engine.diagnosticsSnapshot(nowMs = now + 300L).staleDroppedHttp)
    }

    @Test
    fun fcmSingleServerTermParsingAndIosBridgeSuppressStalePushes() {
        assertEquals(1_764_339_310_000L, parseRaftPushComputedAt("1764339310000"))
        assertNull(parseRaftPushComputedAt("2026-11-28T14:15:10Z"))
        assertNull(parseRaftPushComputedAt("0"))
        assertNull(parseRaftPushComputedAt("-5"))
        assertNull(parseRaftPushComputedAt("1764339310000.5"))

        assertEquals(0L, parseRaftPushReadSeq("0"))
        assertEquals(88L, parseRaftPushReadSeq("88"))
        assertNull(parseRaftPushReadSeq("-1"))
        assertNull(parseRaftPushReadSeq("abc"))

        val term =
            parseRaftFcmSingleServerBadgeTerm(
                mapOf(
                    "type" to "sync",
                    "serverId" to "s1",
                    "serverBadge" to "3",
                    "computedAt" to "1764339310000",
                    "readSeq" to "12",
                    "badge" to "7",
                )
            )
        assertEquals(
            RaftSingleServerBadgeTerm(
                serverId = "s1",
                serverBadge = 3,
                computedAt = 1_764_339_310_000L,
                readSeq = 12L,
                legacyTotalBadge = 7,
            ),
            term,
        )
        // Missing computedAt (older server) returns null.
        assertNull(
            parseRaftFcmSingleServerBadgeTerm(
                mapOf("type" to "sync", "serverId" to "s1", "serverBadge" to "3", "badge" to "7")
            )
        )

        // Verify RaftIosVersionedBadgeBridge with an isolated test engine.
        val prefs = MapPreferenceStore()
        val now = 10_000L
        val engine = newEngine(store = prefs, nowProvider = { now })
        RaftVersionedBadgeStore.installEngineForTest(engine)
        try {
            RaftVersionedBadgeStore.applyFullSnapshot(
                RaftVersionedBadgeSnapshot(
                    computedAt = 2_000L,
                    total = 5,
                    byServer =
                        listOf(
                            RaftServerBadgeTerm("s1", count = 2, readSeq = 3L),
                            RaftServerBadgeTerm("s2", count = 3, readSeq = 1L),
                        ),
                ),
                source = RaftVersionedBadgeSource.Http,
                nowMs = now,
            )
            // Newer push on s1 replaces only s1: 4 + 3 = 7.
            val applied =
                RaftIosVersionedBadgeBridge.applySingleServerPushTerm(
                    serverId = "s1",
                    serverBadge = 4,
                    computedAt = 3_000L,
                    readSeq = 3L,
                    legacyBadge = 99,
                    sourceWire = "sync",
                )
            assertEquals(7, applied)
            // Stale push on s1 returns -1 (caller skips OS badge write).
            val dropped =
                RaftIosVersionedBadgeBridge.applySingleServerPushTerm(
                    serverId = "s1",
                    serverBadge = 0,
                    computedAt = 2_500L,
                    readSeq = 2L,
                    legacyBadge = 0,
                    sourceWire = "retract",
                )
            assertEquals(-1, dropped)

            RaftIosVersionedBadgeBridge.onSignedOut()
            assertFalse(RaftVersionedBadgeStore.state.value.hasFullSnapshot)
            assertEquals(0, RaftVersionedBadgeStore.state.value.effectiveTotal)
        } finally {
            RaftVersionedBadgeStore.installEngineForTest(null)
        }
    }

    @Test
    fun fullSnapshotCapturesPreSnapshotHoldAndReadSeqStateAndCountsReleasedHolds() {
        val now = 100_000L
        val engine = newEngine(nowProvider = { now })
        engine.applyFullSnapshot(
            RaftVersionedBadgeSnapshot(
                computedAt = 1_000L,
                total = 8,
                byServer =
                    listOf(
                        RaftServerBadgeTerm("s1", count = 5, readSeq = 4L),
                        RaftServerBadgeTerm("s2", count = 3, readSeq = 2L),
                    ),
            ),
            source = RaftVersionedBadgeSource.Http,
            nowMs = now,
        )
        // s1: ReadSeq hold (target 10); s2: UntilNextSnapshot hold (no X-Raft-Read-Seq).
        engine.recordLocalLoweringWrite("s1", newLocalCount = 0, readSeq = 10L, isTimeOnlyAction = false, nowMs = now)
        engine.recordLocalLoweringWrite("s2", newLocalCount = 0, readSeq = null, isTimeOnlyAction = false, nowMs = now)

        val result =
            engine.applyFullSnapshot(
                RaftVersionedBadgeSnapshot(
                    computedAt = 2_000L,
                    total = 0,
                    byServer =
                        listOf(
                            RaftServerBadgeTerm("s1", count = 0, readSeq = 10L),
                            RaftServerBadgeTerm("s2", count = 0, readSeq = 3L),
                        ),
                ),
                source = RaftVersionedBadgeSource.Http,
                nowMs = now + 1_000L,
            )

        val pre = assertNotNull(result.preSnapshot)
        assertEquals(2, pre.heldServers)
        assertEquals(1, pre.readSeqBehindServers)
        assertEquals(10L, pre.localReadSeqByServer["s1"])
        assertEquals(4L, pre.snapshotReadSeqByServer["s1"])
        assertEquals(2, result.holdsReleased)

        // Post-apply diagnostics are structurally caught up; the pre-snapshot overlay keeps the signal.
        val post = engine.diagnosticsSnapshot(activeServerId = "s1", nowMs = now + 1_000L)
        assertEquals(0, post.heldServers)
        assertEquals(0, post.readSeqBehindServers)
        assertEquals(10L, post.snapshotReadSeq)
        val overlaid = post.withPreSnapshot(pre, activeServerId = "s1", holdsReleasedBySnapshot = result.holdsReleased)
        assertEquals(2, overlaid.heldServers)
        assertEquals(1, overlaid.readSeqBehindServers)
        assertEquals(10L, overlaid.localReadSeq)
        assertEquals(4L, overlaid.snapshotReadSeq)
        assertEquals(2, overlaid.holdsReleasedBySnapshot)
        assertEquals(0L, post.withPreSnapshot(pre, activeServerId = "missing", holdsReleasedBySnapshot = 0).localReadSeq)
        assertNull(post.holdsReleasedBySnapshot)
        assertNull(post.snapshotReadSeqMax)
        assertNull(post.activeInSnapshot)
    }

    @Test
    fun reconcilingSnapshotReportsWireReadSeqMaxAndActiveMembership() {
        val engine = newEngine(nowProvider = { 100_000L })
        val diag = engine.diagnosticsSnapshot("s1", nowMs = 100_000L)
        val snapshot =
            RaftVersionedBadgeSnapshot(
                computedAt = 1_000L,
                total = 1,
                byServer =
                    listOf(
                        RaftServerBadgeTerm("s2", count = 1, readSeq = 17L),
                        RaftServerBadgeTerm("s3", count = 0, readSeq = 0L),
                    ),
            )
        val absent = diag.withReconcilingSnapshot(snapshot, activeServerId = " s1 ")
        assertEquals(17L, absent.snapshotReadSeqMax)
        assertEquals(false, absent.activeInSnapshot)
        assertEquals(true, diag.withReconcilingSnapshot(snapshot, activeServerId = "s3").activeInSnapshot)
        val empty = diag.withReconcilingSnapshot(snapshot.copy(total = 0, byServer = emptyList()), activeServerId = "s1")
        assertEquals(0L, empty.snapshotReadSeqMax)
        assertEquals(false, empty.activeInSnapshot)
    }

    @Test
    fun fullSnapshotDoesNotCountExpiredOrStillHeldHoldsAsReleased() {
        var now = 100_000L
        val engine = newEngine(nowProvider = { now })
        engine.applyFullSnapshot(
            RaftVersionedBadgeSnapshot(
                computedAt = 1_000L,
                total = 4,
                byServer =
                    listOf(
                        RaftServerBadgeTerm("s1", count = 2, readSeq = 1L),
                        RaftServerBadgeTerm("s2", count = 2, readSeq = 1L),
                    ),
            ),
            source = RaftVersionedBadgeSource.Http,
            nowMs = now,
        )
        engine.recordLocalLoweringWrite("s1", newLocalCount = 0, readSeq = 9L, isTimeOnlyAction = false, nowMs = now)
        engine.recordLocalLoweringWrite("s2", newLocalCount = 1, readSeq = null, isTimeOnlyAction = true, nowMs = now)

        // Lagging readSeq keeps s1 held; TimeOnly keeps s2 held.
        now += 1_000L
        val lagging =
            engine.applyFullSnapshot(
                RaftVersionedBadgeSnapshot(
                    computedAt = 2_000L,
                    total = 4,
                    byServer =
                        listOf(
                            RaftServerBadgeTerm("s1", count = 2, readSeq = 5L),
                            RaftServerBadgeTerm("s2", count = 2, readSeq = 1L),
                        ),
                ),
                source = RaftVersionedBadgeSource.Http,
                nowMs = now,
            )
        assertEquals(0, lagging.holdsReleased)
        assertEquals(2, assertNotNull(lagging.preSnapshot).heldServers)

        // Both holds expire before the next snapshot applies: expiry, not snapshot release.
        now += RAFT_BADGE_HOLD_TIMEOUT_MILLIS
        val afterExpiry =
            engine.applyFullSnapshot(
                RaftVersionedBadgeSnapshot(
                    computedAt = 3_000L,
                    total = 4,
                    byServer =
                        listOf(
                            RaftServerBadgeTerm("s1", count = 2, readSeq = 5L),
                            RaftServerBadgeTerm("s2", count = 2, readSeq = 1L),
                        ),
                ),
                source = RaftVersionedBadgeSource.Http,
                nowMs = now,
            )
        assertEquals(0, afterExpiry.holdsReleased)
        assertEquals(0, assertNotNull(afterExpiry.preSnapshot).heldServers)
        assertEquals(2, afterExpiry.expiredHolds.size)
    }

    @Test
    fun readSeqHeadersSeenCountsPositiveValuesAndResetsWithCounters() {
        val now = 100_000L
        val engine = newEngine(nowProvider = { now })
        engine.applyFullSnapshot(
            RaftVersionedBadgeSnapshot(
                computedAt = 1_000L,
                total = 3,
                byServer = listOf(RaftServerBadgeTerm("s1", count = 3, readSeq = 1L)),
            ),
            source = RaftVersionedBadgeSource.Http,
            nowMs = now,
        )
        engine.recordLocalLoweringWrite("s1", newLocalCount = 2, readSeq = 5L, isTimeOnlyAction = false, nowMs = now)
        engine.recordLocalLoweringWrite("s1", newLocalCount = 1, readSeq = null, isTimeOnlyAction = false, nowMs = now)
        engine.recordLocalLoweringWrite("s1", newLocalCount = 1, readSeq = 0L, isTimeOnlyAction = true, nowMs = now)
        engine.recordObservedReadSeq("s1", readSeq = 7L, nowMs = now)
        engine.recordObservedReadSeq("s1", readSeq = 0L, nowMs = now)
        engine.recordObservedReadSeq(" ", readSeq = 8L, nowMs = now)

        assertEquals(2, engine.diagnosticsSnapshot("s1", nowMs = now, resetCounters = true).readSeqHeadersSeen)
        assertEquals(0, engine.diagnosticsSnapshot("s1", nowMs = now).readSeqHeadersSeen)
    }

    @Test
    fun singleServerPushWithoutReadSeqPreservesLastSnapshotReadSeqAndActiveHold() {
        var now = 100_000L
        val engine = newEngine(nowProvider = { now })

        engine.applyFullSnapshot(
            RaftVersionedBadgeSnapshot(
                computedAt = 1_000L,
                total = 5,
                byServer = listOf(RaftServerBadgeTerm("s1", count = 5, readSeq = 42L)),
            ),
            source = RaftVersionedBadgeSource.Http,
            nowMs = now,
        )

        // FCM alert payload that omits `readSeq` parses to `readSeq = 0L`.
        val omittedReadSeqTerm =
            assertNotNull(
                parseRaftFcmSingleServerBadgeTerm(
                    mapOf(
                        "type" to "alert",
                        "serverId" to "s1",
                        "serverBadge" to "6",
                        "computedAt" to "2000",
                    )
                )
            )
        assertEquals(0L, omittedReadSeqTerm.readSeq)

        now += 1_000L
        val alertResult =
            engine.applySingleServerTerm(
                term = omittedReadSeqTerm,
                source = RaftVersionedBadgeSource.Alert,
                nowMs = now,
            )
        assertTrue(alertResult.applied)
        assertFalse(alertResult.readSeqRegressed)
        assertEquals(6, alertResult.effectiveServerCount)
        assertEquals(42L, engine.serverState("s1")?.lastSnapshotReadSeq)

        val diagAfterAlert = engine.diagnosticsSnapshot("s1", nowMs = now)
        assertEquals(42L, diagAfterAlert.snapshotReadSeq)
        assertEquals(0, diagAfterAlert.readSeqRegressed)
        assertEquals(0, diagAfterAlert.readSeqBehindServers)

        // Arm an active ReadSeq hold (target 50) and deliver a push with readSeq = 0L:
        // hold must remain active and lastSnapshotReadSeq must stay 42L.
        now += 1_000L
        engine.recordLocalLoweringWrite(
            serverId = "s1",
            newLocalCount = 1,
            readSeq = 50L,
            isTimeOnlyAction = false,
            nowMs = now,
        )
        now += 500L
        val heldSyncResult =
            engine.applySingleServerTerm(
                RaftSingleServerBadgeTerm("s1", serverBadge = 6, computedAt = 3_000L, readSeq = 0L),
                source = RaftVersionedBadgeSource.Sync,
                nowMs = now,
            )
        assertTrue(heldSyncResult.applied)
        assertFalse(heldSyncResult.readSeqRegressed)
        assertEquals(1, heldSyncResult.effectiveServerCount)
        assertEquals(1, heldSyncResult.heldServerCount)
        assertIs<ActiveBadgeHold.ReadSeq>(engine.serverState("s1")?.hold)
        assertEquals(42L, engine.serverState("s1")?.lastSnapshotReadSeq)

        // Subsequent full snapshot observes preserved preSnapshot readSeq = 42L and releases hold at 50L.
        now += 500L
        val nextSnapshot =
            engine.applyFullSnapshot(
                RaftVersionedBadgeSnapshot(
                    computedAt = 4_000L,
                    total = 1,
                    byServer = listOf(RaftServerBadgeTerm("s1", count = 1, readSeq = 50L)),
                ),
                source = RaftVersionedBadgeSource.Http,
                nowMs = now,
            )
        assertEquals(42L, assertNotNull(nextSnapshot.preSnapshot).snapshotReadSeqByServer["s1"])
        assertEquals(1, nextSnapshot.holdsReleased)
        assertNull(engine.serverState("s1")?.hold)
        assertEquals(50L, engine.serverState("s1")?.lastSnapshotReadSeq)
    }

    @Test
    fun singleServerPushWithPositiveSmallerReadSeqStillDetectsRegression() {
        val now = 100_000L
        val engine = newEngine(nowProvider = { now })

        engine.applyFullSnapshot(
            RaftVersionedBadgeSnapshot(
                computedAt = 1_000L,
                total = 3,
                byServer = listOf(RaftServerBadgeTerm("s1", count = 3, readSeq = 42L)),
            ),
            source = RaftVersionedBadgeSource.Http,
            nowMs = now,
        )

        val regressed =
            engine.applySingleServerTerm(
                RaftSingleServerBadgeTerm("s1", serverBadge = 2, computedAt = 2_000L, readSeq = 10L),
                source = RaftVersionedBadgeSource.Sync,
                nowMs = now,
            )
        assertTrue(regressed.applied)
        assertTrue(regressed.readSeqRegressed)
        assertEquals(10L, engine.serverState("s1")?.lastSnapshotReadSeq)
        assertEquals(1, engine.diagnosticsSnapshot("s1", nowMs = now).readSeqRegressed)
    }

    @Test
    fun laggingNonHttpBadgeRaiseBehindLocalReadSeqIsGuardedAndCountedPerSource() {
        var now = 100_000L
        val engine = newEngine(nowProvider = { now })

        // Authoritative HTTP snapshot establishes baseline count=2, readSeq=10.
        engine.applyFullSnapshot(
            RaftVersionedBadgeSnapshot(
                computedAt = 1_000L,
                total = 2,
                byServer = listOf(RaftServerBadgeTerm("s1", count = 2, readSeq = 10L)),
            ),
            source = RaftVersionedBadgeSource.Http,
            nowMs = now,
        )

        // Normal read advances localReadSeq=20 without arming a hold (recordObservedReadSeq).
        now += 1_000L
        engine.recordObservedReadSeq(serverId = "s1", readSeq = 20L, nowMs = now)
        assertNull(engine.serverState("s1")?.hold)
        assertEquals(20L, engine.serverState("s1")?.localReadSeq)

        // 1) Lagging realtime full snapshot (readSeq=15 < localReadSeq=20) trying to raise 2 -> 5 is guarded.
        now += 1_000L
        val rtRaise =
            engine.applyFullSnapshot(
                RaftVersionedBadgeSnapshot(
                    computedAt = 2_000L,
                    total = 5,
                    byServer = listOf(RaftServerBadgeTerm("s1", count = 5, readSeq = 15L)),
                ),
                source = RaftVersionedBadgeSource.Realtime,
                nowMs = now,
            )
        assertEquals(2, rtRaise.effectiveTotal)
        assertEquals(15L, engine.serverState("s1")?.lastSnapshotReadSeq)

        // 2) Lagging sync & retract single-server terms trying to raise 2 -> 4 are guarded and counted separately.
        now += 1_000L
        val syncRaise =
            engine.applySingleServerTerm(
                RaftSingleServerBadgeTerm("s1", serverBadge = 4, computedAt = 3_000L, readSeq = 16L),
                source = RaftVersionedBadgeSource.Sync,
                nowMs = now,
            )
        assertEquals(2, syncRaise.effectiveServerCount)
        now += 1_000L
        val retractRaise =
            engine.applySingleServerTerm(
                RaftSingleServerBadgeTerm("s1", serverBadge = 4, computedAt = 4_000L, readSeq = 17L),
                source = RaftVersionedBadgeSource.Retract,
                nowMs = now,
            )
        assertEquals(2, retractRaise.effectiveServerCount)

        // 3) Lagging realtime lowering (2 -> 1) is NOT blocked and NOT counted as guarded.
        now += 1_000L
        val rtLower =
            engine.applyFullSnapshot(
                RaftVersionedBadgeSnapshot(
                    computedAt = 5_000L,
                    total = 1,
                    byServer = listOf(RaftServerBadgeTerm("s1", count = 1, readSeq = 18L)),
                ),
                source = RaftVersionedBadgeSource.Realtime,
                nowMs = now,
            )
        assertEquals(1, rtLower.effectiveTotal)

        // 4) Non-lagging alert push (readSeq=0 omitted) is NOT blocked when hold is null.
        now += 1_000L
        val alertOmittedSeq =
            engine.applySingleServerTerm(
                RaftSingleServerBadgeTerm("s1", serverBadge = 3, computedAt = 6_000L, readSeq = 0L),
                source = RaftVersionedBadgeSource.Alert,
                nowMs = now,
            )
        assertEquals(3, alertOmittedSeq.effectiveServerCount)

        // 5) Arm an active ReadSeq hold (target=30, count=0) without double-counting header; lagging HTTP raise is guarded.
        now += 1_000L
        engine.recordLocalLoweringWrite(
            serverId = "s1",
            newLocalCount = 0,
            readSeq = 30L,
            nowMs = now,
            countReadSeqHeader = false,
        )
        assertIs<ActiveBadgeHold.ReadSeq>(engine.serverState("s1")?.hold)
        now += 1_000L
        val heldHttpRaise =
            engine.applyFullSnapshot(
                RaftVersionedBadgeSnapshot(
                    computedAt = 7_000L,
                    total = 3,
                    byServer = listOf(RaftServerBadgeTerm("s1", count = 3, readSeq = 25L)),
                ),
                source = RaftVersionedBadgeSource.Http,
                nowMs = now,
            )
        assertEquals(0, heldHttpRaise.effectiveTotal)
        assertEquals(1, heldHttpRaise.heldServerCount)

        // 6) Verify per-source guarded counters & single header count, and reset on resetCounters=true.
        val diag = engine.diagnosticsSnapshot("s1", nowMs = now, resetCounters = true)
        assertEquals(1, diag.readSeqHeadersSeen)
        assertEquals(1, diag.readSeqGuardedRealtime)
        assertEquals(1, diag.readSeqGuardedSync)
        assertEquals(1, diag.readSeqGuardedRetract)
        assertEquals(0, diag.readSeqGuardedAlert)
        assertEquals(1, diag.readSeqGuardedHttp)

        val afterReset = engine.diagnosticsSnapshot("s1", nowMs = now)
        assertEquals(0, afterReset.readSeqGuardedRealtime)
        assertEquals(0, afterReset.readSeqGuardedSync)
        assertEquals(0, afterReset.readSeqGuardedRetract)
        assertEquals(0, afterReset.readSeqGuardedHttp)

        // 7) Caught-up realtime snapshot (readSeq=30 >= localReadSeq=30) releases hold and applies new count=2.
        now += 1_000L
        val caughtUp =
            engine.applyFullSnapshot(
                RaftVersionedBadgeSnapshot(
                    computedAt = 8_000L,
                    total = 2,
                    byServer = listOf(RaftServerBadgeTerm("s1", count = 2, readSeq = 30L)),
                ),
                source = RaftVersionedBadgeSource.Realtime,
                nowMs = now,
            )
        assertEquals(2, caughtUp.effectiveTotal)
        assertEquals(0, caughtUp.heldServerCount)
        assertEquals(1, caughtUp.holdsReleased)
    }

    @Test
    fun fullSnapshotWithZeroReadSeqKeepsStoredReadSeqAndCountsNoRegression() {
        val now = 100_000L
        val engine = newEngine(nowProvider = { now })

        engine.applyFullSnapshot(
            RaftVersionedBadgeSnapshot(
                computedAt = 1_000L,
                total = 3,
                byServer = listOf(RaftServerBadgeTerm("s1", count = 3, readSeq = 42L)),
            ),
            source = RaftVersionedBadgeSource.Http,
            nowMs = now,
        )

        // The server sends readSeq = 0 when it did not read this server's read revision this time.
        val zeroReadSeqSnapshots =
            listOf(2_000L to RaftVersionedBadgeSource.Realtime, 3_000L to RaftVersionedBadgeSource.Http)
        for ((computedAt, source) in zeroReadSeqSnapshots) {
            val result =
                engine.applyFullSnapshot(
                    RaftVersionedBadgeSnapshot(
                        computedAt = computedAt,
                        total = 2,
                        byServer = listOf(RaftServerBadgeTerm("s1", count = 2, readSeq = 0L)),
                    ),
                    source = source,
                    nowMs = now,
                )
            assertTrue(result.applied)
            assertFalse(result.readSeqRegressed)
            assertEquals(2, result.effectiveTotal)
            assertEquals(42L, engine.serverState("s1")?.lastSnapshotReadSeq)
        }

        val diag = engine.diagnosticsSnapshot("s1", nowMs = now)
        assertEquals(42L, diag.snapshotReadSeq)
        assertEquals(0, diag.readSeqRegressed)

        // A higher positive readSeq still updates the stored value.
        engine.applyFullSnapshot(
            RaftVersionedBadgeSnapshot(
                computedAt = 4_000L,
                total = 1,
                byServer = listOf(RaftServerBadgeTerm("s1", count = 1, readSeq = 57L)),
            ),
            source = RaftVersionedBadgeSource.Realtime,
            nowMs = now,
        )
        assertEquals(57L, engine.serverState("s1")?.lastSnapshotReadSeq)

        // A positive smaller readSeq is still a regression and is stored as sent.
        val regressed =
            engine.applyFullSnapshot(
                RaftVersionedBadgeSnapshot(
                    computedAt = 5_000L,
                    total = 1,
                    byServer = listOf(RaftServerBadgeTerm("s1", count = 1, readSeq = 50L)),
                ),
                source = RaftVersionedBadgeSource.Realtime,
                nowMs = now,
            )
        assertTrue(regressed.readSeqRegressed)
        assertEquals(50L, engine.serverState("s1")?.lastSnapshotReadSeq)
        assertEquals(1, engine.diagnosticsSnapshot("s1", nowMs = now).readSeqRegressed)
    }

    @Test
    fun fullSnapshotWithZeroReadSeqDoesNotReleaseReadSeqHold() {
        var now = 100_000L
        val engine = newEngine(nowProvider = { now })

        engine.applyFullSnapshot(
            RaftVersionedBadgeSnapshot(
                computedAt = 1_000L,
                total = 5,
                byServer = listOf(RaftServerBadgeTerm("s1", count = 5, readSeq = 42L)),
            ),
            source = RaftVersionedBadgeSource.Http,
            nowMs = now,
        )
        now += 1_000L
        engine.recordLocalLoweringWrite("s1", newLocalCount = 1, readSeq = 50L, isTimeOnlyAction = false, nowMs = now)
        assertIs<ActiveBadgeHold.ReadSeq>(engine.serverState("s1")?.hold)

        now += 500L
        val unknownReadSeq =
            engine.applyFullSnapshot(
                RaftVersionedBadgeSnapshot(
                    computedAt = 2_000L,
                    total = 5,
                    byServer = listOf(RaftServerBadgeTerm("s1", count = 5, readSeq = 0L)),
                ),
                source = RaftVersionedBadgeSource.Http,
                nowMs = now,
            )
        assertTrue(unknownReadSeq.applied)
        assertFalse(unknownReadSeq.readSeqRegressed)
        assertEquals(0, unknownReadSeq.holdsReleased)
        assertEquals(1, unknownReadSeq.heldServerCount)
        assertEquals(1, unknownReadSeq.effectiveTotal)
        assertIs<ActiveBadgeHold.ReadSeq>(engine.serverState("s1")?.hold)
        assertEquals(42L, engine.serverState("s1")?.lastSnapshotReadSeq)

        // A snapshot that has read past the local read releases the hold.
        now += 500L
        val caughtUp =
            engine.applyFullSnapshot(
                RaftVersionedBadgeSnapshot(
                    computedAt = 3_000L,
                    total = 2,
                    byServer = listOf(RaftServerBadgeTerm("s1", count = 2, readSeq = 50L)),
                ),
                source = RaftVersionedBadgeSource.Http,
                nowMs = now,
            )
        assertEquals(42L, assertNotNull(caughtUp.preSnapshot).snapshotReadSeqByServer["s1"])
        assertEquals(1, caughtUp.holdsReleased)
        assertEquals(2, caughtUp.effectiveTotal)
        assertNull(engine.serverState("s1")?.hold)
        assertEquals(50L, engine.serverState("s1")?.lastSnapshotReadSeq)
    }

    @Test
    fun subsequentChannelReadHoldPreservesActiveDoneTimeOnlyHoldAcrossSnapshotAndPersistence() {
        val prefs = MapPreferenceStore()
        var now = 10_000L
        val engine = newEngine(store = prefs, nowProvider = { now }, holdTimeoutMillis = 30_000L)

        // Baseline: server s1 has 3 unread at readSeq = 5.
        engine.applyFullSnapshot(
            RaftVersionedBadgeSnapshot(
                computedAt = 1_000L,
                total = 3,
                byServer = listOf(RaftServerBadgeTerm("s1", count = 3, readSeq = 5L)),
            ),
            source = RaftVersionedBadgeSource.Http,
            nowMs = now,
        )
        assertEquals(3, engine.state.value.effectiveTotal)

        // 1) Done lowers 3 -> 2 at t = 10_000 (arms TimeOnly hold expiring at 40_000).
        engine.recordLocalLoweringWrite(
            serverId = "s1",
            newLocalCount = 2,
            readSeq = null,
            isTimeOnlyAction = true,
            nowMs = now,
        )
        assertEquals(2, engine.state.value.effectiveTotal)

        // 2) Reading another channel lowers 2 -> 1 at t = 12_000 with X-Raft-Read-Seq = 10
        //    (arms ReadSeq hold expiring at 42_000 WITHOUT overwriting the TimeOnly hold).
        now = 12_000L
        engine.recordLocalLoweringWrite(
            serverId = "s1",
            newLocalCount = 1,
            readSeq = 10L,
            isTimeOnlyAction = false,
            nowMs = now,
        )
        assertEquals(1, engine.state.value.effectiveTotal)
        assertEquals(2, engine.serverState("s1")?.holds?.size)
        assertEquals(40_000L, engine.earliestHoldExpiryMillis())

        // Verify persistence round-trip preserves both active holds on s1.
        val restored = newEngine(store = prefs, nowProvider = { now })
        assertEquals(2, restored.serverState("s1")?.holds?.size)
        assertEquals(40_000L, restored.earliestHoldExpiryMillis())
        assertEquals(1, restored.state.value.effectiveTotal)

        // 3) Snapshot arrives at t = 14_000 satisfying ReadSeq (readSeq = 10 >= 10) but computed
        //    before Done landed (count = 2): ReadSeq hold is pruned, TimeOnly hold stays active
        //    and prevents the 1 -> 2 upward bounce!
        now = 14_000L
        val partialCatchUp =
            restored.applyFullSnapshot(
                RaftVersionedBadgeSnapshot(
                    computedAt = 2_000L,
                    total = 2,
                    byServer = listOf(RaftServerBadgeTerm("s1", count = 2, readSeq = 10L)),
                ),
                source = RaftVersionedBadgeSource.Realtime,
                nowMs = now,
            )
        assertEquals(1, partialCatchUp.effectiveTotal)
        assertEquals(1, partialCatchUp.heldServerCount)
        assertEquals(0, partialCatchUp.holdsReleased)
        val remainingHolds = assertNotNull(restored.serverState("s1")).holds
        assertEquals(1, remainingHolds.size)
        assertIs<ActiveBadgeHold.TimeOnly>(remainingHolds.single())

        // Also holds against a single-server push before Done lands.
        now = 15_000L
        val pushBeforeDone =
            restored.applySingleServerTerm(
                RaftSingleServerBadgeTerm("s1", serverBadge = 2, computedAt = 2_500L, readSeq = 10L),
                source = RaftVersionedBadgeSource.Sync,
                nowMs = now,
            )
        assertEquals(1, pushBeforeDone.effectiveServerCount)
        assertEquals(1, pushBeforeDone.heldServerCount)

        // 4) At t = 40_000, the preserved TimeOnly hold expires cleanly.
        now = 40_000L
        val expired = restored.expireHoldsIfDue(nowMs = now)
        assertEquals(listOf(ExpiredBadgeHold(serverId = "s1", ageMs = 30_000L)), expired)
        assertEquals(0, restored.state.value.heldServerCount)
        assertNull(restored.serverState("s1")?.hold)
    }
}
