package build.raft.app.data

import build.raft.app.model.ChannelId
import build.raft.app.model.MessageId
import build.raft.app.model.ServerId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * `#triage:#823` (botiverse/slock #18914 / #18915) in the Activity store: Done writes go through
 * the server's queue, at most 3 in flight; a queued row stays held until its write is sent; a
 * write queued before an account switch is never sent.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedActivityStoreDoneWriteQueueTest {

    @Test
    fun fourthDoneWaitsUntilOneOfTheFirstThreeFinishes() = runTest {
        val inbox = GatedDoneInbox(snapshot(rows(4)))
        val gates = (1..4).associateWith { inbox.gateDone(ChannelId("channel-$it")) }
        val store = queueStore(inbox)
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        val pressed = store.state.value.items
        pressed.forEach { store.dispatch(SharedActivityIntent.MarkDone(it)) }
        runCurrent()

        assertEquals(emptyList(), store.state.value.items, "every row leaves the list at once")
        assertEquals((1..3).map { ChannelId("channel-$it") }, inbox.doneChannelIds, "at most 3 in flight")

        gates.getValue(2).complete(DataResult.Content(InboxDoneResult(ChannelId("channel-2"))))
        runCurrent()
        assertEquals((1..4).map { ChannelId("channel-$it") }, inbox.doneChannelIds, "the 4th is sent when one finished")
        assertFalse("channel:channel-4" in store.state.value.items.map { it.key })
    }

    @Test
    fun aQueuedRowStaysHeldPastTheCapUntilItsWriteIsSent() = runTest {
        val inbox = GatedDoneInbox(snapshot(rows(4)))
        val gates = (1..3).associateWith { inbox.gateDone(ChannelId("channel-$it")) }
        val store = queueStore(inbox)
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        store.state.value.items.forEach { store.dispatch(SharedActivityIntent.MarkDone(it)) }
        runCurrent()
        assertEquals(3, inbox.doneChannelIds.size)

        // Far past every hold's cap from the press: the queued row has no deadline yet.
        advanceTimeBy(10 * ActivityLocalMutationHoldMillis)
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()
        assertFalse("channel:channel-4" in store.state.value.items.map { it.key }, "a row whose write waits stays held")

        gates.getValue(1).complete(DataResult.Content(InboxDoneResult(ChannelId("channel-1"))))
        runCurrent()
        assertTrue(ChannelId("channel-4") in inbox.doneChannelIds)
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()
        assertFalse("channel:channel-4" in store.state.value.items.map { it.key }, "its cap runs from the send")
    }

    @Test
    fun aDoneQueuedBeforeAnAccountSwitchIsNeverSent() = runTest {
        val auth = InMemoryRaftAuthSessionStore(sampleSession())
        val inbox = GatedDoneInbox(snapshot(rows(4)))
        val gates = (1..3).associateWith { inbox.gateDone(ChannelId("channel-$it")) }
        val logs = mutableListOf<String>()
        val store = queueStore(inbox, authStore = auth, diagnosticsLogger = { logs += it })
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        store.state.value.items.forEach { store.dispatch(SharedActivityIntent.MarkDone(it)) }
        runCurrent()
        assertEquals(3, inbox.doneChannelIds.size)

        auth.saveSession(sampleSession(userId = "user-2"))
        gates.getValue(1).complete(DataResult.Content(InboxDoneResult(ChannelId("channel-1"))))
        runCurrent()

        assertFalse(ChannelId("channel-4") in inbox.doneChannelIds, "pressed as user-1, never sent as user-2")
        assertTrue(logs.any { it.startsWith("activity_mark_done result=not_sent reason=writer_changed") })
    }

    private fun TestScope.queueStore(
        inbox: GatedDoneInbox,
        authStore: RaftAuthSessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
        diagnosticsLogger: (String) -> Unit = {},
    ): SharedActivityStore =
        activityStore(
            scope = backgroundScope,
            inboxRepository = inbox,
            authStore = authStore,
            diagnosticsLogger = diagnosticsLogger,
        )

    private fun rows(count: Int): List<InboxItem> =
        (1..count).map { n ->
            activityItem("channel-$n")
                .copy(readStateLatestActivitySeq = "1$n", latestActivityMessageId = MessageId("latest-channel-$n"))
        }

    /** Serves the same rows on every load; a gated channel's Done answers when its gate does. */
    private class GatedDoneInbox(private val serving: InboxSnapshot) : InboxRepository {
        val doneChannelIds = mutableListOf<ChannelId>()
        private val doneGates = mutableMapOf<ChannelId, CompletableDeferred<DataResult<InboxDoneResult>>>()

        fun gateDone(channelId: ChannelId): CompletableDeferred<DataResult<InboxDoneResult>> =
            CompletableDeferred<DataResult<InboxDoneResult>>().also { doneGates[channelId] = it }

        override suspend fun loadInitial(serverId: ServerId, filter: InboxFilter, limit: Int): DataResult<InboxSnapshot> =
            DataResult.Content(serving.copy(server = serving.server.copy(id = serverId)))

        override suspend fun loadMore(serverId: ServerId, filter: InboxFilter, offset: Int, limit: Int): DataResult<InboxSnapshot> =
            DataResult.Empty(EmptyReason.NoInboxItems)

        override suspend fun markDone(channelId: ChannelId, frontier: InboxDoneFrontier): DataResult<InboxDoneResult> {
            doneChannelIds += channelId
            doneGates[channelId]?.let { return it.await() }
            return DataResult.Content(InboxDoneResult(channelId))
        }
    }
}
