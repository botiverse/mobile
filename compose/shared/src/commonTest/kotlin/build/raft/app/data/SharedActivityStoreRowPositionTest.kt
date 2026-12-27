package build.raft.app.data

import build.raft.app.data.realtime.PerReceiverStateVersionStore
import build.raft.app.data.realtime.RealtimeEventMapper
import build.raft.app.data.realtime.RealtimeSocketEvents
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.MessageDelegatedBy
import build.raft.app.model.MessageId
import build.raft.app.model.MessageMention
import build.raft.app.model.MessageNew
import build.raft.app.model.MessageSystemProvenance
import build.raft.app.model.MessageType
import build.raft.app.model.PerReceiverReadStateChanged
import build.raft.app.model.PerReceiverReadStateScope
import build.raft.app.model.ServerId
import build.raft.app.model.TaskId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * `inbox_row_position_v1` (#triage:#244, inbox redesign step 2) at the store: what the contract cases
 * (ActivityRowContractCasesTest) do not pin. The read marker follows a channel row's live patch, a row
 * the rule cannot judge is re-read alone (`?ids=`, its reason and trigger), rows asked for together go
 * in one read, a row the answer leaves out re-reads the list, and a late older answer is kept out by
 * the row's position however long after it lands (no timed hold). Flag off, today's paths.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedActivityStoreRowPositionTest {
    private data class Read(val reason: InboxFetchReason?, val trigger: InboxRefreshTriggerCount?, val rowIds: List<String>?)

    /** List reads answer from [lists] (the last one repeats); row reads wait for [rowAnswer]. */
    private class RecordingInbox(private val lists: List<InboxSnapshot>) : InboxRepository by FakeInboxRepository(lists) {
        val reads = mutableListOf<Read>()
        private var listReads = 0
        var rowAnswer: CompletableDeferred<DataResult<InboxSnapshot>>? = null

        override suspend fun loadInitial(serverId: ServerId, filter: InboxFilter, limit: Int): DataResult<InboxSnapshot> {
            val context = currentCoroutineContext()[InboxFetchReasonContext]
            reads += Read(context?.reason, context?.trigger, rowIds = null)
            return DataResult.Content(lists.getOrElse(listReads++) { lists.last() })
        }

        override suspend fun loadRows(serverId: ServerId, rowIds: List<String>): DataResult<InboxSnapshot> {
            val context = currentCoroutineContext()[InboxFetchReasonContext]
            reads += Read(context?.reason, context?.trigger, rowIds)
            val answer = CompletableDeferred<DataResult<InboxSnapshot>>()
            rowAnswer = answer
            return answer.await()
        }

        val rowReads: List<Read> get() = reads.filter { it.rowIds != null }
        val listReadCount: Int get() = reads.count { it.rowIds == null }
    }

    private class Fixture(val store: SharedActivityStore, val inbox: RecordingInbox) {
        fun row(key: String): InboxItem = store.state.value.items.first { it.key == key }
    }

    private fun TestScope.loadedStore(
        lists: List<InboxSnapshot>,
        rowPosition: Boolean = true,
        peopleActivityRows: Boolean = false,
        versions: PerReceiverStateVersionStore = PerReceiverStateVersionStore(InMemoryRaftKeyValueStore()),
        inPlaceCheckSink: (serverId: String, check: ActivityInPlaceCheck) -> Unit = { _, _ -> },
    ): Fixture {
        val inbox = RecordingInbox(lists)
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                perReceiverStateVersionStore = versions,
                realtimeBackgroundRefreshIntervalMillis = ActivityRealtimeBackgroundRefreshIntervalMillis,
                nowMillis = { testScheduler.currentTime },
                inboxInPlaceEnabled = { true },
                inboxRowPositionEnabled = { rowPosition },
                peopleActivityRowsEnabled = { peopleActivityRows },
                inPlaceCheckSink = inPlaceCheckSink,
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        return Fixture(store, inbox)
    }

    private val channelRow =
        activityItem("channel-1").copy(latestActivitySeq = "10", readStateLatestActivitySeq = "10")
    private val otherRow =
        activityItem("channel-2").copy(latestActivitySeq = "5", readStateLatestActivitySeq = "5")

    private fun live(id: String, channelId: String, seq: Long) =
        SharedActivityIntent.ApplyRealtimeEvent(MessageNew(message(id, channelId = channelId, seq = seq)))

    @Test
    fun aChannelRowsLivePatchMovesItsReadMarkerWithTheFlagOn() = runTest {
        val on = loadedStore(listOf(snapshot(listOf(channelRow))))
        on.store.dispatch(live("m-11", "channel-1", seq = 11L))
        runCurrent()
        assertEquals("11" to "11", on.row(channelRow.key).let { it.latestActivitySeq to it.readStateLatestActivitySeq })

        // Flag off: the marker stays on the served row (as before).
        val off = loadedStore(listOf(snapshot(listOf(channelRow))), rowPosition = false)
        off.store.dispatch(live("m-11", "channel-1", seq = 11L))
        runCurrent()
        assertEquals("11" to "10", off.row(channelRow.key).let { it.latestActivitySeq to it.readStateLatestActivitySeq })
    }

    @Test
    fun aReadOfThePatchedRowCoversItsMessageAndNotANewerOne() = runTest {
        // #15049: the view still serves 11 unread after the read of the patched row (the read is not
        // in it yet): the read hold, at the patched marker, keeps the row read.
        val lagging =
            channelRow.copy(unreadCount = 1, lastMessageId = MessageId("m-11"), latestActivitySeq = "11", readStateLatestActivitySeq = "11")
        val newer = channelRow.copy(unreadCount = 1, latestActivitySeq = "12", readStateLatestActivitySeq = "12")
        fun TestScope.readThenAnswer(rowPosition: Boolean, vararg answers: InboxSnapshot): Fixture {
            val f = loadedStore(listOf(snapshot(listOf(channelRow))) + answers, rowPosition)
            f.store.dispatch(live("m-11", "channel-1", seq = 11L))
            runCurrent()
            f.store.dispatch(readState("channel-1", maxReadSeq = 11L))
            runCurrent()
            assertEquals(0, f.row(channelRow.key).unreadCount)
            answers.forEach { _ ->
                f.store.dispatch(SharedActivityIntent.Refresh)
                runCurrent()
            }
            return f
        }

        assertEquals(0, readThenAnswer(rowPosition = true, snapshot(listOf(lagging))).row(channelRow.key).unreadCount)
        // An answer at 12 has a message the read does not cover: its unread stands.
        val past = readThenAnswer(rowPosition = true, snapshot(listOf(lagging)), snapshot(listOf(newer)))
        assertEquals(1 to "12", past.row(channelRow.key).let { it.unreadCount to it.latestActivitySeq })
        // Flag off too: the read is at 11 and covers the lagging 11 (#raft-architecture:#67, Tenny f9020bd2: the hold
        // ends past the read's own seq, not past the served marker 10 it was taken at); 12 is past it.
        assertEquals(0, readThenAnswer(rowPosition = false, snapshot(listOf(lagging))).row(channelRow.key).unreadCount)
        val pastOff = readThenAnswer(rowPosition = false, snapshot(listOf(lagging)), snapshot(listOf(newer)))
        assertEquals(1 to "12", pastOff.row(channelRow.key).let { it.unreadCount to it.latestActivitySeq })
    }

    @Test
    fun anAnswerAtTheRowsOwnPositionStillRefreshesTheRow() = runTest {
        // Only an answer older than the row is left out; one at its position is taken (a rename here).
        val renamed = otherRow.copy(channelName = "renamed")
        val f = loadedStore(listOf(snapshot(listOf(otherRow)), snapshot(listOf(renamed))))
        f.store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals("renamed", f.row(otherRow.key).channelName)
    }

    @Test
    fun theReadersOwnSendReadsTheRow() = runTest {
        // Web receiveLiveByPosition: my own send reads the conversation on the server, and no read
        // state comes to say so. Flag off, the unread stays until the next answer (as before).
        fun TestScope.afterOwnSend(rowPosition: Boolean): InboxItem {
            val f = loadedStore(listOf(snapshot(listOf(channelRow))), rowPosition)
            f.store.dispatch(live("m-11", "channel-1", seq = 11L))
            f.store.dispatch(
                SharedActivityIntent.ApplyRealtimeEvent(MessageNew(message("m-12", channelId = "channel-1", authorId = "user-1", seq = 12L)))
            )
            runCurrent()
            return f.row(channelRow.key)
        }
        assertEquals(0 to "12", afterOwnSend(rowPosition = true).let { it.unreadCount to it.latestActivitySeq })
        assertEquals(1 to "12", afterOwnSend(rowPosition = false).let { it.unreadCount to it.latestActivitySeq })
    }

    /**
     * Web `receiveLiveByPosition` has no exception for the reader's own message with mentions: an own
     * @-message (sent from another device) reads the row through like any own send. Mobile sent it to
     * the old patch path, which never reads through, so the row's earlier unread stayed on the phone
     * while the server read it. Someone else's @-message still counts and lights the @.
     */
    @Test
    fun theReadersOwnAtMessageReadsTheRowAndAnotherAtMessageStillCounts() = runTest {
        val f = loadedStore(listOf(snapshot(listOf(channelRow))))
        f.store.dispatch(live("m-11", "channel-1", seq = 11L))
        f.store.dispatch(live("m-12", "channel-1", seq = 12L))
        runCurrent()
        assertEquals(2, f.row(channelRow.key).unreadCount)

        f.store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(
                MessageNew(
                    message("m-13", channelId = "channel-1", authorId = "user-1", seq = 13L)
                        .copy(mentions = listOf(MessageMention(type = "user", id = "user-3")))
                )
            )
        )
        runCurrent()
        assertEquals(Triple(0, false, "13"), f.row(channelRow.key).let { Triple(it.unreadCount, it.hasMention, it.latestActivitySeq) })
        assertEquals(1, f.inbox.listReadCount, "taken by the row rule: no list re-read")

        f.store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(
                MessageNew(message("m-14", channelId = "channel-1", seq = 14L).copy(mentions = listOf(MessageMention(type = "user", id = "user-1"))))
            )
        )
        runCurrent()
        assertEquals(1 to true, f.row(channelRow.key).let { it.unreadCount to it.hasMention })
    }

    /**
     * slock#19541 (#raft-architecture:#94): my own reply on a row already shown read is a read too. The
     * answer that comes next was computed before it (at the row's served position, its old unread): the
     * row stays read and keeps my reply as its latest.
     */
    @Test
    fun myOwnReplyOnARowShownReadKeepsItReadAgainstAnOlderAnswer() = runTest {
        val read = channelRow.copy(unreadCount = 0, hasMention = false)
        val older = channelRow.copy(unreadCount = 1, hasMention = true, firstMentionMessageId = MessageId("m-10"))
        val f = loadedStore(listOf(snapshot(listOf(read)), snapshot(listOf(older))))
        f.store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(MessageNew(message("m-11", channelId = "channel-1", authorId = "user-1", seq = 11L)))
        )
        runCurrent()
        f.store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(Triple(0, false, "11"), f.row(channelRow.key).let { Triple(it.unreadCount, it.hasMention, it.latestActivitySeq) })
    }

    /**
     * slock#19541: a message posted as me that the server does not take as my read (an agent sent it for
     * me, or a silent record: `countsUnread: false`) reads nothing: the row's unread stands, as on the server.
     */
    @Test
    fun aMessageAnAgentSentForMeOrASilentRecordReadsNothing() = runTest {
        val unread = channelRow.copy(unreadCount = 1, hasMention = true, firstMentionMessageId = MessageId("m-10"))
        val own = message("m-11", channelId = "channel-1", authorId = "user-1", seq = 11L)
        for ((name, sent) in listOf(
            "delegated" to own.copy(delegatedBy = MessageDelegatedBy(id = "agent-f", name = "friday")),
            "silent record" to own.copy(countsUnread = false),
        )) {
            val f = loadedStore(listOf(snapshot(listOf(unread))))
            f.store.dispatch(SharedActivityIntent.ApplyRealtimeEvent(MessageNew(sent)))
            runCurrent()
            assertEquals(Triple(1, true, "11"), f.row(channelRow.key).let { Triple(it.unreadCount, it.hasMention, it.latestActivitySeq) }, name)
        }
    }

    @Test
    fun anAmbiguousLiveSeqRereadsOnlyItsRowWithItsReasonAndTrigger() = runTest {
        val f = loadedStore(listOf(snapshot(listOf(otherRow, channelRow))))
        // At or below the row's delivered position, never applied here: it may have committed late.
        f.store.dispatch(live("m-9", "channel-1", seq = 9L))
        runCurrent()
        assertEquals(emptyList(), f.inbox.rowReads, "a row re-read waits ActivityRowRereadDelayMillis first")

        advanceTimeBy(ActivityRowRereadDelayMillis + 1L)
        runCurrent()
        assertEquals(
            listOf(Read(InboxFetchReason.PositionReread, InboxRefreshTriggerCount(InboxRefreshTrigger.AmbiguousSeq), listOf("channel-1"))),
            f.inbox.rowReads
        )
        assertEquals(1, f.inbox.listReadCount, "the list is not re-read")

        f.inbox.rowAnswer!!.complete(
            DataResult.Content(snapshot(listOf(channelRow.copy(unreadCount = 2, firstUnreadMessageId = null))))
        )
        runCurrent()
        assertEquals(2, f.row(channelRow.key).unreadCount)
        assertEquals(2, f.store.state.value.totalUnreadCount)
        assertEquals(1, f.inbox.listReadCount)
    }

    @Test
    fun aLateOlderAnswerIsKeptOutAfterTheTimedHoldToo() = runTest {
        val lagging = channelRow.copy(unreadCount = 0)
        val on = loadedStore(listOf(snapshot(listOf(channelRow)), snapshot(listOf(lagging))))
        on.store.dispatch(live("m-11", "channel-1", seq = 11L))
        runCurrent()
        // Past the 90 s realtime hold, a list answer still at 10 lands.
        advanceTimeBy(ActivityLocalMutationHoldMillis + 30_000L)
        on.store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(1 to "11", on.row(channelRow.key).let { it.unreadCount to it.latestActivitySeq })
        assertEquals("message m-11", on.row(channelRow.key).lastMessagePreview)

        // Flag off: the hold lapsed and the lagging answer wins (as before).
        val off = loadedStore(listOf(snapshot(listOf(channelRow)), snapshot(listOf(lagging))), rowPosition = false)
        off.store.dispatch(live("m-11", "channel-1", seq = 11L))
        runCurrent()
        advanceTimeBy(ActivityLocalMutationHoldMillis + 30_000L)
        off.store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(0 to "10", off.row(channelRow.key).let { it.unreadCount to it.latestActivitySeq })
    }

    @Test
    fun anAnswerComputedBeforeTheReadDoesNotBringTheUnreadBackAfterTheTimedHold() = runTest {
        // slock `answer_before_read_lands`: the row keeps the seq read (10). Past the read hold, an
        // answer the server computed before the read (still 1 unread at 10) lands: nothing it counted
        // is unread. A later read state moving the cursor back (Mark as Unread on another device)
        // lets the next answer count again.
        val unread = channelRow.copy(unreadCount = 1)
        val f = loadedStore(listOf(snapshot(listOf(unread)), snapshot(listOf(unread)), snapshot(listOf(unread))))
        f.store.dispatch(readState("channel-1", maxReadSeq = 10L))
        runCurrent()
        assertEquals(0, f.row(channelRow.key).unreadCount)
        advanceTimeBy(ActivityLocalMutationHoldMillis + 30_000L)
        f.store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(0, f.row(channelRow.key).unreadCount)

        f.store.dispatch(readState("channel-1", maxReadSeq = 9L, version = 3L))
        runCurrent()
        f.store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(1, f.row(channelRow.key).unreadCount)
    }

    @Test
    fun markAsUnreadHereClearsTheReadSeqSoTheNextAnswerCounts() = runTest {
        // slock `mark_unread_then_late_read_ack`: Mark as Unread clears the row's read seq (kept as a
        // ceiling), so an answer at the read position counts again.
        val unread = channelRow.copy(unreadCount = 1)
        val f = loadedStore(listOf(snapshot(listOf(unread)), snapshot(listOf(unread))))
        f.store.dispatch(readState("channel-1", maxReadSeq = 10L))
        runCurrent()
        f.store.dispatch(SharedActivityIntent.MarkUnread(f.row(channelRow.key)))
        runCurrent()
        assertEquals(null to "10", f.store.rowPositionReadSeqForTest("channel-1"))
        f.store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(1, f.row(channelRow.key).unreadCount)
    }

    @Test
    fun aCursorMovedBackElsewhereWithoutTheFlagKeepsTheNextAnswerUnreadAlsoWhenHomeTookItFirst() = runTest {
        // slock #15307: Mark as Unread on another device with countable unread only moves the read cursor
        // back (no `markedUnread`). Home shares the read checkpoints and took the fact first, so it reaches
        // this store at the version already held: the row's read seq still goes, and the answer at the old
        // read (1 unread at 10) keeps its unread.
        val versions = PerReceiverStateVersionStore(InMemoryRaftKeyValueStore())
        val unread = channelRow.copy(unreadCount = 1)
        val f = loadedStore(listOf(snapshot(listOf(unread)), snapshot(listOf(unread))), versions = versions)
        f.store.dispatch(readState("channel-1", maxReadSeq = 10L))
        runCurrent()
        assertEquals("10" to null, f.store.rowPositionReadSeqForTest("channel-1"))
        advanceTimeBy(ActivityLocalMutationHoldMillis + 30_000L)

        versions.applyOrObserveReadStateFact(ServerId("server-1"), MemberId("user-1"), ChannelId("channel-1"), 3L, 9L)
        f.store.dispatch(readState("channel-1", maxReadSeq = 9L, version = 3L))
        runCurrent()
        assertEquals(null to "10", f.store.rowPositionReadSeqForTest("channel-1"))
        f.store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(1, f.row(channelRow.key).unreadCount)
    }

    @Test
    fun aReadStateBegunAgainAfterAccessWasLostDropsTheReadSeq() = runTest {
        // slock #15307: access lost deletes the cursor row; an answer serves it `absent` and the read state
        // starts again from v1. The read seq of the old cursor goes (the answer's unread at 10 counts) and
        // the new v1 is accepted, not judged stale against v5.
        val versions = PerReceiverStateVersionStore(InMemoryRaftKeyValueStore())
        val absent = channelRow.copy(unreadCount = 1, readStateAbsent = true)
        val f = loadedStore(listOf(snapshot(listOf(channelRow)), snapshot(listOf(absent))), versions = versions)
        f.store.dispatch(readState("channel-1", maxReadSeq = 10L, version = 5L))
        runCurrent()
        assertEquals("10" to null, f.store.rowPositionReadSeqForTest("channel-1"))
        advanceTimeBy(ActivityLocalMutationHoldMillis + 30_000L)

        f.store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(1, f.row(channelRow.key).unreadCount)
        assertEquals(null to null, f.store.rowPositionReadSeqForTest("channel-1"))
        assertEquals(0L, versions.readReadStateCheckpoint(ServerId("server-1"), MemberId("user-1"), ChannelId("channel-1")).version)

        f.store.dispatch(readState("channel-1", maxReadSeq = 4L, version = 1L))
        runCurrent()
        assertEquals("4" to null, f.store.rowPositionReadSeqForTest("channel-1"))
    }

    @Test
    fun anAbsentAnswerRequestedBeforeAReadDoesNotUndoIt() = runTest {
        // Web `supersededBySocket`: the list read starts, then the first read of the conversation lands (v1);
        // the answer, computed before it, still says `absent`. The read and its checkpoint stand.
        val versions = PerReceiverStateVersionStore(InMemoryRaftKeyValueStore())
        val absent = channelRow.copy(unreadCount = 1, readStateAbsent = true)
        val f = loadedStore(listOf(snapshot(listOf(channelRow)), snapshot(listOf(absent))), versions = versions)
        f.store.dispatch(readState("channel-1", maxReadSeq = 10L, version = 1L))
        f.store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals("10" to null, f.store.rowPositionReadSeqForTest("channel-1"))
        assertEquals(1L, versions.readReadStateCheckpoint(ServerId("server-1"), MemberId("user-1"), ChannelId("channel-1")).version)
        assertEquals(0, f.row(channelRow.key).unreadCount)
    }

    @Test
    fun anAbsentAnswerStillClearsWhenOnlyALocalReadLandedMeanwhile() = runTest {
        // Scout (#4924): only a newer read-state version accepted after the read started stops the clear. A
        // local read ack accepts none: the absent answer still drops the old checkpoint (v5), so the next v1,
        // v2 (a Mark as Unread elsewhere) are not dropped as stale.
        val versions = PerReceiverStateVersionStore(InMemoryRaftKeyValueStore())
        val absent = channelRow.copy(unreadCount = 1, readStateAbsent = true)
        val f = loadedStore(listOf(snapshot(listOf(channelRow)), snapshot(listOf(absent))), versions = versions)
        f.store.dispatch(readState("channel-1", maxReadSeq = 10L, version = 5L))
        runCurrent()
        advanceTimeBy(ActivityLocalMutationHoldMillis + 30_000L)
        f.store.dispatch(SharedActivityIntent.Refresh)
        f.store.dispatch(
            SharedActivityIntent.ApplyReadReceiptResult(
                ReadReceiptRequest.All(ChannelId("channel-1"), ReadReceiptOwner("production", "user-1", "server-1"), revision = 1L),
                succeeded = true,
                maxReadSeq = 12L
            )
        )
        assertEquals("12" to null, f.store.rowPositionReadSeqForTest("channel-1"))
        runCurrent()
        assertEquals(0L, versions.readReadStateCheckpoint(ServerId("server-1"), MemberId("user-1"), ChannelId("channel-1")).version)
        f.store.dispatch(readState("channel-1", maxReadSeq = 11L, version = 2L))
        runCurrent()
        assertEquals(2L, versions.readReadStateCheckpoint(ServerId("server-1"), MemberId("user-1"), ChannelId("channel-1")).version)
    }

    @Test
    fun aReadFoldedFromTheLedgerReadsTheAppliedLiveSeqsItCovers() = runTest {
        // Scout (#4924): row at 10, live 11 and 12 applied; Home takes the read of 12 first, so this store
        // only folds it. A late answer at 10 is read by the read seq, and 11 and 12 do not count again.
        val versions = PerReceiverStateVersionStore(InMemoryRaftKeyValueStore())
        val late = channelRow.copy(unreadCount = 1)
        val f = loadedStore(listOf(snapshot(listOf(channelRow)), snapshot(listOf(late))), versions = versions)
        f.store.dispatch(live("m-11", "channel-1", seq = 11L))
        f.store.dispatch(live("m-12", "channel-1", seq = 12L))
        runCurrent()
        assertEquals(2, f.row(channelRow.key).unreadCount)
        versions.applyOrObserveReadStateFact(ServerId("server-1"), MemberId("user-1"), ChannelId("channel-1"), 2L, 12L)
        f.store.dispatch(readState("channel-1", maxReadSeq = 12L))
        runCurrent()
        assertEquals("12" to null, f.store.rowPositionReadSeqForTest("channel-1"))
        assertEquals(listOf(false, false), f.store.rowPositionStateForTest("channel-1")?.applied?.map { it.counts })
        f.store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(0, f.row(channelRow.key).unreadCount)
    }

    @Test
    fun aLocalReadClearsAnAtOnAnUncountedMessageAndAMentionOnlyRowKeepsIt() = runTest {
        // Web #14805: a task conversation counts chat replies only, while the server's @ is any mention
        // past the read cursor, so a lifecycle line mentioning the reader lists the row with an @ and no
        // unread. Reading the conversation here takes the @ and its jump target. A mention-only row
        // (no count, its first unread is the @) keeps its @, as the server does.
        val uncounted = channelRow.copy(hasMention = true, firstMentionMessageId = MessageId("line-1"))
        val mentionOnly =
            otherRow.copy(hasMention = true, firstUnreadMessageId = MessageId("m-5"), firstMentionMessageId = MessageId("m-5"))
        val owner = ReadReceiptOwner("production", "user-1", "server-1")
        for (rowPosition in listOf(false, true)) {
            val f = loadedStore(listOf(snapshot(listOf(uncounted, mentionOnly))), rowPosition)
            listOf("channel-1", "channel-2").forEachIndexed { index, channelId ->
                f.store.dispatch(
                    SharedActivityIntent.ApplyReadReceiptPrediction(
                        ReadReceiptPrediction(owner, ChannelId(channelId), index + 1L, ReadReceiptTarget.All)
                    )
                )
            }
            runCurrent()
            val label = "inbox_row_position_v1=$rowPosition"
            assertEquals(
                listOf(Triple(0, false, null), Triple(0, true, MessageId("m-5"))),
                listOf(f.row(uncounted.key), f.row(mentionOnly.key)).map { Triple(it.unreadCount, it.hasMention, it.firstMentionMessageId) },
                label
            )
            if (!rowPosition) continue

            // Flag on: the persisted reads leave the cleared row as the read made it (nothing to
            // re-read); the mention-only row still re-reads, its @ being the server's to answer.
            f.store.dispatch(readState("channel-1", maxReadSeq = 10L))
            f.store.dispatch(readState("channel-2", maxReadSeq = 5L))
            advanceTimeBy(ActivityRowRereadDelayMillis + 1L)
            runCurrent()
            assertEquals(false, f.row(uncounted.key).hasMention, label)
            assertEquals(listOf(listOf("channel-2")), f.inbox.rowReads.map { it.rowIds }, label)
        }
    }

    @Test
    fun anotherDevicesReadBelowALifecycleMentionKeepsTheAt() = runTest {
        // #raft-architecture:#67: another device reads the task conversation through 101; the assignment line
        // at 102 @-mentions the viewer. The server keeps that @ (it is after the cursor), so the row does too,
        // flag on (a partial read: the row is re-read) and off (the count goes, the @ stays). A read through
        // 102 clears it.
        val taskRow =
            threadItem("task-conv-1", unreadCount = 1).copy(
                taskConversation = InboxTaskConversation(taskId = TaskId("task-1"), taskTitle = "Ship it"),
                latestActivityMessageId = MessageId("m-100"),
                latestActivitySeq = "100",
                readStateLatestActivitySeq = "100",
                replyCount = 1,
            )
        val receipt =
            SharedActivityIntent.ApplyRealtimeEvent(
                MessageNew(
                    message("m-102", channelId = "task-conv-1", authorId = "system", body = "@User One was assigned", seq = 102L).copy(
                        messageType = MessageType.System,
                        mentions = listOf(MessageMention(type = "user", id = "user-1")),
                        quietForPeople = true,
                    ),
                    systemProvenance =
                        MessageSystemProvenance(
                            systemSubtype = "task.assignment_receipt",
                            causalActorType = "user",
                            causalActorId = "user-2",
                            countsUnread = true,
                            quietForPeople = true,
                        ),
                )
            )
        for (rowPosition in listOf(false, true)) {
            val label = "inbox_row_position_v1=$rowPosition"
            val f = loadedStore(listOf(snapshot(listOf(taskRow))), rowPosition = rowPosition)
            f.store.dispatch(receipt)
            runCurrent()
            assertEquals(true, f.row(taskRow.key).hasMention, label)

            f.store.dispatch(readState("task-conv-1", maxReadSeq = 101L, version = 2L))
            runCurrent()
            assertEquals(true to MessageId("m-102"), f.row(taskRow.key).let { it.hasMention to it.firstMentionMessageId }, label)

            f.store.dispatch(readState("task-conv-1", maxReadSeq = 102L, version = 3L))
            runCurrent()
            assertEquals(0 to false, f.row(taskRow.key).let { it.unreadCount to it.hasMention }, label)
        }
    }

    @Test
    fun anotherDevicesReadBelowAnAtPastTheRowKeepsItThroughTheRowAndListAnswersAfter() = runTest {
        // #raft-architecture:#67 (review of mobile#6786): 100 and 101 unread, then an @ at 102 that does not move
        // the row (past the Activity mute). Another device reads through 101: the count goes and the @ stays. The
        // read hold reaches 101 only, so the row answer and the list answer that follow (the view from before the
        // read) do not take the @ either. Contract case read_below_uncounted_mention_keeps_at is the reducer half.
        val row =
            channelRow.copy(
                unreadCount = 2,
                firstUnreadMessageId = MessageId("m-100"),
                latestActivitySeq = "101",
                readStateLatestActivitySeq = "101",
            )
        val f = loadedStore(listOf(snapshot(listOf(row))))
        f.store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(
                MessageNew(
                    message("m-102", channelId = "channel-1", seq = 102L)
                        .copy(mentions = listOf(MessageMention(type = "user", id = "user-1")))
                ),
                allowLocalPatch = false,
                activityMuted = true
            )
        )
        runCurrent()
        assertEquals(2 to true, f.row(row.key).let { it.unreadCount to it.hasMention })

        f.store.dispatch(readState("channel-1", maxReadSeq = 101L))
        runCurrent()
        assertEquals(0 to true, f.row(row.key).let { it.unreadCount to it.hasMention }, "after the read through 101")

        // A row answer: a live seq at or below the row's position asks for one.
        f.store.dispatch(live("m-99", "channel-1", seq = 99L))
        runCurrent()
        advanceTimeBy(ActivityRowRereadDelayMillis + 1L)
        runCurrent()
        assertEquals(listOf("channel-1"), f.inbox.rowReads.last().rowIds)
        f.inbox.rowAnswer!!.complete(DataResult.Content(snapshot(listOf(row))))
        runCurrent()
        assertEquals(0 to true, f.row(row.key).let { it.unreadCount to it.hasMention }, "after the row answer")

        f.store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(0 to true, f.row(row.key).let { it.unreadCount to it.hasMention }, "after the list answer")
    }

    @Test
    fun anotherDevicesReadBelowALiveMentionKeepsTheAtThroughAHeldListAnswer() = runTest {
        // #raft-architecture:#67 (review of mobile#6786), flag off: 100 and 101 unread, a live @ at 102 patched in
        // place (the row's read-state frontier stays at the served 101), another device reads through 101. The
        // read covers the row and keeps its @. A list answer from before the read (still unread, the @ lit) is
        // held as read: the hold takes the count and leaves the @ the read did not reach.
        val row =
            channelRow.copy(
                unreadCount = 2,
                firstUnreadMessageId = MessageId("m-100"),
                latestActivitySeq = "101",
                readStateLatestActivitySeq = "101",
            )
        // RecordingInbox reads the list it is given as it is at each read: the held answer is added below.
        val lists = mutableListOf(snapshot(listOf(row)))
        val f = loadedStore(lists, rowPosition = false)
        f.store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(
                MessageNew(
                    message("m-102", channelId = "channel-1", seq = 102L)
                        .copy(mentions = listOf(MessageMention(type = "user", id = "user-1")))
                )
            )
        )
        runCurrent()
        val beforeRead = f.row(row.key)
        assertEquals(true to "101", beforeRead.hasMention to beforeRead.readStateLatestActivitySeq)

        f.store.dispatch(readState("channel-1", maxReadSeq = 101L))
        runCurrent()
        assertEquals(0 to true, f.row(row.key).let { it.unreadCount to it.hasMention }, "after the read through 101")

        lists += snapshot(listOf(beforeRead))
        f.store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(0 to true, f.row(row.key).let { it.unreadCount to it.hasMention }, "after the list answer")
    }

    @Test
    fun thisDevicesReadBelowARowIsSettledByTheServersEchoOfIt() = runTest {
        // #raft-architecture:#67 F3 (review of mobile#6786): this device reads through 10, below the row's 11 (an
        // uncounted line with the @), so the row stays as served and the read's confirmation leaves it so. The
        // server sends read_state:updated to every socket of the reader, this one included (slock
        // packages/server/src/routes/channels.ts emitReadStateUpdated: io.to(`user:${userId}`)); that echo is
        // a read this store cannot split, so it re-reads the row (flag on) or the list (flag off), and the
        // answer settles it.
        val row =
            channelRow.copy(
                unreadCount = 1,
                hasMention = true,
                firstUnreadMessageId = MessageId("m-11"),
                firstMentionMessageId = MessageId("m-11"),
                latestActivitySeq = "11",
                readStateLatestActivitySeq = "11",
            )
        val settled = row.copy(unreadCount = 0, firstUnreadMessageId = null)
        val owner = ReadReceiptOwner("production", "user-1", "server-1")
        for (rowPosition in listOf(false, true)) {
            val label = "inbox_row_position_v1=$rowPosition"
            val f = loadedStore(listOf(snapshot(listOf(row)), snapshot(listOf(settled))), rowPosition = rowPosition)
            f.store.dispatch(
                SharedActivityIntent.ApplyReadReceiptPrediction(
                    ReadReceiptPrediction(owner, ChannelId("channel-1"), 1L, ReadReceiptTarget.ToSeq(10L))
                )
            )
            f.store.dispatch(
                SharedActivityIntent.ApplyReadReceiptResult(
                    request = ReadReceiptRequest.ToSeq(channelId = ChannelId("channel-1"), seq = 10L, owner = owner, revision = 1L),
                    succeeded = true,
                    maxReadSeq = 10L,
                )
            )
            runCurrent()
            advanceTimeBy(maxOf(ActivityRealtimeBackgroundRefreshIntervalMillis, ActivityRowRereadDelayMillis) + 1L)
            runCurrent()
            assertEquals(1 to true, f.row(row.key).let { it.unreadCount to it.hasMention }, label)
            assertEquals(emptyList(), f.inbox.rowReads, label)
            assertEquals(1, f.inbox.listReadCount, "the confirmation alone reads nothing: $label")

            // The echo of this device's own read.
            f.store.dispatch(readState("channel-1", maxReadSeq = 10L))
            runCurrent()
            advanceTimeBy(maxOf(ActivityRealtimeBackgroundRefreshIntervalMillis, ActivityRowRereadDelayMillis) + 1L)
            runCurrent()
            if (rowPosition) {
                assertEquals(listOf(listOf("channel-1")), f.inbox.rowReads.map { it.rowIds }, label)
                f.inbox.rowAnswer!!.complete(DataResult.Content(snapshot(listOf(settled))))
                runCurrent()
            } else {
                assertEquals(2, f.inbox.listReadCount, label)
                assertEquals(InboxRefreshTrigger.RemoteReadOffpage, f.inbox.reads.last().trigger?.trigger, label)
            }
            assertEquals(0 to true, f.row(row.key).let { it.unreadCount to it.hasMention }, label)
        }
    }

    @Test
    fun aServerSwitchDropsTheRowState() = runTest {
        val f = loadedStore(listOf(snapshot(listOf(channelRow))))
        f.store.dispatch(live("m-11", "channel-1", seq = 11L))
        runCurrent()
        assertEquals(listOf("11"), f.store.rowPositionStateForTest("channel-1")?.applied?.map { it.seq })

        f.store.dispatch(SharedActivityIntent.ServerSelected("server-2"))
        runCurrent()
        // The other server's answer starts its row afresh: nothing applied here carries over.
        assertEquals(
            ActivityRowClientState(position = "10", applied = emptyList(), inversionObserved = false),
            f.store.rowPositionStateForTest("channel-1")
        )
    }

    @Test
    fun aHiddenListCountsLiveMessagesByTheSharedRule() = runTest {
        // B2: the hidden list's badge +1 (no row patch) follows the same rule as a shown row.
        fun TestScope.badgeAfter(rowPosition: Boolean, intent: SharedActivityIntent.ApplyRealtimeSummaryEvent): Int {
            val f = loadedStore(listOf(snapshot(listOf(channelRow))), rowPosition)
            f.store.dispatch(intent)
            runCurrent()
            return f.store.state.value.totalUnreadCount
        }
        val plain = SharedActivityIntent.ApplyRealtimeSummaryEvent(MessageNew(message("m-11", "channel-1", seq = 11L)), null)
        val muted = plain.copy(activityMuted = true)
        val ownCausedSystem =
            SharedActivityIntent.ApplyRealtimeSummaryEvent(
                MessageNew(
                    message("m-12", "channel-1", authorId = "system", seq = 12L).copy(messageType = MessageType.System),
                    systemProvenance = MessageSystemProvenance("channel.member_joined", causalActorType = "user", causalActorId = "user-1")
                ),
                null
            )

        assertEquals(1, badgeAfter(rowPosition = true, plain))
        assertEquals(0, badgeAfter(rowPosition = true, muted), "past the Activity mute: no count")
        assertEquals(0, badgeAfter(rowPosition = true, ownCausedSystem), "a system line the reader caused")
        // Flag off: today's author-only check counts both.
        assertEquals(1, badgeAfter(rowPosition = false, muted))
        assertEquals(1, badgeAfter(rowPosition = false, ownCausedSystem))
    }

    @Test
    fun aQuietTaskLifecycleLineLeavesAPersonsTaskRowInPlaceWithFlagOnAndOff() = runTest {
        // Step 2c (raft-design #1440, slock #16828/#16837): a task lifecycle line written quiet
        // for people leaves a person's task row untouched (place, preview, seq, read state, no
        // re-read) unless it mentions them; non-quiet lines and chat messages move it as before.
        val taskRow =
            threadItem("task-conv-1", unreadCount = 1).copy(
                taskConversation = InboxTaskConversation(taskId = TaskId("task-1"), taskTitle = "Ship it"),
                latestActivityPreview = "please look",
                latestActivityAt = "2026-11-25T09:00:00.000Z",
                latestActivityMessageId = MessageId("m-100"),
                latestActivitySeq = "100",
                readStateLatestActivitySeq = "100",
                replyCount = 1,
            )

        fun claimLine(
            id: String,
            seq: Long,
            quietForPeople: Boolean,
            mentions: List<MessageMention> = emptyList(),
        ): SharedActivityIntent.ApplyRealtimeEvent =
            SharedActivityIntent.ApplyRealtimeEvent(
                MessageNew(
                    message(id, channelId = "task-conv-1", authorId = "system", body = "Agent took the task", seq = seq).copy(
                        messageType = MessageType.System,
                        mentions = mentions,
                        quietForPeople = quietForPeople,
                    ),
                    systemProvenance =
                        MessageSystemProvenance(
                            systemSubtype = "task.lifecycle_thread",
                            causalActorType = "agent",
                            causalActorId = "agent-1",
                            countsUnread = true,
                            quietForPeople = quietForPeople,
                        ),
                )
            )

        for (rowPosition in listOf(false, true)) {
            val label = "inbox_row_position_v1=$rowPosition"
            val f = loadedStore(listOf(snapshot(listOf(channelRow, taskRow))), rowPosition = rowPosition)

            // Quiet claim line without mention: row stays at index 1 with identical preview/seq/unread and no re-read.
            f.store.dispatch(claimLine("m-101", seq = 101L, quietForPeople = true))
            runCurrent()
            advanceTimeBy(maxOf(ActivityRealtimeBackgroundRefreshIntervalMillis, ActivityRowRereadDelayMillis) + 1L)
            runCurrent()
            assertEquals(1, f.store.state.value.items.indexOfFirst { it.key == taskRow.key }, label)
            assertEquals(
                listOf("100", "please look", 1, false, 1),
                f.row(taskRow.key).let { listOf(it.latestActivitySeq, it.latestActivityPreview, it.unreadCount, it.hasMention, it.replyCount) },
                label,
            )
            assertEquals(emptyList(), f.inbox.rowReads, label)
            assertEquals(1, f.inbox.listReadCount, label)

            // Quiet line mentioning the viewer: moves to index 0, lights `@`, does not add unread.
            f.store.dispatch(
                claimLine(
                    "m-102",
                    seq = 102L,
                    quietForPeople = true,
                    mentions = listOf(MessageMention(type = "user", id = "user-1")),
                )
            )
            runCurrent()
            assertEquals(0, f.store.state.value.items.indexOfFirst { it.key == taskRow.key }, label)
            assertEquals("102", f.row(taskRow.key).latestActivitySeq, label)
            assertEquals(true, f.row(taskRow.key).hasMention, label)
            assertEquals(MessageId("m-102"), f.row(taskRow.key).firstMentionMessageId, label)
            assertEquals(1, f.row(taskRow.key).unreadCount, label)

            // Non-quiet claim line (flag off on server / older event): moves the row as before.
            val nonQuiet = loadedStore(listOf(snapshot(listOf(channelRow, taskRow))), rowPosition = rowPosition)
            nonQuiet.store.dispatch(claimLine("m-101", seq = 101L, quietForPeople = false))
            runCurrent()
            assertEquals(0, nonQuiet.store.state.value.items.indexOfFirst { it.key == taskRow.key }, label)
            assertEquals("101", nonQuiet.row(taskRow.key).latestActivitySeq, label)
            assertEquals(1, nonQuiet.row(taskRow.key).unreadCount, label)

            // Chat reply on the task row: moves to top and bumps unread.
            val chatStore = loadedStore(listOf(snapshot(listOf(channelRow, taskRow))), rowPosition = rowPosition)
            chatStore.store.dispatch(live("m-101", "task-conv-1", seq = 101L))
            runCurrent()
            assertEquals(0, chatStore.store.state.value.items.indexOfFirst { it.key == taskRow.key }, label)
            assertEquals("101", chatStore.row(taskRow.key).latestActivitySeq, label)
            assertEquals(2, chatStore.row(taskRow.key).unreadCount, label)
        }
    }

    @Test
    fun quietLinesLeaveThreadAndChannelRowsInPlaceAndDoNotReopenDoneRows() = runTest {
        val newerRow =
            activityItem("c-top", unreadCount = 0).copy(
                lastMessageId = MessageId("m-200"),
                lastMessageAt = "2026-11-25T10:00:00.000Z",
                latestActivitySeq = "200",
                readStateLatestActivitySeq = "200",
            )
        val quietTargetChannelRow =
            activityItem("c-1", unreadCount = 1).copy(
                lastMessageId = MessageId("m-100"),
                lastMessagePreview = "original channel message",
                lastMessageAt = "2026-11-25T09:00:00.000Z",
                latestActivitySeq = "100",
                readStateLatestActivitySeq = "100",
            )
        val threadRow =
            threadItem("th-1", unreadCount = 1).copy(
                latestActivityMessageId = MessageId("m-50"),
                latestActivityPreview = "original thread reply",
                latestActivityAt = "2026-11-25T09:00:00.000Z",
                latestActivitySeq = "50",
                readStateLatestActivitySeq = "50",
                replyCount = 1,
            )

        fun quietChannelLine(id: String, channelId: String, seq: Long, mentions: List<MessageMention> = emptyList()) =
            SharedActivityIntent.ApplyRealtimeEvent(
                MessageNew(
                    message(id, channelId = channelId, authorId = "system", body = "Converted to task", seq = seq).copy(
                        messageType = MessageType.System,
                        mentions = mentions,
                        quietForPeople = true,
                    ),
                    systemProvenance =
                        MessageSystemProvenance(
                            systemSubtype = "task.converted_summary",
                            causalActorType = "agent",
                            causalActorId = "agent-1",
                            countsUnread = true,
                            quietForPeople = true,
                        ),
                )
            )

        fun quietThreadLine(id: String, seq: Long, mentions: List<MessageMention> = emptyList()) =
            SharedActivityIntent.ApplyRealtimeEvent(
                MessageNew(
                    message(id, channelId = "th-1", authorId = "system", body = "Task created", seq = seq).copy(
                        messageType = MessageType.System,
                        mentions = mentions,
                        quietForPeople = true,
                    ),
                    systemProvenance =
                        MessageSystemProvenance(
                            systemSubtype = "task.created_summary",
                            causalActorType = "agent",
                            causalActorId = "agent-1",
                            countsUnread = true,
                            quietForPeople = true,
                        ),
                )
            )

        for (rowPosition in listOf(false, true)) {
            val label = "inbox_row_position_v1=$rowPosition"
            val f = loadedStore(listOf(snapshot(listOf(newerRow, quietTargetChannelRow, threadRow))), rowPosition = rowPosition)

            // Quiet channel line without mention: row stays at index 1, unchanged, no re-read.
            f.store.dispatch(quietChannelLine("m-101", "c-1", seq = 101L))
            // Quiet thread line without mention: row stays at index 2, unchanged, no re-read.
            f.store.dispatch(quietThreadLine("m-51", seq = 51L))
            // Quiet line on a Done (unlisted) channel: stays unlisted, no re-read.
            f.store.dispatch(quietChannelLine("m-301", "c-done", seq = 301L))
            runCurrent()
            advanceTimeBy(maxOf(ActivityRealtimeBackgroundRefreshIntervalMillis, ActivityRowRereadDelayMillis) + 1L)
            runCurrent()
            assertEquals(1, f.store.state.value.items.indexOfFirst { it.key == quietTargetChannelRow.key }, label)
            assertEquals("100", f.row(quietTargetChannelRow.key).latestActivitySeq, label)
            assertEquals("original channel message", f.row(quietTargetChannelRow.key).lastMessagePreview, label)
            assertEquals(1, f.row(quietTargetChannelRow.key).unreadCount, label)
            assertEquals(2, f.store.state.value.items.indexOfFirst { it.key == threadRow.key }, label)
            assertEquals("50", f.row(threadRow.key).latestActivitySeq, label)
            assertEquals("original thread reply", f.row(threadRow.key).latestActivityPreview, label)
            assertEquals(1, f.row(threadRow.key).replyCount, label)
            assertEquals(emptyList(), f.inbox.rowReads, label)
            assertEquals(1, f.inbox.listReadCount, label)

            // Quiet channel line mentioning viewer: moves to index 0, lights @, does not bump unread.
            f.store.dispatch(
                quietChannelLine("m-102", "c-1", seq = 102L, mentions = listOf(MessageMention("user", "user-1")))
            )
            runCurrent()
            assertEquals(0, f.store.state.value.items.indexOfFirst { it.key == quietTargetChannelRow.key }, label)
            assertEquals("102", f.row(quietTargetChannelRow.key).latestActivitySeq, label)
            assertEquals(true, f.row(quietTargetChannelRow.key).hasMention, label)
            assertEquals(1, f.row(quietTargetChannelRow.key).unreadCount, label)

            // Quiet thread line mentioning viewer: moves to index 0, lights @, does not bump unread.
            f.store.dispatch(
                quietThreadLine("m-52", seq = 52L, mentions = listOf(MessageMention("user", "user-1")))
            )
            runCurrent()
            assertEquals(0, f.store.state.value.items.indexOfFirst { it.key == threadRow.key }, label)
            assertEquals("52", f.row(threadRow.key).latestActivitySeq, label)
            assertEquals(true, f.row(threadRow.key).hasMention, label)
            assertEquals(1, f.row(threadRow.key).unreadCount, label)
        }
    }

    @Test
    fun peopleActivityRowsFlagGatesHistoryOnlyLinesOnChannelAndThreadRowsAcrossBothPaths() = runTest {
        val newerRow =
            activityItem("c-newer").copy(
                latestActivitySeq = "200",
                readStateLatestActivitySeq = "200",
                unreadCount = 0,
            )
        val targetChannelRow =
            activityItem("c-1").copy(
                lastMessagePreview = "original channel message",
                latestActivitySeq = "100",
                readStateLatestActivitySeq = "100",
                unreadCount = 1,
            )
        val threadRow =
            threadItem("th-1", unreadCount = 1).copy(
                latestActivityPreview = "original thread reply",
                latestActivitySeq = "50",
                readStateLatestActivitySeq = "50",
                replyCount = 1,
            )

        fun historyOnly(id: String, channelId: String, seq: Long, mentions: List<MessageMention> = emptyList()) =
            SharedActivityIntent.ApplyRealtimeEvent(
                MessageNew(
                    message(id, channelId = channelId, authorId = "system", body = "History-only notice", seq = seq).copy(
                        messageType = MessageType.System,
                        mentions = mentions,
                        countsUnread = false,
                    ),
                    systemProvenance =
                        MessageSystemProvenance(
                            systemSubtype = "channel.history_notice",
                            causalActorType = "agent",
                            causalActorId = "agent-1",
                            countsUnread = false,
                        ),
                )
            )

        for (rowPosition in listOf(false, true)) {
            // Flag ON: history-only line without mention leaves channel and thread rows untouched, no re-read.
            val on =
                loadedStore(
                    listOf(snapshot(listOf(newerRow, targetChannelRow, threadRow))),
                    rowPosition = rowPosition,
                    peopleActivityRows = true,
                )
            on.store.dispatch(historyOnly("m-101", "c-1", seq = 101L))
            on.store.dispatch(historyOnly("m-51", "th-1", seq = 51L))
            on.store.dispatch(historyOnly("m-301", "c-done", seq = 301L))
            runCurrent()
            advanceTimeBy(maxOf(ActivityRealtimeBackgroundRefreshIntervalMillis, ActivityRowRereadDelayMillis) + 1L)
            runCurrent()
            assertEquals(1, on.store.state.value.items.indexOfFirst { it.key == targetChannelRow.key })
            assertEquals("100", on.row(targetChannelRow.key).latestActivitySeq)
            assertEquals(2, on.store.state.value.items.indexOfFirst { it.key == threadRow.key })
            assertEquals("50", on.row(threadRow.key).latestActivitySeq)
            assertEquals(emptyList(), on.inbox.rowReads)
            assertEquals(1, on.inbox.listReadCount)

            // Flag ON + personal mention: still moves to index 0 and lights @.
            on.store.dispatch(historyOnly("m-102", "c-1", seq = 102L, mentions = listOf(MessageMention("user", "user-1"))))
            runCurrent()
            assertEquals(0, on.store.state.value.items.indexOfFirst { it.key == targetChannelRow.key })
            assertEquals("102", on.row(targetChannelRow.key).latestActivitySeq)
            assertEquals(true, on.row(targetChannelRow.key).hasMention)

            // Flag OFF: history-only line still moves channel row as before (#17075 rule).
            val off =
                loadedStore(
                    listOf(snapshot(listOf(newerRow, targetChannelRow, threadRow))),
                    rowPosition = rowPosition,
                    peopleActivityRows = false,
                )
            off.store.dispatch(historyOnly("m-101", "c-1", seq = 101L))
            runCurrent()
            assertEquals("101", off.row(targetChannelRow.key).latestActivitySeq)
        }
    }

    @Test
    fun liftedRowLeftOutByLaggingFirstWindowIsKeptAtTopWithBadgeDeltaAndSingleRowReread() = runTest {
        val other =
            activityItem("other-1").copy(
                lastMessageAt = "2026-11-11T09:00:00.000Z",
                latestActivitySeq = "200",
                readStateLatestActivitySeq = "200",
                unreadCount = 0,
            )
        val tailRow =
            activityItem("tail-1", unreadCount = 1).copy(
                lastMessageAt = "2026-11-11T08:00:00.000Z",
                latestActivitySeq = "50",
                readStateLatestActivitySeq = "50",
            )
        val initial = snapshot(listOf(other, tailRow), hasMore = true, totalCount = 40, totalUnreadCount = 1)
        val lagging = snapshot(listOf(other), hasMore = true, totalCount = 40, totalUnreadCount = 1)
        val checks = mutableListOf<ActivityInPlaceCheck>()
        val f = loadedStore(listOf(initial, lagging), inPlaceCheckSink = { _, check -> checks += check })

        // Live message lifts tailRow to index 0 (seq 51, unread 2).
        f.store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(
                MessageNew(message("m-51", channelId = "tail-1", seq = 51L, timestamp = "2026-11-11T10:00:00.000Z"))
            )
        )
        runCurrent()
        assertEquals(listOf(tailRow.key, other.key), f.store.state.value.items.map { it.key })
        assertEquals("51", f.row(tailRow.key).latestActivitySeq)
        assertEquals(2, f.row(tailRow.key).unreadCount)
        assertEquals(2, f.store.state.value.totalUnreadCount)

        // Lagging first-window refresh omits tailRow: kept at index 0, badge keeps +1 delta, single row re-read scheduled.
        f.store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(listOf(tailRow.key, other.key), f.store.state.value.items.map { it.key })
        assertEquals("51", f.row(tailRow.key).latestActivitySeq)
        assertEquals(2, f.row(tailRow.key).unreadCount)
        assertEquals(2, f.store.state.value.totalUnreadCount)
        val absentCheck = checks.firstOrNull { it.result == "absent" }
        assertTrue(absentCheck != null && ";keep=live_moved" in absentCheck.outcomeDetail, "expected ;keep=live_moved in $checks")

        // Single-row re-read runs with catch_up_retry and catches up to seq 51.
        advanceTimeBy(ActivityRowRereadDelayMillis + 1L)
        runCurrent()
        assertEquals(1, f.inbox.rowReads.size)
        assertEquals(listOf("tail-1"), f.inbox.rowReads.single().rowIds)
        assertEquals(InboxFetchReason.PositionReread, f.inbox.rowReads.single().reason)
        assertEquals(InboxRefreshTrigger.CatchUpRetry, f.inbox.rowReads.single().trigger?.trigger)
        val caughtUp =
            tailRow.copy(
                lastMessageAt = "2026-11-11T10:00:00.000Z",
                latestActivitySeq = "51",
                readStateLatestActivitySeq = "51",
                unreadCount = 2,
            )
        f.inbox.rowAnswer!!.complete(DataResult.Content(snapshot(listOf(caughtUp), totalCount = 40, totalUnreadCount = 2)))
        runCurrent()
        assertEquals(listOf(tailRow.key, other.key), f.store.state.value.items.map { it.key })
        assertEquals("51", f.row(tailRow.key).latestActivitySeq)
        assertEquals(2, f.row(tailRow.key).unreadCount)
        assertEquals(2, f.inbox.listReadCount, "no row_missing list re-read")
    }

    @Test
    fun liftedRowOmittedOnceByLaggingRowReadThenListedNeverLeavesList() = runTest {
        val other =
            activityItem("other-1").copy(
                lastMessageAt = "2026-11-11T09:00:00.000Z",
                latestActivitySeq = "200",
                readStateLatestActivitySeq = "200",
            )
        val tailRow =
            activityItem("tail-1", unreadCount = 1).copy(
                lastMessageAt = "2026-11-11T08:00:00.000Z",
                latestActivitySeq = "50",
                readStateLatestActivitySeq = "50",
            )
        val initial = snapshot(listOf(other, tailRow), hasMore = true, totalCount = 40, totalUnreadCount = 1)
        val lagging = snapshot(listOf(other), hasMore = true, totalCount = 40, totalUnreadCount = 1)
        val f = loadedStore(listOf(initial, lagging))

        f.store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(
                MessageNew(message("m-51", channelId = "tail-1", seq = 51L, timestamp = "2026-11-11T10:00:00.000Z"))
            )
        )
        runCurrent()
        f.store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()

        // First row read still lags and omits tail-1: row stays in list and retries.
        advanceTimeBy(ActivityRowRereadDelayMillis + 1L)
        runCurrent()
        assertEquals(1, f.inbox.rowReads.size)
        f.inbox.rowAnswer!!.complete(DataResult.Content(snapshot(emptyList())))
        runCurrent()
        assertEquals(listOf(tailRow.key, other.key), f.store.state.value.items.map { it.key })

        // Second row read lists tail-1 at seq 51: stays without ever flashing away or re-reading the list.
        advanceTimeBy(ActivityRowRereadDelayMillis + 1L)
        runCurrent()
        assertEquals(2, f.inbox.rowReads.size)
        val caughtUp =
            tailRow.copy(
                lastMessageAt = "2026-11-11T10:00:00.000Z",
                latestActivitySeq = "51",
                readStateLatestActivitySeq = "51",
                unreadCount = 2,
            )
        f.inbox.rowAnswer!!.complete(DataResult.Content(snapshot(listOf(caughtUp))))
        runCurrent()
        assertEquals(listOf(tailRow.key, other.key), f.store.state.value.items.map { it.key })
        assertEquals("51", f.row(tailRow.key).latestActivitySeq)
        assertEquals(2, f.row(tailRow.key).unreadCount)
        assertEquals(2, f.inbox.listReadCount, "no row_missing list re-read")
    }

    @Test
    fun liftedRowOmittedAcrossRowReadAndAllRetriesIsRemovedWithoutListRereadAndSubtractsDeltaAboveBaseline() = runTest {
        val other =
            activityItem("other-1").copy(
                lastMessageAt = "2026-11-11T09:00:00.000Z",
                latestActivitySeq = "200",
                readStateLatestActivitySeq = "200",
            )
        val tailRow =
            activityItem("tail-1", unreadCount = 1).copy(
                lastMessageAt = "2026-11-11T08:00:00.000Z",
                latestActivitySeq = "50",
                readStateLatestActivitySeq = "50",
            )
        val initial = snapshot(listOf(other, tailRow), hasMore = true, totalCount = 40, totalUnreadCount = 1)
        val lagging = snapshot(listOf(other), hasMore = true, totalCount = 40, totalUnreadCount = 1)
        val f = loadedStore(listOf(initial, lagging))

        f.store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(
                MessageNew(message("m-51", channelId = "tail-1", seq = 51L, timestamp = "2026-11-11T10:00:00.000Z"))
            )
        )
        runCurrent()
        f.store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()

        repeat(ActivityRowInsertMaxRetries + 1) { attempt ->
            advanceTimeBy(ActivityRowRereadDelayMillis + 1L)
            runCurrent()
            assertEquals(attempt + 1, f.inbox.rowReads.size)
            f.inbox.rowAnswer!!.complete(DataResult.Content(snapshot(emptyList())))
            runCurrent()
            if (attempt < ActivityRowInsertMaxRetries) {
                assertEquals(listOf(tailRow.key, other.key), f.store.state.value.items.map { it.key })
            }
        }
        advanceTimeBy(ActivityRealtimeBackgroundRefreshIntervalMillis + 1L)
        runCurrent()

        assertEquals(listOf(other.key), f.store.state.value.items.map { it.key })
        assertEquals(39, f.store.state.value.snapshot?.totalCount)
        // Lagging answer's totalUnreadCount=1 already counted baseline=1; removing subtracts 2 - 1 = 1.
        assertEquals(1, f.store.state.value.totalUnreadCount)
        assertEquals(ActivityRowInsertMaxRetries + 1, f.inbox.rowReads.size)
        assertEquals(2, f.inbox.listReadCount, "no row_missing list re-read")
    }

    @Test
    fun answerDeliveringLiveMovedPositionClearsKeepSoLaterFirstWindowOmittingItDropsIt() = runTest {
        val other =
            activityItem("other-1").copy(
                lastMessageAt = "2026-11-11T09:00:00.000Z",
                latestActivitySeq = "200",
                readStateLatestActivitySeq = "200",
            )
        val tailRow =
            activityItem("tail-1", unreadCount = 1).copy(
                lastMessageAt = "2026-11-11T08:00:00.000Z",
                latestActivitySeq = "50",
                readStateLatestActivitySeq = "50",
            )
        val caughtUp =
            tailRow.copy(
                lastMessageAt = "2026-11-11T10:00:00.000Z",
                latestActivitySeq = "51",
                readStateLatestActivitySeq = "51",
                unreadCount = 2,
            )
        val f =
            loadedStore(
                listOf(
                    snapshot(listOf(other, tailRow), hasMore = false, totalCount = 2, totalUnreadCount = 1),
                    snapshot(listOf(caughtUp, other), hasMore = false, totalCount = 2, totalUnreadCount = 2),
                    snapshot(listOf(other), hasMore = false, totalCount = 1, totalUnreadCount = 0),
                )
            )

        f.store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(
                MessageNew(message("m-51", channelId = "tail-1", seq = 51L, timestamp = "2026-11-11T10:00:00.000Z"))
            )
        )
        runCurrent()
        // First refresh delivers seq 51 -> clears liveMovedSeq.
        f.store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals("51", f.row(tailRow.key).latestActivitySeq)

        // Second refresh omits tail-1 -> dropped immediately, no catch_up_retry row read
        // (1-in-1 position audit from the earlier MessageNew may still run as PositionAudit).
        f.store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        advanceTimeBy(ActivityRowRereadDelayMillis + 1L)
        runCurrent()
        assertEquals(listOf(other.key), f.store.state.value.items.map { it.key })
        assertEquals(
            emptyList(),
            f.inbox.rowReads.filter { it.reason != InboxFetchReason.PositionAudit },
        )
    }

    @Test
    fun liftedRowPastFallbackTimeBoundIsNotKeptWhenFirstWindowOmitsIt() = runTest {
        val other =
            activityItem("other-1").copy(
                lastMessageAt = "2026-11-11T09:00:00.000Z",
                latestActivitySeq = "200",
                readStateLatestActivitySeq = "200",
            )
        val tailRow =
            activityItem("tail-1", unreadCount = 1).copy(
                lastMessageAt = "2026-11-11T08:00:00.000Z",
                latestActivitySeq = "50",
                readStateLatestActivitySeq = "50",
            )
        val f =
            loadedStore(
                listOf(
                    snapshot(listOf(other, tailRow), hasMore = false, totalCount = 2, totalUnreadCount = 1),
                    snapshot(listOf(other), hasMore = false, totalCount = 1, totalUnreadCount = 0),
                )
            )

        f.store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(
                MessageNew(message("m-51", channelId = "tail-1", seq = 51L, timestamp = "2026-11-11T10:00:00.000Z"))
            )
        )
        runCurrent()
        advanceTimeBy(ActivityLiveMovedKeepMillis + 1L)
        f.store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        advanceTimeBy(ActivityRowRereadDelayMillis + 1L)
        runCurrent()
        assertEquals(listOf(other.key), f.store.state.value.items.map { it.key })
        assertEquals(
            emptyList(),
            f.inbox.rowReads.filter { it.reason != InboxFetchReason.PositionAudit },
        )
    }

    // #raft-architecture:#81 (AndyLok, iOS 1.43.0, 2026-12-22 18:53-18:55Z): a task conversation row. A chat
    // message counts; the assignment receipt (a system line that @-mentions the viewer) does not count but lights
    // the @ and moves the row. The page then reads through the chat message: the count goes (the server counts only
    // chat on a task conversation), the receipt's @ past the read stays (web clearReadForChannel). Before, the read
    // left the row at 1 until the next sync row.

    private val listedTaskRow =
        threadItem("task-conv-1").copy(
            taskConversation = InboxTaskConversation(taskId = TaskId("task-1"), taskTitle = "Ship it"),
            latestActivityMessageId = MessageId("m-100"),
            latestActivitySeq = "100",
            readStateLatestActivitySeq = "100",
            replyCount = 1,
        )

    /** `message:new` for the receipt as slock sends it (messageService broadcastSystemMessage, a task conversation). */
    private fun assignmentReceipt(seq: Long): SharedActivityIntent.ApplyRealtimeEvent =
        SharedActivityIntent.ApplyRealtimeEvent(
            assertIs<MessageNew>(
                RealtimeEventMapper().map(
                    RealtimeSocketEvents.MessageNew,
                    """
                    {
                      "id": "m-$seq",
                      "channelId": "task-conv-1",
                      "seq": $seq,
                      "senderType": "user",
                      "senderId": "system",
                      "senderName": "system",
                      "messageType": "system",
                      "content": "@User One was assigned this task by @User Two",
                      "createdAt": "2026-12-22T18:54:46.000Z",
                      "systemSubtype": "task.assignment_receipt",
                      "causalActorType": "user",
                      "causalActorId": "user-2",
                      "countsUnread": true,
                      "quietForPeople": false,
                      "mentions": [{ "type": "user", "id": "user-1", "name": "User One" }],
                      "conversationContext": { "channelType": "task", "parentChannelId": "parent-channel", "parentChannelType": "channel", "taskId": "task-1" }
                    }
                    """.trimIndent(),
                )
            )
        )

    private fun localRead(channelId: String, seq: Long?) =
        SharedActivityIntent.ApplyReadReceiptPrediction(
            ReadReceiptPrediction(
                ReadReceiptOwner("production", "user-1", "server-1"),
                ChannelId(channelId),
                1L,
                seq?.let(ReadReceiptTarget::ToSeq) ?: ReadReceiptTarget.All,
            )
        )

    @Test
    fun aTaskAssignmentReceiptDoesNotCountAndAReadThroughTheChatClearsTheCountAndKeepsTheAt() = runTest {
        val f = loadedStore(listOf(snapshot(listOf(listedTaskRow))))
        f.store.dispatch(live("m-101", "task-conv-1", seq = 101L))
        runCurrent()
        assertEquals(1 to false, f.row(listedTaskRow.key).let { it.unreadCount to it.hasMention }, "a chat message counts")

        f.store.dispatch(assignmentReceipt(seq = 102L))
        runCurrent()
        assertEquals(
            listOf<Any?>(1, true, "102"),
            f.row(listedTaskRow.key).let { listOf(it.unreadCount, it.hasMention, it.latestActivitySeq) },
            "the receipt lights the @ and moves the row, and adds no unread",
        )

        // The page reads through the chat message (the receipt not yet read there).
        f.store.dispatch(localRead("task-conv-1", 101L))
        runCurrent()
        assertEquals(
            listOf<Any?>(0, true, MessageId("m-102")),
            f.row(listedTaskRow.key).let { listOf(it.unreadCount, it.hasMention, it.firstMentionMessageId) },
            "the read covers every counted message: the count goes, the receipt's @ past the read stays",
        )
        assertEquals(0, f.store.state.value.snapshot?.totalUnreadCount)

        // A read through the receipt takes the @ too.
        f.store.dispatch(localRead("task-conv-1", 102L).let { it.copy(prediction = it.prediction.copy(revision = 2L)) })
        runCurrent()
        assertEquals(0 to false, f.row(listedTaskRow.key).let { it.unreadCount to it.hasMention })
    }

    @Test
    fun aCountedMessageAfterTheReadStillKeepsATaskRowsCount() = runTest {
        // #raft-architecture:#81 (1.43.0 #7043): a read below a message that counts covers only part of the count,
        // which cannot be split here: the row stays as it is until its read state re-reads it.
        val f = loadedStore(listOf(snapshot(listOf(listedTaskRow))))
        f.store.dispatch(live("m-101", "task-conv-1", seq = 101L))
        f.store.dispatch(assignmentReceipt(seq = 102L))
        f.store.dispatch(live("m-103", "task-conv-1", seq = 103L))
        runCurrent()
        assertEquals(2 to true, f.row(listedTaskRow.key).let { it.unreadCount to it.hasMention })

        f.store.dispatch(localRead("task-conv-1", 101L))
        runCurrent()
        assertEquals(2 to true, f.row(listedTaskRow.key).let { it.unreadCount to it.hasMention }, "103 is after the read")
    }

    @Test
    fun aPlainThreadsCountedSystemLineStillCountsAndKeepsTheRowPastAReadBelowIt() = runTest {
        // A plain thread counts a system line the server counts (threadSystemMessageCounts): unchanged.
        val threadRow =
            threadItem("thread-1").copy(
                latestActivityMessageId = MessageId("m-100"),
                latestActivitySeq = "100",
                readStateLatestActivitySeq = "100",
                replyCount = 1,
            )
        val f = loadedStore(listOf(snapshot(listOf(threadRow))))
        f.store.dispatch(live("m-101", "thread-1", seq = 101L))
        f.store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(
                MessageNew(
                    message("m-102", channelId = "thread-1", authorId = "system", body = "User Three joined", seq = 102L).copy(
                        messageType = MessageType.System,
                    ),
                    systemProvenance =
                        MessageSystemProvenance(
                            systemSubtype = "channel.member_joined",
                            causalActorType = "user",
                            causalActorId = "user-3",
                            countsUnread = true,
                        ),
                )
            )
        )
        runCurrent()
        assertEquals(2, f.row(threadRow.key).unreadCount, "the thread's system line counts")

        f.store.dispatch(localRead("thread-1", 101L))
        runCurrent()
        assertEquals(2, f.row(threadRow.key).unreadCount, "a read below the counted system line leaves the row")
    }

    private fun readState(channelId: String, maxReadSeq: Long, version: Long = 2L) =
        SharedActivityIntent.ApplyRealtimeEvent(
            PerReceiverReadStateChanged(
                serverId = ServerId("server-1"),
                scopes = listOf(PerReceiverReadStateScope(ChannelId(channelId), maxReadSeq = maxReadSeq, readStateVersion = version))
            )
        )
}
