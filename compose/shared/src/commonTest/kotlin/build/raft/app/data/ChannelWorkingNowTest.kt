@file:OptIn(build.raft.app.RaftCoreInternalApi::class)

package build.raft.app.data

import build.raft.app.channelWorkingThreadPreviewText
import build.raft.app.model.AgentStatus
import build.raft.app.model.ServerId
import build.raft.app.network.raftMobileApiRouteTemplate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ChannelWorkingNowTest {
    private val server = "srv-working"
    private val channel = "ch-billing"

    @Test
    fun routeTemplateKeepsWorkingNowStaticSegment() {
        assertEquals(
            "/api/conversations/working-now",
            raftMobileApiRouteTemplate("https://api.raft.build/api/conversations/working-now?channelId=ch-billing"),
        )
    }

    @Test
    fun parseResponsePreservesServerOrderAndDefensivelySkipsMalformedRows() {
        val raw =
            """
            {
              "rows": [
                {
                  "agentId": "cindy",
                  "since": "2026-12-29T09:48:00.000Z",
                  "place": { "kind": "task", "taskId": "task-31" }
                },
                {
                  "agentId": "builder",
                  "since": "2026-12-29T09:57:00.000Z",
                  "place": { "kind": "thread", "parentMessageId": "msg-1", "title": "Why did **two** refunds fail?" }
                },
                {
                  "agentId": "no-title",
                  "since": "2026-12-29T09:58:00.000Z",
                  "place": { "kind": "thread", "parentMessageId": "msg-2" }
                },
                {
                  "agentId": "blank-title",
                  "since": "2026-12-29T09:58:30.000Z",
                  "place": { "kind": "thread", "parentMessageId": "msg-3", "title": "   " }
                },
                {
                  "agentId": "unknown-kind",
                  "since": "2026-12-29T09:59:00.000Z",
                  "place": { "kind": "dm", "channelId": "dm-1" }
                },
                {
                  "agentId": "bad-task-missing-id",
                  "since": "2026-12-29T09:59:10.000Z",
                  "place": { "kind": "task" }
                },
                {
                  "agentId": "bad-thread-non-string-title",
                  "since": "2026-12-29T09:59:20.000Z",
                  "place": { "kind": "thread", "parentMessageId": "msg-4", "title": 123 }
                },
                {
                  "agentId": "",
                  "since": "2026-12-29T09:59:30.000Z",
                  "place": { "kind": "task", "taskId": "task-99" }
                }
              ]
            }
            """.trimIndent()

        val rows = parseChannelWorkingNowResponseOrNull(raw)
        assertEquals(
            listOf(
                ChannelWorkingRow(
                    agentId = "cindy",
                    since = "2026-12-29T09:48:00.000Z",
                    place = ChannelWorkingPlace.Task("task-31"),
                ),
                ChannelWorkingRow(
                    agentId = "builder",
                    since = "2026-12-29T09:57:00.000Z",
                    place = ChannelWorkingPlace.Thread("msg-1", title = "Why did **two** refunds fail?"),
                ),
                ChannelWorkingRow(
                    agentId = "no-title",
                    since = "2026-12-29T09:58:00.000Z",
                    place = ChannelWorkingPlace.Thread("msg-2", title = null),
                ),
                ChannelWorkingRow(
                    agentId = "blank-title",
                    since = "2026-12-29T09:58:30.000Z",
                    place = ChannelWorkingPlace.Thread("msg-3", title = null),
                ),
            ),
            rows,
        )

        assertEquals(emptyList(), parseChannelWorkingNowResponseOrNull("""{"rows":[]}"""))
        assertNull(parseChannelWorkingNowResponseOrNull(null))
        assertNull(parseChannelWorkingNowResponseOrNull(""))
        assertNull(parseChannelWorkingNowResponseOrNull("not-json"))
        assertNull(parseChannelWorkingNowResponseOrNull("""{"rows":"nope"}"""))
        assertNull(parseChannelWorkingNowResponseOrNull("""{}"""))
    }

    @Test
    fun fetchChannelWorkingNowSendsChannelIdQueryAndReturnsNullOnFailure() = runTest {
        val calls = mutableListOf<Triple<String, List<Pair<String, String>>, ServerId?>>()
        val fakeClient =
            object : RaftNetworkClient {
                var nextResponse: HomeNetworkResponse =
                    HomeNetworkResponse(
                        code = 200,
                        bodyText =
                            """{"rows":[{"agentId":"cindy","since":"2026-12-29T09:48:00Z","place":{"kind":"task","taskId":"t-31"}}]}""",
                    )

                override suspend fun request(
                    priority: DataRequestPriority,
                    path: String,
                    method: String,
                    query: List<Pair<String, String>>,
                    serverIdOverride: ServerId?,
                    bodyText: String?,
                ): HomeNetworkResponse {
                    calls += Triple(path, query, serverIdOverride)
                    return nextResponse
                }
            }

        val okRows = fetchChannelWorkingNow(fakeClient, ServerId(server), channel)
        assertEquals(
            listOf(ChannelWorkingRow("cindy", "2026-12-29T09:48:00Z", ChannelWorkingPlace.Task("t-31"))),
            okRows,
        )
        assertEquals(
            Triple("conversations/working-now", listOf("channelId" to channel), ServerId(server)),
            calls[0],
        )

        fakeClient.nextResponse = HomeNetworkResponse(code = 500, bodyText = """{"error":"boom"}""")
        assertNull(fetchChannelWorkingNow(fakeClient, ServerId(server), channel))
    }

    @Test
    fun scopeCoercionAndPresentationReducerBehavior() {
        assertEquals(ChannelTasksScope.All, ChannelTasksScope.Working.effectiveFor(workingEnabled = false))
        assertEquals(ChannelTasksScope.Working, ChannelTasksScope.Working.effectiveFor(workingEnabled = true))
        assertEquals(ChannelTasksScope.ForMe, ChannelTasksScope.ForMe.effectiveFor(workingEnabled = false))
        assertEquals(ChannelTasksScope.Working, ChannelTasksScope.fromStorageKey("working"))

        val withFilterOpen =
            TasksPresentationState.Default
                .reduce(TasksPresentationIntent.ToggleCreator("agent:cindy"))
                .reduce(TasksPresentationIntent.ToggleAssignee("agent:builder"))
                .reduce(TasksPresentationIntent.SetOpenFilter("channel-filter"))
        val onWorking = withFilterOpen.reduce(TasksPresentationIntent.SelectChannelScope(ChannelTasksScope.Working))
        assertEquals(ChannelTasksScope.Working, onWorking.channelScope)
        assertNull(onWorking.openFilterId)
        assertEquals(setOf("agent:cindy"), onWorking.selectedCreatorIds)
        assertEquals(setOf("agent:builder"), onWorking.selectedAssigneeIds)
    }

    @Test
    fun threadPreviewTextStripsInlineMarkdownAndQuoteReplyPrefix() {
        assertEquals("Why did two refunds fail?", channelWorkingThreadPreviewText("Why did **two** refunds fail?"))
        assertEquals(
            "Checking the billing webhook now",
            channelWorkingThreadPreviewText("> Old quote\n> msg=12345678\n\nChecking the `billing` webhook now"),
        )
        assertNull(channelWorkingThreadPreviewText(null))
        assertNull(channelWorkingThreadPreviewText("   "))
    }

    @Test
    fun busyKeyAndMissingTaskHelpersMatchContract() {
        val statuses =
            mapOf(
                "cindy" to AgentStatus.Working,
                "builder" to AgentStatus.Thinking,
                "idle" to AgentStatus.Online,
                "off" to AgentStatus.Offline,
            )
        assertEquals(
            "builder,cindy",
            channelWorkingBusyKey(listOf("cindy", "idle", "builder", "off", "cindy")) { statuses[it] },
        )

        val rows =
            listOf(
                ChannelWorkingRow("cindy", "2026-12-29T09:48:00Z", ChannelWorkingPlace.Task("task-31")),
                ChannelWorkingRow("builder", "2026-12-29T09:57:00Z", ChannelWorkingPlace.Thread("msg-1", "Hi")),
            )
        assertTrue(channelWorkingHasMissingTask(rows, knownTaskIds = setOf("task-28")))
        assertFalse(channelWorkingHasMissingTask(rows, knownTaskIds = setOf("task-31")))
    }

    @Test
    fun storeFlagOffNeverFetches() = runTest {
        var reads = 0
        val foreground = MutableStateFlow(true)
        val freshness = MutableSharedFlow<RaftFreshnessEvent>(extraBufferCapacity = 4)
        val store =
            SharedChannelWorkingNowStore(
                scope = backgroundScope,
                fetchRows = { _, _ ->
                    reads += 1
                    emptyList()
                },
                isEnabledForServer = { false },
                foreground = foreground,
                freshness = freshness,
                now = { testScheduler.currentTime },
            )
        val token = Any()
        store.acquire(token, server, channel, visible = true, initialBusyKey = "")
        store.onBusyKeyChanged(server, channel, "cindy")
        freshness.tryEmit(RaftFreshnessEvent(RaftFreshnessTrigger.Reconnect, serverId = server, transportEpoch = 1L))
        advanceTimeBy(60_000L)
        runCurrent()

        assertEquals(0, reads)
        assertNull(store.state.value.forChannel(server, channel).rows)
        store.release(token)
    }

    @Test
    fun storeThrottlesBusyChangesToFiveSecondsAndSettlesAt500Ms() = runTest {
        var reads = 0
        val foreground = MutableStateFlow(true)
        val freshness = MutableSharedFlow<RaftFreshnessEvent>(extraBufferCapacity = 4)
        val store =
            SharedChannelWorkingNowStore(
                scope = backgroundScope,
                fetchRows = { _, _ ->
                    reads += 1
                    emptyList()
                },
                isEnabledForServer = { true },
                foreground = foreground,
                freshness = freshness,
                now = { testScheduler.currentTime },
            )
        val token = Any()
        store.acquire(token, server, channel, visible = true, initialBusyKey = "")
        advanceTimeBy(100L)
        runCurrent()
        assertEquals(1, reads)

        // Rapid start/stop bursts every 500ms within the 5s window coalesce into a single read at 5s.
        for (turn in 0 until 8) {
            store.onBusyKeyChanged(server, channel, if (turn % 2 == 0) "cindy" else "")
            advanceTimeBy(500L)
            runCurrent()
        }
        assertEquals(1, reads, "still within 5s min gap after first read (4.1s elapsed)")
        advanceTimeBy(1_000L)
        runCurrent()
        assertEquals(2, reads, "one coalesced read after 5s min gap")

        // After >5s quiet, a busy change settles at 500ms (not 5s).
        advanceTimeBy(6_000L)
        runCurrent()
        val readsBefore = reads
        store.onBusyKeyChanged(server, channel, "builder")
        advanceTimeBy(400L)
        runCurrent()
        assertEquals(readsBefore, reads, "waiting for 500ms settle")
        advanceTimeBy(150L)
        runCurrent()
        assertEquals(readsBefore + 1, reads, "fired after 500ms settle")

        store.release(token)
    }

    @Test
    fun storePeriodicRefreshPausesInBackgroundAndResumesOnForegroundAndReconnect() = runTest {
        var reads = 0
        val foreground = MutableStateFlow(true)
        val freshness = MutableSharedFlow<RaftFreshnessEvent>(extraBufferCapacity = 4)
        val store =
            SharedChannelWorkingNowStore(
                scope = backgroundScope,
                fetchRows = { _, _ ->
                    reads += 1
                    emptyList()
                },
                isEnabledForServer = { true },
                foreground = foreground,
                freshness = freshness,
                now = { testScheduler.currentTime },
            )
        val token = Any()
        store.acquire(token, server, channel, visible = true, initialBusyKey = "")
        runCurrent()
        assertEquals(1, reads)

        // 15s periodic refresh fires while foreground & visible.
        advanceTimeBy(WORKING_NOW_REFRESH_MS)
        runCurrent()
        assertEquals(2, reads)

        // Backgrounding stops periodic ticks and ignores reconnects & busy changes.
        foreground.value = false
        runCurrent()
        store.onBusyKeyChanged(server, channel, "cindy")
        freshness.tryEmit(RaftFreshnessEvent(RaftFreshnessTrigger.Reconnect, serverId = server, transportEpoch = 2L))
        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals(2, reads, "zero reads while backgrounded")

        // Returning to foreground triggers an immediate read and restarts the 15s timer.
        foreground.value = true
        runCurrent()
        assertEquals(3, reads)

        // Reconnect for matching server triggers a read; another server is ignored.
        freshness.tryEmit(RaftFreshnessEvent(RaftFreshnessTrigger.Reconnect, serverId = "other-srv", transportEpoch = 3L))
        runCurrent()
        assertEquals(3, reads)
        freshness.tryEmit(RaftFreshnessEvent(RaftFreshnessTrigger.Reconnect, serverId = server, transportEpoch = 4L))
        runCurrent()
        assertEquals(4, reads)

        store.release(token)
    }

    @Test
    fun storeFirstReadFailureShowsErrorLaterFailureKeepsRowsAndMissingTaskTriggersRefresh() = runTest {
        val foreground = MutableStateFlow(true)
        val freshness = MutableSharedFlow<RaftFreshnessEvent>(extraBufferCapacity = 4)
        var nextAnswer: List<ChannelWorkingRow>? = null
        val store =
            SharedChannelWorkingNowStore(
                scope = backgroundScope,
                fetchRows = { _, _ -> nextAnswer },
                isEnabledForServer = { true },
                foreground = foreground,
                freshness = freshness,
                now = { testScheduler.currentTime },
            )
        var missingTaskRefreshes = 0
        val knownTasks = setOf("task-1")
        val token = Any()
        store.acquire(
            token = token,
            serverId = server,
            channelId = channel,
            visible = true,
            onRowsLoaded = { rows ->
                if (channelWorkingHasMissingTask(rows, knownTasks)) {
                    missingTaskRefreshes += 1
                }
            },
        )
        runCurrent()

        // First read failed -> rows == null && showsFailure == true.
        val first = store.state.value.forChannel(server, channel)
        assertNull(first.rows)
        assertTrue(first.showsFailure)
        assertEquals(0, missingTaskRefreshes)

        // Reconnect succeeds with an unloaded task -> clears failure and triggers missing-task refresh.
        val row = ChannelWorkingRow("cindy", "2026-12-29T09:48:00Z", ChannelWorkingPlace.Task("task-31"))
        nextAnswer = listOf(row)
        freshness.tryEmit(RaftFreshnessEvent(RaftFreshnessTrigger.Reconnect, serverId = server, transportEpoch = 1L))
        runCurrent()

        val loaded = store.state.value.forChannel(server, channel)
        assertEquals(listOf(row), loaded.rows)
        assertFalse(loaded.showsFailure)
        assertEquals(1, missingTaskRefreshes)

        // Subsequent failure keeps previously shown rows and does not flip to error state.
        nextAnswer = null
        freshness.tryEmit(RaftFreshnessEvent(RaftFreshnessTrigger.Reconnect, serverId = server, transportEpoch = 2L))
        runCurrent()

        val kept = store.state.value.forChannel(server, channel)
        assertEquals(listOf(row), kept.rows)
        assertFalse(kept.showsFailure)

        store.release(token)
    }

    @Test
    fun storeClearsCachedRowsWhenLastPanelClosesAndDiscardsStaleResponses() = runTest {
        val foreground = MutableStateFlow(true)
        val freshness = MutableSharedFlow<RaftFreshnessEvent>(extraBufferCapacity = 4)
        val firstGate = CompletableDeferred<List<ChannelWorkingRow>?>()
        val secondGate = CompletableDeferred<List<ChannelWorkingRow>?>()
        var callIndex = 0
        val store =
            SharedChannelWorkingNowStore(
                scope = backgroundScope,
                fetchRows = { _, _ ->
                    when (callIndex++) {
                        0 -> firstGate.await()
                        else -> secondGate.await()
                    }
                },
                isEnabledForServer = { true },
                foreground = foreground,
                freshness = freshness,
                now = { testScheduler.currentTime },
            )
        val panelA = Any()
        val panelB = Any()
        store.acquire(panelA, server, channel, visible = true)
        store.acquire(panelB, server, channel, visible = true)
        runCurrent()

        // Trigger a newer read via reconnect before the first finishes.
        freshness.tryEmit(RaftFreshnessEvent(RaftFreshnessTrigger.Reconnect, serverId = server, transportEpoch = 1L))
        runCurrent()

        val newerRow = ChannelWorkingRow("builder", "2026-12-29T09:57:00Z", ChannelWorkingPlace.Thread("m-1", "New"))
        val staleRow = ChannelWorkingRow("cindy", "2026-12-29T09:40:00Z", ChannelWorkingPlace.Task("task-old"))
        secondGate.complete(listOf(newerRow))
        runCurrent()
        assertEquals(listOf(newerRow), store.state.value.forChannel(server, channel).rows)

        // Late arrival from older read must not overwrite newer rows.
        firstGate.complete(listOf(staleRow))
        runCurrent()
        assertEquals(listOf(newerRow), store.state.value.forChannel(server, channel).rows)

        // Releasing one panel keeps state while second panel is still open.
        store.release(panelA)
        assertEquals(listOf(newerRow), store.state.value.forChannel(server, channel).rows)

        // Releasing the last panel clears cached rows so reopening never flashes stale data.
        store.release(panelB)
        assertNull(store.state.value.forChannel(server, channel).rows)
        assertFalse(store.state.value.forChannel(server, channel).showsFailure)
    }

    @Test
    fun parseResponseDeduplicatesRepeatedAgentIdKeepingLongestRunningFirst() {
        val raw =
            """
            {
              "rows": [
                {
                  "agentId": "cindy",
                  "since": "2026-12-29T09:40:00.000Z",
                  "place": { "kind": "task", "taskId": "task-first" }
                },
                {
                  "agentId": "builder",
                  "since": "2026-12-29T09:50:00.000Z",
                  "place": { "kind": "thread", "parentMessageId": "msg-1", "title": "First thread" }
                },
                {
                  "agentId": "cindy",
                  "since": "2026-12-29T09:55:00.000Z",
                  "place": { "kind": "task", "taskId": "task-duplicate" }
                }
              ]
            }
            """.trimIndent()

        val rows = parseChannelWorkingNowResponseOrNull(raw)
        assertEquals(
            listOf(
                ChannelWorkingRow("cindy", "2026-12-29T09:40:00.000Z", ChannelWorkingPlace.Task("task-first")),
                ChannelWorkingRow("builder", "2026-12-29T09:50:00.000Z", ChannelWorkingPlace.Thread("msg-1", "First thread")),
            ),
            rows,
        )
    }

    @Test
    fun refreshNowTriggersImmediateReadWhenVisibleAndSkipsWhenHidden() = runTest {
        val foreground = MutableStateFlow(true)
        val freshness = MutableSharedFlow<RaftFreshnessEvent>(extraBufferCapacity = 4)
        var calls = 0
        val store =
            SharedChannelWorkingNowStore(
                scope = backgroundScope,
                fetchRows = { _, _ ->
                    calls += 1
                    listOf(ChannelWorkingRow("cindy", "2026-12-29T09:48:00Z", ChannelWorkingPlace.Task("task-$calls")))
                },
                isEnabledForServer = { true },
                foreground = foreground,
                freshness = freshness,
                now = { testScheduler.currentTime },
            )
        val token = Any()
        store.acquire(token, server, channel, visible = true)
        runCurrent()
        assertEquals(1, calls)

        store.refreshNow(server, channel)
        runCurrent()
        assertEquals(2, calls)
        assertEquals(
            listOf(ChannelWorkingRow("cindy", "2026-12-29T09:48:00Z", ChannelWorkingPlace.Task("task-2"))),
            store.state.value.forChannel(server, channel).rows,
        )

        store.setVisible(token, visible = false)
        store.refreshNow(server, channel)
        runCurrent()
        assertEquals(2, calls)

        store.release(token)
    }
}
