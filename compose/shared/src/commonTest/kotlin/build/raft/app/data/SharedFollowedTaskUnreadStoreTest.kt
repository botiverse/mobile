package build.raft.app.data

import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.Message
import build.raft.app.model.MessageConversationContext
import build.raft.app.model.MessageId
import build.raft.app.model.MessageNew
import build.raft.app.model.MessageType
import build.raft.app.model.PerReceiverReadStateChanged
import build.raft.app.model.PerReceiverReadStateScope
import build.raft.app.model.RealtimeRefreshRequired
import build.raft.app.model.RealtimeRefreshScope
import build.raft.app.model.ServerId
import build.raft.app.model.TaskDeleted
import build.raft.app.model.TaskId
import build.raft.app.model.ThreadFollowersUpdated
import build.raft.app.model.ThreadId
import build.raft.app.shell.RaftAppDestination
import build.raft.app.shell.RaftNavBadgeInputs
import build.raft.app.shell.RaftServerMenuEntry
import build.raft.app.shell.raftNavShowsBadge
import build.raft.app.shell.raftServerMenuModel
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Tasks tab / rail unread dot (`#triage:#757`, web `slock#18014`):
 * `GET /api/channels/threads/followed?unreadOnly=1` (no `limit`), counting only `kind == "task"`
 * rows with `unreadCount > 0`, never `kind == "thread"` rows (even with `taskNumber`).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedFollowedTaskUnreadStoreTest {
    @Test
    fun parsesOnlyFollowedTaskConversationsWithPositiveUnreadAndIgnoresLegacyTaskThreads() {
        val body =
            """
            {
              "threads": [
                {
                  "kind": "task",
                  "threadChannelId": "task-conv-unread",
                  "parentChannelId": "ch-1",
                  "parentChannelName": "general",
                  "taskId": "task-1",
                  "taskNumber": 7,
                  "taskTitle": "Ship unread dot",
                  "unreadCount": 2,
                  "replyCount": 4,
                  "isFollowing": true
                },
                {
                  "kind": "task",
                  "threadChannelId": "task-conv-read",
                  "parentChannelId": "ch-1",
                  "parentChannelName": "general",
                  "taskId": "task-2",
                  "taskNumber": 8,
                  "taskTitle": "Already read",
                  "unreadCount": 0,
                  "replyCount": 1,
                  "isFollowing": true
                },
                {
                  "kind": "thread",
                  "threadChannelId": "legacy-thread-with-task-number",
                  "parentMessageId": "msg-1",
                  "parentChannelId": "ch-1",
                  "parentChannelName": "general",
                  "taskNumber": 9,
                  "unreadCount": 5,
                  "replyCount": 5,
                  "isFollowing": true
                },
                {
                  "kind": "thread",
                  "threadChannelId": "plain-thread",
                  "parentMessageId": "msg-2",
                  "parentChannelId": "ch-1",
                  "parentChannelName": "general",
                  "unreadCount": 3,
                  "replyCount": 3,
                  "isFollowing": true
                }
              ]
            }
            """.trimIndent()

        assertEquals(setOf("task-conv-unread"), parseUnreadFollowedTaskConversationIds(body))
        assertEquals(emptySet(), parseUnreadFollowedTaskConversationIds("""{"threads":[]}"""))
        assertNull(parseUnreadFollowedTaskConversationIds("not json"))
        assertNull(parseUnreadFollowedTaskConversationIds(""))
        assertNull(parseUnreadFollowedTaskConversationIds(null))
    }

    @Test
    fun networkDataSourceRequestsUnreadOnlyWithoutPageLimitAndSendsFetchReason() = runTest {
        val recordedQueries = mutableListOf<List<Pair<String, String>>>()
        val recordedHeaders = mutableListOf<Map<String, String>>()
        val recordedServers = mutableListOf<ServerId?>()
        val network =
            object : RaftNetworkClient {
                override suspend fun request(
                    priority: DataRequestPriority,
                    path: String,
                    method: String,
                    query: List<Pair<String, String>>,
                    serverIdOverride: ServerId?,
                    bodyText: String?,
                ): HomeNetworkResponse =
                    requestWithHeaders(priority, path, emptyMap(), method, query, serverIdOverride, bodyText)

                override suspend fun requestWithHeaders(
                    priority: DataRequestPriority,
                    path: String,
                    headers: Map<String, String>,
                    method: String,
                    query: List<Pair<String, String>>,
                    serverIdOverride: ServerId?,
                    bodyText: String?,
                ): HomeNetworkResponse {
                    assertEquals("channels/threads/followed", path)
                    assertEquals("GET", method)
                    assertEquals(DataRequestPriority.Background, priority)
                    recordedQueries += query
                    recordedHeaders += headers
                    recordedServers += serverIdOverride
                    return HomeNetworkResponse(
                        200,
                        """
                        {
                          "threads": [
                            {
                              "kind": "task",
                              "threadChannelId": "task-conv-42",
                              "parentChannelId": "ch-1",
                              "parentChannelName": "triage",
                              "taskId": "task-42",
                              "taskNumber": 757,
                              "taskTitle": "Tasks rail dot",
                              "unreadCount": 1,
                              "replyCount": 1,
                              "isFollowing": true
                            }
                          ]
                        }
                        """.trimIndent(),
                    )
                }
            }

        val dataSource = NetworkFollowedTaskUnreadDataSource(network)
        val result = dataSource.readUnreadTaskConversationIds(ServerId("srv-1"), InboxFetchReason.Initial)

        assertEquals(setOf("task-conv-42"), result)
        assertEquals(listOf(listOf("unreadOnly" to "1")), recordedQueries)
        assertTrue(recordedQueries.single().none { it.first == "limit" || it.first == "offset" })
        assertEquals(
            listOf(mapOf(RaftFetchReasonHeader to "initial") + RaftStaleMaxAgeRequestHeaders),
            recordedHeaders,
        )
        assertEquals<List<ServerId?>>(listOf(ServerId("srv-1")), recordedServers)
    }

    @Test
    fun markReadAndUnfollowClearImmediatelyAndSuppressStaleInFlightResurrection() = runTest {
        val inFlight = CompletableDeferred<Set<String>?>()
        val store =
            SharedFollowedTaskUnreadStore(
                dataSource =
                    object : FollowedTaskUnreadDataSource {
                        override suspend fun readUnreadTaskConversationIds(
                            serverId: ServerId,
                            fetchReason: InboxFetchReason,
                        ): Set<String>? = inFlight.await()
                    },
                scope = this,
                appForeground = MutableStateFlow(true),
                realtimeThrottleMillis = 0L,
            )

        store.load("srv-1")
        // User opens and reads task-1 while the initial fetch is still in flight.
        store.markConversationRead("srv-1", ChannelId("task-1"))
        inFlight.complete(setOf("task-1", "task-2"))
        advanceUntilIdle()

        // task-1 must not resurrect from the stale response; task-2 remains unread.
        assertEquals(setOf("task-2"), store.state.value.unreadConversationIdsFor("srv-1"))
        assertTrue(store.state.value.hasUnreadFor("srv-1"))

        // Unfollowing task-2 clears the dot immediately.
        store.markConversationUnfollowed("srv-1", ChannelId("task-2"))
        assertFalse(store.state.value.hasUnreadFor("srv-1"))
    }

    @Test
    fun staleFollowedThreadsDoesNotOverwriteLoadedLiveTaskUnreadOrMarkColdStartLoaded() = runTest {
        val responses =
            ArrayDeque(
                listOf(
                    // 1. Cold start gets an X-Raft-Stale response -> applies best-effort, does NOT mark loaded.
                    HomeNetworkResponse(
                        code = 200,
                        bodyText =
                            """{"threads":[{"kind":"task","threadChannelId":"task-conv-stale","parentChannelId":"ch-1","parentChannelName":"triage","taskId":"task-stale","taskNumber":1,"taskTitle":"Stale","unreadCount":1,"replyCount":1,"isFollowing":true}]}""",
                        responseHeaders = mapOf("X-Raft-Stale" to listOf("rw_unreachable"), "X-Raft-Stale-Age" to listOf("900")),
                    ),
                    // 2. Fresh recovery lands -> marks loaded with task-conv-fresh.
                    HomeNetworkResponse(
                        code = 200,
                        bodyText =
                            """{"threads":[{"kind":"task","threadChannelId":"task-conv-fresh","parentChannelId":"ch-1","parentChannelName":"triage","taskId":"task-fresh","taskNumber":2,"taskTitle":"Fresh","unreadCount":1,"replyCount":1,"isFollowing":true}]}""",
                    ),
                    // 3. Subsequent X-Raft-Stale response after loaded -> MUST NOT overwrite live state.
                    HomeNetworkResponse(
                        code = 200,
                        bodyText =
                            """{"threads":[{"kind":"task","threadChannelId":"task-conv-resurrected","parentChannelId":"ch-1","parentChannelName":"triage","taskId":"task-resurrected","taskNumber":3,"taskTitle":"Old","unreadCount":1,"replyCount":1,"isFollowing":true}]}""",
                        responseHeaders = mapOf("X-Raft-Stale" to listOf("rw_unreachable"), "X-Raft-Stale-Age" to listOf("1200")),
                    ),
                )
            )
        val network =
            object : RaftNetworkClient {
                override suspend fun request(
                    priority: DataRequestPriority,
                    path: String,
                    method: String,
                    query: List<Pair<String, String>>,
                    serverIdOverride: ServerId?,
                    bodyText: String?,
                ): HomeNetworkResponse = responses.removeFirst()

                override suspend fun requestWithHeaders(
                    priority: DataRequestPriority,
                    path: String,
                    headers: Map<String, String>,
                    method: String,
                    query: List<Pair<String, String>>,
                    serverIdOverride: ServerId?,
                    bodyText: String?,
                ): HomeNetworkResponse = responses.removeFirst()
            }
        val store =
            SharedFollowedTaskUnreadStore(
                dataSource = NetworkFollowedTaskUnreadDataSource(network),
                scope = this,
                appForeground = MutableStateFlow(true),
                realtimeThrottleMillis = 0L,
            )

        store.load("srv-1")
        advanceUntilIdle()
        assertEquals(setOf("task-conv-stale"), store.state.value.unreadConversationIdsFor("srv-1"))
        assertFalse(store.state.value.isLoadedFor("srv-1"), "cold-start stale must not mark slot loaded")

        store.refresh("srv-1", InboxFetchReason.Visibility)
        advanceUntilIdle()
        assertTrue(store.state.value.isLoadedFor("srv-1"))
        assertEquals(setOf("task-conv-fresh"), store.state.value.unreadConversationIdsFor("srv-1"))

        store.markConversationRead("srv-1", ChannelId("task-conv-fresh"), TaskId("task-fresh"))
        assertFalse(store.state.value.hasUnreadFor("srv-1"))

        store.refresh("srv-1", InboxFetchReason.Manual)
        advanceUntilIdle()
        assertFalse(store.state.value.hasUnreadFor("srv-1"), "stale response must not resurrect read task dots")
        assertTrue(store.state.value.unreadConversationIdsFor("srv-1").isEmpty())
    }

    @Test
    fun perServerIsolationKeepsOtherServerCleanAndClearWipesAll() = runTest {
        val store =
            SharedFollowedTaskUnreadStore(
                dataSource =
                    object : FollowedTaskUnreadDataSource {
                        override suspend fun readUnreadTaskConversationIds(
                            serverId: ServerId,
                            fetchReason: InboxFetchReason,
                        ): Set<String> =
                            when (serverId.value) {
                                "srv-1" -> setOf("task-a")
                                else -> emptySet()
                            }
                    },
                scope = this,
                appForeground = MutableStateFlow(true),
            )

        store.load("srv-1")
        store.load("srv-2")
        advanceUntilIdle()

        assertTrue(store.state.value.hasUnreadFor("srv-1"))
        assertFalse(store.state.value.hasUnreadFor("srv-2"))

        store.clear()
        assertFalse(store.state.value.hasUnreadFor("srv-1"))
        assertFalse(store.state.value.hasUnreadFor("srv-2"))
    }

    @Test
    fun realtimeEventsUpdateDotLiveAndRespectForegroundAndMessageKind() = runTest {
        val foreground = MutableStateFlow(true)
        var serverUnread = setOf("task-1")
        var fetches = 0
        val store =
            SharedFollowedTaskUnreadStore(
                dataSource =
                    object : FollowedTaskUnreadDataSource {
                        override suspend fun readUnreadTaskConversationIds(
                            serverId: ServerId,
                            fetchReason: InboxFetchReason,
                        ): Set<String> {
                            fetches += 1
                            return serverUnread
                        }
                    },
                scope = this,
                appForeground = foreground,
                realtimeThrottleMillis = 500L,
            )

        store.load("srv-1")
        advanceUntilIdle()
        assertEquals(1, fetches)
        assertTrue(store.state.value.hasUnreadFor("srv-1"))

        // Zero-unread PerReceiverReadStateChanged clears immediately without a fetch.
        store.applyRealtimeEvent(
            eventServerId = "srv-1",
            event =
                PerReceiverReadStateChanged(
                    serverId = ServerId("srv-1"),
                    scopes =
                        listOf(
                            PerReceiverReadStateScope(
                                scopeId = ChannelId("task-1"),
                                maxReadSeq = 10L,
                                readStateVersion = 2L,
                                unreadCount = 0,
                                markedUnread = false,
                            )
                        ),
                ),
            currentUserId = "user-me",
        )
        assertFalse(store.state.value.hasUnreadFor("srv-1"))
        assertEquals(1, fetches)

        // Own message, system message, and ordinary channel message do NOT trigger a reload.
        store.applyRealtimeEvent("srv-1", sampleMessageNew(ConversationKind.Task, MessageType.Chat, "user-me"), "user-me")
        store.applyRealtimeEvent("srv-1", sampleMessageNew(ConversationKind.Task, MessageType.System, "user-other"), "user-me")
        store.applyRealtimeEvent("srv-1", sampleMessageNew(ConversationKind.Channel, MessageType.Chat, "user-other"), "user-me")
        advanceTimeBy(1_000L)
        advanceUntilIdle()
        assertEquals(1, fetches)

        // Incoming Task v2 reply from another author triggers one coalesced refresh.
        serverUnread = setOf("task-2")
        store.applyRealtimeEvent("srv-1", sampleMessageNew(ConversationKind.Task, MessageType.Chat, "user-other"), "user-me")
        store.applyRealtimeEvent("srv-1", sampleMessageNew(ConversationKind.Task, MessageType.Chat, "agent-1", MemberKind.Agent), "user-me")
        advanceTimeBy(500L)
        advanceUntilIdle()
        assertEquals(2, fetches)
        assertTrue(store.state.value.hasUnreadFor("srv-1"))

        // TaskDeleted with conversationChannelId clears immediately without refetching.
        store.applyRealtimeEvent(
            eventServerId = "srv-1",
            event = TaskDeleted(taskId = TaskId("t-2"), conversationChannelId = ChannelId("task-2")),
            currentUserId = "user-me",
        )
        assertFalse(store.state.value.hasUnreadFor("srv-1"))
        assertEquals(2, fetches)

        // Backgrounded app never fires background refreshes.
        foreground.value = false
        serverUnread = setOf("task-3")
        store.applyRealtimeEvent("srv-1", RealtimeRefreshRequired(RealtimeRefreshScope.Home, "gap"), "user-me")
        advanceUntilIdle()
        assertEquals(2, fetches)
        assertFalse(store.state.value.hasUnreadFor("srv-1"))

        // Foreground return refreshes and lights the dot.
        foreground.value = true
        store.refresh("srv-1", InboxFetchReason.Visibility)
        advanceUntilIdle()
        assertEquals(3, fetches)
        assertTrue(store.state.value.hasUnreadFor("srv-1"))

        // ThreadFollowersUpdated for an unread task conversation triggers a refresh.
        serverUnread = emptySet()
        store.applyRealtimeEvent("srv-1", ThreadFollowersUpdated(ChannelId("task-3")), "user-me")
        advanceTimeBy(500L)
        advanceUntilIdle()
        assertEquals(4, fetches)
        assertFalse(store.state.value.hasUnreadFor("srv-1"))
    }

    @Test
    fun tasksDestinationBadgeAndServerMenuPanelReflectTasksUnread() {
        assertTrue(
            raftNavShowsBadge(
                destination = RaftAppDestination.Tasks,
                selected = false,
                inputs = RaftNavBadgeInputs(tasksUnread = true),
            )
        )
        // Dot hides while Tasks is the selected tab (dotInactiveOnly, matching web).
        assertFalse(
            raftNavShowsBadge(
                destination = RaftAppDestination.Tasks,
                selected = true,
                inputs = RaftNavBadgeInputs(tasksUnread = true),
            )
        )
        assertFalse(
            raftNavShowsBadge(
                destination = RaftAppDestination.Tasks,
                selected = false,
                inputs = RaftNavBadgeInputs(tasksUnread = false),
            )
        )

        val menuWithUnread =
            raftServerMenuModel(
                servers = emptyList(),
                currentServerId = "srv-1",
                currentServerName = "Botiverse",
                tasksUnread = true,
            )
        assertTrue(RaftServerMenuEntry.Tasks in menuWithUnread.attentionEntries)

        val menuClean =
            raftServerMenuModel(
                servers = emptyList(),
                currentServerId = "srv-1",
                currentServerName = "Botiverse",
                tasksUnread = false,
            )
        assertFalse(RaftServerMenuEntry.Tasks in menuClean.attentionEntries)
    }

    @Test
    fun webAlignedRowUnreadMatchesSummaryAndJointTasksAndClearsImmediatelyOnReadOrDelete() = runTest {
        val store =
            SharedFollowedTaskUnreadStore(
                dataSource =
                    object : FollowedTaskUnreadDataSource {
                        override suspend fun readUnreadTaskConversationIds(
                            serverId: ServerId,
                            fetchReason: InboxFetchReason,
                        ): Set<String> = setOf("local-conv-226", "local-conv-joint")

                        override suspend fun readUnreadTaskEntries(
                            serverId: ServerId,
                            fetchReason: InboxFetchReason,
                        ): Set<FollowedTaskUnreadEntry> =
                            setOf(
                                FollowedTaskUnreadEntry(conversationId = "local-conv-226", taskId = "task-226"),
                                FollowedTaskUnreadEntry(conversationId = "local-conv-joint", taskId = "task-joint"),
                            )
                    },
                scope = this,
                appForeground = MutableStateFlow(true),
                realtimeThrottleMillis = 0L,
            )

        // Summary board row omits conversationChannelId; joint task carries host canonical id != local id.
        val summaryTask =
            build.raft.app.model.TaskSummary(
                id = TaskId("task-226"),
                title = "Box drill",
                status = build.raft.app.model.TaskStatus.InProgress,
                taskNumber = 226,
                updatedAtLabel = "now",
                conversationChannelId = null,
                conversationDetailsLoaded = false,
                conversationUnreadCount = 3,
                conversationUnreadReported = true,
            )
        val jointTask =
            build.raft.app.model.TaskSummary(
                id = TaskId("task-joint"),
                title = "Joint task",
                status = build.raft.app.model.TaskStatus.InProgress,
                taskNumber = 72,
                updatedAtLabel = "now",
                conversationChannelId = ChannelId("host-canonical-conv-joint"),
                conversationDetailsLoaded = true,
                conversationUnreadCount = 2,
                conversationUnreadReported = true,
            )
        val staleBoardOnlyTask =
            build.raft.app.model.TaskSummary(
                id = TaskId("task-already-read-on-web"),
                title = "Read on web",
                status = build.raft.app.model.TaskStatus.InProgress,
                taskNumber = 99,
                updatedAtLabel = "now",
                conversationChannelId = null,
                conversationDetailsLoaded = false,
                conversationUnreadCount = 5,
                conversationUnreadReported = true,
            )

        // Before load: falls back to board snapshot `showsConversationUnread`.
        assertTrue(store.state.value.showsConversationUnread("srv-1", staleBoardOnlyTask))

        store.load("srv-1")
        advanceUntilIdle()

        // Once loaded (web TaskChipList rule): live followed-task-unread is authoritative.
        assertTrue(store.state.value.isLoadedFor("srv-1"))
        assertTrue(store.state.value.showsConversationUnread("srv-1", summaryTask))
        assertTrue(store.state.value.showsConversationUnread("srv-1", jointTask))
        assertFalse(store.state.value.showsConversationUnread("srv-1", staleBoardOnlyTask))
        assertEquals(TaskId("task-226"), store.taskIdForConversation("srv-1", ChannelId("local-conv-226")))
        assertEquals(TaskId("task-joint"), store.taskIdForConversation("srv-1", ChannelId("local-conv-joint")))

        // Reading local-conv-226 clears both the conversation and the summary task row immediately,
        // even though the board TaskSummary still has stale conversationUnreadCount = 3.
        store.markConversationRead("srv-1", ChannelId("local-conv-226"))
        assertFalse(store.state.value.showsConversationUnread("srv-1", summaryTask))
        assertTrue(store.state.value.showsConversationUnread("srv-1", jointTask))
        // Mapping stays remembered for read-state coordination.
        assertEquals(TaskId("task-226"), store.taskIdForConversation("srv-1", ChannelId("local-conv-226")))

        // TaskDeleted without conversationChannelId clears by canonical taskId immediately.
        store.applyRealtimeEvent(
            eventServerId = "srv-1",
            event = TaskDeleted(taskId = TaskId("task-joint"), conversationChannelId = null),
            currentUserId = "user-me",
        )
        assertFalse(store.state.value.showsConversationUnread("srv-1", jointTask))
        assertFalse(store.state.value.hasUnreadFor("srv-1"))

        // Explicit joint conversation mapping remembered on open.
        store.rememberTaskConversationMapping("srv-1", ChannelId("local-conv-extra"), TaskId("task-extra"))
        assertEquals(TaskId("task-extra"), store.taskIdForConversation("srv-1", ChannelId("local-conv-extra")))
    }

    @Test
    fun postReadVisibilityFetchesKeepLaggingBackendReadModelSuppressedUntilOmittedOrNewerActivity() = runTest {
        var currentEntries =
            setOf(
                FollowedTaskUnreadEntry(
                    conversationId = "task-conv-1",
                    taskId = "task-1",
                    latestActivitySeq = "105",
                    latestActivityMessageId = "msg-105",
                    latestActivityAt = "2026-12-13T18:00:00Z",
                    replyCount = 4,
                )
            )
        val store =
            SharedFollowedTaskUnreadStore(
                dataSource =
                    object : FollowedTaskUnreadDataSource {
                        override suspend fun readUnreadTaskConversationIds(
                            serverId: ServerId,
                            fetchReason: InboxFetchReason,
                        ): Set<String> = currentEntries.mapTo(linkedSetOf()) { it.conversationId }

                        override suspend fun readUnreadTaskEntries(
                            serverId: ServerId,
                            fetchReason: InboxFetchReason,
                        ): Set<FollowedTaskUnreadEntry> = currentEntries
                    },
                scope = this,
                appForeground = MutableStateFlow(true),
                realtimeThrottleMillis = 0L,
            )

        store.load("srv-1")
        advanceUntilIdle()
        assertEquals(setOf("task-conv-1"), store.state.value.unreadConversationIdsFor("srv-1"))

        // User reads the task conversation locally, then navigates back (Visibility refresh).
        store.markConversationRead("srv-1", ChannelId("task-conv-1"), TaskId("task-1"))
        assertFalse(store.state.value.hasUnreadFor("srv-1"))

        // Two consecutive post-read fetches whose backend read-model has not caught up (still seq 105)
        // must NOT relight the unread dot.
        store.refresh("srv-1", InboxFetchReason.Visibility)
        advanceUntilIdle()
        assertFalse(store.state.value.hasUnreadFor("srv-1"))
        assertTrue(store.state.value.unreadTaskIdsFor("srv-1").isEmpty())

        store.refresh("srv-1", InboxFetchReason.Manual)
        advanceUntilIdle()
        assertFalse(store.state.value.hasUnreadFor("srv-1"))

        // A strictly newer reply (seq 106 > 105) arriving before any omitted fetch advances past
        // the confirmed read watermark and relights the unread dot immediately.
        currentEntries =
            setOf(
                FollowedTaskUnreadEntry(
                    conversationId = "task-conv-1",
                    taskId = "task-1",
                    latestActivitySeq = "106",
                    latestActivityMessageId = "msg-106",
                    latestActivityAt = "2026-12-13T18:01:00Z",
                    replyCount = 5,
                )
            )
        store.refresh("srv-1", InboxFetchReason.RealtimeFallback)
        advanceUntilIdle()
        assertEquals(setOf("task-conv-1"), store.state.value.unreadConversationIdsFor("srv-1"))
        assertEquals(setOf("task-1"), store.state.value.unreadTaskIdsFor("srv-1"))

        // Reading seq 106 and then seeing a caught-up fetch that omits the task clears the watermark
        // cleanly so future unreads are unaffected.
        store.markConversationRead("srv-1", ChannelId("task-conv-1"), TaskId("task-1"))
        assertFalse(store.state.value.hasUnreadFor("srv-1"))

        currentEntries = emptySet()
        store.refresh("srv-1", InboxFetchReason.Visibility)
        advanceUntilIdle()
        assertFalse(store.state.value.hasUnreadFor("srv-1"))

        // A later unread entry lights the dot normally after watermark retirement.
        currentEntries =
            setOf(
                FollowedTaskUnreadEntry(
                    conversationId = "task-conv-1",
                    taskId = "task-1",
                    latestActivitySeq = "107",
                    latestActivityMessageId = "msg-107",
                    latestActivityAt = "2026-12-13T18:02:00Z",
                    replyCount = 6,
                )
            )
        store.refresh("srv-1", InboxFetchReason.RealtimeFallback)
        advanceUntilIdle()
        assertTrue(store.state.value.hasUnreadFor("srv-1"))
    }

    @Test
    fun markerlessReadUnfollowRefollowAndDisjointMarkersNeverHidePostReadRepliesOrLeakSlots() = runTest {
        var currentEntries = emptySet<FollowedTaskUnreadEntry>()
        val foreground = MutableStateFlow(true)
        val store =
            SharedFollowedTaskUnreadStore(
                dataSource =
                    object : FollowedTaskUnreadDataSource {
                        override suspend fun readUnreadTaskConversationIds(
                            serverId: ServerId,
                            fetchReason: InboxFetchReason,
                        ): Set<String> = currentEntries.mapTo(linkedSetOf()) { it.conversationId }

                        override suspend fun readUnreadTaskEntries(
                            serverId: ServerId,
                            fetchReason: InboxFetchReason,
                        ): Set<FollowedTaskUnreadEntry> = currentEntries
                    },
                scope = this,
                appForeground = foreground,
                realtimeThrottleMillis = 0L,
            )

        // Zero-unread read-state pushes on an unfetched server create no slot or state.
        store.applyRealtimeEvent(
            eventServerId = "srv-unfetched",
            event =
                PerReceiverReadStateChanged(
                    serverId = ServerId("srv-unfetched"),
                    scopes = listOf(PerReceiverReadStateScope(ChannelId("ch-general"), maxReadSeq = null, readStateVersion = 1L, unreadCount = 0, markedUnread = false)),
                ),
            currentUserId = "user-me",
        )
        assertFalse(store.state.value.isLoadedFor("srv-unfetched"))

        store.load("srv-1")
        advanceUntilIdle()
        assertFalse(store.state.value.hasUnreadFor("srv-1"))

        // 1. Markerless read on conversation X (not currently in unreadEntries), then backgrounded so
        //    MessageNew is missed; teammate replies at seq 110 -> foreground fetch MUST light the dot!
        store.markConversationRead("srv-1", ChannelId("task-conv-x"), TaskId("task-x"))
        foreground.value = false
        currentEntries =
            setOf(
                FollowedTaskUnreadEntry(
                    conversationId = "task-conv-x",
                    taskId = "task-x",
                    latestActivitySeq = "110",
                    latestActivityMessageId = "msg-110",
                )
            )
        foreground.value = true
        store.refresh("srv-1", InboxFetchReason.Visibility)
        advanceUntilIdle()
        assertEquals(setOf("task-conv-x"), store.state.value.unreadConversationIdsFor("srv-1"))

        // 2. Unfollowing clears the dot immediately WITHOUT leaving a read watermark, so if the user
        //    re-follows while seq 110 is still unread, the next fetch shows the dot again.
        store.markConversationUnfollowed("srv-1", ChannelId("task-conv-x"), TaskId("task-x"))
        assertFalse(store.state.value.hasUnreadFor("srv-1"))
        store.refresh("srv-1", InboxFetchReason.Manual)
        advanceUntilIdle()
        assertEquals(setOf("task-conv-x"), store.state.value.unreadConversationIdsFor("srv-1"))

        // 3. Disjoint marker kinds (seq-only watermark from PerReceiverReadStateChanged vs time-only fetched entry)
        //    do not suppress post-read activity forever.
        store.applyRealtimeEvent(
            eventServerId = "srv-1",
            event =
                PerReceiverReadStateChanged(
                    serverId = ServerId("srv-1"),
                    scopes = listOf(PerReceiverReadStateScope(ChannelId("task-conv-x"), maxReadSeq = 110L, readStateVersion = 2L, unreadCount = 0, markedUnread = false)),
                ),
            currentUserId = "user-me",
        )
        assertFalse(store.state.value.hasUnreadFor("srv-1"))
        currentEntries =
            setOf(
                FollowedTaskUnreadEntry(
                    conversationId = "task-conv-x",
                    taskId = "task-x",
                    latestActivitySeq = null,
                    latestActivityAt = "2026-12-13T19:00:00Z",
                )
            )
        store.refresh("srv-1", InboxFetchReason.Visibility)
        advanceUntilIdle()
        assertEquals(setOf("task-conv-x"), store.state.value.unreadConversationIdsFor("srv-1"))
    }

    @Test
    fun interleavedRefreshReadReceiptAndLateResponseNeverRegressesReadWatermark() = runTest {
        val initialEntries =
            setOf(
                FollowedTaskUnreadEntry(
                    conversationId = "task-conv-1",
                    taskId = "task-1",
                    latestActivitySeq = "105",
                    latestActivityMessageId = "msg-105",
                    latestActivityAt = "2026-12-30T08:00:00Z",
                    replyCount = 5,
                )
            )
        val lateRefreshA = CompletableDeferred<Set<FollowedTaskUnreadEntry>>()
        val followUpRefreshB = CompletableDeferred<Set<FollowedTaskUnreadEntry>>()
        val finalRefreshC = CompletableDeferred<Set<FollowedTaskUnreadEntry>>()
        var callCount = 0
        val store =
            SharedFollowedTaskUnreadStore(
                dataSource =
                    object : FollowedTaskUnreadDataSource {
                        override suspend fun readUnreadTaskConversationIds(
                            serverId: ServerId,
                            fetchReason: InboxFetchReason,
                        ): Set<String> = readUnreadTaskEntries(serverId, fetchReason).mapTo(linkedSetOf()) { it.conversationId }

                        override suspend fun readUnreadTaskEntries(
                            serverId: ServerId,
                            fetchReason: InboxFetchReason,
                        ): Set<FollowedTaskUnreadEntry> =
                            when (++callCount) {
                                1 -> initialEntries
                                2 -> lateRefreshA.await()
                                3 -> followUpRefreshB.await()
                                else -> finalRefreshC.await()
                            }
                    },
                scope = this,
                appForeground = MutableStateFlow(true),
                realtimeThrottleMillis = 0L,
            )

        store.load("srv-1")
        advanceUntilIdle()
        assertEquals(setOf("task-conv-1"), store.state.value.unreadConversationIdsFor("srv-1"))

        // Start refresh A and advance so it is genuinely suspended in flight on lateRefreshA.
        store.refresh("srv-1", InboxFetchReason.Visibility)
        runCurrent()
        assertEquals(2, callCount, "refresh A should be suspended in flight")

        // While refresh A is in flight: read receipt advances watermark to seq 108,
        // then an out-of-order older read-state push arrives with maxReadSeq = 104,
        // and another refresh (B) is queued behind in-flight refresh A.
        store.markConversationRead("srv-1", ChannelId("task-conv-1"), TaskId("task-1"), maxReadSeq = "108")
        assertFalse(store.state.value.hasUnreadFor("srv-1"))
        store.applyRealtimeEvent(
            eventServerId = "srv-1",
            event =
                PerReceiverReadStateChanged(
                    serverId = ServerId("srv-1"),
                    scopes =
                        listOf(
                            PerReceiverReadStateScope(
                                scopeId = ChannelId("task-conv-1"),
                                maxReadSeq = 104L,
                                readStateVersion = 1L,
                                unreadCount = 0,
                                markedUnread = false,
                            )
                        ),
                ),
            currentUserId = "user-me",
        )
        store.refresh("srv-1", InboxFetchReason.Manual)

        // Refresh A returns late with stale seq 105 (plus another unread task):
        // task-conv-1 stays suppressed and queued refresh B immediately starts.
        lateRefreshA.complete(
            setOf(
                FollowedTaskUnreadEntry(
                    conversationId = "task-conv-1",
                    taskId = "task-1",
                    latestActivitySeq = "105",
                    latestActivityMessageId = "msg-105",
                    latestActivityAt = "2026-12-30T08:00:00Z",
                    replyCount = 5,
                ),
                FollowedTaskUnreadEntry(
                    conversationId = "task-conv-2",
                    taskId = "task-2",
                    latestActivitySeq = "200",
                    latestActivityMessageId = "msg-200",
                ),
            )
        )
        advanceUntilIdle()
        assertEquals(setOf("task-conv-2"), store.state.value.unreadConversationIdsFor("srv-1"))
        assertEquals(3, callCount, "queued follow-up refresh B should start once refresh A finishes")

        // Refresh B returns seq 107 (> older push 104, <= confirmed watermark 108):
        // proves the read watermark stayed at 108 and did not regress to 104 or 105.
        followUpRefreshB.complete(
            setOf(
                FollowedTaskUnreadEntry(
                    conversationId = "task-conv-1",
                    taskId = "task-1",
                    latestActivitySeq = "107",
                    latestActivityMessageId = "msg-107",
                    latestActivityAt = "2026-12-30T08:01:00Z",
                    replyCount = 6,
                ),
                FollowedTaskUnreadEntry(
                    conversationId = "task-conv-2",
                    taskId = "task-2",
                    latestActivitySeq = "200",
                    latestActivityMessageId = "msg-200",
                ),
            )
        )
        advanceUntilIdle()
        assertEquals(setOf("task-conv-2"), store.state.value.unreadConversationIdsFor("srv-1"))
        assertFalse("task-1" in store.state.value.unreadTaskIdsFor("srv-1"))

        // A genuinely newer reply (seq 109 > 108) advances past the watermark and lights up.
        store.refresh("srv-1", InboxFetchReason.RealtimeFallback)
        runCurrent()
        assertEquals(4, callCount, "refresh C should be suspended in flight")
        finalRefreshC.complete(
            setOf(
                FollowedTaskUnreadEntry(
                    conversationId = "task-conv-1",
                    taskId = "task-1",
                    latestActivitySeq = "109",
                    latestActivityMessageId = "msg-109",
                    latestActivityAt = "2026-12-30T08:02:00Z",
                    replyCount = 7,
                ),
            )
        )
        advanceUntilIdle()
        assertEquals(setOf("task-conv-1"), store.state.value.unreadConversationIdsFor("srv-1"))
        assertEquals(setOf("task-1"), store.state.value.unreadTaskIdsFor("srv-1"))
    }

    @Test
    fun concurrentRefreshReadReceiptsAndLateResponsesStayCrashFreeAndMonotonic() = runBlocking {
        val storeScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val fakeLock = SynchronizedObject()
        var fetchSeq = 0
        var srv1PostStressStaleArmed = false
        var srv1PostStressStaleStarted = 0
        var srv1PostStressStaleReturned = 0
        var serveNewerMonotonicSeq = false
        val resurrectedMonotonic = atomic(false)
        val staleSeqChoices = listOf("50", "80", "100")

        val dataSource =
            object : FollowedTaskUnreadDataSource {
                override suspend fun readUnreadTaskConversationIds(
                    serverId: ServerId,
                    fetchReason: InboxFetchReason,
                ): Set<String> = readUnreadTaskEntries(serverId, fetchReason).mapTo(linkedSetOf()) { it.conversationId }

                override suspend fun readUnreadTaskEntries(
                    serverId: ServerId,
                    fetchReason: InboxFetchReason,
                ): Set<FollowedTaskUnreadEntry> {
                    val (callIndex, serveNewer, countedPostStressStale) =
                        synchronized(fakeLock) {
                            fetchSeq += 1
                            val postStressStale = serverId.value == "srv-1" && srv1PostStressStaleArmed && !serveNewerMonotonicSeq
                            if (postStressStale) {
                                srv1PostStressStaleStarted += 1
                            }
                            Triple(fetchSeq, serveNewerMonotonicSeq, postStressStale)
                        }
                    if (callIndex % 4 == 0) {
                        delay(1L)
                    } else {
                        yield()
                    }
                    val entries = linkedSetOf<FollowedTaskUnreadEntry>()
                    if (serverId.value == "srv-1") {
                        val seq = if (serveNewer) "1000" else staleSeqChoices[callIndex % staleSeqChoices.size]
                        entries +=
                            FollowedTaskUnreadEntry(
                                conversationId = "task-conv-monotonic",
                                taskId = "task-monotonic",
                                latestActivitySeq = seq,
                                latestActivityMessageId = "msg-mono-$seq",
                                latestActivityAt = if (serveNewer) "2026-12-30T09:00:00Z" else "2026-12-30T08:00:00Z",
                                replyCount = if (serveNewer) 50 else 10,
                            )
                    }
                    val startIndex = (callIndex * 3) % 36
                    for (offset in 0 until 24) {
                        val idx = (startIndex + offset) % 36
                        val prefix = if (serverId.value == "srv-1") "s1" else "s2"
                        entries +=
                            FollowedTaskUnreadEntry(
                                conversationId = "$prefix-task-conv-$idx",
                                taskId = "$prefix-task-$idx",
                                latestActivitySeq = "${10 + (callIndex + idx) % 40}",
                                latestActivityMessageId = "msg-$prefix-$idx-$callIndex",
                                latestActivityAt = "2026-12-30T08:00:00Z",
                                replyCount = 2 + (idx % 5),
                            )
                    }
                    if (countedPostStressStale) {
                        synchronized(fakeLock) {
                            srv1PostStressStaleReturned += 1
                        }
                    }
                    return entries
                }
            }

        val store =
            SharedFollowedTaskUnreadStore(
                dataSource = dataSource,
                scope = storeScope,
                appForeground = MutableStateFlow(true),
                realtimeThrottleMillis = 1L,
            )

        try {
            store.load("srv-1")
            store.load("srv-2")
            var waitedMs = 0
            while ((!store.state.value.isLoadedFor("srv-1") || !store.state.value.isLoadedFor("srv-2")) && waitedMs < 5_000) {
                delay(5L)
                waitedMs += 5
            }
            assertTrue(store.state.value.isLoadedFor("srv-1"))
            assertTrue(store.state.value.isLoadedFor("srv-2"))

            // Establish read watermark at seq 100 before hammering with concurrent refreshes,
            // out-of-order older read receipts, and late stale responses (<= 100).
            store.markConversationRead(
                serverId = "srv-1",
                conversationId = ChannelId("task-conv-monotonic"),
                taskId = TaskId("task-monotonic"),
                maxReadSeq = "100",
            )
            assertFalse("task-conv-monotonic" in store.state.value.unreadConversationIdsFor("srv-1"))

            val workers =
                listOf(
                    launch(Dispatchers.Default) {
                        repeat(120) { step ->
                            when (step % 4) {
                                0 -> store.refresh("srv-1", InboxFetchReason.Visibility)
                                1 -> store.refresh("srv-2", InboxFetchReason.Manual)
                                2 -> store.load("srv-1")
                                else -> store.requestRealtimeRefresh("srv-1")
                            }
                            if (step % 6 == 0) yield()
                        }
                    },
                    launch(Dispatchers.Default) {
                        repeat(120) { step ->
                            store.markConversationRead(
                                serverId = "srv-1",
                                conversationId = ChannelId("task-conv-monotonic"),
                                taskId = TaskId("task-monotonic"),
                                maxReadSeq = (100 + step).toString(),
                            )
                            store.applyRealtimeEvent(
                                eventServerId = "srv-1",
                                event =
                                    PerReceiverReadStateChanged(
                                        serverId = ServerId("srv-1"),
                                        scopes =
                                            listOf(
                                                PerReceiverReadStateScope(
                                                    scopeId = ChannelId("task-conv-monotonic"),
                                                    maxReadSeq = 60L,
                                                    readStateVersion = 1L,
                                                    unreadCount = 0,
                                                    markedUnread = false,
                                                )
                                            ),
                                    ),
                                currentUserId = "user-me",
                            )
                            if (
                                "task-conv-monotonic" in store.state.value.unreadConversationIdsFor("srv-1") ||
                                    "task-monotonic" in store.state.value.unreadTaskIdsFor("srv-1")
                            ) {
                                resurrectedMonotonic.value = true
                            }
                            if (step % 5 == 0) yield()
                        }
                    },
                    launch(Dispatchers.Default) {
                        repeat(120) { step ->
                            val idx = step % 36
                            val convId = ChannelId("s1-task-conv-$idx")
                            val taskId = TaskId("s1-task-$idx")
                            when (step % 6) {
                                0 -> store.markConversationRead("srv-1", convId, taskId, maxReadSeq = "${20 + (step % 30)}")
                                1 -> store.markConversationUnfollowed("srv-1", convId, taskId)
                                2 -> store.rememberTaskConversationMapping("srv-1", convId, taskId)
                                3 -> store.applyRealtimeEvent("srv-1", sampleMessageNew(ConversationKind.Task, MessageType.Chat, "user-other", conversationId = convId.value), "user-me")
                                4 ->
                                    store.applyRealtimeEvent(
                                        eventServerId = "srv-1",
                                        event = TaskDeleted(taskId = taskId, conversationChannelId = if (step % 2 == 0) convId else null),
                                        currentUserId = "user-me",
                                    )
                                else ->
                                    store.applyRealtimeEvent(
                                        eventServerId = "srv-1",
                                        event =
                                            PerReceiverReadStateChanged(
                                                serverId = ServerId("srv-1"),
                                                scopes =
                                                    listOf(
                                                        PerReceiverReadStateScope(
                                                            scopeId = convId,
                                                            maxReadSeq = 25L,
                                                            readStateVersion = step.toLong(),
                                                            unreadCount = if (step % 2 == 0) 0 else 2,
                                                            markedUnread = false,
                                                        )
                                                    ),
                                            ),
                                        currentUserId = "user-me",
                                    )
                            }
                            store.taskIdForConversation("srv-1", convId)
                            if (step % 4 == 0) yield()
                        }
                    },
                    launch(Dispatchers.Default) {
                        repeat(240) { step ->
                            val snapshot = store.state.value
                            if (
                                "task-conv-monotonic" in snapshot.unreadConversationIdsFor("srv-1") ||
                                    "task-monotonic" in snapshot.unreadTaskIdsFor("srv-1")
                            ) {
                                resurrectedMonotonic.value = true
                            }
                            snapshot.unreadConversationIdsFor("srv-2")
                            snapshot.taskIdForConversation("srv-1", ChannelId("s1-task-conv-${step % 36}"))
                            if (step % 8 == 0) yield()
                        }
                    },
                    launch(Dispatchers.Default) {
                        repeat(120) { step ->
                            val convId = ChannelId("s2-task-conv-${step % 36}")
                            val taskId = TaskId("s2-task-${step % 36}")
                            store.rememberTaskConversationMapping("srv-2", convId, taskId)
                            store.markConversationRead("srv-2", convId, taskId, maxReadSeq = "${15 + (step % 20)}")
                            store.refresh("srv-2", InboxFetchReason.Visibility)
                            if (step % 5 == 0) yield()
                        }
                    },
                )
            workers.joinAll()

            // Deterministically verify a post-stress stale srv-1 fetch completes and applies:
            // trigger one stale srv-1 refresh, wait for it to return, then trigger a second srv-1
            // refresh and wait for it to enter readUnreadTaskEntries (which only starts after the
            // prior srv-1 fetch finished applyFetchedResultLocked under lock).
            synchronized(fakeLock) { srv1PostStressStaleArmed = true }
            store.refresh("srv-1", InboxFetchReason.Manual)
            waitedMs = 0
            while (synchronized(fakeLock) { srv1PostStressStaleReturned } < 1 && waitedMs < 5_000) {
                delay(5L)
                waitedMs += 5
            }
            assertTrue(
                synchronized(fakeLock) { srv1PostStressStaleReturned } >= 1,
                "post-stress stale srv-1 fetch did not complete",
            )
            val startedBeforeBarrier = synchronized(fakeLock) { srv1PostStressStaleStarted }
            store.refresh("srv-1", InboxFetchReason.Manual)
            waitedMs = 0
            while (synchronized(fakeLock) { srv1PostStressStaleStarted } <= startedBeforeBarrier && waitedMs < 5_000) {
                delay(5L)
                waitedMs += 5
            }
            assertTrue(
                synchronized(fakeLock) { srv1PostStressStaleStarted } > startedBeforeBarrier,
                "barrier srv-1 fetch did not start after post-stress stale apply",
            )
            assertFalse(
                resurrectedMonotonic.value,
                "read watermark regressed or stale late response resurrected task-conv-monotonic during concurrent stress",
            )
            assertFalse("task-conv-monotonic" in store.state.value.unreadConversationIdsFor("srv-1"))
            assertFalse("task-monotonic" in store.state.value.unreadTaskIdsFor("srv-1"))

            // Genuine newer activity (seq 1000 > max read watermark) must still light up cleanly.
            synchronized(fakeLock) { serveNewerMonotonicSeq = true }
            store.refresh("srv-1", InboxFetchReason.Manual)
            waitedMs = 0
            while ("task-conv-monotonic" !in store.state.value.unreadConversationIdsFor("srv-1") && waitedMs < 5_000) {
                delay(5L)
                waitedMs += 5
            }
            assertTrue("task-conv-monotonic" in store.state.value.unreadConversationIdsFor("srv-1"))
            assertTrue("task-monotonic" in store.state.value.unreadTaskIdsFor("srv-1"))

            store.clear()
            assertFalse(store.state.value.hasUnreadFor("srv-1"))
            assertFalse(store.state.value.hasUnreadFor("srv-2"))
        } finally {
            storeScope.cancel()
        }
    }

    private fun sampleMessageNew(
        channelKind: ConversationKind,
        messageType: MessageType,
        authorId: String,
        authorKind: MemberKind = MemberKind.Human,
        conversationId: String = "conv-1",
    ): MessageNew =
        MessageNew(
            message =
                Message(
                    id = MessageId("msg-$authorId"),
                    threadId = ThreadId(conversationId),
                    channelId = ChannelId(conversationId),
                    author =
                        MemberProfile(
                            id = MemberId(authorId),
                            displayName = authorId,
                            handle = authorId,
                            kind = authorKind,
                        ),
                    timestampLabel = "now",
                    body = "hello",
                    messageType = messageType,
                    conversationContext = MessageConversationContext(channelKind = channelKind),
                )
        )
}
