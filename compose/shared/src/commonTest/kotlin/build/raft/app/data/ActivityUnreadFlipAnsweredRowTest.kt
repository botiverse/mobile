package build.raft.app.data

import build.raft.app.model.ActivityChanged
import build.raft.app.model.MessageId
import build.raft.app.model.MessageNew
import build.raft.app.model.ServerId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * slock #19019 (#raft-architecture:#67), App side: each unread flip is also sent as
 * `slock.state.transition` `activity:unread_flip` with the row's inbox key, and a clear
 * (`direction=to_read`) made by a server answer (a list load, a row re-read) carries the row as
 * that answer served it, before this store's holds and keeps: `answered_unread_count`,
 * `answered_seq`, `answered_last_message_id`, `answered_max_read_seq`,
 * `answered_read_state_version`, `answered_materialized_read_seq` (`-`: the list does not serve it)
 * and `answered_backend`. `-` for none. The fleet event `slock.activity.unread_state_flipped`
 * carries none of them.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ActivityUnreadFlipAnsweredRowTest {
    @Test
    fun anAnswersClearCarriesTheAnsweredRowInWebsOrderWithDashesForNone() {
        val served =
            threadItem("thread-1", unreadCount = 2).copy(
                latestActivitySeq = "100",
                latestActivityMessageId = MessageId("reply-100"),
                readStateMaxReadSeq = "99",
                readStateVersion = 2L,
            )
        val answered = ActivityUnreadFlipAnsweredRow.of(served, backend = "postgres")
        assertEquals(
            ";answered_unread_count=2;answered_seq=100;answered_last_message_id=reply-100;answered_max_read_seq=99" +
                ";answered_read_state_version=2;answered_materialized_read_seq=-;answered_backend=postgres",
            answered.outcomeDetail(),
        )
        // A channel row's id is its lastMessageId; no cursor and no backend header are `-`.
        val channel = activityItem("channel-1").copy(lastMessageId = MessageId("m-7"), latestActivitySeq = null)
        assertEquals(
            ";answered_unread_count=0;answered_seq=-;answered_last_message_id=m-7;answered_max_read_seq=-" +
                ";answered_read_state_version=-;answered_materialized_read_seq=-;answered_backend=-",
            ActivityUnreadFlipAnsweredRow.of(channel, backend = null).outcomeDetail(),
        )

        val trace = ActivityUnreadFlipTrace(nowMillis = { 5_000L })
        val shown = served.copy(unreadCount = 3)
        val cleared = served.copy(unreadCount = 0)
        val flip =
            trace.detectFlips(
                previous = listOf(shown),
                next = listOf(cleared),
                source = ActivityUnreadFlipSource.ListRefresh,
                answered = mapOf(served.key to answered),
            ).single()
        assertEquals(answered, flip.answered)
        val attrs = flip.rowFlipTraceAttrs()
        val key = attrs["key"]!!.jsonObject
        assertEquals("inbox", key["domain"]?.jsonPrimitive?.content)
        assertEquals(ActivityUnreadFlipTraceEvent, key["event"]?.jsonPrimitive?.content)
        assertEquals("applied", key["outcome"]?.jsonPrimitive?.content)
        assertEquals(served.key, key["entityId"]?.jsonPrimitive?.content)
        val meta = attrs["meta"]!!.jsonObject
        assertEquals(
            "direction=to_read;source=list_refresh;cause=none;joint=0;row_kind=thread;seq_changed=none" + answered.outcomeDetail(),
            meta["outcomeDetail"]?.jsonPrimitive?.content,
        )
        assertEquals("5000", meta["timestamp"]?.jsonPrimitive?.content)

        // The fleet event carries no id, seq or answered field.
        val fleet = flip.toTraceAttrs()
        assertTrue(fleet.keys.none { it.startsWith("answered") || it == "entityId" }, "fleet keys: ${fleet.keys}")

        // A flip to unread, or a clear with no answer, carries no answered row.
        val toUnread =
            trace.detectFlips(listOf(cleared), listOf(shown), ActivityUnreadFlipSource.ListRefresh, mapOf(served.key to answered)).single()
        assertNull(toUnread.answered)
        assertFalse("answered_" in toUnread.rowFlipOutcomeDetail())
        assertNull(trace.detectFlips(listOf(shown), listOf(cleared), ActivityUnreadFlipSource.LocalRead).single().answered)
    }

    /**
     * The answered fields are the served row, not the row the store shows after its keep: a live
     * message moved the shown row to m-11 / seq 11; the lagging re-read serves m-10 / seq 10, read
     * elsewhere (cursor v3 at 10). The store keeps the newer message and takes the read: the clear
     * carries m-10 / 10 / 0 / 10 / 3 / risingwave while the row shows m-11 / 11.
     */
    @Test
    fun aListAnswersClearCarriesTheServedRowNotTheKeptOne() = runTest {
        val unreadRow =
            activityItem("channel-1", unreadCount = 2).copy(
                lastMessageId = MessageId("m-10"),
                latestActivitySeq = "10",
                readStateLatestActivitySeq = "10",
            )
        val servedRead =
            unreadRow.copy(
                unreadCount = 0,
                firstUnreadMessageId = null,
                readStateMaxReadSeq = "10",
                readStateVersion = 3L,
            )
        val inbox =
            FakeInboxRepository(
                initialSnapshots =
                    listOf(
                        snapshot(listOf(unreadRow)),
                        snapshot(listOf(servedRead)).copy(inboxBackend = "risingwave"),
                    ),
            )
        val flips = mutableListOf<ActivityUnreadStateFlipped>()
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                realtimeBackgroundRefreshIntervalMillis = 500L,
                nowMillis = { testScheduler.currentTime },
                unreadFlipSink = { _, event -> flips += event },
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        store.dispatch(SharedActivityIntent.ApplyRealtimeEvent(MessageNew(message("m-11", channelId = "channel-1", seq = 11L))))
        runCurrent()
        assertEquals(MessageId("m-11"), store.state.value.items.single().lastMessageId)
        assertTrue(flips.isEmpty(), "the live preview moves no unread with in-place off")

        advanceTimeBy(1_000L)
        store.dispatch(SharedActivityIntent.ApplyRealtimeEvent(ActivityChanged(serverId = ServerId("server-1"), source = "reread")))
        runCurrent()

        val shown = store.state.value.items.single()
        assertEquals(MessageId("m-11") to 0, shown.lastMessageId to shown.unreadCount, "the keep holds the live message; the read is taken")
        val clear = flips.first { it.direction == ActivityUnreadFlipDirection.ToRead }
        assertEquals(unreadRow.key, clear.entityId)
        assertEquals(
            ActivityUnreadFlipAnsweredRow(
                unreadCount = 0,
                seq = "10",
                lastMessageId = "m-10",
                maxReadSeq = "10",
                readStateVersion = 3L,
                materializedReadSeq = null,
                backend = "risingwave",
            ),
            clear.answered,
        )
    }

    /**
     * #raft-architecture:#81: a sync engine `inbox_row` upsert is a server answer too (the row as
     * `?ids=` serves it): the clear it makes carries that row, backend [ActivitySyncInboxRowsAnsweredBackend],
     * so a 0 the server sent is told from one this store made.
     */
    @Test
    fun aSyncInboxRowUpsertsClearCarriesTheUpsertedRow() = runTest {
        val unreadRow =
            activityItem("ch-1", unreadCount = 2).copy(latestActivitySeq = "10", readStateLatestActivitySeq = "10")
        val flips = mutableListOf<ActivityUnreadStateFlipped>()
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = FakeInboxRepository(initialSnapshots = listOf(snapshot(listOf(unreadRow)))),
                realtimeBackgroundRefreshIntervalMillis = ActivityRealtimeBackgroundRefreshIntervalMillis,
                nowMillis = { testScheduler.currentTime },
                inboxInPlaceEnabled = { true },
                inboxRowPositionEnabled = { true },
                unreadFlipSink = { _, event -> flips += event },
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        assertEquals(2, store.state.value.items.single().unreadCount)

        val upsert = syncInboxRowUpsert(1, "ch-1", syncInboxChannelRow("ch-1", "12", unread = 0, maxReadSeq = "12"))
        val changes =
            parseSyncChangesPage(syncChangesBody("c1.1.1", changes = listOf(upsert)))!!.changes.filterIsInstance<RaftSyncInboxRowChange>()
        assertIs<RaftSyncInboxRowsOutcome.Applied>(store.applySyncInboxRows("server-1", changes))
        runCurrent()

        assertEquals(0, store.state.value.items.single().unreadCount)
        val clear = flips.single { it.direction == ActivityUnreadFlipDirection.ToRead }
        assertEquals(ActivityUnreadFlipSource.BackgroundReread, clear.source)
        assertEquals(unreadRow.key, clear.entityId)
        assertEquals(
            ActivityUnreadFlipAnsweredRow(
                unreadCount = 0,
                seq = "12",
                lastMessageId = "m-12",
                maxReadSeq = "12",
                readStateVersion = 2L,
                materializedReadSeq = null,
                backend = "sync",
            ),
            clear.answered,
        )
        val detail = clear.rowFlipOutcomeDetail()
        assertTrue(";answered_unread_count=0;" in detail && detail.endsWith(";answered_backend=sync"), detail)
    }
}
