package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.ChannelId
import build.raft.app.model.InboxItemKind
import build.raft.app.network.sync.SyncCoreLocalWriteOwner
import build.raft.app.network.sync.SyncCoreViewerStateWrite
import build.raft.app.network.sync.SyncCoreViewerWriteSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive

/**
 * `#triage:#1019` (web parity with `botiverse/slock#20075`): `slock.activity.read_all_settled`
 * telemetry tests covering wire serialization, caps, leftover arithmetic, 20 s settlement,
 * `202` pending deferral, total-hold deferral (`hold_expired`), local mark-unread exclusion,
 * write failure, server switch, filter switching, and superseded presses.
 */
@OptIn(ExperimentalCoroutinesApi::class, RaftCoreInternalApi::class)
class SharedActivityReadAllSettledTraceTest {
    private data class CapturedSettled(val serverId: String, val event: ActivityReadAllSettledEvent)

    @Test
    fun toTraceAttrsSerializesExactWireContractCapsAt1000AndContainsNoIdentifiers() {
        val judged =
            ActivityReadAllSettledEvent(
                outcome = ActivityReadAllOutcome.Judged,
                wasPending = true,
                screenLeftover = 2_500,
                serverLeftover = -3,
                holdExpired = true,
            ).toTraceAttrs()

        assertEquals(setOf("outcome", "was_pending", "screen_leftover", "server_leftover", "hold_expired"), judged.keys)
        assertEquals("judged", judged["outcome"]?.jsonPrimitive?.content)
        assertEquals(true, judged["was_pending"]?.jsonPrimitive?.boolean)
        assertEquals(ActivityReadAllLeftoverCap, judged["screen_leftover"]?.jsonPrimitive?.int)
        assertEquals(0, judged["server_leftover"]?.jsonPrimitive?.int)
        assertEquals(true, judged["hold_expired"]?.jsonPrimitive?.boolean)

        val judgedWithoutServerFetch =
            ActivityReadAllSettledEvent(
                outcome = ActivityReadAllOutcome.Judged,
                wasPending = false,
                screenLeftover = 4,
                serverLeftover = null,
                holdExpired = false,
            ).toTraceAttrs()
        assertEquals(setOf("outcome", "was_pending", "screen_leftover", "hold_expired"), judgedWithoutServerFetch.keys)
        assertFalse("server_leftover" in judgedWithoutServerFetch)
        assertEquals(4, judgedWithoutServerFetch["screen_leftover"]?.jsonPrimitive?.int)
        assertEquals(false, judgedWithoutServerFetch["hold_expired"]?.jsonPrimitive?.boolean)

        val notJudged =
            ActivityReadAllSettledEvent(
                outcome = ActivityReadAllOutcome.NotJudged,
                wasPending = false,
                notJudgedReason = ActivityReadAllNotJudgedReason.FilteredView,
            ).toTraceAttrs()
        assertEquals(setOf("outcome", "was_pending", "not_judged_reason"), notJudged.keys)
        assertEquals("not_judged", notJudged["outcome"]?.jsonPrimitive?.content)
        assertEquals(false, notJudged["was_pending"]?.jsonPrimitive?.boolean)
        assertEquals("filtered_view", notJudged["not_judged_reason"]?.jsonPrimitive?.content)

        val writeFailed =
            ActivityReadAllSettledEvent(
                outcome = ActivityReadAllOutcome.WriteFailed,
                wasPending = false,
            ).toTraceAttrs()
        assertEquals(setOf("outcome", "was_pending"), writeFailed.keys)
        assertEquals("write_failed", writeFailed["outcome"]?.jsonPrimitive?.content)
    }

    @Test
    fun leftoverHelpersExcludeNewerActivityMarkedUnreadNonCanonicalSeqAndNonConversations() {
        val chOld = activityItem("ch-old", unreadCount = 2).copy(latestActivitySeq = "10")
        val chNew = activityItem("ch-new", unreadCount = 3).copy(latestActivitySeq = "11")
        val chMarked = activityItem("ch-marked", unreadCount = 1).copy(latestActivitySeq = "9")
        val chNoSeq = activityItem("ch-noseq", unreadCount = 4).copy(latestActivitySeq = null)
        val threadOld = threadItem("th-old", unreadCount = 2).copy(latestActivitySeq = "10")
        val objRow =
            activityItem("obj-1", unreadCount = 5).copy(
                key = "object:artifact:1",
                kind = InboxItemKind.Object,
                latestActivitySeq = "999",
            )
        val mentionRow = mentionActionItem("res-1").copy(unreadCount = 2, latestActivitySeq = "998")

        // Max seq ignores non-conversation rows (Object, MentionAction).
        assertEquals("11", activityReadAllMaxListedSeq(listOf(chOld, chNew, chNoSeq, objRow, mentionRow)))
        assertNull(activityReadAllMaxListedSeq(listOf(chNoSeq, objRow, mentionRow)))

        // Total 12 = chOld(2) + threadOld(2) + chNew(3) + chMarked(1) + chNoSeq(4).
        // Explained = chNew(3) + chMarked(1) + chNoSeq(4) = 8 -> leftover = 4.
        val leftover =
            activityReadAllLeftover(
                throughSeq = "10",
                totalUnreadCount = 12,
                items = listOf(chOld, chNew, chMarked, chNoSeq, threadOld, objRow, mentionRow),
                markedUnreadScopeIds = setOf("ch-marked"),
            )
        assertEquals(4, leftover)
    }

    @Test
    fun markAllRead200CleanSettledEmitsOnceAfter20sAndExcludesNewerActivity() = runTest {
        val oldRow = activityItem("channel-1", unreadCount = 2).copy(latestActivitySeq = "100")
        val newerRow = activityItem("channel-new", unreadCount = 1).copy(latestActivitySeq = "101")
        val inbox =
            FakeInboxRepository(
                initialSnapshots =
                    listOf(
                        snapshot(listOf(oldRow), totalCount = 1, totalUnreadCount = 2),
                        snapshot(
                            listOf(newerRow, oldRow.copy(unreadCount = 0)),
                            totalCount = 2,
                            totalUnreadCount = 1,
                        ),
                    )
            )
        val captured = mutableListOf<CapturedSettled>()
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                readReceiptRepository = FakeReadReceiptRepository(),
                nowMillis = { testScheduler.currentTime },
                activityReadAllTraceSink = { sid, event -> captured += CapturedSettled(sid, event) },
            )

        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        store.dispatch(SharedActivityIntent.MarkAllRead)
        runCurrent()

        advanceTimeBy(19_000L)
        runCurrent()
        assertTrue(captured.isEmpty(), "must not emit before 20 s")

        advanceTimeBy(100_000L)
        runCurrent()
        assertEquals(1, store.state.value.totalUnreadCount)
        val settled = captured.single()
        assertEquals("server-1", settled.serverId)
        assertEquals(
            ActivityReadAllSettledEvent(
                outcome = ActivityReadAllOutcome.Judged,
                wasPending = false,
                screenLeftover = 0,
                serverLeftover = 0,
                holdExpired = false,
            ),
            settled.event,
        )
    }

    @Test
    fun serverLeftoverBeyondFirstPageIsReportedOnBothScreenAndServer() = runTest {
        val row = activityItem("channel-1", unreadCount = 2).copy(latestActivitySeq = "100")
        val inbox =
            FakeInboxRepository(
                initialSnapshots =
                    listOf(
                        snapshot(listOf(row), totalCount = 1, totalUnreadCount = 2),
                        // Post-write first page has row read, but server still reports 3 unread beyond page 1.
                        snapshot(listOf(row.copy(unreadCount = 0)), totalCount = 1, totalUnreadCount = 3),
                    )
            )
        val captured = mutableListOf<CapturedSettled>()
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                readReceiptRepository = FakeReadReceiptRepository(),
                nowMillis = { testScheduler.currentTime },
                activityReadAllTraceSink = { sid, event -> captured += CapturedSettled(sid, event) },
            )

        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        store.dispatch(SharedActivityIntent.MarkAllRead)
        runCurrent()

        advanceTimeBy(20_000L)
        runCurrent()
        assertEquals(
            ActivityReadAllSettledEvent(
                outcome = ActivityReadAllOutcome.Judged,
                wasPending = false,
                screenLeftover = 3,
                serverLeftover = 3,
                holdExpired = false,
            ),
            captured.single().event,
        )
    }

    @Test
    fun pending202WaitsForFrontierAndDefersWhenReadAllHoldSuppressesServerAnswerWithoutExtraRequest() = runTest {
        val pending202 =
            ReadMutationPendingReceipt(
                mutationId = "0d4f8a52-8c1e-4b8f-9f0e-3a6c2b1d5e77",
                authoritySeq = 500L,
                frontierUrl = "/api/read-mutations/frontier?mutationId=0d4f8a52-8c1e-4b8f-9f0e-3a6c2b1d5e77",
            )
        val pendingReadAll = CompletableDeferred<DataResult<ReadReceiptResult>>()
        val readReceipts = FakeReadReceiptRepository(pendingInboxReadAllResult = pendingReadAll)
        var frontierTerminal = false
        readReceipts.frontierPollResponder = { _, _, _ -> frontierTerminal }

        val row = activityItem("channel-1", unreadCount = 2).copy(latestActivitySeq = "100")
        val inbox =
            FakeInboxRepository(
                initialSnapshots =
                    listOf(
                        snapshot(listOf(row), totalCount = 1, totalUnreadCount = 5),
                        // Post-terminal fetch still returns lagging pre-write row (suppressed by readOverlay ->
                        // keeps readAllTotalHold active with keptServerAnswer = true) and raw server total = 5.
                        snapshot(listOf(row), totalCount = 1, totalUnreadCount = 5),
                    )
            )
        val captured = mutableListOf<CapturedSettled>()
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                readReceiptRepository = readReceipts,
                nowMillis = { testScheduler.currentTime },
                localMutationHoldMillis = 90_000L,
                pendingReadAllPollDelayMillis = 1_000L,
                pendingReadAllMaxPolls = 10,
                readAllPostWriteCatchUpMillis = 90_000L,
                activityReadAllTraceSink = { sid, event -> captured += CapturedSettled(sid, event) },
            )

        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        store.dispatch(SharedActivityIntent.MarkAllRead)
        runCurrent()
        pendingReadAll.complete(DataResult.Content(ReadReceiptResult(changed = true, pendingMutation = pending202)))
        runCurrent()

        // While 202 is still pending for 5 s, no timer has started.
        advanceTimeBy(5_000L)
        runCurrent()
        assertTrue(captured.isEmpty())
        assertEquals(1, inbox.initialLoadCount)

        // Frontier becomes terminal -> post-write refresh #2 runs, gets suppressed by hold.
        frontierTerminal = true
        advanceTimeBy(1_000L)
        runCurrent()
        assertEquals(2, inbox.initialLoadCount)

        // At 20 s (and 85 s) after terminal, hold is still active (expires at +90 s), so check defers.
        advanceTimeBy(85_000L)
        runCurrent()
        assertTrue(captured.isEmpty(), "must defer while readAllTotalHold is suppressing a server answer")
        assertEquals(2, inbox.initialLoadCount, "must not send any extra network request")

        // At +95 s (hold expiry 90 s + 5 s grace), settles once with hold_expired = true, was_pending = true.
        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals(2, inbox.initialLoadCount, "still zero extra network requests")
        assertEquals(
            ActivityReadAllSettledEvent(
                outcome = ActivityReadAllOutcome.Judged,
                wasPending = true,
                screenLeftover = 0,
                serverLeftover = 5,
                holdExpired = true,
            ),
            captured.single().event,
        )
    }

    @Test
    fun conversationMarkedUnreadLocallyAfterPressIsNotCountedAsLeftover() = runTest {
        val row = activityItem("channel-1", unreadCount = 2).copy(latestActivitySeq = "100")
        val row2 = activityItem("channel-2", unreadCount = 1).copy(latestActivitySeq = "99")
        val inbox =
            FakeInboxRepository(
                initialSnapshots =
                    listOf(
                        snapshot(listOf(row, row2), totalCount = 2, totalUnreadCount = 3),
                        snapshot(
                            listOf(row.copy(unreadCount = 0), row2.copy(unreadCount = 0)),
                            totalCount = 2,
                            totalUnreadCount = 0,
                        ),
                        // Refresh after user marks both row (in Activity) and row2 (cross-surface) unread.
                        snapshot(
                            listOf(row.copy(unreadCount = 1), row2.copy(unreadCount = 1)),
                            totalCount = 2,
                            totalUnreadCount = 2,
                        ),
                    )
            )
        val captured = mutableListOf<CapturedSettled>()
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                readReceiptRepository = FakeReadReceiptRepository(),
                nowMillis = { testScheduler.currentTime },
                activityReadAllTraceSink = { sid, event -> captured += CapturedSettled(sid, event) },
            )

        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        store.dispatch(SharedActivityIntent.MarkAllRead)
        runCurrent()

        advanceTimeBy(10_000L)
        runCurrent()
        store.dispatch(SharedActivityIntent.MarkUnread(store.state.value.items.first()))
        store.applyLocalViewerStateWrite(
            SyncCoreViewerStateWrite.MarkedUnread(
                owner =
                    SyncCoreLocalWriteOwner(
                        environmentId = "test-env",
                        serverId = "server-1",
                        principalId = "user-1",
                    ),
                channelId = ChannelId("channel-2"),
                unreadCount = 1,
                markedUnread = false,
                taskId = null,
                source = SyncCoreViewerWriteSource.Home,
            )
        )
        runCurrent()
        store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()

        advanceTimeBy(15_000L)
        runCurrent()
        assertEquals(2, store.state.value.totalUnreadCount)
        assertEquals(
            ActivityReadAllSettledEvent(
                outcome = ActivityReadAllOutcome.Judged,
                wasPending = false,
                screenLeftover = 0,
                serverLeftover = 0,
                holdExpired = false,
            ),
            captured.single().event,
        )
    }

    @Test
    fun writeFailureServerSwitchNonAllFilterSecondPressAndMissingServerFetch() = runTest {
        val row = activityItem("channel-1", unreadCount = 2).copy(latestActivitySeq = "100")

        // 1. Write failure -> immediate write_failed.
        run {
            val failed = CompletableDeferred<DataResult<ReadReceiptResult>>()
            failed.complete(DataResult.Error(ScreenError(code = "read_all_failed", httpStatus = 500)))
            val captured = mutableListOf<CapturedSettled>()
            val store =
                activityStore(
                    scope = backgroundScope,
                    inboxRepository = FakeInboxRepository(listOf(snapshot(listOf(row)))),
                    readReceiptRepository = FakeReadReceiptRepository(pendingInboxReadAllResult = failed),
                    nowMillis = { testScheduler.currentTime },
                    activityReadAllTraceSink = { sid, event -> captured += CapturedSettled(sid, event) },
                )
            store.dispatch(SharedActivityIntent.LoadInitial)
            runCurrent()
            store.dispatch(SharedActivityIntent.MarkAllRead)
            runCurrent()
            assertEquals(
                listOf(ActivityReadAllSettledEvent(outcome = ActivityReadAllOutcome.WriteFailed, wasPending = false)),
                captured.map { it.event },
            )
        }

        // 2. Server switch before 20 s -> immediate not_judged, no duplicate after 20 s.
        run {
            val captured = mutableListOf<CapturedSettled>()
            val store =
                activityStore(
                    scope = backgroundScope,
                    inboxRepository =
                        FakeInboxRepository(
                            listOf(
                                snapshot(listOf(row)),
                                snapshot(listOf(row.copy(unreadCount = 0))),
                                snapshot(emptyList(), serverId = "server-2"),
                            )
                        ),
                    readReceiptRepository = FakeReadReceiptRepository(),
                    nowMillis = { testScheduler.currentTime },
                    activityReadAllTraceSink = { sid, event -> captured += CapturedSettled(sid, event) },
                )
            store.dispatch(SharedActivityIntent.LoadInitial)
            runCurrent()
            store.dispatch(SharedActivityIntent.MarkAllRead)
            runCurrent()
            advanceTimeBy(5_000L)
            store.dispatch(SharedActivityIntent.ServerSelected("server-2"))
            runCurrent()
            advanceTimeBy(30_000L)
            runCurrent()
            assertEquals(
                listOf(
                    ActivityReadAllSettledEvent(
                        outcome = ActivityReadAllOutcome.NotJudged,
                        wasPending = false,
                        notJudgedReason = ActivityReadAllNotJudgedReason.ServerChanged,
                    )
                ),
                captured.map { it.event },
            )
            assertEquals("server-1", captured.single().serverId)
        }

        // 3a. Press on Unread filter (including switching back to All within 20 s) -> judged (#triage:#1019 / #triage:#1055).
        run {
            val captured = mutableListOf<CapturedSettled>()
            val store =
                activityStore(
                    scope = backgroundScope,
                    inboxRepository =
                        FakeInboxRepository(
                            listOf(
                                snapshot(listOf(row), totalCount = 1, totalUnreadCount = 2),
                                snapshot(listOf(row), totalCount = 1, totalUnreadCount = 2),
                                snapshot(emptyList(), totalCount = 0, totalUnreadCount = 0),
                                snapshot(listOf(row.copy(unreadCount = 0)), totalCount = 1, totalUnreadCount = 0),
                            )
                        ),
                    readReceiptRepository = FakeReadReceiptRepository(),
                    nowMillis = { testScheduler.currentTime },
                    activityReadAllTraceSink = { sid, event -> captured += CapturedSettled(sid, event) },
                )
            store.dispatch(SharedActivityIntent.LoadInitial)
            runCurrent()
            store.dispatch(SharedActivityIntent.SetFilter(InboxFilter.Unread))
            runCurrent()
            store.dispatch(SharedActivityIntent.MarkAllRead)
            runCurrent()
            store.dispatch(SharedActivityIntent.SetFilter(InboxFilter.All))
            runCurrent()
            advanceTimeBy(25_000L)
            runCurrent()
            assertEquals(
                listOf(
                    ActivityReadAllSettledEvent(
                        outcome = ActivityReadAllOutcome.Judged,
                        wasPending = false,
                        screenLeftover = 0,
                        serverLeftover = 0,
                        holdExpired = false,
                    )
                ),
                captured.map { it.event },
            )
        }

        // 3b. Press on filtered view (Mentions) -> not_judged with filtered_view reason.
        run {
            val captured = mutableListOf<CapturedSettled>()
            val store =
                activityStore(
                    scope = backgroundScope,
                    inboxRepository =
                        FakeInboxRepository(
                            listOf(
                                snapshot(listOf(row)),
                                snapshot(listOf(row)),
                                snapshot(emptyList()),
                            )
                        ),
                    readReceiptRepository = FakeReadReceiptRepository(),
                    nowMillis = { testScheduler.currentTime },
                    activityReadAllTraceSink = { sid, event -> captured += CapturedSettled(sid, event) },
                )
            store.dispatch(SharedActivityIntent.LoadInitial)
            runCurrent()
            store.dispatch(SharedActivityIntent.SetFilter(InboxFilter.Mentions))
            runCurrent()
            store.dispatch(SharedActivityIntent.MarkAllRead)
            runCurrent()
            advanceTimeBy(25_000L)
            runCurrent()
            assertEquals(
                listOf(
                    ActivityReadAllSettledEvent(
                        outcome = ActivityReadAllOutcome.NotJudged,
                        wasPending = false,
                        notJudgedReason = ActivityReadAllNotJudgedReason.FilteredView,
                    )
                ),
                captured.map { it.event },
            )
        }

        // 4. No post-write server answer (stale answer) -> judged with serverLeftover == null (omitted in wire JSON).
        run {
            val captured = mutableListOf<CapturedSettled>()
            val staleAfter =
                snapshot(listOf(row.copy(unreadCount = 0)), totalCount = 1, totalUnreadCount = 0)
                    .copy(staleReason = RaftStaleReason.RwUnreachable)
            val store =
                activityStore(
                    scope = backgroundScope,
                    inboxRepository = FakeInboxRepository(listOf(snapshot(listOf(row)), staleAfter)),
                    readReceiptRepository = FakeReadReceiptRepository(),
                    nowMillis = { testScheduler.currentTime },
                    activityReadAllTraceSink = { sid, event -> captured += CapturedSettled(sid, event) },
                )
            store.dispatch(SharedActivityIntent.LoadInitial)
            runCurrent()
            store.dispatch(SharedActivityIntent.MarkAllRead)
            runCurrent()
            advanceTimeBy(20_000L)
            runCurrent()
            val event = captured.single().event
            assertEquals(ActivityReadAllOutcome.Judged, event.outcome)
            assertEquals(0, event.screenLeftover)
            assertNull(event.serverLeftover)
            assertFalse("server_leftover" in event.toTraceAttrs())
        }

        // 5. Second press before first settles -> first is not_judged, second is judged.
        run {
            val newerRow = activityItem("channel-2", unreadCount = 1).copy(latestActivitySeq = "101")
            val captured = mutableListOf<CapturedSettled>()
            val store =
                activityStore(
                    scope = backgroundScope,
                    inboxRepository =
                        FakeInboxRepository(
                            listOf(
                                snapshot(listOf(row), totalCount = 1, totalUnreadCount = 2),
                                snapshot(listOf(newerRow, row.copy(unreadCount = 0)), totalCount = 2, totalUnreadCount = 1),
                                snapshot(
                                    listOf(newerRow.copy(unreadCount = 0), row.copy(unreadCount = 0)),
                                    totalCount = 2,
                                    totalUnreadCount = 0,
                                ),
                            )
                        ),
                    readReceiptRepository = FakeReadReceiptRepository(),
                    nowMillis = { testScheduler.currentTime },
                    activityReadAllTraceSink = { sid, event -> captured += CapturedSettled(sid, event) },
                )
            store.dispatch(SharedActivityIntent.LoadInitial)
            runCurrent()
            store.dispatch(SharedActivityIntent.MarkAllRead)
            runCurrent()
            advanceTimeBy(5_000L)
            runCurrent()
            // Second press after newerRow arrived with 1 unread.
            store.dispatch(SharedActivityIntent.MarkAllRead)
            runCurrent()
            assertEquals(
                listOf(
                    ActivityReadAllSettledEvent(
                        outcome = ActivityReadAllOutcome.NotJudged,
                        wasPending = false,
                        notJudgedReason = ActivityReadAllNotJudgedReason.PressedAgain,
                    )
                ),
                captured.map { it.event },
            )
            advanceTimeBy(20_000L)
            runCurrent()
            assertEquals(2, captured.size)
            assertEquals(
                ActivityReadAllSettledEvent(
                    outcome = ActivityReadAllOutcome.Judged,
                    wasPending = false,
                    screenLeftover = 0,
                    serverLeftover = 0,
                    holdExpired = false,
                ),
                captured[1].event,
            )
        }
    }
}
