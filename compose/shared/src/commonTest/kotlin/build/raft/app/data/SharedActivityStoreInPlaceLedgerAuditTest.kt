package build.raft.app.data

import build.raft.app.data.realtime.PerReceiverReadStateCheckpoint
import build.raft.app.data.realtime.PerReceiverStateVersionStore
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.MessageId
import build.raft.app.model.MessageNew
import build.raft.app.model.ServerId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * #raft-architecture:#67, class B (`mobile_inbox_inplace_v0` audit only, no product change). The drift checks judge
 * the served row as the ledger adjudicates it (web inboxStore.ts:1850-1909): a newer accepted read that covers the
 * served row's latest activity makes its unread 0, as the store keeps it, so a read the server's view has not taken
 * yet is not counted as a conflict. And the patch records `read_on_arrival=1` when the conversation was read as the
 * message arrived (`sel` is worked out when the check is emitted).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedActivityStoreInPlaceLedgerAuditTest {
    private class Fixture(
        val store: SharedActivityStore,
        val versions: PerReceiverStateVersionStore,
        val checks: MutableList<ActivityInPlaceCheck>,
    )

    private fun TestScope.loadedStore(lists: List<List<InboxItem>>): Fixture {
        val versions = PerReceiverStateVersionStore(InMemoryRaftKeyValueStore())
        val checks = mutableListOf<ActivityInPlaceCheck>()
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = FakeInboxRepository(initialSnapshots = lists.map(::snapshot)),
                perReceiverStateVersionStore = versions,
                realtimeBackgroundRefreshIntervalMillis = ActivityRealtimeBackgroundRefreshIntervalMillis,
                nowMillis = { testScheduler.currentTime },
                inboxInPlaceEnabled = { true },
                inboxRowPositionEnabled = { true },
                conversationsReadOnSight = { setOf("channel-1") },
                inPlaceCheckSink = { _, check -> checks += check },
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        return Fixture(store, versions, checks)
    }

    private val row10 = activityItem("channel-1").copy(latestActivitySeq = "10", readStateLatestActivitySeq = "10")

    /** The row as served at 11, still counting it, with a read state older than the ledger's. */
    private val served11 =
        row10.copy(
            latestActivitySeq = "11",
            readStateLatestActivitySeq = "11",
            readStateVersion = 2L,
            lastMessageId = MessageId("m-11"),
            latestActivityMessageId = MessageId("m-11"),
            unreadCount = 1,
        )

    /** m-11 arrives in the open conversation (read on arrival: the row stays at 0). */
    private fun liveSelected() =
        SharedActivityIntent.ApplyRealtimeEvent(
            event = MessageNew(message("m-11", channelId = "channel-1", seq = 11L)),
            activeConversationId = "channel-1",
        )

    private fun liveUnselected() =
        SharedActivityIntent.ApplyRealtimeEvent(MessageNew(message("m-11", channelId = "channel-1", seq = 11L)))

    /** A newer read of channel-1 through 11 than the served row's (version 2), as a read ack or read_state:updated leaves it. */
    private fun Fixture.acceptReadThrough11() {
        versions.writeReadStateCheckpoint(ServerId("server-1"), MemberId("user-1"), ChannelId("channel-1"), PerReceiverReadStateCheckpoint(version = 5L, maxReadSeq = 11L))
    }

    private fun Fixture.syncServed11() {
        val row = syncInboxChannelRow("channel-1", "11", unread = 1, maxReadSeq = "10")
        val changes =
            parseSyncChangesPage(syncChangesBody("c1.1.1", changes = listOf(syncInboxRowUpsert(1, "channel-1", row))))!!
                .changes.filterIsInstance<RaftSyncInboxRowChange>()
        store.applySyncInboxRows("server-1", changes)
    }

    private fun ActivityInPlaceCheck.fields(): Map<String, String> =
        outcomeDetail.split(';').associate { it.substringBefore('=') to it.substringAfter('=', "") }

    @Test
    fun aSyncRowANewerLedgerReadCoversIsJudgedRead() = runTest {
        val f = loadedStore(listOf(listOf(row10)))
        f.store.dispatch(liveSelected())
        runCurrent()
        assertEquals(0, f.store.state.value.items.single().unreadCount)
        f.acceptReadThrough11()
        f.syncServed11()
        runCurrent()
        val check = f.checks.single()
        assertEquals(ActivityInPlaceScopeSyncRow, check.scope)
        assertEquals("0/0", check.fields()["unread"], check.outcomeDetail)
        assertEquals(ActivityInPlaceCheckOutcome.Noop, check.outcome)
    }

    @Test
    fun aSyncRowWithNoNewerLedgerReadStillConflictsAndSaysReadOnArrival() = runTest {
        val f = loadedStore(listOf(listOf(row10)))
        f.store.dispatch(liveSelected())
        runCurrent()
        f.syncServed11()
        runCurrent()
        val check = f.checks.first()
        assertEquals(ActivityInPlaceCheckOutcome.Conflict, check.outcome)
        assertEquals("0/1", check.fields()["unread"], check.outcomeDetail)
        assertEquals("1", check.fields()["read_on_arrival"], check.outcomeDetail)
    }

    @Test
    fun aListAnswerANewerLedgerReadCoversIsJudgedRead() = runTest {
        val f = loadedStore(listOf(listOf(row10), listOf(served11)))
        f.store.dispatch(liveSelected())
        runCurrent()
        // Accepted before the list read is sent: a read accepted while it is in flight skips the check (read_changed).
        f.acceptReadThrough11()
        f.store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        val check = f.checks.single()
        assertEquals("list", check.scope)
        assertEquals("0/0", check.fields()["unread"], check.outcomeDetail)
        assertEquals(ActivityInPlaceCheckOutcome.Noop, check.outcome)
    }

    @Test
    fun aMessageNotReadOnArrivalSaysNothingOfIt() = runTest {
        val f = loadedStore(listOf(listOf(row10)))
        f.store.dispatch(liveUnselected())
        runCurrent()
        assertEquals(1, f.store.state.value.items.single().unreadCount)
        f.syncServed11()
        runCurrent()
        val check = f.checks.first()
        assertFalse("read_on_arrival" in check.fields(), check.outcomeDetail)
        assertTrue(check.outcomeDetail.contains(";own=0;sender_type=user;message_type=chat"), check.outcomeDetail)
    }
}
