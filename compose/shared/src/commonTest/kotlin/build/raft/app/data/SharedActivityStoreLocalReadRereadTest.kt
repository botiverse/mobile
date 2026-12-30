package build.raft.app.data

import build.raft.app.data.realtime.PerReceiverReadStateCheckpoint
import build.raft.app.data.realtime.PerReceiverStateVersionStore
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.MemberId
import build.raft.app.model.MessageNew
import build.raft.app.model.PerReceiverReadStateChanged
import build.raft.app.model.PerReceiverReadStateScope
import build.raft.app.model.ServerId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * #raft-architecture:#81 (AndyLok, Android 1.43.0): a thread just opened, and a channel just read, showed their unread
 * again on a background re-read (`?ids=`) at the same latest seq (`cause=open_read_reverted`, `seq_changed=none`).
 *
 * The read's ack raised the row's read seq without its `readStateVersion`. A read state older than the ack that was
 * folded after it (an earlier read's socket fact, or a checkpoint saved before the read) has a lower cursor, so it was
 * taken for a Mark as Unread elsewhere: the read seq and the read hold went, and the next answer computed before the
 * read brought the unread back. Web takes the ack into its ledger with its version (`applyReadAllAck`).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedActivityStoreLocalReadRereadTest {
    private class RecordingInbox(var list: InboxSnapshot) : InboxRepository by FakeInboxRepository(listOf(list)) {
        var rows: InboxSnapshot = list
        var rowReads = 0

        override suspend fun loadInitial(serverId: ServerId, filter: InboxFilter, limit: Int): DataResult<InboxSnapshot> =
            DataResult.Content(list)

        override suspend fun loadRows(serverId: ServerId, rowIds: List<String>): DataResult<InboxSnapshot> {
            rowReads += 1
            return DataResult.Content(rows)
        }
    }

    /** One row kind and how it is read here: a thread opened from the list (all), a channel by its page's visible read (to a seq). */
    private enum class Shape(val scopeId: String, val target: ReadReceiptTarget) {
        OpenedThread("thread-1", ReadReceiptTarget.All),
        ReadChannel("channel-1", ReadReceiptTarget.ToSeq(100L)),
    }

    /** The read marker an answer computed before the read carries. */
    private enum class AnswerMarker(val seq: String?, val version: Long?) { None(null, null), Older("95", 1L) }

    private val owner = ReadReceiptOwner("production", "user-1", "server-1")

    private fun row(shape: Shape, seq: Long, unread: Int, marker: AnswerMarker = AnswerMarker.None, replies: Int = 5): InboxItem =
        when (shape) {
            Shape.OpenedThread -> threadItem(shape.scopeId, unreadCount = unread).copy(replyCount = replies)
            Shape.ReadChannel -> activityItem(shape.scopeId, unread)
        }.copy(
            hasMention = unread > 0,
            latestActivitySeq = seq.toString(),
            readStateLatestActivitySeq = seq.toString(),
            readStateMaxReadSeq = marker.seq,
            readStateVersion = marker.version,
        )

    private class Fixture(
        val shape: Shape,
        val store: SharedActivityStore,
        val inbox: RecordingInbox,
        val versions: PerReceiverStateVersionStore,
    ) {
        fun unread(): Pair<Int, Boolean> = store.state.value.items.single().let { it.unreadCount to it.hasMention }
    }

    private fun TestScope.loadedStore(shape: Shape, rowPosition: Boolean = true): Fixture {
        val inbox = RecordingInbox(snapshot(listOf(row(shape, seq = 100L, unread = 5))))
        val versions = PerReceiverStateVersionStore(InMemoryRaftKeyValueStore())
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                perReceiverStateVersionStore = versions,
                realtimeBackgroundRefreshIntervalMillis = ActivityRealtimeBackgroundRefreshIntervalMillis,
                nowMillis = { testScheduler.currentTime },
                inboxInPlaceEnabled = { rowPosition },
                inboxRowPositionEnabled = { rowPosition },
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        return Fixture(shape, store, inbox, versions).also { assertEquals(5 to true, it.unread()) }
    }

    /** The read here, then its write's answer 90 ms later. */
    private fun TestScope.readHere(f: Fixture, ackVersion: Long? = 3L) {
        val channelId = ChannelId(f.shape.scopeId)
        f.store.dispatch(SharedActivityIntent.ApplyReadReceiptPrediction(ReadReceiptPrediction(owner, channelId, 1L, f.shape.target)))
        runCurrent()
        assertEquals(0 to false, f.unread(), "${f.shape}: read at once")
        advanceTimeBy(90L)
        val request =
            when (val target = f.shape.target) {
                ReadReceiptTarget.All -> ReadReceiptRequest.All(channelId, owner, revision = 1L)
                is ReadReceiptTarget.ToSeq -> ReadReceiptRequest.ToSeq(channelId, target.seq, owner, revision = 1L)
            }
        f.store.dispatch(
            SharedActivityIntent.ApplyReadReceiptResult(request, succeeded = true, maxReadSeq = 100L, readStateVersion = ackVersion)
        )
        runCurrent()
    }

    private fun TestScope.readState(f: Fixture, maxReadSeq: Long, version: Long) {
        f.store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(
                PerReceiverReadStateChanged(
                    serverId = ServerId("server-1"),
                    scopes = listOf(PerReceiverReadStateScope(ChannelId(f.shape.scopeId), maxReadSeq = maxReadSeq, readStateVersion = version)),
                )
            )
        )
        runCurrent()
    }

    /** A background row re-read (asked by a message at or below the row's position), answered with [answer]. */
    private fun TestScope.reread(f: Fixture, answer: InboxItem) {
        f.inbox.rows = snapshot(listOf(answer))
        val before = f.inbox.rowReads
        f.store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(MessageNew(message("m-old-$before", channelId = f.shape.scopeId, seq = 90L - before)))
        )
        advanceTimeBy(ActivityRowRereadDelayMillis + 1L)
        runCurrent()
        assertTrue(f.inbox.rowReads > before, "the row was re-read")
    }

    private val cases = Shape.entries.flatMap { shape -> AnswerMarker.entries.map { marker -> shape to marker } }

    @Test
    fun anEarlierReadsStateAfterTheAckDoesNotBringTheUnreadBack() = runTest {
        for ((shape, marker) in cases) {
            val label = "$shape, answer marker $marker"
            val f = loadedStore(shape)
            readHere(f)
            // An earlier read's `read_state:updated` (version 2) comes after this read's answer (version 3).
            readState(f, maxReadSeq = 97L, version = 2L)
            reread(f, row(shape, seq = 100L, unread = 5, marker = marker))
            assertEquals(0 to false, f.unread(), "$label: computed before the read, same latest seq: stays read")

            // This read's own state, then one more lagging answer.
            readState(f, maxReadSeq = 100L, version = 3L)
            reread(f, row(shape, seq = 100L, unread = 5, marker = marker))
            assertEquals(0 to false, f.unread(), "$label: still read")

            reread(f, row(shape, seq = 101L, unread = 1, marker = marker, replies = 6))
            assertEquals(1 to true, f.unread(), "$label: a newer latest seq is unread")
        }
    }

    @Test
    fun aCheckpointSavedBeforeTheReadDoesNotBringTheUnreadBack() = runTest {
        for ((shape, marker) in cases) {
            val label = "$shape, answer marker $marker"
            val f = loadedStore(shape)
            // Held from before (another store of this process, or an earlier run), not folded into this row yet.
            f.versions.writeReadStateCheckpoint(
                ServerId("server-1"),
                MemberId("user-1"),
                ChannelId(shape.scopeId),
                PerReceiverReadStateCheckpoint(version = 1L, maxReadSeq = 95L),
            )
            readHere(f)
            // The first answer after the ack is a list one (the log's `local_read` at 34.492), the second the re-read.
            f.inbox.list = snapshot(listOf(row(shape, seq = 100L, unread = 5, marker = marker)))
            f.store.dispatch(SharedActivityIntent.Refresh)
            runCurrent()
            assertEquals(0 to false, f.unread(), "$label: the list answer")
            reread(f, row(shape, seq = 100L, unread = 5, marker = marker))
            assertEquals(0 to false, f.unread(), "$label: the row re-read")

            reread(f, row(shape, seq = 101L, unread = 1, marker = marker, replies = 6))
            assertEquals(1 to true, f.unread(), "$label: a newer latest seq is unread")
        }
    }

    @Test
    fun aMarkAsUnreadElsewhereAfterTheReadStillShowsTheUnread() = runTest {
        for (shape in Shape.entries) {
            val f = loadedStore(shape)
            readHere(f)
            // Newer than the ack, its cursor moved back: a counted Mark as Unread on another device.
            readState(f, maxReadSeq = 95L, version = 4L)
            reread(f, row(shape, seq = 100L, unread = 5).copy(readStateMaxReadSeq = "95", readStateVersion = 4L))
            assertEquals(5 to true, f.unread(), "$shape")
        }
    }

    @Test
    fun aHoldOutlastsAMarkerPastTheAckAtTheSameLatestSeq() = runTest {
        // Without the position rule the hold alone keeps the row: a quiet line (102) stored past the read moves the
        // read-state marker, not the row's latest seq, so the unread served at 100 is all read.
        val f = loadedStore(Shape.ReadChannel, rowPosition = false)
        readHere(f)
        for (marker in AnswerMarker.entries) {
            f.inbox.list =
                snapshot(listOf(row(Shape.ReadChannel, seq = 100L, unread = 5, marker = marker).copy(readStateLatestActivitySeq = "102")))
            f.store.dispatch(SharedActivityIntent.Refresh)
            runCurrent()
            assertEquals(0 to false, f.unread(), "answer marker $marker")
        }
        // #raft-architecture:#81: RisingWave lags Postgres, so fresh Postgres `readStateMaxReadSeq = 100`
        // paired with stale RisingWave `unreadCount = 1` at the same `latestActivitySeq = 100` (plus quiet
        // line `readStateLatestActivitySeq = 102`) must stay read.
        f.inbox.list =
            snapshot(
                listOf(row(Shape.ReadChannel, seq = 100L, unread = 1).copy(readStateLatestActivitySeq = "102", readStateMaxReadSeq = "100", readStateVersion = 3L))
            )
        f.store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(0 to false, f.unread(), "fresh Postgres read marker with lagging RW unread at same latest seq stays read")

        // A genuinely newer counting message (latestActivitySeq = 101 > 100) releases the hold immediately.
        f.inbox.list =
            snapshot(
                listOf(row(Shape.ReadChannel, seq = 101L, unread = 1).copy(readStateLatestActivitySeq = "102", readStateMaxReadSeq = "100", readStateVersion = 3L))
            )
        f.store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(1 to true, f.unread(), "a newer counting latest seq releases the hold")
    }

    @Test
    fun concurrentListRefreshAndPostAckRereadWithPreExistingCheckpointStayRead() = runTest {
        // #raft-architecture:#81 Gap A: a concurrent GET in flight during local_read (and a stale GET 1.2s after
        // read POST 200 — with or without readStateVersion) must not false-rewind on an older checkpoint.
        for (ackVersion in listOf(3L, null)) {
            for (shape in Shape.entries) {
                val label = "$shape ackVersion=$ackVersion"
                val f = loadedStore(shape)
                // Older checkpoint from Home or earlier session.
                f.versions.writeReadStateCheckpoint(
                    ServerId("server-1"),
                    MemberId("user-1"),
                    ChannelId(shape.scopeId),
                    PerReceiverReadStateCheckpoint(version = 1L, maxReadSeq = 95L),
                )
                // Start local read (prediction armed; POST still in flight).
                val channelId = ChannelId(shape.scopeId)
                f.store.dispatch(
                    SharedActivityIntent.ApplyReadReceiptPrediction(ReadReceiptPrediction(owner, channelId, 1L, shape.target))
                )
                runCurrent()
                assertEquals(0 to false, f.unread(), "$label: cleared at prediction")

                // Concurrent list_refresh arrives BEFORE the read POST acks, returning stale unread=5.
                f.inbox.list = snapshot(listOf(row(shape, seq = 100L, unread = 5, marker = AnswerMarker.Older)))
                f.store.dispatch(SharedActivityIntent.Refresh)
                runCurrent()
                assertEquals(0 to false, f.unread(), "$label: concurrent list_refresh stays read")

                // Read POST returns 200 (with or without readStateVersion).
                advanceTimeBy(120L)
                val request =
                    when (val target = shape.target) {
                        ReadReceiptTarget.All -> ReadReceiptRequest.All(channelId, owner, revision = 1L)
                        is ReadReceiptTarget.ToSeq -> ReadReceiptRequest.ToSeq(channelId, target.seq, owner, revision = 1L)
                    }
                f.store.dispatch(
                    SharedActivityIntent.ApplyReadReceiptResult(request, succeeded = true, maxReadSeq = 100L, readStateVersion = ackVersion)
                )
                runCurrent()

                // 1.2s after read POST 200: stale list_refresh and background_reread both stay read.
                advanceTimeBy(1_200L)
                f.inbox.list = snapshot(listOf(row(shape, seq = 100L, unread = 5, marker = AnswerMarker.Older)))
                f.store.dispatch(SharedActivityIntent.Refresh)
                runCurrent()
                assertEquals(0 to false, f.unread(), "$label: post-ack list_refresh stays read")

                reread(f, row(shape, seq = 100L, unread = 5, marker = AnswerMarker.Older))
                assertEquals(0 to false, f.unread(), "$label: post-ack background_reread stays read")
            }
        }
    }

    @Test
    fun remoteMarkUnreadArrivingWhileReadAckInFlightStillAppliesOnceAckLands() = runTest {
        // #raft-architecture:#81 Gap A: a remote counted Mark as Unread (v4) arriving before our older read's
        // HTTP response (v3) must not be lost — once our v3 ack settles, v4 > v3 rewinds and shows unread.
        val f = loadedStore(Shape.ReadChannel)
        val channelId = ChannelId(Shape.ReadChannel.scopeId)
        f.store.dispatch(
            SharedActivityIntent.ApplyReadReceiptPrediction(ReadReceiptPrediction(owner, channelId, 1L, Shape.ReadChannel.target))
        )
        runCurrent()
        assertEquals(0 to false, f.unread())

        // Remote Mark as Unread (v4, cursor 95) arrives via socket while HTTP ack (v3) is still in flight.
        readState(f, maxReadSeq = 95L, version = 4L)

        // Our older HTTP response (v3, cursor 100) returns: v4 > v3 takes effect and drops the read hold.
        f.store.dispatch(
            SharedActivityIntent.ApplyReadReceiptResult(
                ReadReceiptRequest.ToSeq(channelId, 100L, owner, revision = 1L),
                succeeded = true,
                maxReadSeq = 100L,
                readStateVersion = 3L,
            )
        )
        runCurrent()
        f.inbox.list =
            snapshot(listOf(row(Shape.ReadChannel, seq = 100L, unread = 5).copy(readStateMaxReadSeq = "95", readStateVersion = 4L)))
        f.store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(5 to true, f.unread(), "remote Mark as Unread v4 > ack v3 shows unread")
    }

    @Test
    fun readAckClearsAppliedLiveSeqsSoStaleRereadBelowThemDoesNotResurrectUnread() = runTest {
        // #raft-architecture:#81 Gap B: live message 101 applied above served position 100, then read locally
        // and acked at 101. Even after the read hold expires (or is absent), a stale list_refresh /
        // background_reread at position 100 must not replay 101 back as unread.
        val f = loadedStore(Shape.ReadChannel)
        f.store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(MessageNew(message("m-101", channelId = "channel-1", seq = 101L)))
        )
        runCurrent()
        assertEquals(6 to true, f.unread())

        val channelId = ChannelId("channel-1")
        f.store.dispatch(
            SharedActivityIntent.ApplyReadReceiptPrediction(ReadReceiptPrediction(owner, channelId, 1L, ReadReceiptTarget.ToSeq(101L)))
        )
        runCurrent()
        assertEquals(0 to false, f.unread())
        f.store.dispatch(
            SharedActivityIntent.ApplyReadReceiptResult(
                ReadReceiptRequest.ToSeq(channelId, 101L, owner, revision = 1L),
                succeeded = true,
                maxReadSeq = 101L,
                readStateVersion = 3L,
            )
        )
        runCurrent()

        // Advance past readOverlay hold expiry so only rowPositions (readSeq + applied) protects the row.
        advanceTimeBy(ActivityLocalMutationHoldMillis + 1_000L)
        f.inbox.list =
            snapshot(listOf(row(Shape.ReadChannel, seq = 100L, unread = 5).copy(readStateMaxReadSeq = "101", readStateVersion = 3L)))
        f.store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(0 to false, f.unread(), "stale list_refresh at 100 must not resurrect read live seq 101")

        reread(f, row(Shape.ReadChannel, seq = 100L, unread = 5).copy(readStateMaxReadSeq = "101", readStateVersion = 3L))
        assertEquals(0 to false, f.unread(), "stale background_reread at 100 must not resurrect read live seq 101")

        // A genuinely newer live message 102 after the read still counts.
        f.store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(MessageNew(message("m-102", channelId = "channel-1", seq = 102L)))
        )
        runCurrent()
        assertEquals(1 to false, f.unread(), "live message 102 past readSeq 101 counts")
    }

    @Test
    fun laggingRwUnreadWithFreshPostgresReadStateAndQuietLineStaysReadInBothModes() = runTest {
        // #raft-architecture:#81 Gap C: 1.5s after read POST 200, Postgres has fresh readStateMaxReadSeq=100
        // and quiet line readStateLatestActivitySeq=102, while RisingWave still serves unreadCount=5 at
        // latestActivitySeq=100. Must stay read on both list_refresh and background_reread; genuine
        // markedUnread=true or newer latestActivitySeq=101 must still show unread.
        for (rowPosition in listOf(false, true)) {
            val f = loadedStore(Shape.ReadChannel, rowPosition = rowPosition)
            readHere(f)
            advanceTimeBy(1_500L)

            val laggingWithFreshReadState =
                row(Shape.ReadChannel, seq = 100L, unread = 5)
                    .copy(readStateLatestActivitySeq = "102", readStateMaxReadSeq = "100", readStateVersion = 3L)
            f.inbox.list = snapshot(listOf(laggingWithFreshReadState))
            f.store.dispatch(SharedActivityIntent.Refresh)
            runCurrent()
            assertEquals(0 to false, f.unread(), "rowPosition=$rowPosition: list_refresh stays read")

            if (rowPosition) {
                reread(f, laggingWithFreshReadState)
                assertEquals(0 to false, f.unread(), "rowPosition=true: background_reread stays read")
            }

            // Genuine newer counting message at 101 shows unread.
            f.inbox.list =
                snapshot(
                    listOf(
                        row(Shape.ReadChannel, seq = 101L, unread = 1)
                            .copy(readStateLatestActivitySeq = "102", readStateMaxReadSeq = "100", readStateVersion = 3L)
                    )
                )
            f.store.dispatch(SharedActivityIntent.Refresh)
            runCurrent()
            assertEquals(1 to true, f.unread(), "rowPosition=$rowPosition: newer counting seq 101 is unread")
        }

        // Genuine markedUnread=true on the served row releases the hold even at latestActivitySeq=100.
        val markedFixture = loadedStore(Shape.ReadChannel, rowPosition = false)
        readHere(markedFixture)
        markedFixture.inbox.list =
            snapshot(
                listOf(
                    row(Shape.ReadChannel, seq = 100L, unread = 1)
                        .copy(
                            readStateLatestActivitySeq = "102",
                            readStateMaxReadSeq = "100",
                            readStateVersion = 4L,
                            markedUnread = true,
                        )
                )
            )
        markedFixture.store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(1 to true, markedFixture.unread(), "markedUnread=true releases the hold")
    }

    @Test
    fun markReadFallsBackToLatestActivitySeqForNonJointKnownSeqOnly() = runTest {
        // #raft-architecture:#81 Gap D: markRead uses max(readStateLatestActivitySeq, latestActivitySeq) as
        // knownSeq for non-joint rows so the offline outbox does not drop or lag behind live patches, while
        // keeping readStateLatestActivitySeq alone for joint rows.
        val pendingStore = ReadReceiptPendingStore(InMemoryRaftKeyValueStore())
        val gate = CompletableDeferred<DataResult<ReadReceiptResult>>()
        val readRepo =
            object : ReadReceiptRepository by FakeReadReceiptRepository() {
                override suspend fun markChannelReadAll(channelId: ChannelId): DataResult<ReadReceiptResult> = gate.await()
                override suspend fun markChannelReadAll(serverId: ServerId, channelId: ChannelId): DataResult<ReadReceiptResult> = gate.await()
            }
        val coordinator =
            ReadReceiptCoordinator(
                scope = backgroundScope,
                repository = readRepo,
                pendingStore = pendingStore,
            )
        val nonJointRow =
            activityItem("channel-1", unreadCount = 2).copy(
                latestActivitySeq = "105",
                readStateLatestActivitySeq = "100",
            )
        val jointRow =
            activityItem("joint-1", unreadCount = 2).copy(
                channelKind = ConversationKind.Joint,
                channelType = "joint",
                latestActivitySeq = "999",
                readStateLatestActivitySeq = "50",
            )
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = FakeInboxRepository(listOf(snapshot(listOf(nonJointRow, jointRow)))),
                nowMillis = { testScheduler.currentTime },
                readReceiptOwnerFactory = { serverId, userId -> ReadReceiptOwner("production", userId, serverId) },
            )
        store.updateRuntimeIntegrations(
            readReceiptCoordinator = coordinator,
            readReceiptOwnerFactory = { serverId, userId -> ReadReceiptOwner("production", userId, serverId) },
        )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        store.dispatch(SharedActivityIntent.MarkRead(nonJointRow))
        store.dispatch(SharedActivityIntent.MarkRead(jointRow))
        runCurrent()

        assertEquals(105L, pendingStore.seq(owner, ChannelId("channel-1")), "non-joint row uses higher latestActivitySeq")
        assertEquals(50L, pendingStore.seq(owner, ChannelId("joint-1")), "joint row never mixes latestActivitySeq into knownSeq")
    }

    @Test
    fun inFlightToSeqReadReleasesImmediatelyOnNewerUnreadAnswerWithoutRowUnjudgedBounce() = runTest {
        // #raft-architecture:#81 Cases 1 & 3 (12-28 iOS thread 2.5s / 12-30 Android thread 35s):
        // Row starts at seq=100 (unread=1). A bounded ToSeq(100) prediction clears it locally while POST /read
        // is still in flight. A foreground refresh returns newer unread messages at seq=105 (unread=3,
        // readStateMaxReadSeq=100). The hold must release immediately with seq_changed != none (never hold 3
        // unread messages at 0 while advancing latestActivitySeq to 105 and then bounce back via row_unjudged).
        val channelId = ChannelId(Shape.ReadChannel.scopeId)
        val inbox = RecordingInbox(snapshot(listOf(row(Shape.ReadChannel, seq = 100L, unread = 1))))
        val versions = PerReceiverStateVersionStore(InMemoryRaftKeyValueStore())
        val flips = mutableListOf<ActivityUnreadStateFlipped>()
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                perReceiverStateVersionStore = versions,
                realtimeBackgroundRefreshIntervalMillis = ActivityRealtimeBackgroundRefreshIntervalMillis,
                nowMillis = { testScheduler.currentTime },
                inboxInPlaceEnabled = { true },
                inboxRowPositionEnabled = { true },
                unreadFlipSink = { _, event -> flips += event },
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        assertEquals(1, store.state.value.items.single().unreadCount)

        store.dispatch(
            SharedActivityIntent.ApplyReadReceiptPrediction(
                ReadReceiptPrediction(owner, channelId, 1L, ReadReceiptTarget.ToSeq(100L))
            )
        )
        runCurrent()
        assertEquals(0, store.state.value.items.single().unreadCount)

        val newerServerRow =
            row(Shape.ReadChannel, seq = 105L, unread = 3)
                .copy(readStateMaxReadSeq = "100", readStateVersion = 2L)
        inbox.list = snapshot(listOf(newerServerRow))
        inbox.rows = snapshot(listOf(newerServerRow))
        store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(3, store.state.value.items.single().unreadCount, "newer unread messages past ToSeq(100) show immediately")
        assertEquals("105", store.state.value.items.single().latestActivitySeq)
        val toUnreadFlip = flips.single { it.direction == ActivityUnreadFlipDirection.ToUnread }
        assertEquals(ActivityUnreadFlipCause.NewerActivity, toUnreadFlip.cause)
        assertEquals(ActivityUnreadSeqChange.Both, toUnreadFlip.seqChanged)

        // When the in-flight ToSeq(100) POST later acks, no spurious row_unjudged reread is triggered.
        store.dispatch(
            SharedActivityIntent.ApplyReadReceiptResult(
                ReadReceiptRequest.ToSeq(channelId, 100L, owner, revision = 1L),
                succeeded = true,
                maxReadSeq = 100L,
                readStateVersion = 2L,
            )
        )
        advanceTimeBy(ActivityRowRereadDelayMillis + 100L)
        runCurrent()
        assertEquals(0, inbox.rowReads, "no spurious row_unjudged reread after ToSeq ack")
        assertEquals(3, store.state.value.items.single().unreadCount, "row remains accurately unread at 3")
    }

    @Test
    fun firstOpenReadOnAbsentFrontierSurvivesLaggingAbsentAnswerAfterV1Socket() = runTest {
        // #raft-architecture:#81 Case 4 (12-29 04:29 iOS DM 2.5s open_read_reverted):
        // A never-before-read DM (`readState: absent`, `readStateLatestActivitySeq = null`,
        // `latestActivitySeq = 30534801`, `unread = 1`) is opened from Activity (`open_read` / read-all).
        // 1) A lagging refresh arrives while POST /read-all is in flight (still absent + unread=1): kept read.
        // 2) POST /read-all returns v1/30534801 and socket `read_state:updated` v1 arrives: `higherKept` uses
        //    `latestActivitySeq` so confirmRead returns Held (zero spurious `row_unjudged` row reads).
        // 3) Even if a subsequent refresh starts after v1 and hits lagging RisingWave still returning
        //    `readStateAbsent = true, unread = 1`, `Forget` does not wipe out the active local read hold,
        //    preventing `open_read_reverted` until RisingWave catches up with v1.
        val dmChannelId = ChannelId("dm-first-read")
        val initialDm =
            activityItem(dmChannelId.value, unreadCount = 1).copy(
                key = "dm:${dmChannelId.value}",
                kind = build.raft.app.model.InboxItemKind.DirectMessage,
                channelKind = ConversationKind.DirectMessage,
                hasMention = false,
                latestActivitySeq = "30534801",
                readStateLatestActivitySeq = null,
                readStateMaxReadSeq = null,
                readStateVersion = null,
                readStateAbsent = true,
            )
        val inbox = RecordingInbox(snapshot(listOf(initialDm)))
        val versions = PerReceiverStateVersionStore(InMemoryRaftKeyValueStore())
        val flips = mutableListOf<ActivityUnreadStateFlipped>()
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                perReceiverStateVersionStore = versions,
                realtimeBackgroundRefreshIntervalMillis = ActivityRealtimeBackgroundRefreshIntervalMillis,
                nowMillis = { testScheduler.currentTime },
                inboxInPlaceEnabled = { true },
                inboxRowPositionEnabled = { true },
                unreadFlipSink = { _, event -> flips += event },
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        assertEquals(1, store.state.value.items.single().unreadCount)

        // Open the unread DM (open_read -> noteOpened + ReadReceiptTarget.All).
        store.dispatch(SharedActivityIntent.RowOpened(initialDm))
        store.dispatch(
            SharedActivityIntent.ApplyReadReceiptPrediction(
                ReadReceiptPrediction(owner, dmChannelId, 1L, ReadReceiptTarget.All),
            )
        )
        runCurrent()
        assertEquals(0, store.state.value.items.single().unreadCount)

        // Refresh while POST /read-all is still in flight returns lagging absent row.
        inbox.list = snapshot(listOf(initialDm))
        store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(0, store.state.value.items.single().unreadCount, "held read while POST /read-all is in flight")

        // POST /read-all acks with v1 / 30534801 and socket delivers read_state:updated v1.
        store.dispatch(
            SharedActivityIntent.ApplyReadReceiptResult(
                ReadReceiptRequest.All(dmChannelId, owner, revision = 1L),
                succeeded = true,
                maxReadSeq = 30534801L,
                readStateVersion = 1L,
            )
        )
        store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(
                PerReceiverReadStateChanged(
                    serverId = ServerId("server-1"),
                    scopes = listOf(PerReceiverReadStateScope(dmChannelId, maxReadSeq = 30534801L, readStateVersion = 1L)),
                )
            )
        )
        advanceTimeBy(ActivityRowRereadDelayMillis + 100L)
        runCurrent()
        assertEquals(0, inbox.rowReads, "first read ack covering latestActivitySeq must not trigger spurious row_unjudged")

        // A later refresh starts AFTER v1 was accepted, yet hits lagging RisingWave still serving `readStateAbsent = true`.
        advanceTimeBy(1_000L)
        inbox.list = snapshot(listOf(initialDm))
        store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(
            0,
            store.state.value.items.single().unreadCount,
            "lagging absent answer must not wipe out active local read hold or revert open_read",
        )
        assertTrue(
            flips.none { it.direction == ActivityUnreadFlipDirection.ToUnread },
            "no open_read_reverted flip: $flips",
        )

        // Once RisingWave catches up with v1 (unread=0, version=1), the checkpoint re-accepts cleanly.
        val caughtUpDm =
            initialDm.copy(
                unreadCount = 0,
                readStateAbsent = false,
                readStateVersion = 1L,
                readStateMaxReadSeq = "30534801",
                readStateLatestActivitySeq = "30534801",
            )
        inbox.list = snapshot(listOf(caughtUpDm))
        store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(0, store.state.value.items.single().unreadCount)
    }
}
