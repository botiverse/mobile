package build.raft.app.data.realtime

import build.raft.app.data.InMemoryRaftKeyValueStore
import build.raft.app.model.ChannelId
import build.raft.app.model.Heartbeat
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.Message
import build.raft.app.model.MessageId
import build.raft.app.model.MessageNew
import build.raft.app.model.ServerId
import build.raft.app.model.SyncResumeResponse
import build.raft.app.model.ThreadId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RealtimeCursorPolicyTest {
    @Test
    fun heartbeatOnlyUpdatesServerMaxSeq() {
        val state = RealtimeCursorPolicy.fromAppliedSeq(41)

        val update = RealtimeCursorPolicy.updateFromEvent(state, Heartbeat(seq = 44))

        assertEquals(41L, update.state.appliedLastSeq)
        assertEquals(44L, update.state.serverMaxSeq)
        assertEquals(41L, update.state.resumeLastSeq)
        assertTrue(update.serverAhead)
    }

    @Test
    fun appliedEventsAdvanceResumeSeq() {
        val afterMessage =
            RealtimeCursorPolicy.updateFromEvent(
                RealtimeCursorPolicy.fromAppliedSeq(41),
                MessageNew(message(seq = 42))
            ).state

        val afterResume =
            RealtimeCursorPolicy.updateFromEvent(
                afterMessage,
                SyncResumeResponse(messages = emptyList(), currentSeq = 45, hasMore = false)
            ).state

        assertEquals(45L, afterResume.appliedLastSeq)
        assertEquals(45L, afterResume.serverMaxSeq)
        assertEquals(45L, afterResume.resumeLastSeq)
    }

    @Test
    fun visibleGapRequestUsesVisibleStreamSeq() {
        val request =
            RealtimeVisibleStreamGapPolicy.syncRequest(
                channelId = ChannelId("channel-1"),
                visibleMaxSeq = 10,
                serverSeq = 90
            )

        assertEquals(ChannelId("channel-1"), request?.channelId)
        assertEquals(10L, request?.sinceSeq)
        assertEquals(90L, request?.serverSeq)
    }

    @Test
    fun namedVisibleStreamCursorIgnoresGlobalAppliedSeq() {
        val sinceSeq =
            RealtimeCursorPolicy.visibleStreamSinceSeq(
                visibleMaxSeq = 10,
                globalAppliedSeq = 90
            )

        assertEquals(10L, sinceSeq)
        assertTrue(
            RealtimeCursorPolicy.shouldSyncVisibleStream(
                channelId = ChannelId("channel-1"),
                visibleMaxSeq = sinceSeq,
                serverSeq = 90
            )
        )
    }

    @Test
    fun appliedSeqCursorPersistsPerServerAndNeverRegresses() {
        val store = RealtimeAppliedSeqCursorStore(InMemoryRaftKeyValueStore())
        val serverOne = ServerId("server-1")
        val serverTwo = ServerId("server-2")

        store.saveAppliedLastSeq(serverOne, 42)
        store.saveAppliedLastSeq(serverOne, 41)
        store.saveAppliedLastSeq(serverTwo, 7)

        assertEquals(42L, store.readAppliedLastSeq(serverOne))
        assertEquals(7L, store.readAppliedLastSeq(serverTwo))
    }

    @Test
    fun appliedSeqCursorResetsIntoNewEpochPerServer() {
        val store = RealtimeAppliedSeqCursorStore(InMemoryRaftKeyValueStore())
        val serverOne = ServerId("server-1")
        val serverTwo = ServerId("server-2")

        store.saveAppliedLastSeq(serverOne, 42)
        store.saveAppliedLastSeq(serverTwo, 9)
        val nextEpoch = store.reset(serverOne)

        assertEquals(nextEpoch, store.currentEpoch(serverOne))
        assertEquals(0L, store.readAppliedLastSeq(serverOne))
        store.saveAppliedLastSeq(serverOne, 5)
        assertEquals(5L, store.readAppliedLastSeq(serverOne, nextEpoch))
        assertEquals(42L, store.readAppliedLastSeq(serverOne, DefaultMessageSeqEpoch))
        assertEquals(9L, store.readAppliedLastSeq(serverTwo))
    }

    @Test
    fun appliedSeqCursorCanReadLegacyDefaultEpochKey() {
        val keyValueStore = InMemoryRaftKeyValueStore()
        val store = RealtimeAppliedSeqCursorStore(keyValueStore)
        val serverId = ServerId("server-1")
        keyValueStore.putString("realtime.cursor.appliedLastSeq.server-1", "42")

        assertEquals(42L, store.readAppliedLastSeq(serverId))
        store.saveAppliedLastSeq(serverId, 43)
        assertEquals("43", keyValueStore.getString("realtime.cursor.appliedLastSeq.server-1"))
        assertEquals(43L, store.readAppliedLastSeq(serverId, DefaultMessageSeqEpoch))
    }

    @Test
    fun rebaselineDropsInMemoryWatermarkAndAdvancesEpoch() {
        val state = RealtimeCursorPolicy.fromAppliedSeq(42, epoch = "epoch-a")

        val update = RealtimeCursorPolicy.rebaseline(state, nextEpoch = "epoch-b")

        assertEquals(0L, update.state.appliedLastSeq)
        assertEquals(0L, update.state.serverMaxSeq)
        assertEquals("epoch-b", update.state.epoch)
        assertTrue(update.rebaselineRequired)
    }

    @Test
    fun sameServerReconnectKeepsTheAppliedSeqAsResumeCursorInANewEpoch() {
        val state =
            RealtimeCursorPolicy.updateFromEvent(
                RealtimeCursorPolicy.fromAppliedSeq(89, epoch = "epoch-a"),
                Heartbeat(seq = 95),
            ).state

        val plan = RealtimeCursorPolicy.reconnect(state, nextEpoch = "epoch-b", sameServer = true)

        assertEquals(89L, plan.resumeLastSeq)
        assertEquals(89L, plan.state.resumeLastSeq)
        assertEquals("epoch-b", plan.state.epoch)
        assertFalse(plan.catchUpRequired)
    }

    @Test
    fun reconnectWithoutAResumableSeqRebaselinesAndRequiresCatchUp() {
        data class Case(val name: String, val appliedSeq: Long, val sameServer: Boolean)
        listOf(
            Case("other server: its seqs below 89 would be skipped", appliedSeq = 89, sameServer = false),
            Case("same server, nothing applied yet", appliedSeq = 0, sameServer = true),
        ).forEach { case ->
            val state = RealtimeCursorPolicy.fromAppliedSeq(case.appliedSeq, epoch = "epoch-a")

            val plan = RealtimeCursorPolicy.reconnect(state, nextEpoch = "epoch-b", sameServer = case.sameServer)

            assertEquals(0L, plan.resumeLastSeq, case.name)
            assertEquals(RealtimeCursorPolicy.fromAppliedSeq(0L, epoch = "epoch-b"), plan.state, case.name)
            assertTrue(plan.catchUpRequired, case.name)
        }
    }

    @Test
    fun heartbeatSyncRequestSkipsCaughtUpScopeAndFallsBackAfterFiveMinutes() {
        val lastFallbackAtMs = mutableMapOf<String, Long>()
        val channelId = ChannelId("channel-1")

        // Server seq moved ahead due to another channel, but this visible scope is caught up.
        assertNull(
            RealtimeVisibleStreamGapPolicy.heartbeatSyncRequest(
                channelId = channelId,
                visibleMaxSeq = 50L,
                serverSeq = 120L,
                scopeSeqs = mapOf("channel-1" to 50L),
                nowEpochMillis = 1_000L,
                lastFallbackAtMs = lastFallbackAtMs,
            )
        )
        // Before 5 minutes, still skipped.
        assertNull(
            RealtimeVisibleStreamGapPolicy.heartbeatSyncRequest(
                channelId = channelId,
                visibleMaxSeq = 50L,
                serverSeq = 130L,
                scopeSeqs = mapOf("channel-1" to 50L),
                nowEpochMillis = 1_000L + HEARTBEAT_SCOPE_FALLBACK_INTERVAL_MS - 1L,
                lastFallbackAtMs = lastFallbackAtMs,
            )
        )
        // At >= 5 minutes with serverSeq > visibleMaxSeq, periodic fallback fires.
        val fallback =
            assertNotNull(
                RealtimeVisibleStreamGapPolicy.heartbeatSyncRequest(
                    channelId = channelId,
                    visibleMaxSeq = 50L,
                    serverSeq = 130L,
                    scopeSeqs = mapOf("channel-1" to 50L),
                    nowEpochMillis = 1_000L + HEARTBEAT_SCOPE_FALLBACK_INTERVAL_MS,
                    lastFallbackAtMs = lastFallbackAtMs,
                )
            )
        assertEquals(130L, fallback.serverSeq)

        // When scopeSeq advances beyond visibleMaxSeq, sync fires immediately regardless of fallback timer.
        val scopeAhead =
            assertNotNull(
                RealtimeVisibleStreamGapPolicy.heartbeatSyncRequest(
                    channelId = channelId,
                    visibleMaxSeq = 50L,
                    serverSeq = 140L,
                    scopeSeqs = mapOf("channel-1" to 55L),
                    nowEpochMillis = 1_000L + HEARTBEAT_SCOPE_FALLBACK_INTERVAL_MS + 100L,
                    lastFallbackAtMs = lastFallbackAtMs,
                )
            )
        assertEquals(55L, scopeAhead.serverSeq)

        // Missing scope key or null scopeSeqs fails safe to server-wide seq.
        assertNotNull(
            RealtimeVisibleStreamGapPolicy.heartbeatSyncRequest(
                channelId = channelId,
                visibleMaxSeq = 50L,
                serverSeq = 145L,
                scopeSeqs = emptyMap(),
                nowEpochMillis = 2_000L + HEARTBEAT_SCOPE_FALLBACK_INTERVAL_MS,
                lastFallbackAtMs = lastFallbackAtMs,
            )
        )
        assertNotNull(
            RealtimeVisibleStreamGapPolicy.heartbeatSyncRequest(
                channelId = channelId,
                visibleMaxSeq = 50L,
                serverSeq = 145L,
                scopeSeqs = null,
                nowEpochMillis = 2_000L + HEARTBEAT_SCOPE_FALLBACK_INTERVAL_MS,
                lastFallbackAtMs = lastFallbackAtMs,
            )
        )
    }

    @Test
    fun normalizeHeartbeatScopeChannelIdsDeduplicatesAndCapsAtTwelve() {
        val raw =
            listOf(" ch-1 ", "", "   ", "ch-1", "x".repeat(129)) +
                (2..15).map { "ch-$it" }
        val normalized = normalizeHeartbeatScopeChannelIds(raw)
        assertEquals(RealtimeSocketEvents.HeartbeatScopesMaxIds, normalized.size)
        assertEquals(listOf("ch-1") + (2..12).map { "ch-$it" }, normalized)
    }

    private fun message(seq: Long): Message =
        Message(
            id = MessageId("message-$seq"),
            threadId = ThreadId("thread-1"),
            channelId = ChannelId("channel-1"),
            seq = seq,
            author =
                MemberProfile(
                    id = MemberId("member-1"),
                    displayName = "Member One",
                    handle = "member-one",
                    kind = MemberKind.Human
                ),
            timestampLabel = "12:00",
            body = "Message $seq"
        )
}
