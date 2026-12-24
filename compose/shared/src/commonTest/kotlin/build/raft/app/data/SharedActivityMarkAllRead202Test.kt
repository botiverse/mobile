package build.raft.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class SharedActivityMarkAllRead202Test {
    @Test
    fun parseInboxReadAllResultDistinguishes202PendingFrom200Ok() {
        val pendingBody =
            """
            {
              "code": "READ_MUTATION_PENDING",
              "status": "admitted",
              "outcome": "unknown",
              "mutationId": "0d4f8a52-8c1e-4b8f-9f0e-3a6c2b1d5e77",
              "authoritySeq": 162653,
              "frontierUrl": "/api/read-mutations/frontier?mutationId=0d4f8a52-8c1e-4b8f-9f0e-3a6c2b1d5e77"
            }
            """.trimIndent()
        val parsedPending = assertNotNull(parseInboxReadAllResult(pendingBody, statusCode = 202))
        val receipt = assertNotNull(parsedPending.pendingMutation)
        assertEquals("0d4f8a52-8c1e-4b8f-9f0e-3a6c2b1d5e77", receipt.mutationId)
        assertEquals(162653L, receipt.authoritySeq)
        assertTrue(receipt.frontierUrl.endsWith(receipt.mutationId))

        // Malformed 202 must NEVER silently fall back to WireReadReceipt(ok = true).
        assertNull(parseInboxReadAllResult("""{"status":"admitted"}""", statusCode = 202))

        // Normal 200 response stays immediate and non-pending.
        val parsedOk = assertNotNull(parseInboxReadAllResult("""{"ok":true,"markedCount":3,"scopes":[]}""", statusCode = 200))
        assertNull(parsedOk.pendingMutation)
    }

    @Test
    fun parseReadMutationFrontierTerminalEvaluatesSeqAndItemState() {
        val id = "0d4f8a52-8c1e-4b8f-9f0e-3a6c2b1d5e77"
        val executingBody =
            """
            {
              "lastTerminalAuthoritySeq": 162652,
              "items": [{"mutationId": "$id", "authoritySeq": 162653, "state": "executing"}]
            }
            """.trimIndent()
        assertEquals(false, parseReadMutationFrontierTerminal(executingBody, id, 162653L))

        val appliedBySeq = """{"lastTerminalAuthoritySeq": 162653, "items": []}"""
        assertEquals(true, parseReadMutationFrontierTerminal(appliedBySeq, id, 162653L))

        val appliedByState =
            """
            {
              "lastTerminalAuthoritySeq": 162652,
              "items": [{"mutationId": "$id", "authoritySeq": 162653, "state": "applied"}]
            }
            """.trimIndent()
        assertEquals(true, parseReadMutationFrontierTerminal(appliedByState, id, 162653L))

        val retiredByState =
            """
            {
              "lastTerminalAuthoritySeq": 162652,
              "items": [{"mutationId": "$id", "authoritySeq": 162653, "state": "retired_no_effect"}]
            }
            """.trimIndent()
        assertEquals(true, parseReadMutationFrontierTerminal(retiredByState, id, 162653L))

        assertNull(parseReadMutationFrontierTerminal("""{}""", id, 162653L))
    }

    @Test
    fun markAllRead202WaitsForFrontierTerminalAndNeverFlashesStaleTotalMinusLoadedRows() = runTest {
        val pending202 =
            ReadMutationPendingReceipt(
                mutationId = "0d4f8a52-8c1e-4b8f-9f0e-3a6c2b1d5e77",
                authoritySeq = 162653L,
                frontierUrl = "/api/read-mutations/frontier?mutationId=0d4f8a52-8c1e-4b8f-9f0e-3a6c2b1d5e77",
            )
        val pendingReadAll = CompletableDeferred<DataResult<ReadReceiptResult>>()
        val readReceipts = FakeReadReceiptRepository(pendingInboxReadAllResult = pendingReadAll)
        var frontierTerminal = false
        readReceipts.frontierPollResponder = { _, _, _ -> frontierTerminal }

        // Loaded page has 1 row with 29 unread, while server total is 45 (simulating multi-page total
        // where naive `45 - 29` would flash 16 unread while the Unread list looks empty).
        val loadedRow = activityItem("channel-1", unreadCount = 29)
        val inbox =
            FakeInboxRepository(
                initialSnapshots =
                    listOf(
                        // 1. Initial load
                        snapshot(listOf(loadedRow), totalCount = 1, totalUnreadCount = 45),
                        // 2. Incidental refresh while 202 is still pending (server still returns pre-write 45)
                        snapshot(listOf(loadedRow), totalCount = 1, totalUnreadCount = 45),
                        // 3. Post-terminal refresh while RisingWave lags by a few seconds (still returns pre-tap row)
                        snapshot(listOf(loadedRow), totalCount = 1, totalUnreadCount = 45),
                        // 4. Caught-up refresh after RisingWave applies the write
                        snapshot(listOf(loadedRow.copy(unreadCount = 0)), totalCount = 1, totalUnreadCount = 0),
                    )
            )
        var unreadChangedCalls = 0
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                readReceiptRepository = readReceipts,
                onUnreadCountsChanged = { unreadChangedCalls += 1 },
                pendingReadAllPollDelayMillis = 1_000L,
                pendingReadAllMaxPolls = 10,
                readAllPostWriteCatchUpMillis = 15_000L,
            )

        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        assertEquals(45, store.state.value.totalUnreadCount)
        assertEquals(1, inbox.initialLoadCount)

        // Tap Mark All Read -> optimistic total drops to 0.
        store.dispatch(SharedActivityIntent.MarkAllRead)
        runCurrent()
        assertEquals(0, store.state.value.totalUnreadCount)

        // Server answers 202 after 10 s: App must NOT refresh inbox or reconcile badges yet.
        pendingReadAll.complete(DataResult.Content(ReadReceiptResult(changed = true, pendingMutation = pending202)))
        runCurrent()
        assertEquals(1, inbox.initialLoadCount, "must not fire premature refresh on 202")
        assertEquals(0, unreadChangedCalls, "must not reconcile unread counts before frontier is terminal")
        assertEquals(1, readReceipts.frontierPollCalls.size)

        // An incidental background refresh arriving while 202 is still pending must keep totalUnreadCount = 0
        // instead of flashing `45 - 29 = 16`.
        store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(2, inbox.initialLoadCount)
        assertEquals(0, store.state.value.totalUnreadCount, "must not flash 45 - 29 = 16 while 202 is pending")

        // Server finishes applying mutation -> next frontier poll sees terminal = true -> fires refresh + badge update.
        frontierTerminal = true
        advanceTimeBy(1_000L)
        runCurrent()
        assertTrue(readReceipts.frontierPollCalls.size >= 2)
        assertEquals(1, unreadChangedCalls, "should notify unread counts once frontier is terminal")
        assertEquals(3, inbox.initialLoadCount, "should fire post-terminal refresh")
        // Refresh #3 still returned lagging pre-tap row suppressed by readOverlay -> stays 0, not 16.
        assertEquals(0, store.state.value.totalUnreadCount)

        // Refresh #4 returns caught-up 0 unread -> clears catch-up hold cleanly.
        store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(4, inbox.initialLoadCount)
        assertEquals(0, store.state.value.totalUnreadCount)
    }

    @Test
    fun markAllRead202FallsBackToRefreshWhenFrontierPollingUnavailable() = runTest {
        val pending202 =
            ReadMutationPendingReceipt(
                mutationId = "11111111-2222-4333-8444-555555555555",
                authoritySeq = 500L,
                frontierUrl = "/api/read-mutations/frontier?mutationId=11111111-2222-4333-8444-555555555555",
            )
        val pendingReadAll = CompletableDeferred<DataResult<ReadReceiptResult>>()
        val readReceipts = FakeReadReceiptRepository(pendingInboxReadAllResult = pendingReadAll)
        readReceipts.frontierPollResponder = { _, _, _ -> null }

        val inbox =
            FakeInboxRepository(
                initialSnapshots =
                    listOf(
                        snapshot(listOf(activityItem("channel-1", unreadCount = 3)), totalCount = 1, totalUnreadCount = 3),
                        snapshot(listOf(activityItem("channel-1", unreadCount = 0)), totalCount = 1, totalUnreadCount = 0),
                    )
            )
        var unreadChangedCalls = 0
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                readReceiptRepository = readReceipts,
                onUnreadCountsChanged = { unreadChangedCalls += 1 },
                pendingReadAllPollDelayMillis = 500L,
                pendingReadAllMaxPolls = 10,
            )

        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        store.dispatch(SharedActivityIntent.MarkAllRead)
        runCurrent()
        pendingReadAll.complete(DataResult.Content(ReadReceiptResult(changed = true, pendingMutation = pending202)))
        advanceTimeBy(3_000L)
        runCurrent()

        // After 5 consecutive null errors, falls back cleanly instead of sticking forever.
        assertEquals(5, readReceipts.frontierPollCalls.size)
        assertEquals(1, unreadChangedCalls)
        assertEquals(2, inbox.initialLoadCount)
        assertFalse(store.state.value.loading)
    }
}
