package build.raft.app

import build.raft.app.data.RaftCachedSystemTimeZone
import build.raft.app.data.RaftTimeZoneRuntime
import build.raft.app.data.invalidateCachedSystemTimeZone
import build.raft.app.data.resolveEffectiveRaftTimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TimeZoneContext

class RaftDatetimeFoundationTest {
    @Test
    fun newZoneOwnerUsesFreshWholeMinutesAndFallsBackExplicitly() {
        var offset: Int? = -300
        val owner =
            raftTestDatetimeFoundationOwner(
                localOffsetMinutesAt = { offset },
            )

        assertEquals(-300, owner.localOffsetMinutesAt(epochMillis = 0L, legacyOffsetMinutes = 480))
        offset = 60
        assertEquals(60, owner.localOffsetMinutesAt(epochMillis = 1L, legacyOffsetMinutes = 480))
        offset = null
        assertEquals(480, owner.localOffsetMinutesAt(epochMillis = 2L, legacyOffsetMinutes = 480))
    }

    @Test
    fun knownDstBoundaryIsEvaluatedAtEachInstantInsteadOfCachingAnOffset() {
        // America/New_York switches from UTC-05:00 to UTC-04:00 at
        // 2026-03-08T07:00:00Z. The fake owns only the rules; the Mobile owner
        // contract under test is that each requested instant is re-evaluated.
        val beforeDst = 1_772_953_199_000L
        val afterDst = 1_772_953_201_000L
        val owner =
            raftTestDatetimeFoundationOwner(
                localOffsetMinutesAt = { epochMillis ->
                    if (epochMillis < afterDst) -300 else -240
                },
            )

        assertEquals(-300, owner.localOffsetMinutesAt(beforeDst, legacyOffsetMinutes = 0))
        assertEquals(-240, owner.localOffsetMinutesAt(afterDst, legacyOffsetMinutes = 0))
    }

    @Test
    fun cachedSystemTimeZoneReusesWithinTtlExpiresAfterTtlAndInvalidatesImmediatelyOnOsChange() {
        val timeSource = TestTimeSource()
        var reads = 0
        var simulatedZone = TimeZoneContext.System.get("America/Los_Angeles")
        var osChangeCallback: (() -> Unit)? = null
        val cache =
            RaftCachedSystemTimeZone(
                ttl = 2.seconds,
                timeSource = timeSource,
                ensureObserver = { cb -> osChangeCallback = cb },
                readSystemTimeZone = {
                    reads += 1
                    simulatedZone
                },
            )

        assertEquals("America/Los_Angeles", cache.current().id)
        assertEquals(1, reads)

        // Repeated reads within the 2s TTL hit the cache without querying the OS.
        timeSource += 1.seconds
        simulatedZone = TimeZoneContext.System.get("Asia/Tokyo")
        assertEquals("America/Los_Angeles", cache.current().id)
        assertEquals(1, reads)

        // OS timezone change notification invalidates immediately even within TTL.
        osChangeCallback?.invoke()
        assertEquals("Asia/Tokyo", cache.current().id)
        assertEquals(2, reads)

        // Advancing past the TTL forces a fresh OS read.
        simulatedZone = TimeZoneContext.System.get("Europe/London")
        timeSource += 2.seconds
        assertEquals("Europe/London", cache.current().id)
        assertEquals(3, reads)

        // Explicit invalidate() forces immediate re-read.
        simulatedZone = TimeZone.UTC
        cache.invalidate()
        assertEquals("UTC", cache.current().id)
        assertEquals(4, reads)
    }

    @Test
    fun preferredTimeZoneOverrideAppliesImmediatelyWithoutWaitingForSystemZoneTtl() {
        RaftTimeZoneRuntime.resetForTest()
        try {
            val systemZone = resolveEffectiveRaftTimeZone()
            RaftTimeZoneRuntime.update("America/New_York")
            assertEquals("America/New_York", resolveEffectiveRaftTimeZone().id)

            RaftTimeZoneRuntime.update("Asia/Shanghai")
            assertEquals("Asia/Shanghai", resolveEffectiveRaftTimeZone().id)

            RaftTimeZoneRuntime.update(null)
            invalidateCachedSystemTimeZone()
            assertEquals(systemZone.id, resolveEffectiveRaftTimeZone().id)
        } finally {
            RaftTimeZoneRuntime.resetForTest()
        }
    }
}
