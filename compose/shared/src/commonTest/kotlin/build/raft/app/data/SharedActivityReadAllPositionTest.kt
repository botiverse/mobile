package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.ChannelId
import build.raft.app.model.InboxItemKind
import build.raft.app.model.ServerId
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

/**
 * `#triage:#1019` & `#triage:#1055`: First-principles "Mark all as read" server contract parity
 * (`X-Raft-Read-All-Position`, `X-Raft-Read-All-Included`, `readAllCovered`, 10-minute client TTL,
 * pending retry schedule surviving failed reads, cross-server resume, `ProcessActivityUnreadStore`
 * `limit=1` badge reads, and cached `filterSnapshots` clearing on `Unread -> Mark all -> All`).
 */
@OptIn(ExperimentalCoroutinesApi::class, RaftCoreInternalApi::class)
class SharedActivityReadAllPositionTest {

    @Test
    fun strictParserAcceptsOptionalReadAllCoveredOnConversationRowsOnly() {
        val json =
            """
            {
              "items": [
                {
                  "kind": "channel",
                  "channelId": "ch-covered",
                  "channelName": "quiet",
                  "unreadCount": 4,
                  "hasMention": true,
                  "readAllCovered": true
                },
                {
                  "kind": "channel",
                  "channelId": "ch-uncovered",
                  "channelName": "busy",
                  "unreadCount": 2,
                  "hasMention": false,
                  "readAllCovered": false
                },
                {
                  "kind": "thread",
                  "threadChannelId": "th-covered",
                  "parentChannelId": "ch-covered",
                  "parentChannelName": "quiet",
                  "unreadCount": 1,
                  "readAllCovered": true
                }
              ],
              "hasMore": false,
              "totalCount": 3,
              "totalUnreadCount": 7
            }
            """.trimIndent()

        val parsed = assertNotNull(parseSharedInboxSnapshot(json))
        assertEquals(3, parsed.items.size)
        assertEquals(true, parsed.items[0].readAllCovered)
        assertEquals(false, parsed.items[1].readAllCovered)
        assertEquals(true, parsed.items[2].readAllCovered)

        val coveredCleared = parsed.items[0].applyReadAllCoveredMark()
        assertEquals(0, coveredCleared.unreadCount)
        assertFalse(coveredCleared.hasMention)
        assertNull(coveredCleared.readAllCovered)

        val uncoveredKept = parsed.items[1].applyReadAllCoveredMark()
        assertEquals(2, uncoveredKept.unreadCount)
        assertNull(uncoveredKept.readAllCovered)
    }

    @Test
    fun positionRegistryIsolatesOwnersExpiresAt10MinutesAndReplacesOnNewPress() {
        var now = 1_000L
        val registry = ActivityReadAllPositionRegistry(nowMillis = { now })

        val first = assertNotNull(registry.record("user-1", "server-1", "r1.100"))
        assertEquals("r1.100", first.position)
        assertEquals("r1.100", registry.currentToken("user-1", "server-1"))
        assertNull(registry.currentToken("user-1", "server-2"))
        assertNull(registry.currentToken("user-2", "server-1"))

        // Newer press replaces old token and refreshes 10-minute TTL.
        now += 60_000L
        registry.record("user-1", "server-1", "r1.200")
        assertEquals("r1.200", registry.currentToken("user-1", "server-1"))

        // Just before 10 minutes: still live; at 10 minutes: expired and dropped.
        now += ReadAllTokenSendMillis - 1L
        assertEquals("r1.200", registry.currentToken("user-1", "server-1"))
        now += 1L
        assertNull(registry.currentToken("user-1", "server-1"))

        // Recording null clears an active token (e.g. flag turned off on a newer press).
        registry.record("user-1", "server-1", "r1.300")
        assertEquals("r1.300", registry.currentToken("user-1", "server-1"))
        registry.record("user-1", "server-1", null)
        assertNull(registry.currentToken("user-1", "server-1"))
    }

    @Test
    fun pendingHoldsPast90sAppliesCoveredMarksRetriesAcrossFailuresAndSettlesOnIncluded() = runTest {
        val registry = ActivityReadAllPositionRegistry(nowMillis = { testScheduler.currentTime })
        val quiet = activityItem("ch-quiet", unreadCount = 5).copy(latestActivitySeq = "100")
        val busy = activityItem("ch-busy", unreadCount = 2).copy(latestActivitySeq = "101")
        val responses =
            ArrayDeque<DataResult<InboxSnapshot>>(
                listOf(
                    // 1. Initial load
                    DataResult.Content(snapshot(listOf(quiet), totalCount = 1, totalUnreadCount = 40)),
                    // 2. Post-press immediate refresh #1 -> pending (covered quiet + uncovered busy + primary object unread 1)
                    DataResult.Content(
                        snapshot(
                            listOf(quiet.copy(readAllCovered = true), busy.copy(readAllCovered = false)),
                            totalCount = 2,
                            totalUnreadCount = 42,
                        ).copy(
                            objectCounts = ActivityObjectCounts(objectUnreadCount = 1, objectMentionUnreadCount = 0, objectCount = 1),
                            readAllIncluded = ReadAllIncludedAnswer.Pending,
                            readAllPositionSent = "r1.555",
                        )
                    ),
                    // 3-5. Immediate re-reads 1..3 -> still pending
                    DataResult.Content(
                        snapshot(listOf(quiet.copy(readAllCovered = true), busy.copy(readAllCovered = false)), totalCount = 2, totalUnreadCount = 42)
                            .copy(readAllIncluded = ReadAllIncludedAnswer.Pending, readAllPositionSent = "r1.555")
                    ),
                    DataResult.Content(
                        snapshot(listOf(quiet.copy(readAllCovered = true), busy.copy(readAllCovered = false)), totalCount = 2, totalUnreadCount = 42)
                            .copy(readAllIncluded = ReadAllIncludedAnswer.Pending, readAllPositionSent = "r1.555")
                    ),
                    DataResult.Content(
                        snapshot(listOf(quiet.copy(readAllCovered = true), busy.copy(readAllCovered = false)), totalCount = 2, totalUnreadCount = 42)
                            .copy(readAllIncluded = ReadAllIncludedAnswer.Pending, readAllPositionSent = "r1.555")
                    ),
                    // 6. Backoff read fails with HTTP 500 -> loop must keep running!
                    DataResult.Error(ScreenError(code = "http_500", httpStatus = 500, retryable = true)),
                    // 7. Read past 90 s (still pending during long RW stall) -> must STILL hold (not jump to 42!)
                    DataResult.Content(
                        snapshot(listOf(quiet.copy(readAllCovered = true), busy.copy(readAllCovered = false)), totalCount = 2, totalUnreadCount = 42)
                            .copy(readAllIncluded = ReadAllIncludedAnswer.Pending, readAllPositionSent = "r1.555")
                    ),
                    // 8. Server finally catches up -> included with authoritative total = 3 (including off-page row)
                    DataResult.Content(
                        snapshot(listOf(quiet.copy(unreadCount = 0), busy.copy(unreadCount = 2)), totalCount = 2, totalUnreadCount = 3)
                            .copy(readAllIncluded = ReadAllIncludedAnswer.Included, readAllPositionSent = "r1.555")
                    ),
                )
            )
        var loadCalls = 0
        val inbox =
            object : InboxRepository {
                override suspend fun loadInitial(serverId: ServerId, filter: InboxFilter, limit: Int): DataResult<InboxSnapshot> {
                    loadCalls += 1
                    return if (responses.size > 1) responses.removeFirst() else responses.first()
                }
                override suspend fun loadMore(serverId: ServerId, filter: InboxFilter, offset: Int, limit: Int) =
                    DataResult.Empty(EmptyReason.NoInboxItems)
                override suspend fun markDone(channelId: ChannelId, frontier: InboxDoneFrontier) =
                    DataResult.Content(InboxDoneResult(channelId))
            }
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                readReceiptRepository = FakeReadReceiptRepository(inboxReadAllPosition = "r1.555"),
                nowMillis = { testScheduler.currentTime },
                localMutationHoldMillis = 90_000L,
                realtimeBackgroundRefreshIntervalMillis = 0L,
                readAllPositionRegistry = registry,
            )

        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        assertEquals(40, store.state.value.totalUnreadCount)

        store.dispatch(SharedActivityIntent.MarkAllRead)
        runCurrent()

        // Token recorded in shared process registry.
        assertEquals("r1.555", registry.currentToken("user-1", "server-1"))
        // Pending applied: quiet is marked read (0), busy stays unread (2), total is 2 (NOT 42!), object count taken as served.
        assertEquals(2, store.state.value.totalUnreadCount)
        assertEquals(0, store.state.value.items.first { it.channelId == ChannelId("ch-quiet") }.unreadCount)
        assertEquals(2, store.state.value.items.first { it.channelId == ChannelId("ch-busy") }.unreadCount)
        assertTrue(store.state.value.items.all { it.readAllCovered == null })

        // Advance past 90 s (through 5s -> failure -> 10s -> 20s -> 30s -> 30s): loop survives HTTP 500,
        // keeps holding past 90 s, and finally adopts server's authoritative `included` total = 3!
        advanceTimeBy(120_000L)
        runCurrent()
        assertTrue(loadCalls >= 8, "expected retry loop to survive failure and reach included answer, got $loadCalls")
        assertEquals(3, store.state.value.totalUnreadCount)
    }

    @Test
    fun markAllReadOnUnreadClearsCachedAllFilterSnapshotAndPreventsStaleFlashOnSwitchBack() = runTest {
        val row = activityItem("qa-1460-staging", unreadCount = 2).copy(hasMention = true, latestActivitySeq = "500")
        val allLoadGate = CompletableDeferred<Unit>()
        var loadIndex = 0
        val inbox =
            FakeInboxRepository(
                initialSnapshots =
                    listOf(
                        // 1. Initial All load (2 unread) -> cached into filterSnapshots[All] when switching to Unread
                        snapshot(listOf(row), totalCount = 1, totalUnreadCount = 2),
                        // 2. Unread load (2 unread)
                        snapshot(listOf(row), totalCount = 1, totalUnreadCount = 2),
                        // 3. Post-MarkAllRead refresh on Unread (empty)
                        snapshot(emptyList(), totalCount = 0, totalUnreadCount = 0),
                        // 4. Switch back to All network refresh (suspended on allLoadGate to observe instant cached render!)
                        snapshot(listOf(row.copy(unreadCount = 0, hasMention = false)), totalCount = 1, totalUnreadCount = 0),
                    ),
                beforeInitialLoad = { call ->
                    loadIndex = call
                    if (call == 4) allLoadGate.await()
                },
            )
        val summaryFacts = mutableListOf<ActivityUnreadSummaryFact>()
        val summaryInvalidations = mutableListOf<ActivityUnreadSummaryInvalidation>()
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                readReceiptRepository = FakeReadReceiptRepository(),
                nowMillis = { testScheduler.currentTime },
                persistSlices = listOf(createSharedActivityPersistSlice(InMemoryPersistStorage())),
                onSummaryFact = { summaryFacts += it },
                onSummaryInvalidated = { summaryInvalidations += it },
            )

        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        assertEquals(2, store.state.value.totalUnreadCount)

        // Switch All -> Unread (caches All snapshot in filterSnapshots[All]).
        store.dispatch(SharedActivityIntent.SetFilter(InboxFilter.Unread))
        runCurrent()
        assertEquals(InboxFilter.Unread, store.state.value.selectedFilter)

        // Tap Mark All Read on Unread, wait 4 s (Jony Suite 2!), then switch back to All.
        store.dispatch(SharedActivityIntent.MarkAllRead)
        runCurrent()
        assertTrue(
            summaryInvalidations.none { it.source == "activity:mark_all_read" },
            "must emit 0-unread summary fact instead of pre-write invalidation on Unread",
        )
        assertTrue(summaryFacts.any { it.totalUnreadCount == 0 && it.preserveTotalCount })

        advanceTimeBy(4_000L)
        runCurrent()

        // Switch Unread -> All BEFORE network call #4 completes: cached All snapshot MUST already show 0 unread and 0 badge!
        store.dispatch(SharedActivityIntent.SetFilter(InboxFilter.All))
        runCurrent()
        assertEquals(4, loadIndex)
        assertEquals(0, store.state.value.totalUnreadCount, "cached filterSnapshots[All] must not flash 2 unread")
        assertEquals(0, store.state.value.items.single().unreadCount, "cached All row must not flash red badge 2")
        assertFalse(store.state.value.items.single().hasMention)

        allLoadGate.complete(Unit)
        runCurrent()
        assertEquals(0, store.state.value.totalUnreadCount)
    }

    @Test
    fun pending202CapturesPositionTokenFromFrontierAndSurvivesServerSwitch() = runTest {
        val registry = ActivityReadAllPositionRegistry(nowMillis = { testScheduler.currentTime })
        val pending202 =
            ReadMutationPendingReceipt(
                mutationId = "0d4f8a52-8c1e-4b8f-9f0e-3a6c2b1d5e77",
                authoritySeq = 500L,
                frontierUrl = "/api/read-mutations/frontier?mutationId=0d4f8a52-8c1e-4b8f-9f0e-3a6c2b1d5e77",
            )
        val pendingReadAll = CompletableDeferred<DataResult<ReadReceiptResult>>()
        val readReceipts = FakeReadReceiptRepository(pendingInboxReadAllResult = pendingReadAll)
        readReceipts.frontierResultResponder = { _, _, _ ->
            ReadMutationFrontierResult(terminal = true, readAllPosition = "r1.202")
        }

        val row = activityItem("ch-1", unreadCount = 6).copy(latestActivitySeq = "100")
        val inbox =
            FakeInboxRepository(
                initialSnapshots =
                    listOf(
                        // 1. Initial load on server-1
                        snapshot(listOf(row), serverId = "server-1", totalCount = 1, totalUnreadCount = 6),
                        // 2. Post-202 terminal load on server-1 -> pending
                        snapshot(listOf(row.copy(readAllCovered = true)), serverId = "server-1", totalCount = 1, totalUnreadCount = 6)
                            .copy(readAllIncluded = ReadAllIncludedAnswer.Pending, readAllPositionSent = "r1.202"),
                        // 3. Switch to server-2
                        snapshot(emptyList(), serverId = "server-2", totalCount = 0, totalUnreadCount = 0),
                        // 4. Switch back to server-1 within 10 min -> server still answers pending with stale total 6
                        snapshot(listOf(row.copy(readAllCovered = true)), serverId = "server-1", totalCount = 1, totalUnreadCount = 6)
                            .copy(readAllIncluded = ReadAllIncludedAnswer.Pending, readAllPositionSent = "r1.202"),
                    )
            )
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                readReceiptRepository = readReceipts,
                nowMillis = { testScheduler.currentTime },
                readAllPositionRegistry = registry,
            )

        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        store.dispatch(SharedActivityIntent.MarkAllRead)
        runCurrent()
        pendingReadAll.complete(DataResult.Content(ReadReceiptResult(changed = true, pendingMutation = pending202)))
        runCurrent()

        assertEquals("r1.202", registry.currentToken("user-1", "server-1"))
        assertEquals(0, store.state.value.totalUnreadCount)

        // Switch away to server-2 and come back to server-1: resumed token keeps total = 0 on `pending`!
        store.dispatch(SharedActivityIntent.ServerSelected("server-2"))
        runCurrent()
        store.dispatch(SharedActivityIntent.ServerSelected("server-1"))
        runCurrent()
        assertEquals(0, store.state.value.totalUnreadCount)
    }

    @Test
    fun processActivityUnreadStoreHoldsPendingBadgeReadRetriesAndSettlesOnIncluded() = runTest {
        val registry = ActivityReadAllPositionRegistry(nowMillis = { testScheduler.currentTime })
        val owner = ProcessActivityUnreadOwner("https://api.raft.build/api", "user-1", "server-1")
        registry.record(owner.accountId, owner.serverId, "r1.777")

        val answers =
            ArrayDeque<DataResult<ActivityUnreadSummarySnapshot>>(
                listOf(
                    // 1. Lagging RW summary answers pending with stale 40 conversation unread + 1 primary object unread
                    DataResult.Content(
                        ActivityUnreadSummarySnapshot(
                            totalUnreadCount = 41,
                            totalCount = 51,
                            objectUnreadCount = 1,
                            objectCount = 1,
                            readAllIncluded = ReadAllIncludedAnswer.Pending,
                            readAllPositionSent = "r1.777",
                        )
                    ),
                    // 2. First backoff retry fails -> must keep retrying!
                    DataResult.Error(ScreenError(code = "http_500", httpStatus = 500, retryable = true)),
                    // 3. Second backoff retry answers included -> adopts authoritative count = 2
                    DataResult.Content(
                        ActivityUnreadSummarySnapshot(
                            totalUnreadCount = 2,
                            totalCount = 51,
                            objectUnreadCount = 1,
                            objectCount = 1,
                            readAllIncluded = ReadAllIncludedAnswer.Included,
                            readAllPositionSent = "r1.777",
                        )
                    ),
                )
            )
        var fetchCalls = 0
        val store =
            ProcessActivityUnreadStore(
                fetchSummary = { _, _ ->
                    fetchCalls += 1
                    if (answers.size > 1) answers.removeFirst() else answers.first()
                },
                ownerResolver = { if (it == "server-1") owner else null },
                scope = backgroundScope,
                throttleMillis = 0L,
                nowMillis = { testScheduler.currentTime },
                readAllPositionRegistry = registry,
            )

        store.refresh(ServerId("server-1"), reason = "test")
        runCurrent()
        assertEquals(1, fetchCalls)
        // Held conversation unread (0) + authoritative primary object unread (1) = 1 (NOT 41!).
        assertEquals(1, store.currentProjection(ServerId("server-1")).totalUnreadCount)

        // Advance through 5 s retry (HTTP 500) + 10 s retry (`included` -> 2).
        advanceTimeBy(16_000L)
        runCurrent()
        assertEquals(3, fetchCalls)
        assertEquals(2, store.currentProjection(ServerId("server-1")).totalUnreadCount)
    }

    @Test
    fun includedOnBadgeReadLaterPageOrIdsRereadDoesNotEndListHoldOrRetries() = runTest {
        val registry = ActivityReadAllPositionRegistry(nowMillis = { testScheduler.currentTime })
        val owner = ProcessActivityUnreadOwner("https://api.raft.build/api", "user-1", "server-1")
        val row1 = activityItem("ch-1", unreadCount = 5).copy(latestActivitySeq = "100")
        val row2 = activityItem("ch-2", unreadCount = 3).copy(latestActivitySeq = "90")

        var initialCalls = 0
        val initialResponses =
            ArrayDeque<DataResult<InboxSnapshot>>(
                listOf(
                    // 1. Initial load
                    DataResult.Content(snapshot(listOf(row1), totalCount = 2, totalUnreadCount = 8, hasMore = true)),
                    // 2-5. Post-press + 3 immediate re-reads -> still pending
                    DataResult.Content(
                        snapshot(listOf(row1.copy(readAllCovered = true)), totalCount = 2, totalUnreadCount = 8, hasMore = true)
                            .copy(readAllIncluded = ReadAllIncludedAnswer.Pending, readAllPositionSent = "r1.901")
                    ),
                    DataResult.Content(
                        snapshot(listOf(row1.copy(readAllCovered = true)), totalCount = 2, totalUnreadCount = 8, hasMore = true)
                            .copy(readAllIncluded = ReadAllIncludedAnswer.Pending, readAllPositionSent = "r1.901")
                    ),
                    DataResult.Content(
                        snapshot(listOf(row1.copy(readAllCovered = true)), totalCount = 2, totalUnreadCount = 8, hasMore = true)
                            .copy(readAllIncluded = ReadAllIncludedAnswer.Pending, readAllPositionSent = "r1.901")
                    ),
                    DataResult.Content(
                        snapshot(listOf(row1.copy(readAllCovered = true)), totalCount = 2, totalUnreadCount = 8, hasMore = true)
                            .copy(readAllIncluded = ReadAllIncludedAnswer.Pending, readAllPositionSent = "r1.901")
                    ),
                    // 6. Scheduled 5 s backoff retry -> finally included!
                    DataResult.Content(
                        snapshot(listOf(row1.copy(unreadCount = 0)), totalCount = 2, totalUnreadCount = 0, hasMore = true)
                            .copy(readAllIncluded = ReadAllIncludedAnswer.Included, readAllPositionSent = "r1.901")
                    ),
                )
            )
        val inbox =
            object : InboxRepository {
                override suspend fun loadInitial(serverId: ServerId, filter: InboxFilter, limit: Int): DataResult<InboxSnapshot> {
                    initialCalls += 1
                    return if (initialResponses.size > 1) initialResponses.removeFirst() else initialResponses.first()
                }
                override suspend fun loadMore(serverId: ServerId, filter: InboxFilter, offset: Int, limit: Int): DataResult<InboxSnapshot> =
                    // Later page answers `included`, which MUST NOT clear the first-page list hold or stop its retry timer!
                    DataResult.Content(
                        snapshot(listOf(row2.copy(unreadCount = 0)), totalCount = 2, totalUnreadCount = 8, hasMore = false)
                            .copy(readAllIncluded = ReadAllIncludedAnswer.Included, readAllPositionSent = "r1.901")
                    )
                override suspend fun loadRows(serverId: ServerId, rowIds: List<String>): DataResult<InboxSnapshot> =
                    DataResult.Content(
                        snapshot(listOf(row1.copy(unreadCount = 0)), totalCount = 1, totalUnreadCount = 0)
                            .copy(readAllIncluded = ReadAllIncludedAnswer.Included, readAllPositionSent = "r1.901")
                    )
                override suspend fun markDone(channelId: ChannelId, frontier: InboxDoneFrontier) =
                    DataResult.Content(InboxDoneResult(channelId))
            }
        val listStore =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                readReceiptRepository = FakeReadReceiptRepository(inboxReadAllPosition = "r1.901"),
                nowMillis = { testScheduler.currentTime },
                realtimeBackgroundRefreshIntervalMillis = 0L,
                readAllPositionRegistry = registry,
            )
        val badgeStore =
            ProcessActivityUnreadStore(
                fetchSummary = { _, _ ->
                    // Badge `limit=1` read answers `included` first!
                    DataResult.Content(
                        ActivityUnreadSummarySnapshot(
                            totalUnreadCount = 0,
                            totalCount = 2,
                            readAllIncluded = ReadAllIncludedAnswer.Included,
                            readAllPositionSent = "r1.901",
                        )
                    )
                },
                ownerResolver = { if (it == "server-1") owner else null },
                scope = backgroundScope,
                throttleMillis = 0L,
                nowMillis = { testScheduler.currentTime },
                readAllPositionRegistry = registry,
            )

        listStore.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        listStore.dispatch(SharedActivityIntent.MarkAllRead)
        runCurrent()
        assertEquals(5, initialCalls)
        assertEquals(0, listStore.state.value.totalUnreadCount)

        // 1. Badge read answers `included` -> token stays in registry and list hold/retries stay armed!
        badgeStore.refresh(ServerId("server-1"), reason = "test")
        runCurrent()
        assertEquals("r1.901", registry.currentToken("user-1", "server-1"))

        // 2. LoadMore (page 2) answers `included` -> MUST NOT clear the list's hold or cancel its 5 s retry!
        listStore.dispatch(SharedActivityIntent.LoadMore)
        runCurrent()
        assertEquals(0, listStore.state.value.totalUnreadCount)

        // 3. After 5 s, the list's own backoff retry STILL fires and receives `included` (#6)!
        advanceTimeBy(6_000L)
        runCurrent()
        assertEquals(6, initialCalls, "badge and page-2 `included` must not stop the list's pending retry loop")
        assertEquals(0, listStore.state.value.totalUnreadCount)
    }

    @Test
    fun includedFromPrePressOrOlderTokenRequestIsIgnoredForNewestPress() = runTest {
        val registry = ActivityReadAllPositionRegistry(nowMillis = { testScheduler.currentTime })
        val row = activityItem("ch-1", unreadCount = 5).copy(latestActivitySeq = "100")
        val rowNew = activityItem("ch-2", unreadCount = 4).copy(latestActivitySeq = "101")
        val prePressReadGate = CompletableDeferred<Unit>()
        val press2WriteGate = CompletableDeferred<DataResult<ReadReceiptResult>>()
        val olderTokenReadGate = CompletableDeferred<Unit>()

        var loadCall = 0
        val inbox =
            object : InboxRepository {
                override suspend fun loadInitial(serverId: ServerId, filter: InboxFilter, limit: Int): DataResult<InboxSnapshot> {
                    loadCall += 1
                    return when (loadCall) {
                        1 -> DataResult.Content(snapshot(listOf(row), totalCount = 1, totalUnreadCount = 5))
                        2 -> {
                            // Sent BEFORE press #1 starts -> resolves while press #1 is finished (`r1.100`)
                            // carrying NO token and stale unread = 5; must be ignored as pre-press!
                            prePressReadGate.await()
                            DataResult.Content(snapshot(listOf(row), totalCount = 1, totalUnreadCount = 5))
                        }
                        3 ->
                            // Post-press #1 load -> `included` with 4 new unread on ch-2 (sets up press #2)
                            DataResult.Content(
                                snapshot(listOf(row.copy(unreadCount = 0), rowNew), totalCount = 2, totalUnreadCount = 4)
                                    .copy(readAllIncluded = ReadAllIncludedAnswer.Included, readAllPositionSent = "r1.100")
                            )
                        4 -> {
                            // Refresh sent with press #1's OLD token `r1.100` -> suspends until press #2
                            // starts (`pending = true`), then answers `included` for `r1.100` with stale total = 4!
                            olderTokenReadGate.await()
                            DataResult.Content(
                                snapshot(listOf(row.copy(unreadCount = 0), rowNew), totalCount = 2, totalUnreadCount = 4)
                                    .copy(readAllIncluded = ReadAllIncludedAnswer.Included, readAllPositionSent = "r1.100")
                            )
                        }
                        else ->
                            DataResult.Content(
                                snapshot(listOf(row.copy(unreadCount = 0), rowNew.copy(unreadCount = 0)), totalCount = 2, totalUnreadCount = 0)
                                    .copy(readAllIncluded = ReadAllIncludedAnswer.Included, readAllPositionSent = "r1.200")
                            )
                    }
                }
                override suspend fun loadMore(serverId: ServerId, filter: InboxFilter, offset: Int, limit: Int) =
                    DataResult.Empty(EmptyReason.NoInboxItems)
                override suspend fun markDone(channelId: ChannelId, frontier: InboxDoneFrontier) =
                    DataResult.Content(InboxDoneResult(channelId))
            }
        var pressCount = 0
        val readReceipts =
            object : ReadReceiptRepository by FakeReadReceiptRepository() {
                override suspend fun markInboxReadAll(serverId: ServerId, clientRequestId: String?): DataResult<ReadReceiptResult> {
                    pressCount += 1
                    return if (pressCount == 1) {
                        DataResult.Content(ReadReceiptResult(readAllPosition = "r1.100"))
                    } else {
                        press2WriteGate.await()
                    }
                }
            }
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                readReceiptRepository = readReceipts,
                nowMillis = { testScheduler.currentTime },
                realtimeBackgroundRefreshIntervalMillis = 0L,
                readAllPositionRegistry = registry,
            )

        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        // Start a refresh BEFORE press #1, then press #1 (`r1.100`) and release pre-press read #2.
        store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(2, loadCall)
        store.dispatch(SharedActivityIntent.MarkAllRead)
        prePressReadGate.complete(Unit)
        runCurrent()
        assertEquals("r1.100", registry.currentToken("user-1", "server-1"))
        // Load #3 returned `included` with 4 new unread on ch-2.
        assertEquals(4, store.state.value.totalUnreadCount)

        // Start refresh #4 carrying OLD token `r1.100`, then press Mark All Read #2 (write in-flight on press2WriteGate).
        store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(4, loadCall)
        store.dispatch(SharedActivityIntent.MarkAllRead)
        runCurrent()
        assertEquals(0, store.state.value.totalUnreadCount)

        // Release load #4 (`included` for OLD token `r1.100`, stale total = 4) while press #2 is in-flight -> MUST be ignored!
        olderTokenReadGate.complete(Unit)
        runCurrent()
        assertEquals(0, store.state.value.totalUnreadCount, "older token `included` must not undo press #2's hold")

        // Finish press #2 with new token `r1.200` -> load #5 settles cleanly at 0.
        press2WriteGate.complete(DataResult.Content(ReadReceiptResult(readAllPosition = "r1.200")))
        runCurrent()
        assertEquals("r1.200", registry.currentToken("user-1", "server-1"))
        assertEquals(0, store.state.value.totalUnreadCount)
    }

    @Test
    fun subsequentPendingAfterIncludedStillHoldsUsingCurrentTotalsWithin10Minutes() = runTest {
        val registry = ActivityReadAllPositionRegistry(nowMillis = { testScheduler.currentTime })
        val row = activityItem("ch-1", unreadCount = 5).copy(latestActivitySeq = "100")
        val rowNew = activityItem("ch-2", unreadCount = 1).copy(latestActivitySeq = "101")
        val inbox =
            FakeInboxRepository(
                initialSnapshots =
                    listOf(
                        // 1. Initial load
                        snapshot(listOf(row), totalCount = 1, totalUnreadCount = 5),
                        // 2. First post-press read -> `included` with 1 new unread (authoritative!)
                        snapshot(listOf(row.copy(unreadCount = 0), rowNew), totalCount = 2, totalUnreadCount = 1)
                            .copy(readAllIncluded = ReadAllIncludedAnswer.Included, readAllPositionSent = "r1.333"),
                        // 3. Later refresh 30 s later hits another lagging RW node -> `pending` with stale total 6!
                        snapshot(
                            listOf(row.copy(readAllCovered = true), rowNew.copy(readAllCovered = false)),
                            totalCount = 2,
                            totalUnreadCount = 6,
                        ).copy(readAllIncluded = ReadAllIncludedAnswer.Pending, readAllPositionSent = "r1.333"),
                        // 4. Retry catches up -> `included` with 1
                        snapshot(listOf(row.copy(unreadCount = 0), rowNew), totalCount = 2, totalUnreadCount = 1)
                            .copy(readAllIncluded = ReadAllIncludedAnswer.Included, readAllPositionSent = "r1.333"),
                    )
            )
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                readReceiptRepository = FakeReadReceiptRepository(inboxReadAllPosition = "r1.333"),
                nowMillis = { testScheduler.currentTime },
                realtimeBackgroundRefreshIntervalMillis = 0L,
                readAllPositionRegistry = registry,
            )

        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        store.dispatch(SharedActivityIntent.MarkAllRead)
        runCurrent()
        assertEquals(1, store.state.value.totalUnreadCount)
        assertEquals("r1.333", registry.currentToken("user-1", "server-1"))

        // 30 s later, refresh hits a lagging copy (`pending`, stale total 6) -> holds cleanly at 1, NOT 6!
        advanceTimeBy(30_000L)
        store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(1, store.state.value.totalUnreadCount)
    }

    @Test
    fun primaryOnlyPinnedIncludedDoesNotRetireWholeListPendingHold() = runTest {
        val registry = ActivityReadAllPositionRegistry(nowMillis = { testScheduler.currentTime })
        val quiet = activityItem("ch-quiet", unreadCount = 5).copy(latestActivitySeq = "100")
        val busy = activityItem("ch-busy", unreadCount = 2).copy(latestActivitySeq = "101")
        var allPhase = 0
        val inbox =
            object : InboxRepository {
                override suspend fun loadInitial(serverId: ServerId, filter: InboxFilter, limit: Int): DataResult<InboxSnapshot> {
                    if (filter == InboxFilter.Pinned) {
                        // Primary-only scope answers `included` immediately while RW still lags for All.
                        return DataResult.Content(
                            snapshot(emptyList(), totalCount = 0, totalUnreadCount = 0)
                                .copy(readAllIncluded = ReadAllIncludedAnswer.Included, readAllPositionSent = "r1.601")
                        )
                    }
                    allPhase += 1
                    return when {
                        allPhase == 1 ->
                            DataResult.Content(snapshot(listOf(quiet), totalCount = 1, totalUnreadCount = 40))
                        allPhase <= 6 ->
                            DataResult.Content(
                                snapshot(listOf(quiet.copy(readAllCovered = true)), totalCount = 1, totalUnreadCount = 40)
                                    .copy(readAllIncluded = ReadAllIncludedAnswer.Pending, readAllPositionSent = "r1.601")
                            )
                        else ->
                            DataResult.Content(
                                snapshot(listOf(quiet.copy(unreadCount = 0), busy), totalCount = 2, totalUnreadCount = 2)
                                    .copy(readAllIncluded = ReadAllIncludedAnswer.Included, readAllPositionSent = "r1.601")
                            )
                    }
                }
                override suspend fun loadMore(serverId: ServerId, filter: InboxFilter, offset: Int, limit: Int) =
                    DataResult.Empty(EmptyReason.NoInboxItems)
                override suspend fun markDone(channelId: ChannelId, frontier: InboxDoneFrontier) =
                    DataResult.Content(InboxDoneResult(channelId))
            }
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                readReceiptRepository = FakeReadReceiptRepository(inboxReadAllPosition = "r1.601"),
                nowMillis = { testScheduler.currentTime },
                realtimeBackgroundRefreshIntervalMillis = 0L,
                readAllPositionRegistry = registry,
            )

        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        store.dispatch(SharedActivityIntent.MarkAllRead)
        runCurrent()
        assertEquals(0, store.state.value.totalUnreadCount)

        // Visit primary-only Pinned (answers `included`) then return to All (still `pending`, stale 40).
        store.dispatch(SharedActivityIntent.SetFilter(InboxFilter.Pinned))
        runCurrent()
        store.dispatch(SharedActivityIntent.SetFilter(InboxFilter.All))
        runCurrent()
        assertEquals(0, store.state.value.totalUnreadCount, "Pinned `included` must not retire All's pending hold")

        // Retry loop resumes on All and settles cleanly when `included` arrives.
        advanceTimeBy(15_000L)
        runCurrent()
        assertEquals(2, store.state.value.totalUnreadCount)
    }

    @Test
    fun pendingBackoffScheduleFollowsExactThreeImmediateThen5s10s20s30sCadence() = runTest {
        val registry = ActivityReadAllPositionRegistry(nowMillis = { testScheduler.currentTime })
        val row = activityItem("ch-1", unreadCount = 5).copy(latestActivitySeq = "100")
        val postPressTimes = mutableListOf<Long>()
        var loadIndex = 0
        val inbox =
            object : InboxRepository {
                override suspend fun loadInitial(serverId: ServerId, filter: InboxFilter, limit: Int): DataResult<InboxSnapshot> {
                    loadIndex += 1
                    if (loadIndex > 1) postPressTimes += testScheduler.currentTime
                    return when (loadIndex) {
                        1 -> DataResult.Content(snapshot(listOf(row), totalCount = 1, totalUnreadCount = 5))
                        // Non-transient error so `staleRecovery` stays idle and only `settleReadAllPending`'s
                        // own 20 s backoff step fires (transient 5xx recovery is covered in the 90 s+ test).
                        7 -> DataResult.Error(ScreenError(code = "network_parse_failed", retryable = false))
                        9 ->
                            DataResult.Content(
                                snapshot(listOf(row.copy(unreadCount = 0)), totalCount = 1, totalUnreadCount = 0)
                                    .copy(readAllIncluded = ReadAllIncludedAnswer.Included, readAllPositionSent = "r1.702")
                            )
                        else ->
                            DataResult.Content(
                                snapshot(listOf(row.copy(readAllCovered = true)), totalCount = 1, totalUnreadCount = 5)
                                    .copy(readAllIncluded = ReadAllIncludedAnswer.Pending, readAllPositionSent = "r1.702")
                            )
                    }
                }
                override suspend fun loadMore(serverId: ServerId, filter: InboxFilter, offset: Int, limit: Int) =
                    DataResult.Empty(EmptyReason.NoInboxItems)
                override suspend fun markDone(channelId: ChannelId, frontier: InboxDoneFrontier) =
                    DataResult.Content(InboxDoneResult(channelId))
            }
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                readReceiptRepository = FakeReadReceiptRepository(inboxReadAllPosition = "r1.702"),
                nowMillis = { testScheduler.currentTime },
                realtimeBackgroundRefreshIntervalMillis = 0L,
                readAllPositionRegistry = registry,
            )

        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        store.dispatch(SharedActivityIntent.MarkAllRead)
        runCurrent()
        advanceTimeBy(70_000L)
        runCurrent()

        assertEquals(
            listOf(0L, 0L, 0L, 0L, 5_000L, 15_000L, 35_000L, 65_000L),
            postPressTimes,
            "expected post-press + 3 immediate then exact 5s -> 10s -> 20s -> 30s backoff cadence",
        )
        assertEquals(0, store.state.value.totalUnreadCount)
    }

    @Test
    fun markAllReadSupersedingInFlightForegroundPullClearsSpinnerFlagsEvenIfPostWriteLoadFails() = runTest {
        val row = activityItem("ch-1", unreadCount = 5).copy(latestActivitySeq = "100")
        val pullGate = CompletableDeferred<Unit>()
        var loadCall = 0
        val inbox =
            object : InboxRepository {
                override suspend fun loadInitial(serverId: ServerId, filter: InboxFilter, limit: Int): DataResult<InboxSnapshot> {
                    loadCall += 1
                    return when (loadCall) {
                        1 -> DataResult.Content(snapshot(listOf(row), totalCount = 1, totalUnreadCount = 5))
                        2 -> {
                            pullGate.await()
                            DataResult.Content(snapshot(listOf(row), totalCount = 1, totalUnreadCount = 5))
                        }
                        else -> DataResult.Error(ScreenError(code = "http_500", httpStatus = 500, retryable = true))
                    }
                }
                override suspend fun loadMore(serverId: ServerId, filter: InboxFilter, offset: Int, limit: Int) =
                    DataResult.Empty(EmptyReason.NoInboxItems)
                override suspend fun markDone(channelId: ChannelId, frontier: InboxDoneFrontier) =
                    DataResult.Content(InboxDoneResult(channelId))
            }
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                readReceiptRepository = FakeReadReceiptRepository(inboxReadAllPosition = "r1.803"),
                nowMillis = { testScheduler.currentTime },
                realtimeBackgroundRefreshIntervalMillis = 0L,
            )

        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()
        assertTrue(store.state.value.pullRefreshing)
        assertTrue(store.state.value.refreshing)

        store.dispatch(SharedActivityIntent.MarkAllRead)
        runCurrent()
        assertFalse(store.state.value.loading)
        assertFalse(store.state.value.refreshing)
        assertFalse(store.state.value.pullRefreshing)
        assertFalse(store.state.value.loadingMore)
        assertEquals(0, store.state.value.totalUnreadCount)
    }

    @Test
    fun processActivityUnreadStoreIgnoresPreTokenAnswerAndReflectsDownwardObjectUnreadWhilePending() = runTest {
        val registry = ActivityReadAllPositionRegistry(nowMillis = { testScheduler.currentTime })
        val owner = ProcessActivityUnreadOwner("https://api.raft.build/api", "user-1", "server-1")
        registry.record(owner.accountId, owner.serverId, "r1.888")

        val answers =
            ArrayDeque<DataResult<ActivityUnreadSummarySnapshot>>(
                listOf(
                    // 1. Pre-token response (no token sent) arriving after r1.888 was recorded -> must be ignored!
                    DataResult.Content(
                        ActivityUnreadSummarySnapshot(
                            totalUnreadCount = 40,
                            totalCount = 50,
                            objectUnreadCount = 0,
                            objectCount = 0,
                            readAllIncluded = null,
                            readAllPositionSent = null,
                        )
                    ),
                    // 2. Retry with r1.888 -> pending with 2 primary object unreads
                    DataResult.Content(
                        ActivityUnreadSummarySnapshot(
                            totalUnreadCount = 42,
                            totalCount = 52,
                            objectUnreadCount = 2,
                            objectCount = 2,
                            readAllIncluded = ReadAllIncludedAnswer.Pending,
                            readAllPositionSent = "r1.888",
                        )
                    ),
                    // 3. Next pending retry -> object unread drops 2 -> 1 (must reflect downward change immediately)
                    DataResult.Content(
                        ActivityUnreadSummarySnapshot(
                            totalUnreadCount = 41,
                            totalCount = 52,
                            objectUnreadCount = 1,
                            objectCount = 2,
                            readAllIncluded = ReadAllIncludedAnswer.Pending,
                            readAllPositionSent = "r1.888",
                        )
                    ),
                    // 4. Server catches up -> included with 1
                    DataResult.Content(
                        ActivityUnreadSummarySnapshot(
                            totalUnreadCount = 1,
                            totalCount = 52,
                            objectUnreadCount = 1,
                            objectCount = 2,
                            readAllIncluded = ReadAllIncludedAnswer.Included,
                            readAllPositionSent = "r1.888",
                        )
                    ),
                )
            )
        var fetchCalls = 0
        val store =
            ProcessActivityUnreadStore(
                fetchSummary = { _, _ ->
                    fetchCalls += 1
                    if (answers.size > 1) answers.removeFirst() else answers.first()
                },
                ownerResolver = { if (it == "server-1") owner else null },
                scope = backgroundScope,
                throttleMillis = 0L,
                nowMillis = { testScheduler.currentTime },
                readAllPositionRegistry = registry,
            )

        store.refresh(ServerId("server-1"), reason = "test")
        runCurrent()
        assertEquals(1, fetchCalls)
        assertEquals(0, store.currentProjection(ServerId("server-1")).totalUnreadCount, "pre-token response must not overwrite 0 with stale 40")

        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(2, fetchCalls)
        assertEquals(2, store.currentProjection(ServerId("server-1")).totalUnreadCount)

        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals(3, fetchCalls)
        assertEquals(1, store.currentProjection(ServerId("server-1")).totalUnreadCount, "downward objectUnreadCount must apply while pending")

        advanceTimeBy(20_000L)
        runCurrent()
        assertEquals(4, fetchCalls)
        assertEquals(1, store.currentProjection(ServerId("server-1")).totalUnreadCount)
    }
}
