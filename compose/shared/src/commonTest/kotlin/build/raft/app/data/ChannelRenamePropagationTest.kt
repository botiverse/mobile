@file:OptIn(build.raft.app.RaftCoreInternalApi::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package build.raft.app.data

import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.data.realtime.RealtimeEventMapper
import build.raft.app.data.realtime.RealtimeSocketEvents
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.Message
import build.raft.app.model.MessageId
import build.raft.app.model.RealtimeRefreshRequired
import build.raft.app.model.RealtimeRefreshScope
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import build.raft.app.model.ThreadId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChannelRenamePropagationTest {
    @Test
    fun channelUpdatedDecodesNameDescriptionAndFallbackServerId() {
        val mapper = RealtimeEventMapper()
        val withNestedServerAndDesc =
            assertIs<RealtimeRefreshRequired>(
                mapper.map(
                    RealtimeSocketEvents.ChannelUpdated,
                    """
                    {
                      "channel": {
                        "id": "ch-1",
                        "serverId": "srv-1",
                        "name": "  mobile-release  ",
                        "description": "  Release triage  ",
                        "archivedAt": null
                      }
                    }
                    """.trimIndent()
                )
            )
        assertEquals(RealtimeRefreshScope.Home, withNestedServerAndDesc.scope)
        assertEquals(ServerId("srv-1"), withNestedServerAndDesc.serverId)
        assertEquals(ChannelId("ch-1"), withNestedServerAndDesc.channelId)
        assertEquals("mobile-release", withNestedServerAndDesc.channelName)
        assertEquals("Release triage", withNestedServerAndDesc.channelDescription)
        assertTrue(withNestedServerAndDesc.channelDescriptionPresent)
        assertEquals(false, withNestedServerAndDesc.channelArchived)

        val clearedDescription =
            assertIs<RealtimeRefreshRequired>(
                mapper.map(
                    RealtimeSocketEvents.ChannelUpdated,
                    """
                    {
                      "serverId": "srv-top",
                      "channel": {
                        "id": "ch-1",
                        "serverId": "srv-nested",
                        "name": "mobile-release-2",
                        "description": null,
                        "archivedAt": null
                      }
                    }
                    """.trimIndent()
                )
            )
        assertEquals(ServerId("srv-top"), clearedDescription.serverId)
        assertEquals("mobile-release-2", clearedDescription.channelName)
        assertNull(clearedDescription.channelDescription)
        assertTrue(clearedDescription.channelDescriptionPresent)

        val omittedDescription =
            assertIs<RealtimeRefreshRequired>(
                mapper.map(
                    RealtimeSocketEvents.ChannelUpdated,
                    """{"channel":{"id":"ch-1","serverId":"srv-1","name":"mobile-release-3"}}"""
                )
            )
        assertEquals("mobile-release-3", omittedDescription.channelName)
        assertNull(omittedDescription.channelDescription)
        assertFalse(omittedDescription.channelDescriptionPresent)
        assertNull(omittedDescription.channelArchived)
    }

    @Test
    fun identityHubOverlaysCanonicalChannelEntityOverStaleCanonicalEntryAndSkipsDm() {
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
        val candidateChannel =
            SharedConversationDirectoryProjection(
                serverId = "server-1",
                canonicalChannelId = "ch-1",
                aliases = setOf("ch-1"),
                conversationKind = ConversationKind.Channel,
                surfaceKind = RaftThreadSurfaceKind.Channel,
                channelKind = "channel",
                title = "old-name",
                subtitle = "old desc",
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
        hub.publishCandidate(
            authority = authority,
            revision = 1L,
            next = listOf(candidateChannel, canonicalDm).toSharedConversationDirectoryState(),
        )
        hub.publishCanonical(authority = authority, projection = candidateChannel)
        hub.publishCanonical(authority = authority, projection = canonicalDm)

        entityStore.applyPatch(
            serverId = ServerId("server-1"),
            channelId = ChannelId("ch-1"),
            patch =
                ChannelEntityPatch(
                    name = "#new-name",
                    description = "new desc",
                    updateDescription = true,
                ),
        )
        val resolved = assertNotNull(hub.resolveProjection(ServerId("server-1"), "ch-1"))
        assertEquals("new-name", resolved.title)
        assertEquals("new desc", resolved.subtitle)
        assertEquals("NE", resolved.avatarLabel)

        entityStore.applyPatch(
            serverId = ServerId("server-1"),
            channelId = ChannelId("dm-1"),
            patch = ChannelEntityPatch(name = "clobbered"),
        )
        assertEquals("Alice", hub.resolveProjection(ServerId("server-1"), "dm-1")?.title)
    }

    @Test
    fun homeSnapshotWithChannelProfileUpdatesChannelNameAndOptionalDescription() {
        val initial =
            HomeSnapshot(
                server = ServerSummary(ServerId("server-1"), "Raft"),
                currentMember =
                    MemberProfile(
                        id = MemberId("user-1"),
                        displayName = "Artin",
                        handle = "artin",
                        kind = MemberKind.Human,
                    ),
                channels =
                    listOf(
                        HomeChannelRow(
                            threadId = ThreadId("ch-1"),
                            channelId = ChannelId("ch-1"),
                            kind = ConversationKind.Channel,
                            name = "old-name",
                            subtitle = "keep-me",
                        )
                    ),
                directMessages = emptyList(),
                unreadTotal = 0,
            )

        val renamedOnly = initial.withChannelProfile(ChannelId("ch-1"), name = "new-name")
        assertEquals("new-name", renamedOnly.channels.single().name)
        assertEquals("keep-me", renamedOnly.channels.single().subtitle)

        val clearedDesc =
            renamedOnly.withChannelProfile(
                channelId = ChannelId("ch-1"),
                name = "new-name-2",
                description = null,
                updateDescription = true,
            )
        assertEquals("new-name-2", clearedDesc.channels.single().name)
        assertNull(clearedDesc.channels.single().subtitle)
    }

    @Test
    fun activityStoreAndPinsApplyChannelRenamedAcrossRowsFiltersAndPlaceholders() = runTest {
        val channelRow =
            InboxItem(
                key = "channel:ch-1",
                kind = InboxItemKind.Channel,
                channelId = ChannelId("ch-1"),
                channelName = "old-name",
                channelKind = ConversationKind.Channel,
                unreadCount = 1,
                latestActivitySeq = "10",
            )
        val threadRow =
            InboxItem(
                key = threadPinKey("th-1"),
                kind = InboxItemKind.Thread,
                channelId = ChannelId("ch-1"),
                channelName = "old-name",
                channelKind = ConversationKind.Channel,
                threadChannelId = ChannelId("th-1"),
                parentChannelId = ChannelId("ch-1"),
                parentChannelName = "old-name",
                parentChannelKind = ConversationKind.Channel,
                parentMessageId = MessageId("msg-1"),
                unreadCount = 2,
                latestActivitySeq = "12",
            )
        val taskRow =
            InboxItem(
                key = threadPinKey("task-conv-1"),
                kind = InboxItemKind.Thread,
                channelId = ChannelId("task-conv-1"),
                channelName = "Task #7",
                channelKind = ConversationKind.Task,
                threadChannelId = ChannelId("task-conv-1"),
                parentChannelId = ChannelId("ch-1"),
                parentChannelName = "old-name",
                parentChannelKind = ConversationKind.Channel,
                taskNumber = 7,
                taskStatus = TaskStatus.InProgress,
                unreadCount = 1,
                latestActivitySeq = "14",
            )
        val dmRow =
            InboxItem(
                key = "dm:dm-1",
                kind = InboxItemKind.DirectMessage,
                channelId = ChannelId("dm-1"),
                channelName = "Alice",
                channelKind = ConversationKind.DirectMessage,
                channelType = "dm",
                unreadCount = 1,
                latestActivitySeq = "15",
            )
        val unlistedChannelPin =
            ActivityPinRow(
                key = "channel:ch-1",
                item = channelRow.copy(unreadCount = 0),
                placeholder = true,
                place =
                    ActivityPinPlace(
                        kind = "channel",
                        channelId = "ch-1",
                        channelName = "old-name",
                        channelType = "channel",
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
                        parentChannelName = "old-name",
                        parentChannelType = "channel",
                        taskNumber = 9,
                    ),
            )
        val pinsRepo =
            object : ActivityPinsRepository {
                override suspend fun listPins(serverId: ServerId, priority: DataRequestPriority): DataResult<List<ActivityPinRow>> =
                    DataResult.Content(listOf(unlistedChannelPin, unlistedTaskPin))

                override suspend fun pin(serverId: ServerId, ref: ActivityPinRef): DataResult<Unit> = DataResult.Content(Unit)
                override suspend fun unpin(serverId: ServerId, ref: ActivityPinRef): DataResult<Unit> = DataResult.Content(Unit)
                override suspend fun reorder(serverId: ServerId, pins: List<ActivityPinRef>): DataResult<Unit> = DataResult.Content(Unit)
            }
        val entityStore = SharedChannelEntityStore()
        val pinsStore =
            SharedActivityPinsStore(
                repository = pinsRepo,
                scope = backgroundScope,
                channelEntityStore = entityStore,
            )
        pinsStore.loadNow("server-1")

        val allItems = listOf(channelRow, threadRow, taskRow, dmRow)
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
        // Populate a second cached filter view so we verify filterSnapshots patching too.
        store.dispatch(SharedActivityIntent.SetFilter(InboxFilter.Unread))
        runCurrent()

        entityStore.applyPatch(
            serverId = ServerId("server-1"),
            channelId = ChannelId("ch-1"),
            patch = ChannelEntityPatch(name = "new-name"),
        )
        runCurrent()

        val activeItems = store.state.value.snapshot!!.items.associateBy { it.key }
        assertEquals("new-name", activeItems["channel:ch-1"]?.channelName)
        assertEquals("new-name", activeItems[threadPinKey("th-1")]?.parentChannelName)
        assertEquals("new-name", activeItems[threadPinKey("th-1")]?.channelName)
        assertEquals("new-name", activeItems[threadPinKey("task-conv-1")]?.parentChannelName)
        assertEquals("Alice", activeItems["dm:dm-1"]?.channelName)

        val cachedAllItems = store.state.value.filterSnapshots[InboxFilter.All]!!.items.associateBy { it.key }
        assertEquals("new-name", cachedAllItems["channel:ch-1"]?.channelName)
        assertEquals("new-name", cachedAllItems[threadPinKey("task-conv-1")]?.parentChannelName)

        val pinsByKey = pinsStore.state.value.pins.associateBy { it.key }
        assertEquals("new-name", pinsByKey["channel:ch-1"]?.item?.channelName)
        assertEquals("new-name", pinsByKey[threadPinKey("task-conv-unlisted")]?.item?.parentChannelName)
        assertEquals("new-name", pinsByKey[threadPinKey("task-conv-unlisted")]?.place?.parentChannelName)
    }

    @Test
    fun withServedChannelNamesCopiesFreshNamesOntoKeptRowsWithoutTouchingDm() {
        val keptChannel =
            InboxItem(
                key = "channel:ch-1",
                kind = InboxItemKind.Channel,
                channelId = ChannelId("ch-1"),
                channelName = "old-name",
                channelKind = ConversationKind.Channel,
                latestActivitySeq = "20",
            )
        val servedChannel = keptChannel.copy(channelName = "new-name", latestActivitySeq = "10")
        assertEquals("new-name", keptChannel.withServedChannelNames(servedChannel).channelName)

        val keptThread =
            InboxItem(
                key = threadPinKey("th-1"),
                kind = InboxItemKind.Thread,
                channelId = ChannelId("th-1"),
                channelName = "old-name",
                parentChannelId = ChannelId("ch-1"),
                parentChannelName = "old-name",
                parentChannelKind = ConversationKind.Channel,
                latestActivitySeq = "20",
            )
        val servedThread = keptThread.copy(channelName = "new-name", parentChannelName = "new-name", latestActivitySeq = "10")
        val mergedThread = keptThread.withServedChannelNames(servedThread)
        assertEquals("new-name", mergedThread.channelName)
        assertEquals("new-name", mergedThread.parentChannelName)

        val keptDm =
            InboxItem(
                key = "dm:dm-1",
                kind = InboxItemKind.DirectMessage,
                channelId = ChannelId("dm-1"),
                channelName = "Alice",
                channelKind = ConversationKind.DirectMessage,
                channelType = "dm",
            )
        val servedDm = keptDm.copy(channelName = "wrong-peer")
        assertEquals("Alice", keptDm.withServedChannelNames(servedDm).channelName)
    }

    @Test
    fun tasksDataStoreAndPresentationApplyChannelRenamed() = runTest {
        val entityStore = SharedChannelEntityStore()
        val dataStore = SharedTasksDataStore(scope = backgroundScope, channelEntityStore = entityStore)
        val ch1Task =
            TaskSummary(
                id = TaskId("t-1"),
                title = "Ship fix",
                status = TaskStatus.InProgress,
                taskNumber = 765,
                channelId = ChannelId("ch-1"),
                channelName = "old-name",
                updatedAtLabel = "now",
            )
        val ch2Task =
            TaskSummary(
                id = TaskId("t-2"),
                title = "Unrelated",
                status = TaskStatus.Todo,
                taskNumber = 12,
                channelId = ChannelId("ch-2"),
                channelName = "other",
                updatedAtLabel = "now",
            )
        dataStore.publishSnapshot(
            serverId = "server-1",
            scope = SharedTasksScope.Server,
            snapshot = TaskSnapshot(tasks = listOf(ch1Task, ch2Task), summaryCounts = emptyMap()),
        )
        dataStore.publishSnapshot(
            serverId = "server-1",
            scope = SharedTasksScope.Channel(ChannelId("ch-1")),
            snapshot = TaskSnapshot(tasks = listOf(ch1Task), summaryCounts = emptyMap()),
        )

        entityStore.applyPatch(
            serverId = ServerId("server-1"),
            channelId = ChannelId("ch-1"),
            patch = ChannelEntityPatch(name = "new-name"),
        )
        runCurrent()

        val serverTasks = dataStore.projection("server-1", SharedTasksScope.Server).tasks.associateBy { it.id.value }
        assertEquals("new-name", serverTasks["t-1"]?.channelName)
        assertEquals("other", serverTasks["t-2"]?.channelName)

        val channelSlice = dataStore.channelProjectionFlow("server-1", "ch-1", null).first()
        assertEquals("new-name", channelSlice.tasks.single().channelName)

        val presentation =
            TasksPresentationState(selectedChannelNames = setOf("old-name", "other"))
                .reduce(TasksPresentationIntent.RenameChannel(oldName = "old-name", newName = "new-name"))
        assertEquals(setOf("new-name", "other"), presentation.selectedChannelNames)
    }

    @Test
    fun homeSearchSavedStoreApplyChannelRenamedUpdatesSavedSearchAndCache() = runTest {
        val savedItem =
            InboxItem(
                key = "saved:m-1",
                kind = InboxItemKind.Channel,
                channelId = ChannelId("ch-1"),
                channelName = "old-name",
                channelKind = ConversationKind.Channel,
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
                parentChannelName = "old-name",
                parentChannelKind = ConversationKind.Channel,
                latestActivityMessageId = MessageId("m-2"),
            )
        val searchHit =
            InboxItem(
                key = "search:m-3",
                kind = InboxItemKind.Channel,
                channelId = ChannelId("ch-1"),
                channelName = "old-name",
                channelKind = ConversationKind.Channel,
                lastMessageId = MessageId("m-3"),
            )
        val savedRepo =
            object : SavedRepository {
                override suspend fun loadInitial(serverId: ServerId, limit: Int): DataResult<SavedSnapshot> =
                    DataResult.Content(
                        SavedSnapshot(
                            server = ServerSummary(serverId, "Raft"),
                            items = listOf(savedItem, savedThreadItem),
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
        val entityStore = SharedChannelEntityStore()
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
            serverId = ServerId("server-1"),
            channelId = ChannelId("ch-1"),
            patch = ChannelEntityPatch(name = "renamed-chan"),
        )
        runCurrent()

        assertEquals("renamed-chan", store.state.value.saved.items[0].channelName)
        assertEquals("renamed-chan", store.state.value.saved.items[1].parentChannelName)
        assertEquals("renamed-chan", store.state.value.search.items.single().channelName)
        assertEquals("renamed-chan", savedCache.read("server-1", "user-1")?.items?.firstOrNull()?.channelName)
        store.clear()
    }

    @Test
    fun artifactsHomeStoreSnapshotCacheAndSummaryStoreApplyChannelRenamed() = runTest {
        val wireCard =
            ArtifactCardWireDto(
                id = "art-1",
                url = "https://raft.test/a/art-1",
                title = "Spec",
                kind = "markdown",
                version = 1,
                pinned = false,
                latestVersion = 1,
                author = ArtifactActorWireDto(type = "user", id = "u-1", name = "artin", displayName = "Artin"),
                createdAt = "2026-04-01T00:00:00Z",
                updatedAt = "2026-04-01T00:00:00Z",
                commentCount = 0,
                home =
                    ArtifactHomeWireDto(
                        kind = "conversation",
                        conversation = ArtifactHomeConversationWireDto(id = "ch-1", name = "old-name", type = "channel"),
                    ),
            )
        val parsedSummary = assertNotNull(wireCard.toArtifactSummaryOrNull())
        val parsedHome = assertIs<ArtifactHome.Conversation>(parsedSummary.home)
        assertEquals("ch-1", parsedHome.channelId)
        assertEquals("old-name", parsedHome.name)

        val dmSummary =
            parsedSummary.copy(
                id = "art-dm",
                home = ArtifactHome.Conversation(name = "Alice", dm = true, peerDisplayName = "Alice", channelId = "dm-1"),
            )
        val rowChannel =
            ArtifactsHomeRow(
                summary = parsedSummary,
                author = ArtifactsHomeActor(type = "user", id = "u-1", name = "artin", displayName = "Artin"),
                openedAt = null,
                news = ArtifactsHomeNews(),
            )
        val rowDm = rowChannel.copy(summary = dmSummary)
        val entityStore = SharedChannelEntityStore()
        val snapshotCache = ArtifactsHomeSnapshotCache(channelEntityStore = entityStore)
        val fakeApi =
            object : ArtifactsHomeSource {
                override suspend fun page(
                    serverId: String,
                    query: ArtifactsHomeQuery,
                    cursor: String?,
                    priority: DataRequestPriority,
                ): ArtifactsHomeLoad<ArtifactsHomePage> =
                    ArtifactsHomeLoad.Ok(ArtifactsHomePage(rows = listOf(rowChannel, rowDm), nextCursor = null, counts = null))

                override suspend fun authors(serverId: String, q: String): ArtifactsHomeLoad<List<ArtifactsHomeActor>> =
                    ArtifactsHomeLoad.Ok(emptyList())

                override suspend fun conversations(serverId: String, q: String): ArtifactsHomeLoad<List<ArtifactsHomeConversation>> =
                    ArtifactsHomeLoad.Ok(
                        listOf(
                            ArtifactsHomeConversation(id = "ch-1", name = "old-name", type = "channel"),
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
        val homeStore =
            SharedArtifactsHomeStore(
                api = fakeApi,
                scope = CoroutineScope(StandardTestDispatcher(testScheduler)),
                channelEntityStore = entityStore,
                snapshotCache = snapshotCache,
                environmentIdProvider = { "https://api.raft.test" },
            )
        homeStore.dispatch(ArtifactsHomeIntent.Start(serverId = "s-1", readerId = "u-1"))
        homeStore.dispatch(ArtifactsHomeIntent.OpenChoices(ArtifactsHomeChoiceKind.Conversation))
        advanceUntilIdle()

        val targetChannel = ArtifactLinkTarget(id = "art-1")
        val targetDm = ArtifactLinkTarget(id = "art-dm")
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
                                artifactSummaryKey("s-1", targetChannel) to
                                    ArtifactSummaryEntry(ArtifactSummaryAnswer.Ok(parsedSummary), expiresAtMillis = 60_000L),
                                artifactSummaryKey("s-1", targetDm) to
                                    ArtifactSummaryEntry(ArtifactSummaryAnswer.Ok(dmSummary), expiresAtMillis = 60_000L),
                            )
                    ),
                channelEntityStore = entityStore,
            )

        entityStore.applyPatch(
            serverId = ServerId("s-1"),
            channelId = ChannelId("ch-1"),
            patch = ChannelEntityPatch(name = "#new-name"),
        )
        advanceUntilIdle()

        val updatedRowHome = assertIs<ArtifactHome.Conversation>(homeStore.state.value.rows!!.first().summary.home)
        assertEquals("new-name", updatedRowHome.name)
        val dmRowHome = assertIs<ArtifactHome.Conversation>(homeStore.state.value.rows!![1].summary.home)
        assertEquals("Alice", dmRowHome.name)
        assertEquals("new-name", homeStore.state.value.conversationChoices.conversations.first().name)

        val cacheKey =
            assertNotNull(
                artifactsHomeSnapshotCacheKey("https://api.raft.test", "u-1", "s-1", ArtifactsHomeQuery())
            )
        val cachedHome = assertIs<ArtifactHome.Conversation>(snapshotCache.peek(cacheKey)!!.rows.first().summary.home)
        assertEquals("new-name", cachedHome.name)

        val updatedSummaryEntry = summaryStore.state.value.entries[artifactSummaryKey("s-1", targetChannel)]!!
        val updatedSummaryHome =
            assertIs<ArtifactHome.Conversation>(assertIs<ArtifactSummaryAnswer.Ok>(updatedSummaryEntry.answer).summary.home)
        assertEquals("new-name", updatedSummaryHome.name)
        assertEquals(Long.MIN_VALUE, updatedSummaryEntry.expiresAtMillis)
        homeStore.clear()
    }

    @Test
    fun syncChangesRouterEmitsChannelProfileRowsForNonDmChannelUpserts() = runTest {
        val captured = mutableListOf<Pair<String, List<RaftSyncChannelProfileUpdate>>>()
        val targets =
            object : RaftSyncStoreTargets {
                override fun rosterServer(serverId: String): ServerSummary? = null
                override suspend fun supersedeRosterLoad(serverId: String, reason: String) = Unit
                override fun machineNames(serverId: String): Map<String, String> = emptyMap()
                override suspend fun applyRosterRows(
                    serverId: String,
                    upserts: List<MemberProfile>,
                    deletes: List<Pair<MemberId, MemberKind>>,
                ) = Unit

                override suspend fun applyMachineRows(
                    serverId: String,
                    upserts: List<ComputerSummary>,
                    deletes: Set<String>,
                ) = Unit

                override suspend fun applyChannelProfileRows(
                    serverId: String,
                    updates: List<RaftSyncChannelProfileUpdate>,
                ) {
                    captured += serverId to updates
                }

                override fun refreshHome(serverId: String, reason: String) = Unit
                override fun refreshActivity(serverId: String, reason: String) = Unit
                override suspend fun applyRemoteDone(
                    serverId: String,
                    channelId: String,
                    doneFrontierSeq: String?,
                ): ActivityRemoteDoneOutcome = ActivityRemoteDoneOutcome.CannotTell

                override suspend fun refreshChannelMembers(
                    serverId: String,
                    channelIds: Set<String>?,
                    reason: String,
                ): RaftSyncChannelMembersRefreshResult = RaftSyncChannelMembersRefreshResult.AllSucceeded

                override suspend fun reloadRoster(serverId: String, reason: String): RaftSyncSnapshotRead =
                    RaftSyncSnapshotRead.Taken

                override suspend fun reloadMachines(serverId: String, reason: String): RaftSyncSnapshotRead =
                    RaftSyncSnapshotRead.Taken

                override suspend fun applyMessageRows(serverId: String, messages: List<Message>) = Unit
            }
        val router = RaftSyncChangesStoreRouter(targets, RaftSyncReloadLedger())
        val page =
            assertNotNull(
                parseSyncChangesPage(
                    syncChangesBody(
                        "c1.10.1",
                        changes =
                            listOf(
                                syncUpsert(
                                    1,
                                    "channel",
                                    "ch-1",
                                    """{"id":"ch-1","type":"channel","name":"renamed-from-sync","description":"Sync desc"}""",
                                ),
                                syncUpsert(
                                    2,
                                    "channel",
                                    "dm-1",
                                    """{"id":"dm-1","type":"dm","name":"Alice"}""",
                                ),
                            ),
                    )
                )
            )
        router.apply(syncTestScope, page.changes.toSyncApplyPlan())

        assertEquals(1, captured.size)
        assertEquals("server-1", captured.single().first)
        assertEquals(
            listOf(
                RaftSyncChannelProfileUpdate(
                    channelId = ChannelId("ch-1"),
                    name = "renamed-from-sync",
                    description = "Sync desc",
                    updateDescription = true,
                    channelType = "channel",
                )
            ),
            captured.single().second,
        )
    }

    @Test
    fun channelUpdatedDecodesChannelTypeAndVisitorVisibleAndSkipsDmType() {
        val mapper = RealtimeEventMapper()
        val publicWithVisitor =
            assertIs<RealtimeRefreshRequired>(
                mapper.map(
                    RealtimeSocketEvents.ChannelUpdated,
                    """
                    {
                      "channel": {
                        "id": "ch-1",
                        "serverId": "srv-1",
                        "type": "channel",
                        "visitorVisible": true
                      }
                    }
                    """.trimIndent()
                )
            )
        assertEquals("channel", publicWithVisitor.channelType)
        assertEquals(true, publicWithVisitor.channelGuestVisible)
        assertNull(publicWithVisitor.channelName)

        val privateFallbackGuestVisible =
            assertIs<RealtimeRefreshRequired>(
                mapper.map(
                    RealtimeSocketEvents.ChannelUpdated,
                    """
                    {
                      "channel": {
                        "id": "ch-1",
                        "serverId": "srv-1",
                        "type": "private",
                        "guestVisible": false
                      }
                    }
                    """.trimIndent()
                )
            )
        assertEquals("private", privateFallbackGuestVisible.channelType)
        assertEquals(false, privateFallbackGuestVisible.channelGuestVisible)

        val dmRow =
            assertIs<RealtimeRefreshRequired>(
                mapper.map(
                    RealtimeSocketEvents.ChannelUpdated,
                    """{"channel":{"id":"dm-1","serverId":"srv-1","type":"dm"}}"""
                )
            )
        assertNull(dmRow.channelType)
        assertNull(dmRow.channelGuestVisible)
    }

    @Test
    fun identityHubOverlaysCanonicalVisibilityOverCanonicalAndCandidateAndClearsGuestVisibleOnPrivate() {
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
        val privateChannel =
            SharedConversationDirectoryProjection(
                serverId = "server-1",
                canonicalChannelId = "ch-1",
                aliases = setOf("ch-1"),
                conversationKind = ConversationKind.Channel,
                surfaceKind = RaftThreadSurfaceKind.Channel,
                channelKind = "private",
                title = "secret-room",
                guestVisible = false,
            )
        val dm =
            SharedConversationDirectoryProjection(
                serverId = "server-1",
                canonicalChannelId = "dm-1",
                aliases = setOf("dm-1"),
                conversationKind = ConversationKind.DirectMessage,
                surfaceKind = RaftThreadSurfaceKind.DirectMessage,
                channelKind = "dm",
                title = "Alice",
            )
        hub.publishCandidate(
            authority = authority,
            revision = 1L,
            next = listOf(privateChannel, dm).toSharedConversationDirectoryState(),
        )
        // Canonical entry shadows candidate; canonical entity store overlay must take precedence.
        hub.publishCanonical(authority = authority, projection = privateChannel)
        hub.publishCanonical(authority = authority, projection = dm)

        entityStore.applyPatch(
            serverId = ServerId("server-1"),
            channelId = ChannelId("ch-1"),
            patch = ChannelEntityPatch(channelType = "channel", visitorVisible = true),
        )
        val madePublic = assertNotNull(hub.resolveProjection(ServerId("server-1"), "ch-1"))
        assertEquals("channel", madePublic.channelKind)
        assertEquals(ConversationKind.Channel, madePublic.conversationKind)
        assertEquals("secret-room", madePublic.title)
        assertTrue(madePublic.guestVisible)

        // Making non-#all private clears guestVisible even when guestVisible is omitted.
        entityStore.applyPatch(
            serverId = ServerId("server-1"),
            channelId = ChannelId("ch-1"),
            patch = ChannelEntityPatch(channelType = "private"),
        )
        val madePrivate = assertNotNull(hub.resolveProjection(ServerId("server-1"), "ch-1"))
        assertEquals("private", madePrivate.channelKind)
        assertFalse(madePrivate.guestVisible)

        entityStore.applyPatch(
            serverId = ServerId("server-1"),
            channelId = ChannelId("dm-1"),
            patch = ChannelEntityPatch(channelType = "channel"),
        )
        assertEquals("dm", hub.resolveProjection(ServerId("server-1"), "dm-1")?.channelKind)
    }

    @Test
    fun homeSnapshotWithChannelProfileUpdatesVisibilityAndVisitorVisible() {
        val initial =
            HomeSnapshot(
                server = ServerSummary(ServerId("server-1"), "Raft"),
                currentMember =
                    MemberProfile(
                        id = MemberId("user-1"),
                        displayName = "Artin",
                        handle = "artin",
                        kind = MemberKind.Human,
                    ),
                channels =
                    listOf(
                        HomeChannelRow(
                            threadId = ThreadId("ch-1"),
                            channelId = ChannelId("ch-1"),
                            kind = ConversationKind.Channel,
                            channelType = "private",
                            name = "secret",
                            guestVisible = false,
                        )
                    ),
                directMessages = emptyList(),
                unreadTotal = 0,
            )

        val madePublic = initial.withChannelProfile(ChannelId("ch-1"), channelType = "channel")
        assertEquals("channel", madePublic.channels.single().channelType)
        assertEquals("secret", madePublic.channels.single().name)
        assertFalse(madePublic.channels.single().guestVisible)

        val visitorOn = madePublic.withChannelProfile(ChannelId("ch-1"), guestVisible = true)
        assertEquals("channel", visitorOn.channels.single().channelType)
        assertTrue(visitorOn.channels.single().guestVisible)

        val backToPrivate = visitorOn.withChannelProfile(ChannelId("ch-1"), channelType = "private")
        assertEquals("private", backToPrivate.channels.single().channelType)
        assertFalse(backToPrivate.channels.single().guestVisible)
    }

    @Test
    fun channelVisibilityMetadataPropagatesAcrossActivityPinsTasksSavedArtifactsAndSyncRouter() = runTest {
        val channelRow =
            InboxItem(
                key = "channel:ch-1",
                kind = InboxItemKind.Channel,
                channelId = ChannelId("ch-1"),
                channelName = "secret",
                channelKind = ConversationKind.Channel,
                channelType = "private",
                unreadCount = 1,
                latestActivitySeq = "10",
            )
        val threadRow =
            InboxItem(
                key = threadPinKey("th-1"),
                kind = InboxItemKind.Thread,
                channelId = ChannelId("th-1"),
                channelName = "secret",
                channelKind = ConversationKind.Thread,
                channelType = "thread",
                threadChannelId = ChannelId("th-1"),
                parentChannelId = ChannelId("ch-1"),
                parentChannelName = "secret",
                parentChannelKind = ConversationKind.Channel,
                parentChannelType = "private",
                parentMessageId = MessageId("msg-1"),
                unreadCount = 1,
                latestActivitySeq = "12",
            )
        val dmRow =
            InboxItem(
                key = "dm:dm-1",
                kind = InboxItemKind.DirectMessage,
                channelId = ChannelId("dm-1"),
                channelName = "Alice",
                channelKind = ConversationKind.DirectMessage,
                channelType = "dm",
                unreadCount = 1,
                latestActivitySeq = "15",
            )
        // Served metadata carries channelType onto kept rows without touching DM.
        assertEquals("channel", channelRow.withServedChannelNames(channelRow.copy(channelType = "channel")).channelType)
        assertEquals("channel", threadRow.withServedChannelNames(threadRow.copy(parentChannelType = "channel")).parentChannelType)
        assertEquals("dm", dmRow.withServedChannelNames(dmRow.copy(channelType = "channel")).channelType)

        val listedChannelPin =
            ActivityPinRow(
                key = "channel:ch-1",
                item = channelRow.copy(unreadCount = 0),
                placeholder = true,
                place =
                    ActivityPinPlace(
                        kind = "channel",
                        channelId = "ch-1",
                        channelName = "secret",
                        channelType = "private",
                    ),
            )
        val unlistedTaskPin =
            ActivityPinRow(
                key = threadPinKey("task-conv-unlisted"),
                item =
                    threadRow.copy(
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
                        parentChannelName = "secret",
                        parentChannelType = "private",
                        taskNumber = 9,
                    ),
            )
        val pinsRepo =
            object : ActivityPinsRepository {
                override suspend fun listPins(serverId: ServerId, priority: DataRequestPriority): DataResult<List<ActivityPinRow>> =
                    DataResult.Content(listOf(listedChannelPin, unlistedTaskPin))
                override suspend fun pin(serverId: ServerId, ref: ActivityPinRef): DataResult<Unit> = DataResult.Content(Unit)
                override suspend fun unpin(serverId: ServerId, ref: ActivityPinRef): DataResult<Unit> = DataResult.Content(Unit)
                override suspend fun reorder(serverId: ServerId, pins: List<ActivityPinRef>): DataResult<Unit> = DataResult.Content(Unit)
            }
        val entityStore = SharedChannelEntityStore()
        val pinsStore =
            SharedActivityPinsStore(
                repository = pinsRepo,
                scope = backgroundScope,
                channelEntityStore = entityStore,
            )
        pinsStore.loadNow("server-1")
        val activityRepo = FakeInboxRepository(initialSnapshots = listOf(snapshot(listOf(channelRow, threadRow, dmRow))))
        val activityStore =
            activityStore(
                scope = backgroundScope,
                inboxRepository = activityRepo,
                activityPinsStore = pinsStore,
                channelEntityStore = entityStore,
            )
        activityStore.dispatch(SharedActivityIntent.LoadInitial)
        // Tasks (backed by the same SharedChannelEntityStore, loaded before the patch so live reactive propagation is verified)
        val tasksStore = SharedTasksDataStore(scope = backgroundScope, channelEntityStore = entityStore)
        val task =
            TaskSummary(
                id = TaskId("t-1"),
                title = "Fix visibility",
                status = TaskStatus.InProgress,
                taskNumber = 775,
                channelId = ChannelId("ch-1"),
                channelName = "secret",
                channelType = "private",
                updatedAtLabel = "now",
            )
        tasksStore.publishSnapshot("server-1", SharedTasksScope.Server, TaskSnapshot(tasks = listOf(task), summaryCounts = emptyMap()))
        runCurrent()
        assertEquals("private", tasksStore.projection("server-1", SharedTasksScope.Server).tasks.single().channelType)

        entityStore.applyPatch(
            serverId = ServerId("server-1"),
            channelId = ChannelId("ch-1"),
            patch = ChannelEntityPatch(channelType = "channel"),
        )
        runCurrent()

        val activityItems = activityStore.state.value.snapshot!!.items.associateBy { it.key }
        assertEquals("channel", activityItems["channel:ch-1"]?.channelType)
        assertEquals("thread", activityItems[threadPinKey("th-1")]?.channelType)
        assertEquals("channel", activityItems[threadPinKey("th-1")]?.parentChannelType)
        assertEquals("dm", activityItems["dm:dm-1"]?.channelType)
        val pinsByKey = pinsStore.state.value.pins.associateBy { it.key }
        assertEquals("channel", pinsByKey["channel:ch-1"]?.item?.channelType)
        assertEquals("channel", pinsByKey[threadPinKey("task-conv-unlisted")]?.item?.parentChannelType)
        assertEquals("channel", pinsByKey[threadPinKey("task-conv-unlisted")]?.place?.parentChannelType)
        assertEquals("channel", tasksStore.projection("server-1", SharedTasksScope.Server).tasks.single().channelType)

        // Artifacts Home & Summary cache
        val privateArtifact =
            ArtifactSummary(
                id = "art-priv",
                title = "Spec",
                description = null,
                kind = ArtifactKind.Markdown,
                version = 1,
                pinned = false,
                latestVersion = 1,
                home = ArtifactHome.Conversation(name = "secret", dm = false, private = true, channelId = "ch-1"),
            )
        val artifactsEntityStore = SharedChannelEntityStore()
        val artifactsCache = ArtifactsHomeSnapshotCache(channelEntityStore = artifactsEntityStore)
        val row =
            ArtifactsHomeRow(
                summary = privateArtifact,
                author = ArtifactsHomeActor(type = "user", id = "u-1", name = "artin", displayName = "Artin"),
                openedAt = null,
                news = ArtifactsHomeNews(),
            )
        val artifactsStore =
            SharedArtifactsHomeStore(
                api =
                    object : ArtifactsHomeSource {
                        override suspend fun page(
                            serverId: String,
                            query: ArtifactsHomeQuery,
                            cursor: String?,
                            priority: DataRequestPriority,
                        ): ArtifactsHomeLoad<ArtifactsHomePage> =
                            ArtifactsHomeLoad.Ok(ArtifactsHomePage(rows = listOf(row), nextCursor = null, counts = null))
                        override suspend fun authors(serverId: String, q: String): ArtifactsHomeLoad<List<ArtifactsHomeActor>> =
                            ArtifactsHomeLoad.Ok(emptyList())
                        override suspend fun conversations(serverId: String, q: String): ArtifactsHomeLoad<List<ArtifactsHomeConversation>> =
                            ArtifactsHomeLoad.Ok(listOf(ArtifactsHomeConversation(id = "ch-1", name = "secret", type = "private")))
                        override suspend fun setSettled(serverId: String, artifactId: String, settled: Boolean): ArtifactsHomeLoad<ArtifactsHomeSettlement> =
                            ArtifactsHomeLoad.Ok(ArtifactsHomeSettlement(null))
                        override suspend fun setFollowing(serverId: String, artifactId: String, following: Boolean): ArtifactsHomeLoad<Boolean> =
                            ArtifactsHomeLoad.Ok(following)
                    },
                scope = CoroutineScope(StandardTestDispatcher(testScheduler)),
                channelEntityStore = artifactsEntityStore,
                snapshotCache = artifactsCache,
                environmentIdProvider = { "https://api.raft.test" },
            )
        artifactsStore.dispatch(ArtifactsHomeIntent.Start(serverId = "s-1", readerId = "u-1"))
        artifactsStore.dispatch(ArtifactsHomeIntent.OpenChoices(ArtifactsHomeChoiceKind.Conversation))
        advanceUntilIdle()

        artifactsEntityStore.applyPatch(
            serverId = ServerId("s-1"),
            channelId = ChannelId("ch-1"),
            patch = ChannelEntityPatch(channelType = "channel"),
        )
        advanceUntilIdle()
        val updatedArtifactHome = assertIs<ArtifactHome.Conversation>(artifactsStore.state.value.rows!!.single().summary.home)
        assertFalse(updatedArtifactHome.private)
        assertEquals("channel", artifactsStore.state.value.conversationChoices.conversations.single().type)
        artifactsStore.clear()

        // SyncChangesStoreRouter emits visibility-only upsert rows with visitorVisible.
        val captured = mutableListOf<List<RaftSyncChannelProfileUpdate>>()
        val router =
            RaftSyncChangesStoreRouter(
                object : RaftSyncStoreTargets {
                    override fun rosterServer(serverId: String): ServerSummary? = null
                    override suspend fun supersedeRosterLoad(serverId: String, reason: String) = Unit
                    override fun machineNames(serverId: String): Map<String, String> = emptyMap()
                    override suspend fun applyRosterRows(serverId: String, upserts: List<MemberProfile>, deletes: List<Pair<MemberId, MemberKind>>) = Unit
                    override suspend fun applyMachineRows(serverId: String, upserts: List<ComputerSummary>, deletes: Set<String>) = Unit
                    override suspend fun applyChannelProfileRows(serverId: String, updates: List<RaftSyncChannelProfileUpdate>) {
                        captured += updates
                    }
                    override fun refreshHome(serverId: String, reason: String) = Unit
                    override fun refreshActivity(serverId: String, reason: String) = Unit
                    override suspend fun applyRemoteDone(serverId: String, channelId: String, doneFrontierSeq: String?): ActivityRemoteDoneOutcome =
                        ActivityRemoteDoneOutcome.CannotTell
                    override suspend fun refreshChannelMembers(serverId: String, channelIds: Set<String>?, reason: String): RaftSyncChannelMembersRefreshResult =
                        RaftSyncChannelMembersRefreshResult.AllSucceeded
                    override suspend fun reloadRoster(serverId: String, reason: String): RaftSyncSnapshotRead = RaftSyncSnapshotRead.Taken
                    override suspend fun reloadMachines(serverId: String, reason: String): RaftSyncSnapshotRead = RaftSyncSnapshotRead.Taken
                    override suspend fun applyMessageRows(serverId: String, messages: List<Message>) = Unit
                },
                RaftSyncReloadLedger(),
            )
        val syncPage =
            assertNotNull(
                parseSyncChangesPage(
                    syncChangesBody(
                        "c1.11.1",
                        changes =
                            listOf(
                                syncUpsert(
                                    1,
                                    "channel",
                                    "ch-1",
                                    """{"id":"ch-1","type":"channel","visitorVisible":true}""",
                                ),
                            ),
                    )
                )
            )
        router.apply(syncTestScope, syncPage.changes.toSyncApplyPlan())
        assertEquals(
            listOf(
                RaftSyncChannelProfileUpdate(
                    channelId = ChannelId("ch-1"),
                    channelType = "channel",
                    guestVisible = true,
                )
            ),
            captured.single(),
        )
    }
}
