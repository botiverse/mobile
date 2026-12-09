package build.raft.app

import build.raft.app.SharedThreadStoreTest.Companion.basePayload
import build.raft.app.SharedThreadStoreTest.Companion.sampleSession
import build.raft.app.SharedThreadStoreTest.FakeThreadApi
import build.raft.app.SharedThreadStoreTestFakes.FakeConversationRepository
import build.raft.app.SharedThreadStoreTestFixtures.cachePayloadForTest
import build.raft.app.SharedThreadStoreTestFixtures.contentPayload
import build.raft.app.SharedThreadStoreTestFixtures.joinedHomeSnapshot
import build.raft.app.SharedThreadStoreTestFixtures.unjoinedHomeSnapshot
import build.raft.app.data.DataResult
import build.raft.app.data.HomeSnapshot
import build.raft.app.data.HomeSnapshotLookup
import build.raft.app.data.InMemoryRaftAuthSessionStore
import build.raft.app.data.PermissionBlocker
import build.raft.app.data.SharedHomeContentState
import build.raft.app.data.SharedHomeState
import build.raft.app.data.ThreadSnapshot
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.thread.InitialConversationAccessHint
import build.raft.app.thread.SharedThreadIntent
import build.raft.app.thread.SharedThreadStore
import build.raft.app.thread.ThreadAccessResolution
import build.raft.app.thread.resolveInitialConversationAccessHint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/**
 * #proj-mobile:#603: a Channel / DM opened from its live Home row commits its first content frame
 * with that row's write authority, as #6595 does for reply threads, instead of waiting for the
 * initial Home lookup to commit it a moment later (mid slide). The canonical load still decides:
 * NoPermission closes the composer.
 */
class ThreadChannelInitialAccessSeedTest {
    private fun liveHome(snapshot: HomeSnapshot = joinedHomeSnapshot(), durable: Boolean = false): SharedHomeState =
        SharedHomeState(
            content =
                SharedHomeContentState.Content(
                    snapshot = snapshot,
                    session = sampleSession(),
                    isDurableIdentityCache = durable,
                )
        )

    @Test
    fun theHintComesOnlyFromTheLiveHomeOfTheSameServer() {
        val channel = basePayload()
        assertNotNull(resolveInitialConversationAccessHint(channel, liveHome(), expectedServerId = "server-1"))
        assertNull(
            resolveInitialConversationAccessHint(channel, liveHome(durable = true), expectedServerId = "server-1"),
            "the durable identity cache restored before the first Home request is not live",
        )
        assertNull(
            resolveInitialConversationAccessHint(channel, liveHome(), expectedServerId = "server-2"),
            "another server's Home never seeds this page",
        )
        assertNull(resolveInitialConversationAccessHint(channel, liveHome(), expectedServerId = null))
        assertNull(
            resolveInitialConversationAccessHint(channel, liveHome(unjoinedHomeSnapshot()), expectedServerId = "server-1"),
            "an unjoined / read-only row seeds nothing",
        )
        val otherServerSnapshot =
            joinedHomeSnapshot().copy(server = ServerSummary(id = ServerId("server-2"), name = "Other"))
        assertNull(
            resolveInitialConversationAccessHint(channel, liveHome(otherServerSnapshot), expectedServerId = "server-1"),
            "a Home still showing another server is not this server's row",
        )
        val reply =
            channel.copy(surfaceKind = RaftThreadSurfaceKind.ReplyThread, parentChannelId = "channel-1", parentMessageId = "m1")
        assertNull(resolveInitialConversationAccessHint(reply, liveHome(), expectedServerId = "server-1"))
    }

    private class Opened(val store: SharedThreadStore, val scope: CoroutineScope, val repository: FakeConversationRepository)

    private fun kotlinx.coroutines.test.TestScope.openChannel(
        hint: InitialConversationAccessHint?,
        canonical: DataResult<ThreadSnapshot> = DataResult.Content(SharedThreadStoreTest.threadSnapshot(body = "network body")),
    ): Opened {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val neverCompletingHome = CompletableDeferred<HomeSnapshotLookup?>()
        val repository =
            FakeConversationRepository(threadResult = canonical).apply {
                getThreadStarted = CompletableDeferred()
                releaseGetThread = CompletableDeferred()
            }
        val dataSource =
            testSharedThreadDataSource(
                storeScope = backgroundScope,
                networkApi = FakeThreadApi(failChannelMessages = true),
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                conversationRepository = repository,
                // The initial Home lookup never answers: only the seed can grant access here.
                homeSnapshotLookupProvider = { neverCompletingHome.await() },
            )
        dataSource.cachePayloadForTest(contentPayload("cached channel"))
        val store =
            SharedThreadStore(
                dataSource = dataSource,
                scope = scope,
                initialAccessLookupDeadline = { CompletableDeferred<Unit>().await() },
            )
        store.dispatch(SharedThreadIntent.Start(basePayload(), initialConversationAccessHint = hint))
        return Opened(store, scope, repository)
    }

    private fun hint(serverId: String = "server-1"): InitialConversationAccessHint =
        assertNotNull(resolveInitialConversationAccessHint(basePayload(), liveHome(), expectedServerId = "server-1"))
            .copy(serverId = serverId)

    @Test
    fun aSeededChannelCommitsItsFirstContentFrameWritable() = runTest {
        val opened = openChannel(hint())
        runCurrent()
        val state = opened.store.state.value
        assertEquals("content", state.payload.status, "state=$state")
        assertEquals(ThreadAccessResolution.Resolved, state.accessResolution, "state=$state")
        assertTrue(state.writeActionsEnabled, "state=$state")
        assertTrue(state.payload.joined, "state=$state")
        assertTrue(state.payload.composer.enabled, "state=$state")
        assertFalse(state.canonicalAccessResolved, "the canonical load still decides; state=$state")
        opened.scope.cancel()
    }

    @Test
    fun withoutTheSeedTheFirstContentFrameWaitsForTheHomeLookup() = runTest {
        val opened = openChannel(hint = null)
        runCurrent()
        val state = opened.store.state.value
        assertEquals("content", state.payload.status, "state=$state")
        assertFalse(state.writeActionsEnabled, "state=$state")
        opened.scope.cancel()
    }

    @Test
    fun aHintForAnotherServerSeedsNothing() = runTest {
        val opened = openChannel(hint(serverId = "server-2"))
        runCurrent()
        assertFalse(opened.store.state.value.writeActionsEnabled, "state=${opened.store.state.value}")
        opened.scope.cancel()
    }

    @Test
    fun aCanonicalNoPermissionClosesTheSeededComposer() = runTest {
        val opened =
            openChannel(
                hint(),
                canonical = DataResult.NoPermission(PermissionBlocker(code = "channel_forbidden")),
            )
        runCurrent()
        assertTrue(opened.store.state.value.writeActionsEnabled, "seeded; state=${opened.store.state.value}")

        opened.repository.releaseGetThread?.complete(Unit)
        advanceTimeBy(50)
        runCurrent()
        val revoked = opened.store.state.value
        assertEquals(ThreadAccessResolution.NoPermission, revoked.accessResolution, "state=$revoked")
        assertFalse(revoked.writeActionsEnabled, "state=$revoked")
        assertFalse(revoked.payload.composer.enabled, "state=$revoked")
        opened.scope.cancel()
    }
}
