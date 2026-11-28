package build.raft.app.push

import build.raft.app.data.InMemoryRaftKeyValueStore
import build.raft.app.data.RaftServerBadgeTerm
import build.raft.app.data.RaftVersionedBadgeSnapshot
import build.raft.app.data.RaftVersionedBadgeSource
import build.raft.app.data.RaftVersionedBadgeStore
import build.raft.app.data.VersionedBadgeEngine
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The FCM `type` split of the unified notification contract (slock docs/contracts/notifications.md
 * §4.3) and the device's notifications switch (§3.1): off stops alerts, not retractions or syncs.
 */
class RaftFirebaseMessagingDecisionTest {
    @After
    fun tearDown() {
        RaftVersionedBadgeStore.installEngineForTest(null)
    }

    @Test
    fun eachTypeTakesItsPath() {
        val cases =
            listOf(
                mapOf("type" to "alert") to RaftFcmMessageDecision.Alert,
                // An older server sends no type: its data message is an alert.
                mapOf("serverId" to "s1") to RaftFcmMessageDecision.Alert,
                mapOf("type" to "retract", "serverId" to "s1", "conversationId" to "c1", "throughSeq" to "4") to RaftFcmMessageDecision.Retract,
                mapOf("type" to "sync", "badge" to "3") to RaftFcmMessageDecision.Sync,
                mapOf("type" to "probe", "probeId" to "probe-123") to RaftFcmMessageDecision.Probe,
                mapOf("type" to "something_new") to RaftFcmMessageDecision.DropUnknownType,
            )
        for ((data, expected) in cases) {
            assertEquals(data.toString(), expected, raftFcmMessageDecision(data, alertsEnabled = { true }))
        }
    }

    @Test
    fun switchedOffNotificationsDropAlertsButStillRetractAndSync() {
        var switchRead = false
        val off = {
            switchRead = true
            false
        }
        assertEquals(RaftFcmMessageDecision.DropAlertsDisabled, raftFcmMessageDecision(mapOf("type" to "alert"), off))
        switchRead = false
        assertEquals(RaftFcmMessageDecision.Retract, raftFcmMessageDecision(mapOf("type" to "retract"), off))
        assertEquals(RaftFcmMessageDecision.Sync, raftFcmMessageDecision(mapOf("type" to "sync"), off))
        assertEquals(RaftFcmMessageDecision.Probe, raftFcmMessageDecision(mapOf("type" to "probe", "probeId" to "p-1"), off))
        assertFalse("the switch is read only for an alert", switchRead)
    }

    @Test
    fun inTheForegroundOnlyTheInAppBannerShowsMessages() {
        assertEquals(true, raftFcmAlertSuppressedInForeground("dm", foreground = true))
        assertEquals(true, raftFcmAlertSuppressedInForeground("RAFT_MESSAGE", foreground = true))
        assertEquals(false, raftFcmAlertSuppressedInForeground("dm", foreground = false))
        // No in-app banner for these: the system notification still shows.
        assertEquals(false, raftFcmAlertSuppressedInForeground("reminder", foreground = true))
        assertEquals(false, raftFcmAlertSuppressedInForeground("test", foreground = true))
    }

    @Test
    fun versionedPushBadgeResolutionDropsStaleRespectsHoldsAndFallsBackForLegacy() {
        val now = 10_000L
        val engine = VersionedBadgeEngine(InMemoryRaftKeyValueStore(), nowEpochMillis = { now })
        RaftVersionedBadgeStore.installEngineForTest(engine)

        // Seed full snapshot: s1 = 4, s2 = 3 (total = 7).
        RaftVersionedBadgeStore.applyFullSnapshot(
            RaftVersionedBadgeSnapshot(
                computedAt = 2_000L,
                total = 7,
                byServer =
                    listOf(
                        RaftServerBadgeTerm("s1", count = 4, readSeq = 5L),
                        RaftServerBadgeTerm("s2", count = 3, readSeq = 1L),
                    ),
            ),
            source = RaftVersionedBadgeSource.Http,
            nowMs = now,
        )

        // Newer sync on s1 updates s1 to 1 -> effectiveServerBadge = 1, telemetryTotalBadge = 4 (1 + 3).
        val freshSync =
            resolveAndroidFcmPushBadge(
                data =
                    mapOf(
                        "type" to "sync",
                        "serverId" to "s1",
                        "serverBadge" to "1",
                        "computedAt" to "3000",
                        "readSeq" to "6",
                        "badge" to "99",
                    ),
                source = RaftVersionedBadgeSource.Sync,
            )
        assertTrue(freshSync.shouldApplyBadge)
        assertTrue(freshSync.usedVersionedStore)
        assertEquals("s1", freshSync.serverId)
        assertEquals(1, freshSync.effectiveServerBadge)
        assertEquals(4, freshSync.telemetryTotalBadge)

        // Stale alert on s1 (computedAt = 2500 < 3000) is dropped; badge updates must be suppressed.
        val staleAlert =
            resolveAndroidFcmPushBadge(
                data =
                    mapOf(
                        "type" to "alert",
                        "serverId" to "s1",
                        "serverBadge" to "8",
                        "computedAt" to "2500",
                        "readSeq" to "5",
                        "badge" to "11",
                    ),
                source = RaftVersionedBadgeSource.Alert,
            )
        assertFalse(staleAlert.shouldApplyBadge)
        assertTrue(staleAlert.usedVersionedStore)
        assertNull(staleAlert.effectiveServerBadge)
        assertNull(staleAlert.telemetryTotalBadge)

        // Local ReadSeq hold on s1 (count = 0, targetReadSeq = 10) keeps effectiveServerBadge = 0
        // against a newer-computedAt push whose readSeq = 8 is still lagging.
        RaftVersionedBadgeStore.recordLocalLoweringWrite(
            serverId = "s1",
            newLocalCount = 0,
            readSeq = 10L,
            isTimeOnlyAction = false,
            nowMs = now,
        )
        val heldRetract =
            resolveAndroidFcmPushBadge(
                data =
                    mapOf(
                        "type" to "retract",
                        "serverId" to "s1",
                        "serverBadge" to "2",
                        "computedAt" to "4000",
                        "readSeq" to "8",
                        "badge" to "5",
                    ),
                source = RaftVersionedBadgeSource.Retract,
            )
        assertTrue(heldRetract.shouldApplyBadge)
        assertEquals(0, heldRetract.effectiveServerBadge)
        assertEquals(3, heldRetract.telemetryTotalBadge)

        // Legacy server without computedAt falls back to raw serverBadge + badge unchanged.
        val legacy =
            resolveAndroidFcmPushBadge(
                data = mapOf("type" to "sync", "serverId" to "s1", "serverBadge" to "6", "badge" to "9"),
                source = RaftVersionedBadgeSource.Sync,
            )
        assertTrue(legacy.shouldApplyBadge)
        assertFalse(legacy.usedVersionedStore)
        assertEquals(6, legacy.effectiveServerBadge)
        assertEquals(9, legacy.telemetryTotalBadge)
    }
}
