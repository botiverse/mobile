@file:OptIn(build.raft.app.RaftCoreInternalApi::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package build.raft.app.data

import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MessageId
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * End-to-end store convergence tests for `#proj-mobile:#778` Phase 3:
 * verifies that [SharedConversationIdentityHub], [SharedActivityStore], [SharedActivityPinsStore],
 * [SharedTasksDataStore], [SharedTasksQueryStore], [SharedHomeSearchSavedStore],
 * [SharedHomeSavedStateCache], [SharedArtifactsHomeStore], [ArtifactsHomeSnapshotCache], and
 * [SharedArtifactSummaryStore] react directly to [SharedChannelEntityStore] without legacy fan-out,
 * while strictly protecting DMs, DM threads, task titles, Agent Lounges, and cross-server/external
 * Artifact homes.
 */
class SharedChannelEntityStorePhase3Test {
    private val serverOne = ServerId("server-1")

    @Test
    fun conversationIdentityHubCanonicalOverlayOverridesStaleCanonicalAndSkipsDmAndThreads() = runTest {
        val entityStore = SharedChannelEntityStore()
        val hub = SharedConversationIdentityHub(channelEntityStore = entityStore)
        val authority =
            SharedConversationIdentityAuthority(
                environmentId = "https://api.raft.test",
                accountId = "user-1",
                serverId = "server-1",
                authGeneration = 1L,
                selectionGeneration = 1L,
            )
        val staleCanonicalChannel =
            SharedConversationDirectoryProjection(
                serverId = "server-1",
                canonicalChannelId = "ch-1",
                aliases = setOf("ch-1"),
                conversationKind = ConversationKind.Channel,
                surfaceKind = RaftThreadSurfaceKind.Channel,
                channelKind = "private",
                title = "secret-room",
                subtitle = "Old description",
                archived = false,
            )
        val canonicalDm =
            SharedConversationDirectoryProjection(
                serverId = "server-1",
                canonicalChannelId = "dm-1",
                aliases = setOf("dm-1"),
                conversationKind = ConversationKind.DirectMessage,
                surfaceKind = RaftThreadSurfaceKind.DirectMessage,
                channelKind = "dm",
                title = "Alice",
            )
        val canonicalReplyThread =
            SharedConversationDirectoryProjection(
                serverId = "server-1",
                canonicalChannelId = "th-1",
                aliases = setOf("th-1"),
                conversationKind = ConversationKind.Thread,
                surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                channelKind = "thread",
                title = "Original thread title",
                parentChannelId = "ch-1",
            )
        val canonicalTask =
            SharedConversationDirectoryProjection(
                serverId = "server-1",
                canonicalChannelId = "task-conv-1",
                aliases = setOf("task-conv-1"),
                conversationKind = ConversationKind.Task,
                surfaceKind = RaftThreadSurfaceKind.Channel,
                channelKind = "task",
                title = "Fix visibility icon",
                parentChannelId = "ch-1",
            )
        val canonicalLounge =
            SharedConversationDirectoryProjection(
                serverId = "server-1",
                canonicalChannelId = "ch-lounge",
                aliases = setOf("ch-lounge"),
                conversationKind = ConversationKind.Channel,
                surfaceKind = RaftThreadSurfaceKind.Channel,
                channelKind = "channel",
                title = "Ada's Lounge",
                loungeAgentId = "agent-1",
            )
        hub.publishCandidate(
            authority = authority,
            revision = 1L,
            next = listOf(staleCanonicalChannel, canonicalDm, canonicalReplyThread, canonicalTask, canonicalLounge).toSharedConversationDirectoryState(),
        )
        // Stale canonical entry published (simulating an already-opened channel).
        hub.publishCanonical(authority = authority, projection = staleCanonicalChannel)
        hub.publishCanonical(authority = authority, projection = canonicalDm)
        hub.publishCanonical(authority = authority, projection = canonicalReplyThread)
        hub.publishCanonical(authority = authority, projection = canonicalTask)
        hub.publishCanonical(authority = authority, projection = canonicalLounge)

        // Mutate canonical entity store directly (without hub.patchChannelProfile):
        // pending patch overlays immediately even before canonical entity ingestion.
        entityStore.applyPatch(
            serverId = serverOne,
            channelId = ChannelId("ch-1"),
            patch =
                ChannelEntityPatch(
                    name = "public-launch",
                    channelType = "channel",
                    description = "Updated description",
                    updateDescription = true,
                    archived = true,
                ),
        )
        // Patches targeting a task conversation or Agent Lounge must never clobber them.
        entityStore.applyPatch(
            serverId = serverOne,
            channelId = ChannelId("task-conv-1"),
            patch = ChannelEntityPatch(name = "clobbered-task", channelType = "channel"),
        )
        entityStore.applyPatch(
            serverId = serverOne,
            channelId = ChannelId("ch-lounge"),
            patch = ChannelEntityPatch(name = "_lounge-agent-1", channelType = "private"),
        )

        val resolvedSync = assertNotNull(hub.resolveProjection(serverOne, "ch-1"))
        assertEquals("public-launch", resolvedSync.title)
        assertEquals("channel", resolvedSync.channelKind)
        assertEquals("Updated description", resolvedSync.subtitle)
        assertTrue(resolvedSync.archived)

        val observed = hub.observeServer(serverOne).first()
        val observedCh1 = assertNotNull(observed.resolve("ch-1"))
        assertEquals("public-launch", observedCh1.title)
        assertEquals("channel", observedCh1.channelKind)
        assertTrue(observedCh1.archived)

        // DM, reply-thread, task conversation, and Agent Lounge rows are never mutated.
        assertEquals("Alice", hub.resolveProjection(serverOne, "dm-1")?.title)
        assertEquals("Original thread title", hub.resolveProjection(serverOne, "th-1")?.title)
        val taskProjection = assertNotNull(hub.resolveProjection(serverOne, "task-conv-1"))
        assertEquals("Fix visibility icon", taskProjection.title)
        assertEquals(ConversationKind.Task, taskProjection.conversationKind)
        assertEquals("task", taskProjection.channelKind)
        val loungeProjection = assertNotNull(hub.resolveProjection(serverOne, "ch-lounge"))
        assertEquals("Ada's Lounge", loungeProjection.title)
        assertEquals("channel", loungeProjection.channelKind)
    }

    @Test
    fun activityStoreAndPinsStoreOverlayCanonicalChannelsAndProtectNonChannels() = runTest {
        val entityStore = SharedChannelEntityStore()
        val channelRow =
            InboxItem(
                key = "channel:ch-1",
                kind = InboxItemKind.Channel,
                channelId = ChannelId("ch-1"),
                channelName = "secret-room",
                channelKind = ConversationKind.Channel,
                channelType = "private",
                unreadCount = 1,
                latestActivitySeq = "10",
            )
        val threadRow =
            InboxItem(
                key = threadPinKey("th-1"),
                kind = InboxItemKind.Thread,
                channelId = ChannelId("ch-1"),
                channelName = "secret-room",
                channelKind = ConversationKind.Channel,
                threadChannelId = ChannelId("th-1"),
                parentChannelId = ChannelId("ch-1"),
                parentChannelName = "secret-room",
                parentChannelKind = ConversationKind.Channel,
                parentChannelType = "private",
                parentMessageId = MessageId("msg-1"),
                unreadCount = 2,
                latestActivitySeq = "12",
            )
        val taskRow =
            InboxItem(
                key = threadPinKey("task-conv-1"),
                kind = InboxItemKind.Thread,
                channelId = ChannelId("task-conv-1"),
                channelName = "Keep my task title",
                channelKind = ConversationKind.Task,
                channelType = "task",
                threadChannelId = ChannelId("task-conv-1"),
                parentChannelId = ChannelId("ch-1"),
                parentChannelName = "secret-room",
                parentChannelKind = ConversationKind.Channel,
                parentChannelType = "private",
                taskNumber = 778,
                taskStatus = TaskStatus.InProgress,
                unreadCount = 1,
                latestActivitySeq = "14",
            )
        val objectRow =
            InboxItem(
                key = "object:artifact:art-1",
                kind = InboxItemKind.Object,
                channelId = ChannelId("ch-1"),
                channelName = "Spec",
                channelKind = ConversationKind.Channel,
                activityObject =
                    ActivityObjectRow(
                        objectKind = "artifact",
                        objectId = "art-1",
                        title = "Spec",
                        homeKind = "channel",
                        homeLabel = "secret-room",
                        homeChannelId = "ch-1",
                    ),
                latestActivitySeq = "15",
            )
        val loungeObjectRow =
            InboxItem(
                key = "object:artifact:art-lounge",
                kind = InboxItemKind.Object,
                channelId = ChannelId("ch-lounge"),
                channelName = "Lounge Spec",
                channelKind = ConversationKind.Channel,
                activityObject =
                    ActivityObjectRow(
                        objectKind = "artifact",
                        objectId = "art-lounge",
                        title = "Lounge Spec",
                        homeKind = "channel",
                        homeLabel = "lounge-agent-1",
                        homeChannelId = "ch-lounge",
                        homeLoungeAgent = ChannelLoungeAgent(id = "agent-1", name = "Ada"),
                    ),
                latestActivitySeq = "16",
            )
        val dmRow =
            InboxItem(
                key = "dm:dm-1",
                kind = InboxItemKind.DirectMessage,
                channelId = ChannelId("dm-1"),
                channelName = "Alice",
                channelKind = ConversationKind.DirectMessage,
                channelType = "dm",
                latestActivitySeq = "17",
            )
        val dmThreadRow =
            InboxItem(
                key = threadPinKey("th-dm"),
                kind = InboxItemKind.Thread,
                channelId = ChannelId("th-dm"),
                channelName = "Alice",
                channelKind = ConversationKind.DirectMessage,
                threadChannelId = ChannelId("th-dm"),
                parentChannelId = ChannelId("dm-1"),
                parentChannelName = "Alice",
                parentChannelKind = ConversationKind.DirectMessage,
                parentChannelType = "dm",
                latestActivitySeq = "18",
            )
        val unlistedChannelPin =
            ActivityPinRow(
                key = "channel:ch-unlisted",
                item =
                    channelRow.copy(
                        key = "channel:ch-unlisted",
                        channelId = ChannelId("ch-unlisted"),
                        unreadCount = 0,
                    ),
                placeholder = true,
                place =
                    ActivityPinPlace(
                        kind = "channel",
                        channelId = "ch-unlisted",
                        channelName = "secret-room",
                        channelType = "private",
                    ),
            )
        val liveChannelPin =
            ActivityPinRow(
                key = "channel:ch-1",
                item = channelRow.copy(unreadCount = 0),
                placeholder = true,
                place =
                    ActivityPinPlace(
                        kind = "channel",
                        channelId = "ch-1",
                        channelName = "secret-room",
                        channelType = "private",
                    ),
            )
        val unlistedTaskPin =
            ActivityPinRow(
                key = threadPinKey("task-conv-unlisted"),
                item =
                    taskRow.copy(
                        key = threadPinKey("task-conv-unlisted"),
                        channelId = ChannelId("task-conv-unlisted"),
                        threadChannelId = ChannelId("task-conv-unlisted"),
                        unreadCount = 0,
                    ),
                placeholder = true,
                place =
                    ActivityPinPlace(
                        kind = "task",
                        threadChannelId = "task-conv-unlisted",
                        parentChannelId = "ch-1",
                        parentChannelName = "secret-room",
                        parentChannelType = "private",
                        taskNumber = 9,
                    ),
            )
        val pinsRepo =
            object : ActivityPinsRepository {
                override suspend fun listPins(serverId: ServerId, priority: DataRequestPriority): DataResult<List<ActivityPinRow>> =
                    DataResult.Content(listOf(liveChannelPin, unlistedChannelPin, unlistedTaskPin))

                override suspend fun pin(serverId: ServerId, ref: ActivityPinRef): DataResult<Unit> = DataResult.Content(Unit)
                override suspend fun unpin(serverId: ServerId, ref: ActivityPinRef): DataResult<Unit> = DataResult.Content(Unit)
                override suspend fun reorder(serverId: ServerId, pins: List<ActivityPinRef>): DataResult<Unit> = DataResult.Content(Unit)
            }
        val pinsStore =
            SharedActivityPinsStore(
                repository = pinsRepo,
                scope = backgroundScope,
                channelEntityStore = entityStore,
            )
        pinsStore.loadNow("server-1")

        val allItems = listOf(channelRow, threadRow, taskRow, objectRow, loungeObjectRow, dmRow, dmThreadRow)
        val repo = FakeInboxRepository(initialSnapshots = listOf(snapshot(allItems), snapshot(allItems)))
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = repo,
                activityPinsStore = pinsStore,
                channelEntityStore = entityStore,
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        store.dispatch(SharedActivityIntent.SetFilter(InboxFilter.Unread))
        runCurrent()

        val token = entityStore.beginRequest("server-1")
        entityStore.ingestServerChannels(
            token,
            listOf(
                CanonicalChannelEntity(
                    serverId = serverOne,
                    channelId = ChannelId("ch-1"),
                    name = "public-launch",
                    channelType = "channel",
                ),
                CanonicalChannelEntity(
                    serverId = serverOne,
                    channelId = ChannelId("ch-unlisted"),
                    name = "unlisted-public",
                    channelType = "channel",
                ),
                CanonicalChannelEntity(
                    serverId = serverOne,
                    channelId = ChannelId("ch-lounge"),
                    name = "should-not-overwrite-lounge",
                    channelType = "channel",
                    loungeAgentId = "agent-1",
                ),
            ),
        )
        runCurrent()

        val activeItems = store.state.value.snapshot!!.items.associateBy { it.key }
        assertEquals("public-launch", activeItems["channel:ch-1"]?.channelName)
        assertEquals("channel", activeItems["channel:ch-1"]?.channelType)
        assertEquals("public-launch", activeItems[threadPinKey("th-1")]?.parentChannelName)
        assertEquals("channel", activeItems[threadPinKey("th-1")]?.parentChannelType)
        assertEquals("public-launch", activeItems[threadPinKey("task-conv-1")]?.parentChannelName)
        assertEquals("channel", activeItems[threadPinKey("task-conv-1")]?.parentChannelType)
        assertEquals("Keep my task title", activeItems[threadPinKey("task-conv-1")]?.channelName)
        assertEquals("public-launch", activeItems["object:artifact:art-1"]?.activityObject?.homeLabel)
        // Non-channels and Lounges remain untouched.
        assertEquals("lounge-agent-1", activeItems["object:artifact:art-lounge"]?.activityObject?.homeLabel)
        assertEquals("Alice", activeItems["dm:dm-1"]?.channelName)
        assertEquals("Alice", activeItems[threadPinKey("th-dm")]?.parentChannelName)

        // Cached filter snapshot and Pins store both converged directly from SharedChannelEntityStore.
        val cachedAllItems = store.state.value.filterSnapshots[InboxFilter.All]!!.items.associateBy { it.key }
        assertEquals("public-launch", cachedAllItems["channel:ch-1"]?.channelName)
        assertEquals("channel", cachedAllItems["channel:ch-1"]?.channelType)
        assertEquals("public-launch", cachedAllItems["object:artifact:art-1"]?.activityObject?.homeLabel)

        val pinsByKey = pinsStore.state.value.pins.associateBy { it.key }
        assertEquals("public-launch", pinsByKey["channel:ch-1"]?.item?.channelName)
        assertEquals("channel", pinsByKey["channel:ch-1"]?.item?.channelType)
        assertEquals("unlisted-public", pinsByKey["channel:ch-unlisted"]?.item?.channelName)
        assertEquals("channel", pinsByKey["channel:ch-unlisted"]?.item?.channelType)
        assertEquals("unlisted-public", pinsByKey["channel:ch-unlisted"]?.place?.channelName)
        assertEquals("channel", pinsByKey["channel:ch-unlisted"]?.place?.channelType)
        assertEquals("public-launch", pinsByKey[threadPinKey("task-conv-unlisted")]?.item?.parentChannelName)
        assertEquals("public-launch", pinsByKey[threadPinKey("task-conv-unlisted")]?.place?.parentChannelName)
        assertEquals("channel", pinsByKey[threadPinKey("task-conv-unlisted")]?.place?.parentChannelType)

        // Verify pinsStore re-attaches its canonical channel observer on loadNow() after clear().
        pinsStore.clear()
        pinsStore.loadNow("server-1")
        entityStore.applyPatch(
            serverId = serverOne,
            channelId = ChannelId("ch-unlisted"),
            patch = ChannelEntityPatch(name = "reattached-after-clear", channelType = "private"),
        )
        runCurrent()
        val reattachedPin = assertNotNull(pinsStore.state.value.pins.firstOrNull { it.key == "channel:ch-unlisted" })
        assertEquals("reattached-after-clear", reattachedPin.item.channelName)
        assertEquals("private", reattachedPin.item.channelType)
        assertEquals("reattached-after-clear", reattachedPin.place?.channelName)
        assertEquals("private", reattachedPin.place?.channelType)

        store.clear()
        pinsStore.clear()
    }

    @Test
    fun tasksDataStoreAndQueryStoreOverlayCanonicalChannelsWithoutSpuriousCountsRefetch() = runTest {
        val entityStore = SharedChannelEntityStore()
        val dataStore = SharedTasksDataStore(scope = backgroundScope, channelEntityStore = entityStore)
        val serverUuid = TasksQueryTestFixtures.ServerUuid
        val ch1Task =
            TaskSummary(
                id = TaskId("t-1"),
                title = "Fix visibility icon",
                status = TaskStatus.InProgress,
                taskNumber = 42,
                channelId = ChannelId("ch-1"),
                channelName = "secret-room",
                channelType = "private",
                conversationChannelId = ChannelId("task-conv-1"),
                updatedAtLabel = "2026-11-01T00:00:00.000Z",
                activityAt = "2026-11-01T00:00:00.000Z",
            )
        val dmTask =
            TaskSummary(
                id = TaskId("t-dm"),
                title = "DM task",
                status = TaskStatus.Todo,
                taskNumber = 43,
                channelId = ChannelId("dm-1"),
                channelName = "Alice",
                channelType = "dm",
                updatedAtLabel = "2026-11-01T00:00:00.000Z",
                activityAt = "2026-11-01T00:00:00.000Z",
            )
        val loungeTask =
            TaskSummary(
                id = TaskId("t-lounge"),
                title = "Lounge task",
                status = TaskStatus.Todo,
                taskNumber = 44,
                channelId = ChannelId("ch-lounge"),
                channelName = "_lounge-agent-1",
                channelType = "channel",
                updatedAtLabel = "2026-11-01T00:00:00.000Z",
                activityAt = "2026-11-01T00:00:00.000Z",
            )
        dataStore.publishSnapshot(
            serverId = serverUuid,
            scope = SharedTasksScope.Server,
            snapshot = TaskSnapshot(tasks = listOf(ch1Task, dmTask, loungeTask), summaryCounts = emptyMap()),
        )
        dataStore.publishSnapshot(
            serverId = serverUuid,
            scope = SharedTasksScope.Channel(ChannelId("ch-1")),
            snapshot = TaskSnapshot(tasks = listOf(ch1Task), summaryCounts = emptyMap()),
        )

        val queryRepo =
            FakeTasksQueryRepository(
                page = { TasksPageResult.Page(listOf(ch1Task, dmTask), nextCursor = null) },
            )
        val queryStore =
            SharedTasksQueryStore(
                scope = backgroundScope,
                repository = queryRepo,
                serverId = { ServerId(serverUuid) },
                viewerId = { TasksQueryTestFixtures.ViewerId },
                preferences = InMemoryTasksPageQueryPreferences(savedScope = TasksPageScope.All),
                nowEpochMillis = { 1_794_000_000_000L },
            )
        queryStore.start()
        runCurrent()
        // Baseline projection seed into queryStore.
        queryStore.onProjection(dataStore.projection(serverUuid, SharedTasksScope.Server).tasks, bulk = true)
        advanceTimeBy(SharedTasksQueryStore.CountsRefreshDelayMs + 1_000L)
        runCurrent()
        val countsBeforeRename = queryRepo.countCalls.size

        // Mutate SharedChannelEntityStore directly (including a patch on ch-lounge to verify Lounge guard).
        entityStore.applyPatch(
            serverId = ServerId(serverUuid),
            channelId = ChannelId("ch-1"),
            patch = ChannelEntityPatch(name = "public-launch", channelType = "channel"),
        )
        entityStore.applyPatch(
            serverId = ServerId(serverUuid),
            channelId = ChannelId("ch-lounge"),
            patch = ChannelEntityPatch(name = "clobbered-lounge", channelType = "private"),
        )
        runCurrent()

        val serverSnap = dataStore.projection(serverUuid, SharedTasksScope.Server)
        val updatedServerTask = assertNotNull(serverSnap.tasks.firstOrNull { it.id == TaskId("t-1") })
        assertEquals("public-launch", updatedServerTask.channelName)
        assertEquals("channel", updatedServerTask.channelType)
        assertEquals("Fix visibility icon", updatedServerTask.title)
        assertEquals(ChannelId("task-conv-1"), updatedServerTask.conversationChannelId)
        assertEquals(TaskStatus.InProgress, serverSnap.projectionIndex.nonDmRefStatuses["#public-launch:#42"])
        assertEquals("Alice", serverSnap.tasks.first { it.id == TaskId("t-dm") }.channelName)
        assertEquals("_lounge-agent-1", serverSnap.tasks.first { it.id == TaskId("t-lounge") }.channelName)
        assertEquals("channel", serverSnap.tasks.first { it.id == TaskId("t-lounge") }.channelType)

        val channelSlice = dataStore.channelProjectionFlow(serverUuid, "ch-1", null).first()
        assertEquals("public-launch", channelSlice.tasks.single().channelName)
        assertEquals("channel", channelSlice.tasks.single().channelType)

        // Feed the updated canonical projection into SharedTasksQueryStore: row updates in place
        // WITHOUT scheduling a spurious `/api/tasks/server/counts` refetch.
        queryStore.onProjection(serverSnap.tasks, bulk = false)
        advanceTimeBy(SharedTasksQueryStore.CountsRefreshDelayMs + 1_000L)
        runCurrent()
        assertEquals("public-launch", queryStore.state.value.tasks["t-1"]?.channelName)
        assertEquals("channel", queryStore.state.value.tasks["t-1"]?.channelType)
        assertEquals(countsBeforeRename, queryRepo.countCalls.size)
    }

    @Test
    fun homeSearchSavedStoreAndCacheOverlayCanonicalChannels() = runTest {
        val entityStore = SharedChannelEntityStore()
        val savedItem =
            InboxItem(
                key = "saved:m-1",
                kind = InboxItemKind.Channel,
                channelId = ChannelId("ch-1"),
                channelName = "secret-room",
                channelKind = ConversationKind.Channel,
                channelType = "private",
                lastMessageId = MessageId("m-1"),
            )
        val savedThreadItem =
            InboxItem(
                key = "saved:m-2",
                kind = InboxItemKind.Thread,
                channelId = ChannelId("th-1"),
                channelName = "Thread",
                threadChannelId = ChannelId("th-1"),
                parentChannelId = ChannelId("ch-1"),
                parentChannelName = "secret-room",
                parentChannelKind = ConversationKind.Channel,
                parentChannelType = "private",
                latestActivityMessageId = MessageId("m-2"),
            )
        val savedDmItem =
            InboxItem(
                key = "saved:m-dm",
                kind = InboxItemKind.DirectMessage,
                channelId = ChannelId("dm-1"),
                channelName = "Alice",
                channelKind = ConversationKind.DirectMessage,
                channelType = "dm",
                lastMessageId = MessageId("m-dm"),
            )
        val searchHit =
            InboxItem(
                key = "search:m-3",
                kind = InboxItemKind.Channel,
                channelId = ChannelId("ch-1"),
                channelName = "secret-room",
                channelKind = ConversationKind.Channel,
                channelType = "private",
                lastMessageId = MessageId("m-3"),
            )
        val savedRepo =
            object : SavedRepository {
                override suspend fun loadInitial(serverId: ServerId, limit: Int): DataResult<SavedSnapshot> =
                    DataResult.Content(
                        SavedSnapshot(
                            server = ServerSummary(serverId, "Raft"),
                            items = listOf(savedItem, savedThreadItem, savedDmItem),
                        )
                    )

                override suspend fun loadMore(serverId: ServerId, offset: Int, limit: Int): DataResult<SavedSnapshot> =
                    DataResult.Empty(EmptyReason.NoMessages)

                override suspend fun saveMessage(serverId: ServerId, messageId: MessageId): DataResult<SavedMessageMutationResult> =
                    DataResult.Content(SavedMessageMutationResult(messageId))

                override suspend fun unsaveMessage(serverId: ServerId, messageId: MessageId): DataResult<SavedMessageMutationResult> =
                    DataResult.Content(SavedMessageMutationResult(messageId))
            }
        val searchRepo =
            object : SearchRepository {
                override suspend fun search(
                    serverId: ServerId,
                    query: String,
                    offset: Int,
                    limit: Int,
                    options: SearchQueryOptions,
                    cursor: String?,
                ): DataResult<SearchSnapshot> =
                    DataResult.Content(
                        SearchSnapshot(
                            server = ServerSummary(serverId, "Raft"),
                            query = query,
                            items = listOf(searchHit),
                        )
                    )
            }
        val savedCache = SharedHomeSavedStateCache(savedList = null, channelEntityStore = entityStore)
        val store =
            SharedHomeSearchSavedStore(
                authStore = InMemoryRaftAuthSessionStore(sampleSession()),
                savedRepository = savedRepo,
                searchRepository = searchRepo,
                savedStateCache = savedCache,
                scope = backgroundScope,
                searchDebounceMillis = 0L,
                channelEntityStore = entityStore,
            )
        store.dispatch(SharedHomeSearchSavedIntent.OpenSaved)
        store.dispatch(SharedHomeSearchSavedIntent.SearchQueryChanged("needle"))
        runCurrent()

        entityStore.applyPatch(
            serverId = serverOne,
            channelId = ChannelId("ch-1"),
            patch = ChannelEntityPatch(name = "public-launch", channelType = "channel"),
        )
        runCurrent()

        assertEquals("public-launch", store.state.value.saved.items[0].channelName)
        assertEquals("channel", store.state.value.saved.items[0].channelType)
        assertEquals("public-launch", store.state.value.saved.items[1].parentChannelName)
        assertEquals("channel", store.state.value.saved.items[1].parentChannelType)
        assertEquals("Alice", store.state.value.saved.items[2].channelName)
        assertEquals("public-launch", store.state.value.search.items.single().channelName)
        assertEquals("channel", store.state.value.search.items.single().channelType)
        val cached = assertNotNull(savedCache.read("server-1", "user-1"))
        assertEquals("public-launch", cached.items[0].channelName)
        assertEquals("channel", cached.items[0].channelType)
        store.clear()
    }

    @Test
    fun artifactsStoresAndCacheOverlayCanonicalChannelsAndProtectDmLoungeExternal() = runTest {
        val entityStore = SharedChannelEntityStore()
        val baseSummary =
            ArtifactSummary(
                id = "art-1",
                title = "Spec",
                description = null,
                kind = ArtifactKind.Markdown,
                version = 1,
                pinned = false,
                latestVersion = 1,
                home = ArtifactHome.Conversation(name = "secret-room", dm = false, private = true, channelId = "ch-1"),
                authorName = "Artin",
                updatedAt = "2026-04-01T00:00:00Z",
                commentCount = 0,
            )
        val dmSummary =
            baseSummary.copy(
                id = "art-dm",
                home = ArtifactHome.Conversation(name = "Alice", dm = true, peerDisplayName = "Alice", channelId = "dm-1"),
            )
        val loungeSummary =
            baseSummary.copy(
                id = "art-lounge",
                home =
                    ArtifactHome.Conversation(
                        name = "lounge-agent-1",
                        dm = false,
                        channelId = "ch-1",
                        loungeAgent = ChannelLoungeAgent(id = "agent-1", name = "Ada"),
                    ),
            )
        val crossServerSummary =
            baseSummary.copy(
                id = "art-foreign",
                fromAnotherServer = true,
            )
        val sharedWithoutCopySummary =
            baseSummary.copy(
                id = "art-shared-no-copy",
                home =
                    ArtifactHome.Conversation(
                        name = "",
                        dm = false,
                        joint = true,
                        channelId = "ch-1",
                    ),
            )
        val actor = ArtifactsHomeActor(type = "user", id = "u-1", name = "artin", displayName = "Artin")
        fun row(summary: ArtifactSummary, fromAnotherServer: Boolean = false) =
            ArtifactsHomeRow(
                summary = summary,
                author = actor,
                openedAt = null,
                news = ArtifactsHomeNews(),
                fromAnotherServer = fromAnotherServer,
            )
        val snapshotCache = ArtifactsHomeSnapshotCache(channelEntityStore = entityStore)
        val fakeApi =
            object : ArtifactsHomeSource {
                override suspend fun page(
                    serverId: String,
                    query: ArtifactsHomeQuery,
                    cursor: String?,
                    priority: DataRequestPriority,
                ): ArtifactsHomeLoad<ArtifactsHomePage> =
                    ArtifactsHomeLoad.Ok(
                        ArtifactsHomePage(
                            rows =
                                listOf(
                                    row(baseSummary),
                                    row(dmSummary),
                                    row(loungeSummary),
                                    row(crossServerSummary, fromAnotherServer = true),
                                    row(sharedWithoutCopySummary),
                                ),
                            nextCursor = null,
                            counts = null,
                        )
                    )

                override suspend fun authors(serverId: String, q: String): ArtifactsHomeLoad<List<ArtifactsHomeActor>> =
                    ArtifactsHomeLoad.Ok(emptyList())

                override suspend fun conversations(serverId: String, q: String): ArtifactsHomeLoad<List<ArtifactsHomeConversation>> =
                    ArtifactsHomeLoad.Ok(
                        listOf(
                            ArtifactsHomeConversation(id = "ch-1", name = "secret-room", type = "private"),
                            ArtifactsHomeConversation(id = "dm-1", name = "Alice", type = "dm"),
                        )
                    )

                override suspend fun setSettled(
                    serverId: String,
                    artifactId: String,
                    settled: Boolean,
                ): ArtifactsHomeLoad<ArtifactsHomeSettlement> = ArtifactsHomeLoad.Ok(ArtifactsHomeSettlement(null))

                override suspend fun setFollowing(
                    serverId: String,
                    artifactId: String,
                    following: Boolean,
                ): ArtifactsHomeLoad<Boolean> = ArtifactsHomeLoad.Ok(following)
            }
        val homeLogs = mutableListOf<String>()
        val uncaught = mutableListOf<Throwable>()
        val homeScope =
            CoroutineScope(
                StandardTestDispatcher(testScheduler) +
                    CoroutineExceptionHandler { _, throwable -> uncaught += throwable },
            )
        val homeStore =
            SharedArtifactsHomeStore(
                api = fakeApi,
                scope = homeScope,
                logger = { homeLogs += it },
                snapshotCache = snapshotCache,
                environmentIdProvider = { "https://api.raft.test" },
                channelEntityStore = entityStore,
            )
        homeStore.dispatch(ArtifactsHomeIntent.Start(serverId = "server-1", readerId = "u-1"))
        homeStore.dispatch(ArtifactsHomeIntent.OpenChoices(ArtifactsHomeChoiceKind.Conversation))
        advanceUntilIdle()
        assertTrue(uncaught.isEmpty(), "uncaught in homeScope: ${uncaught.map { it.stackTraceToString() }}")
        assertNotNull(homeStore.state.value.rows, "initial rows null: state=${homeStore.state.value} logs=$homeLogs")

        val targetChannel = ArtifactLinkTarget(id = "art-1")
        val targetDm = ArtifactLinkTarget(id = "art-dm")
        val targetForeign = ArtifactLinkTarget(id = "art-foreign")
        val summaryStore =
            SharedArtifactSummaryStore(
                api =
                    object : RaftArtifactSummariesApi {
                        override suspend fun summaries(serverId: String, targets: List<ArtifactLinkTarget>): HomeNetworkResponse =
                            error("unused")
                    },
                scope = backgroundScope,
                nowMillis = { 10_000L },
                initialState =
                    SharedArtifactSummaryState(
                        entries =
                            mapOf(
                                artifactSummaryKey("server-1", targetChannel) to
                                    ArtifactSummaryEntry(ArtifactSummaryAnswer.Ok(baseSummary), expiresAtMillis = 60_000L),
                                artifactSummaryKey("server-1", targetDm) to
                                    ArtifactSummaryEntry(ArtifactSummaryAnswer.Ok(dmSummary), expiresAtMillis = 60_000L),
                                artifactSummaryKey("server-1", targetForeign) to
                                    ArtifactSummaryEntry(ArtifactSummaryAnswer.Ok(crossServerSummary), expiresAtMillis = 60_000L),
                            )
                    ),
                channelEntityStore = entityStore,
            )

        entityStore.applyPatch(
            serverId = serverOne,
            channelId = ChannelId("ch-1"),
            patch = ChannelEntityPatch(name = "public-launch", channelType = "channel", archived = true),
        )
        advanceUntilIdle()

        val rowsById = homeStore.state.value.rows!!.associateBy { it.summary.id }
        val updatedHome = assertIs<ArtifactHome.Conversation>(rowsById["art-1"]!!.summary.home)
        assertEquals("public-launch", updatedHome.name)
        assertFalse(updatedHome.private)
        assertTrue(updatedHome.archived)

        // DM, Lounge, cross-server, and shared-without-copy homes remain strictly untouched.
        assertEquals("Alice", assertIs<ArtifactHome.Conversation>(rowsById["art-dm"]!!.summary.home).name)
        assertEquals("lounge-agent-1", assertIs<ArtifactHome.Conversation>(rowsById["art-lounge"]!!.summary.home).name)
        assertEquals("secret-room", assertIs<ArtifactHome.Conversation>(rowsById["art-foreign"]!!.summary.home).name)
        assertEquals("", assertIs<ArtifactHome.Conversation>(rowsById["art-shared-no-copy"]!!.summary.home).name)
        assertTrue(assertIs<ArtifactHome.Conversation>(rowsById["art-shared-no-copy"]!!.summary.home).sharedChannelWithoutCopy)

        // Conversation choices updated cleanly.
        val convs = homeStore.state.value.conversationChoices.conversations
        assertEquals("public-launch", convs[0].name)
        assertEquals("channel", convs[0].type)
        assertEquals("Alice", convs[1].name)

        // Snapshot cache peek overlays canonical entity on read.
        val cacheKey =
            assertNotNull(
                artifactsHomeSnapshotCacheKey("https://api.raft.test", "u-1", "server-1", ArtifactsHomeQuery())
            )
        val cachedHome = assertIs<ArtifactHome.Conversation>(snapshotCache.peek(cacheKey)!!.rows.first().summary.home)
        assertEquals("public-launch", cachedHome.name)
        assertFalse(cachedHome.private)
        assertTrue(cachedHome.archived)

        // SharedArtifactSummaryStore updated same-server summary and marked it stale; DM & foreign untouched.
        val updatedEntry = summaryStore.state.value.entries[artifactSummaryKey("server-1", targetChannel)]!!
        val updatedSummaryHome =
            assertIs<ArtifactHome.Conversation>(assertIs<ArtifactSummaryAnswer.Ok>(updatedEntry.answer).summary.home)
        assertEquals("public-launch", updatedSummaryHome.name)
        assertFalse(updatedSummaryHome.private)
        assertTrue(updatedSummaryHome.archived)
        assertEquals(Long.MIN_VALUE, updatedEntry.expiresAtMillis)

        val dmEntry = summaryStore.state.value.entries[artifactSummaryKey("server-1", targetDm)]!!
        assertEquals(60_000L, dmEntry.expiresAtMillis)
        val foreignEntry = summaryStore.state.value.entries[artifactSummaryKey("server-1", targetForeign)]!!
        assertEquals(60_000L, foreignEntry.expiresAtMillis)
        assertEquals(
            "secret-room",
            assertIs<ArtifactHome.Conversation>(assertIs<ArtifactSummaryAnswer.Ok>(foreignEntry.answer).summary.home).name,
        )

        homeStore.clear()
        summaryStore.clearChannelEntityObserver()
    }
}
