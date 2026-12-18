package build.raft.app.data

import build.raft.app.model.ChannelId
import build.raft.app.model.ServerId
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit tests for lazy channel task reply-count loading (`GET /api/tasks/channel/:channelId/reply-counts`,
 * slock#19439): payload parsing, 100-ID batching and cross-server forwarding, old-server `404`/`405`/`501`
 * silent per-channel degradation, store backfill & preservation, owner/server fencing, and header preservation.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedTaskReplyCountLoaderTest {
    @Test
    fun parseSharedChannelTaskReplyCountsPayloadHandlesValidEmptyAndMalformedPayloads() {
        assertEquals(
            mapOf(TaskId("task-1") to 0, TaskId("task-2") to 12),
            parseSharedChannelTaskReplyCountsPayload("""{"counts":{"task-1":0,"task-2":12}}"""),
        )
        assertEquals(
            emptyMap(),
            parseSharedChannelTaskReplyCountsPayload("""{"counts":{}}"""),
        )
        assertEquals(
            mapOf(TaskId("task-ok") to 2),
            parseSharedChannelTaskReplyCountsPayload("""{"counts":{"":3,"   ":1,"task-neg":-1," task-ok ":2}}"""),
        )
        assertNull(parseSharedChannelTaskReplyCountsPayload("{}"))
        assertNull(parseSharedChannelTaskReplyCountsPayload("not json"))
    }

    @Test
    fun networkApiAndDataSourceChunkAt100DeduplicateAndForwardCrossServerOverride() = runTest {
        val requests = mutableListOf<RecordedReplyCountsRequest>()
        val networkClient =
            object : RaftNetworkClient {
                override suspend fun request(
                    priority: DataRequestPriority,
                    path: String,
                    method: String,
                    query: List<Pair<String, String>>,
                    serverIdOverride: ServerId?,
                    bodyText: String?,
                ): HomeNetworkResponse {
                    val ids = query.firstOrNull { it.first == "taskIds" }?.second?.split(",")?.filter(String::isNotBlank).orEmpty()
                    requests += RecordedReplyCountsRequest(method, path, priority, serverIdOverride, ids)
                    val entries = ids.mapIndexed { idx, id -> "\"$id\":${idx % 5}" }.joinToString(",")
                    return HomeNetworkResponse(code = 200, bodyText = """{"counts":{$entries}}""")
                }
            }
        val dataSource = SharedTasksDataSource(api = NetworkRaftTasksApi(networkClient))

        // Empty / blank-only ids make zero network calls.
        assertEquals(
            ChannelTaskReplyCountsResult.Counts(emptyMap()),
            dataSource.loadChannelTaskReplyCounts(
                serverId = ServerId("server-peer"),
                channelId = ChannelId("ch-42"),
                taskIds = listOf(TaskId(""), TaskId("   ")),
            ),
        )
        assertTrue(requests.isEmpty())

        // 250 unique ids (plus duplicates and blanks) split into 100 + 100 + 50 with cross-server override.
        val rawIds =
            buildList {
                repeat(250) { index -> add(TaskId("task-${index + 1}")) }
                add(TaskId("task-1"))
                add(TaskId(" task-250 "))
                add(TaskId("   "))
            }
        val result =
            assertIs<ChannelTaskReplyCountsResult.Counts>(
                dataSource.loadChannelTaskReplyCounts(
                    serverId = ServerId("server-peer"),
                    channelId = ChannelId("ch-42"),
                    taskIds = rawIds,
                    priority = DataRequestPriority.Background,
                ),
            )
        assertEquals(250, result.counts.size)
        assertEquals(3, requests.size)
        assertEquals(listOf(100, 100, 50), requests.map { it.taskIds.size })
        requests.forEach { req ->
            assertEquals("GET", req.method)
            assertEquals("tasks/channel/ch-42/reply-counts", req.path)
            assertEquals(DataRequestPriority.Background, req.priority)
            assertEquals(ServerId("server-peer"), req.serverIdOverride)
        }
    }

    @Test
    fun dataSourceStopsEarlyOn404AndMapsStatusCodesAccurately() = runTest {
        var calls = 0
        val api =
            object : RaftTasksApi {
                override suspend fun serverTasks(serverId: ServerId, priority: DataRequestPriority) =
                    HomeNetworkResponse(code = 501, bodyText = null)

                override suspend fun updateTaskStatus(taskId: TaskId, status: TaskStatus) =
                    HomeNetworkResponse(code = 501, bodyText = null)

                override suspend fun channelTaskReplyCounts(
                    serverId: ServerId,
                    channelId: ChannelId,
                    taskIds: List<TaskId>,
                    priority: DataRequestPriority,
                ): HomeNetworkResponse {
                    calls += 1
                    return HomeNetworkResponse(code = 404, bodyText = null, errorBodyText = """{"error":"Not found"}""")
                }
            }
        val dataSource = SharedTasksDataSource(api = api)
        val ids = (1..150).map { TaskId("task-$it") }
        assertEquals(
            ChannelTaskReplyCountsResult.Unsupported,
            dataSource.loadChannelTaskReplyCounts(ServerId("server-1"), ChannelId("ch-1"), ids),
        )
        assertEquals(1, calls, "404 on first batch must stop without sending second batch")

        assertEquals(ChannelTaskReplyCountsResult.Unsupported, HomeNetworkResponse(405, null).toChannelTaskReplyCountsResult())
        assertEquals(ChannelTaskReplyCountsResult.Unsupported, HomeNetworkResponse(501, null).toChannelTaskReplyCountsResult())
        val badRequest = assertIs<ChannelTaskReplyCountsResult.Error>(HomeNetworkResponse(400, null).toChannelTaskReplyCountsResult())
        assertFalse(badRequest.retryable)
        val serverErr = assertIs<ChannelTaskReplyCountsResult.Error>(HomeNetworkResponse(500, null).toChannelTaskReplyCountsResult())
        assertTrue(serverErr.retryable)
        assertEquals(
            ChannelTaskReplyCountsResult.ChannelNotFound,
            HomeNetworkResponse(
                code = 404,
                bodyText = null,
                errorBodyText = """{"code":"task_channel_not_found","error":"Channel not found"}""",
            ).toChannelTaskReplyCountsResult(),
        )
        assertEquals(
            ChannelTaskReplyCountsResult.Unsupported,
            HomeNetworkResponse(
                code = 404,
                bodyText = null,
                errorBodyText = "Cannot GET /api/tasks/channel/ch-1/reply-counts",
            ).toChannelTaskReplyCountsResult(),
        )
    }

    @Test
    fun structuredChannelNotFound404RecoversOnNextLiveRefreshEpochWhileRoute404StaysSilenced() = runTest {
        val store = SharedTasksDataStore()
        val chPrivate = ChannelId("ch-private")
        val chOld = ChannelId("ch-old")
        store.loadSnapshot("server-1", SharedTasksScope.Channel(chPrivate), forceRefresh = true) {
            DataResult.Content(TaskSnapshot(tasks = listOf(sampleTask("t-priv", "ch-private", replyCount = null)), summaryCounts = emptyMap()))
        }
        store.loadSnapshot("server-1", SharedTasksScope.Channel(chOld), forceRefresh = true) {
            DataResult.Content(TaskSnapshot(tasks = listOf(sampleTask("t-old", "ch-old", replyCount = null)), summaryCounts = emptyMap()))
        }

        var joinedPrivate = false
        val calls = mutableListOf<String>()
        val loader =
            SharedTaskReplyCountLoader(
                scope = this,
                fetchCounts = { _, channelId, _ ->
                    calls += channelId.value
                    when (channelId) {
                        chPrivate ->
                            if (joinedPrivate) {
                                ChannelTaskReplyCountsResult.Counts(mapOf(TaskId("t-priv") to 3))
                            } else {
                                ChannelTaskReplyCountsResult.ChannelNotFound
                            }
                        else -> ChannelTaskReplyCountsResult.Unsupported
                    }
                },
                applyCounts = { serverId, counts, expectedOwner ->
                    store.applyTaskConversationReplyCounts(serverId, counts, expectedOwner)
                },
                batchDelayMillis = 0L,
            )

        // Epoch 2: pre-join structured 404 silences repeated requests at epoch 2.
        loader.request("server-1", chPrivate, TaskId("t-priv"), channelLiveEpoch = 2L)
        loader.flushAndJoin()
        loader.request("server-1", chPrivate, TaskId("t-priv"), channelLiveEpoch = 2L)
        loader.flushAndJoin()
        assertEquals(listOf("ch-private"), calls)

        // After joining & reloading live (epoch 3), private channel recovers and populates count.
        joinedPrivate = true
        loader.request("server-1", chPrivate, TaskId("t-priv"), channelLiveEpoch = 3L)
        loader.flushAndJoin()
        assertEquals(listOf("ch-private", "ch-private"), calls)
        assertEquals(3, store.projection("server-1", SharedTasksScope.Channel(chPrivate)).tasks.single().conversationReplyCount)

        // Route-level 404 (Unsupported) stays silenced even across live epoch bumps.
        loader.request("server-1", chOld, TaskId("t-old"), channelLiveEpoch = 2L)
        loader.flushAndJoin()
        loader.request("server-1", chOld, TaskId("t-old"), channelLiveEpoch = 3L)
        loader.flushAndJoin()
        assertEquals(listOf("ch-private", "ch-private", "ch-old"), calls)
    }

    @Test
    fun ownerIdentityFailureDoesNotBrickFlushSchedulerAndLiveEpochTracksChannelCommits() = runTest {
        val store = SharedTasksDataStore()
        val ch1 = ChannelId("ch-1")
        val scope = SharedTasksScope.Channel(ch1)
        // Before any live commit, epoch is 0L (protects cold-open offline stand-ins).
        assertEquals(0L, store.currentLiveChannelReplyCountEpoch("server-1", ch1))
        store.loadSnapshot("server-1", scope, forceRefresh = true) {
            DataResult.Content(TaskSnapshot(tasks = listOf(sampleTask("task-1", "ch-1", replyCount = null)), summaryCounts = emptyMap()))
        }
        val firstLiveEpoch = store.currentLiveChannelReplyCountEpoch("server-1", ch1)
        assertEquals(2L, firstLiveEpoch)

        var failOwnerRead = true
        val loader =
            SharedTaskReplyCountLoader(
                scope = this,
                fetchCounts = { _, _, _ -> ChannelTaskReplyCountsResult.Counts(mapOf(TaskId("task-1") to 5)) },
                applyCounts = { serverId, counts, expectedOwner ->
                    store.applyTaskConversationReplyCounts(serverId, counts, expectedOwner)
                },
                ownerIdentityProvider = {
                    if (failOwnerRead) error("transient session store failure")
                    null
                },
                batchDelayMillis = 16L,
            )

        loader.request("server-1", ch1, TaskId("task-1"), channelLiveEpoch = firstLiveEpoch)
        advanceUntilIdle()
        assertNull(store.projection("server-1", scope).tasks.single().conversationReplyCount)

        // Once ownerIdentityProvider recovers, the loader is not bricked and flushAndJoin drains queued work.
        failOwnerRead = false
        loader.flushAndJoin()
        assertEquals(5, store.projection("server-1", scope).tasks.single().conversationReplyCount)
        // Applying reply counts does not bump liveEpoch (deleted/omitted rows do not loop).
        assertEquals(firstLiveEpoch, store.currentLiveChannelReplyCountEpoch("server-1", ch1))

        // Pull-to-refresh bumps liveEpoch strictly (2L -> 3L) so transient errors can recover.
        store.loadSnapshot("server-1", scope, forceRefresh = true) {
            DataResult.Content(TaskSnapshot(tasks = listOf(sampleTask("task-1", "ch-1", replyCount = null)), summaryCounts = emptyMap()))
        }
        assertEquals(3L, store.currentLiveChannelReplyCountEpoch("server-1", ch1))
        assertEquals(5, store.projection("server-1", scope).tasks.single().conversationReplyCount)
    }

    @Test
    fun queryStoreSkipsLaneRereadAndCountRefreshOnReplyCountOnlyHydration() = runTest {
        val repository = FakeTasksQueryRepository()
        val queryStore =
            SharedTasksQueryStore(
                scope = backgroundScope,
                repository = repository,
                serverId = { ServerId(TasksQueryTestFixtures.ServerUuid) },
                viewerId = { TasksQueryTestFixtures.ViewerId },
                nowEpochMillis = { 1_794_000_000_000L },
            )
        queryStore.start()
        advanceUntilIdle()
        val initialPages = repository.pageCalls.size
        val initialCounts = repository.countCalls.size

        val channelRowOmitted =
            sampleTask("task-channel-1", "ch-1", replyCount = null, revision = 1).copy(
                sourceMessageReported = true,
                sourceSenderReported = false,
            )
        queryStore.onProjection(listOf(channelRowOmitted), bulk = true)
        advanceUntilIdle()
        assertEquals(initialPages, repository.pageCalls.size)
        assertEquals(initialCounts, repository.countCalls.size)

        // Hydrating conversationReplyCount (null -> 4) must NOT reread Mine/from_my_message lanes or refresh server counts.
        val channelRowHydrated = channelRowOmitted.copy(conversationReplyCount = 4)
        queryStore.onProjection(listOf(channelRowHydrated), bulk = false)
        advanceUntilIdle()
        assertEquals(initialPages, repository.pageCalls.size, "reply-count hydration must not trigger GET /tasks/server lane rereads")
        assertEquals(initialCounts, repository.countCalls.size, "reply-count hydration must not trigger /tasks/server/counts refresh")
    }

    @Test
    fun loaderCoalescesDedupesChunksAndBackfillsChannelAndServerProjections() = runTest {
        val store = SharedTasksDataStore()
        val channelId = ChannelId("ch-1")
        val channelScope = SharedTasksScope.Channel(channelId)
        val unknownTasks =
            (1..120).map { index ->
                sampleTask(id = "task-$index", channelId = channelId.value, replyCount = null, revision = 1)
            }
        val alreadyKnown = sampleTask(id = "task-known", channelId = channelId.value, replyCount = 9, revision = 1)
        val allTasks = unknownTasks + alreadyKnown
        store.loadSnapshot("server-1", channelScope, forceRefresh = true) {
            DataResult.Content(TaskSnapshot(tasks = allTasks, summaryCounts = emptyMap()))
        }
        store.loadSnapshot("server-1", SharedTasksScope.Server, forceRefresh = true) {
            DataResult.Content(TaskSnapshot(tasks = allTasks, summaryCounts = emptyMap()))
        }

        val batches = mutableListOf<List<TaskId>>()
        val loader =
            SharedTaskReplyCountLoader(
                scope = this,
                fetchCounts = { _, _, taskIds ->
                    batches += taskIds
                    ChannelTaskReplyCountsResult.Counts(
                        taskIds.associateWith { id ->
                            // Include explicit 0s and non-zero counts; also inject task-known to verify !overwriteKnown.
                            id.value.removePrefix("task-").toIntOrNull()?.rem(4) ?: 0
                        } + (TaskId("task-known") to 99),
                    )
                },
                applyCounts = { serverId, counts, expectedOwner ->
                    store.applyTaskConversationReplyCounts(serverId, counts, expectedOwner)
                },
                batchDelayMillis = 16L,
            )

        // Duplicate requests + requestForTasks skip alreadyKnown and coalesce into one channel flush.
        loader.request("server-1", channelId, TaskId("task-1"))
        loader.request("server-1", channelId, listOf(TaskId("task-1"), TaskId("task-2")))
        loader.requestForTasks("server-1", channelId, allTasks)
        advanceTimeBy(15L)
        assertTrue(batches.isEmpty(), "requests must coalesce until batch delay elapses")
        advanceUntilIdle()

        assertEquals(listOf(100, 20), batches.map { it.size })
        assertFalse(batches.flatten().contains(TaskId("task-known")), "already-known task must not be requested")

        val channelProjected = store.projection("server-1", channelScope).tasks.associateBy { it.id }
        val serverProjected = store.projection("server-1", SharedTasksScope.Server).tasks.associateBy { it.id }
        assertEquals(1, channelProjected[TaskId("task-1")]?.conversationReplyCount)
        assertEquals(0, channelProjected[TaskId("task-4")]?.conversationReplyCount, "explicit 0 backfilled")
        assertEquals(0, serverProjected[TaskId("task-4")]?.conversationReplyCount, "server projection updated too")
        assertEquals(9, channelProjected[TaskId("task-known")]?.conversationReplyCount, "existing known count preserved")
    }

    @Test
    fun loaderDegradesSilentlyPerChannelOn404WithoutPoisoningOtherChannels() = runTest {
        val store = SharedTasksDataStore()
        val oldCh = ChannelId("ch-old")
        val okCh = ChannelId("ch-ok")
        store.loadSnapshot("server-1", SharedTasksScope.Channel(oldCh), forceRefresh = true) {
            DataResult.Content(TaskSnapshot(tasks = listOf(sampleTask("t-old", "ch-old", replyCount = null)), summaryCounts = emptyMap()))
        }
        store.loadSnapshot("server-1", SharedTasksScope.Channel(okCh), forceRefresh = true) {
            DataResult.Content(TaskSnapshot(tasks = listOf(sampleTask("t-ok", "ch-ok", replyCount = null)), summaryCounts = emptyMap()))
        }

        val calls = mutableListOf<String>()
        val loader =
            SharedTaskReplyCountLoader(
                scope = this,
                fetchCounts = { serverId, channelId, _ ->
                    calls += "${serverId.value}:${channelId.value}"
                    if (channelId == oldCh) {
                        ChannelTaskReplyCountsResult.Unsupported
                    } else {
                        ChannelTaskReplyCountsResult.Counts(mapOf(TaskId("t-ok") to 6))
                    }
                },
                applyCounts = { serverId, counts, expectedOwner ->
                    store.applyTaskConversationReplyCounts(serverId, counts, expectedOwner)
                },
                batchDelayMillis = 0L,
            )

        loader.request("server-1", oldCh, TaskId("t-old"))
        loader.flushAndJoin()
        assertEquals(listOf("server-1:ch-old"), calls)
        assertNull(store.projection("server-1", SharedTasksScope.Channel(oldCh)).tasks.single().conversationReplyCount)

        // Second request on the 404 channel degrades silently with zero network traffic.
        loader.request("server-1", oldCh, TaskId("t-old"))
        loader.flushAndJoin()
        assertEquals(listOf("server-1:ch-old"), calls)

        // Another channel on the same server still loads normally.
        loader.request("server-1", okCh, TaskId("t-ok"))
        loader.flushAndJoin()
        assertEquals(listOf("server-1:ch-old", "server-1:ch-ok"), calls)
        assertEquals(6, store.projection("server-1", SharedTasksScope.Channel(okCh)).tasks.single().conversationReplyCount)

        // Clearing the server forgets the cached 404 so a later probe can succeed.
        loader.clearServer("server-1")
        loader.request("server-1", oldCh, TaskId("t-old"))
        loader.flushAndJoin()
        assertEquals(listOf("server-1:ch-old", "server-1:ch-ok", "server-1:ch-old"), calls)
    }

    @Test
    fun loaderFencesStaleInFlightResultsAcrossClearServerAndOwnerSwitch() = runTest {
        var activeOwner = "https://api.raft.build|user-A"
        val store = SharedTasksDataStore(ownerIdentityProvider = { activeOwner })
        val ch1 = ChannelId("ch-1")
        val scope = SharedTasksScope.Channel(ch1)
        store.loadSnapshot("server-1", scope, forceRefresh = true) {
            DataResult.Content(TaskSnapshot(tasks = listOf(sampleTask("task-1", "ch-1", replyCount = null)), summaryCounts = emptyMap()))
        }

        // Case A: clearServer cancels and fences in-flight response for that server.
        val gateA = CompletableDeferred<ChannelTaskReplyCountsResult>()
        val loader =
            SharedTaskReplyCountLoader(
                scope = this,
                fetchCounts = { _, _, _ -> gateA.await() },
                applyCounts = { serverId, counts, expectedOwner ->
                    store.applyTaskConversationReplyCounts(serverId, counts, expectedOwner)
                },
                ownerIdentityProvider = { activeOwner },
                batchDelayMillis = 0L,
            )
        loader.request("server-1", ch1, TaskId("task-1"))
        advanceUntilIdle()
        loader.clearServer("server-1")
        gateA.complete(ChannelTaskReplyCountsResult.Counts(mapOf(TaskId("task-1") to 8)))
        advanceUntilIdle()
        assertNull(store.projection("server-1", scope).tasks.single().conversationReplyCount)

        // Case B: owner switches while in-flight -> stale owner's counts cannot apply to new owner's task.
        val gateB = CompletableDeferred<ChannelTaskReplyCountsResult>()
        val loaderB =
            SharedTaskReplyCountLoader(
                scope = this,
                fetchCounts = { _, _, _ -> gateB.await() },
                applyCounts = { serverId, counts, expectedOwner ->
                    store.applyTaskConversationReplyCounts(serverId, counts, expectedOwner)
                },
                ownerIdentityProvider = { activeOwner },
                batchDelayMillis = 0L,
            )
        loaderB.request("server-1", ch1, TaskId("task-1"))
        advanceUntilIdle()
        activeOwner = "https://api.raft.build|user-B"
        store.clearOwnerData()
        store.loadSnapshot("server-1", scope, forceRefresh = true) {
            DataResult.Content(TaskSnapshot(tasks = listOf(sampleTask("task-1", "ch-1", replyCount = null)), summaryCounts = emptyMap()))
        }
        gateB.complete(ChannelTaskReplyCountsResult.Counts(mapOf(TaskId("task-1") to 77)))
        advanceUntilIdle()
        assertNull(
            store.projection("server-1", scope).tasks.single().conversationReplyCount,
            "user-A's in-flight reply count must not pollute user-B",
        )

        // Case C: matching owner identity applies backfilled counts cleanly without deadlock.
        val loaderC =
            SharedTaskReplyCountLoader(
                scope = this,
                fetchCounts = { _, _, _ -> ChannelTaskReplyCountsResult.Counts(mapOf(TaskId("task-1") to 11)) },
                applyCounts = { serverId, counts, expectedOwner ->
                    store.applyTaskConversationReplyCounts(serverId, counts, expectedOwner)
                },
                ownerIdentityProvider = { activeOwner },
                batchDelayMillis = 0L,
            )
        loaderC.request("server-1", ch1, TaskId("task-1"))
        loaderC.flushAndJoin()
        assertEquals(11, store.projection("server-1", scope).tasks.single().conversationReplyCount)
    }

    @Test
    fun applyCountsRespectsServerIsolationAndOmittedDeletedTasksDoNotLoop() = runTest {
        val store = SharedTasksDataStore()
        val ch1 = ChannelId("ch-1")
        val ch2 = ChannelId("ch-2")
        store.loadSnapshot("server-1", SharedTasksScope.Channel(ch1), forceRefresh = true) {
            DataResult.Content(TaskSnapshot(tasks = listOf(sampleTask("task-s1", "ch-1", replyCount = null)), summaryCounts = emptyMap()))
        }
        store.loadSnapshot("server-2", SharedTasksScope.Channel(ch2), forceRefresh = true) {
            DataResult.Content(TaskSnapshot(tasks = listOf(sampleTask("task-s2", "ch-2", replyCount = null)), summaryCounts = emptyMap()))
        }

        // Counts tagged for server-1 must never mutate server-2's task.
        assertFalse(store.applyTaskConversationReplyCounts("server-1", mapOf(TaskId("task-s2") to 15)))
        assertNull(store.projection("server-2", SharedTasksScope.Channel(ch2)).tasks.single().conversationReplyCount)

        // Omitted task in server response (deleted/moved) leaves count null and completes cleanly.
        var fetches = 0
        val loader =
            SharedTaskReplyCountLoader(
                scope = this,
                fetchCounts = { _, _, _ ->
                    fetches += 1
                    ChannelTaskReplyCountsResult.Counts(emptyMap())
                },
                applyCounts = { serverId, counts, expectedOwner ->
                    store.applyTaskConversationReplyCounts(serverId, counts, expectedOwner)
                },
                batchDelayMillis = 0L,
            )
        loader.request("server-1", ch1, TaskId("task-s1"))
        loader.flushAndJoin()
        assertEquals(1, fetches)
        assertNull(store.projection("server-1", SharedTasksScope.Channel(ch1)).tasks.single().conversationReplyCount)
    }

    @Test
    fun headerStorePreservesKnownReplyCountWhenOmittedChannelRowArrives() {
        val initial = sampleTask("task-1", "ch-1", replyCount = 5, revision = 2)
        val omittedNewer = sampleTask("task-1", "ch-1", replyCount = null, revision = 3)
        val explicitZero = sampleTask("task-1", "ch-1", replyCount = 0, revision = 3)
        val ref =
            TaskConversationChannelRef(
                conversationChannelId = ChannelId("conv-task-1"),
                parentChannelId = ChannelId("ch-1"),
                taskId = TaskId("task-1"),
            )

        val s0 = TaskConversationHeaderState(conversationChannelId = ref.conversationChannelId, ref = ref)
        val s1 = s0.reduce(TaskConversationHeaderIntent.TaskSeen(initial))
        assertEquals(5, s1.lastSeenTask?.conversationReplyCount)
        val s2 = s1.reduce(TaskConversationHeaderIntent.TaskSeen(omittedNewer))
        assertEquals(5, s2.lastSeenTask?.conversationReplyCount, "omitted channel row must preserve known count")
        val s3 = s2.reduce(TaskConversationHeaderIntent.TaskSeen(explicitZero))
        assertEquals(0, s3.lastSeenTask?.conversationReplyCount, "explicit 0 must replace 5")
    }

    private data class RecordedReplyCountsRequest(
        val method: String,
        val path: String,
        val priority: DataRequestPriority,
        val serverIdOverride: ServerId?,
        val taskIds: List<String>,
    )

    private fun sampleTask(
        id: String,
        channelId: String,
        replyCount: Int?,
        revision: Long = 1L,
    ): TaskSummary =
        TaskSummary(
            id = TaskId(id),
            revision = revision,
            title = "Task $id",
            status = TaskStatus.Todo,
            taskNumber = 7,
            channelId = ChannelId(channelId),
            channelName = "general",
            channelType = "channel",
            updatedAtLabel = "2026-10-27T09:30:00.000Z",
            conversationChannelId = ChannelId("conv-$id"),
            conversationAnchored = true,
            conversationReplyCount = replyCount,
            conversationDetailsLoaded = true,
        )
}
