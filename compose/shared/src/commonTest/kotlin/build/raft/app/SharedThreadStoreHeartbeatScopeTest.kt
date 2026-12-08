package build.raft.app

import build.raft.app.SharedThreadStoreTest.Companion.basePayload
import build.raft.app.SharedThreadStoreTest.Companion.sampleSession
import build.raft.app.SharedThreadStoreTest.FakeThreadApi
import build.raft.app.SharedThreadStoreTestFakes.FakeConversationRepository
import build.raft.app.data.InMemoryRaftAuthSessionStore
import build.raft.app.data.realtime.HEARTBEAT_SCOPE_FALLBACK_INTERVAL_MS
import build.raft.app.thread.SharedThreadIntent
import build.raft.app.thread.SharedThreadStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest

/**
 * Verifies per-visible-scope heartbeat gap suppression and 5-minute periodic fallback
 * (`botiverse/slock #18418`) end-to-end through [SharedThreadStore].
 */
class SharedThreadStoreHeartbeatScopeTest {
    @Test
    fun heartbeatWithCaughtUpScopeSeqSkipsSyncUntilScopeAdvancesOrFallbackIntervalElapses() = runTest {
        val scopeJob = SupervisorJob()
        val scope = CoroutineScope(coroutineContext + scopeJob)
        val repository = FakeConversationRepository()
        val dataSource =
            testSharedThreadDataSource(
                storeScope = scope,
                networkApi = FakeThreadApi(),
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                conversationRepository = repository,
            )
        var nowMs = 1_000_000L
        val store =
            SharedThreadStore(
                dataSource = dataSource,
                scope = scope,
                freshnessNowMillis = { nowMs },
            )
        val initialPayload = basePayload().copy(canLoadMoreAfter = false)
        store.accept(SharedThreadIntent.Start(initialPayload))
        val loadedPayload = store.state.value.payload
        val visibleMaxSeq = loadedPayload.messages.mapNotNull { it.seq }.maxOrNull() ?: 0L
        assertTrue(visibleMaxSeq > 0L, "expected loaded thread snapshot to contain sequenced messages")
        val scopeId = loadedPayload.sourceThreadId ?: loadedPayload.streamChannelId ?: error("missing scope id")

        // Server-wide seq moved ahead (another channel posted), but this visible scope is still at visibleMaxSeq.
        store.accept(
            SharedThreadIntent.RecoverRealtimeGap(
                serverSeq = visibleMaxSeq + 50L,
                scopeSeqs = mapOf(scopeId to visibleMaxSeq),
            )
        )
        delay(20)
        assertEquals(0, repository.latestRequests.size, "caught-up visible scope must skip heartbeat sync")

        // Advance clock just under 5 minutes: still skipped.
        nowMs += HEARTBEAT_SCOPE_FALLBACK_INTERVAL_MS - 1L
        store.accept(
            SharedThreadIntent.RecoverRealtimeGap(
                serverSeq = visibleMaxSeq + 60L,
                scopeSeqs = mapOf(scopeId to visibleMaxSeq),
            )
        )
        delay(20)
        assertEquals(0, repository.latestRequests.size, "must still skip before 5-minute fallback elapses")

        // Advance clock to 5-minute fallback threshold: periodic self-heal sync runs once.
        nowMs += 1L
        store.accept(
            SharedThreadIntent.RecoverRealtimeGap(
                serverSeq = visibleMaxSeq + 60L,
                scopeSeqs = mapOf(scopeId to visibleMaxSeq),
            )
        )
        delay(20)
        assertEquals(1, repository.latestRequests.size, "5-minute fallback must trigger catch-up")

        // Immediately afterwards, when scopeSeq itself advances, sync triggers immediately without waiting 5m.
        nowMs += 1_000L
        store.accept(
            SharedThreadIntent.RecoverRealtimeGap(
                serverSeq = visibleMaxSeq + 70L,
                scopeSeqs = mapOf(scopeId to visibleMaxSeq + 5L),
            )
        )
        delay(20)
        assertEquals(2, repository.latestRequests.size, "scopeSeq > visibleMaxSeq must sync immediately")

        // Missing scope key in scopeSeqs fails safe to server-wide seq check.
        nowMs += 1_000L
        store.accept(
            SharedThreadIntent.RecoverRealtimeGap(
                serverSeq = visibleMaxSeq + 80L,
                scopeSeqs = mapOf("other-channel" to visibleMaxSeq + 80L),
            )
        )
        delay(20)
        assertEquals(3, repository.latestRequests.size, "missing scope key must fail safe and sync")

        scopeJob.cancelAndJoin()
    }
}
