package build.raft.app.data

import build.raft.app.model.ChannelId
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MessageId
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * End-to-end tests for `saved_message` incremental sync on `GET /api/sync/changes` and batch
 * hydration `GET /api/channels/saved?ids=...` (`#raft-architecture:#84`, `botiverse/slock#19179`).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SyncChangesSavedMessagesTest {
    // ---- Wire contract & parser -----------------------------------------------------------------

    @Test
    fun parsesSavedMessageUpsertDeleteAndSavedReset() {
        val page =
            parseSyncChangesPage(
                syncChangesBody(
                    cursor = "c1.12.900",
                    changes =
                        listOf(
                            syncSavedMessageUpsert(
                                seq = 10,
                                messageId = "m-1",
                                channelId = "ch-1",
                                savedAt = "2026-12-15T10:00:00.000Z",
                            ),
                            syncSavedMessageDelete(seq = 11, messageId = "m-2"),
                        ),
                    savedReset = """{"reason":"access_lost","snapshots":["saved"]}""",
                )
            )!!
        assertEquals("c1.12.900", page.cursor)
        assertEquals(
            RaftSyncChange.SavedMessageUpsert(
                seq = 10,
                id = "m-1",
                row = RaftSyncSavedMessageRow("m-1", "ch-1", "2026-12-15T10:00:00.000Z"),
            ),
            page.changes[0],
        )
        assertEquals(RaftSyncChange.SavedMessageDelete(seq = 11, id = "m-2"), page.changes[1])
        assertEquals(RaftSyncSavedReset(reason = "access_lost", snapshots = listOf("saved")), page.savedReset)
        assertEquals(0, page.skippedUnknownEntities)
    }

    @Test
    fun preservesBackwardCompatibilityWithoutSavedResetOrCapability() {
        val olderPage = parseSyncChangesPage(syncChangesBody("c1.1.1", changes = listOf(syncStale(1, "ch-1", null))))!!
        assertNull(olderPage.savedReset)
        assertEquals(1, olderPage.changes.size)

        val nullSavedReset = parseSyncChangesPage(syncChangesBody("c1.1.1", savedReset = "null"))!!
        assertNull(nullSavedReset.savedReset)

        assertEquals(
            "inbox_row,saved_message",
            syncChangesCapabilitiesQuery(setOf(SYNC_CAPABILITY_INBOX_ROW, SYNC_CAPABILITY_SAVED_MESSAGE)),
        )
    }

    @Test
    fun rejectsMalformedSavedMessageUpsertsAndReportsUnknownOpOrResetReason() {
        listOf(
            """{"seq":1,"entity":"saved_message","id":"m-1","op":"upsert"}""",
            """{"seq":1,"entity":"saved_message","id":"m-1","op":"upsert","row":{"messageId":"m-1","channelId":"ch-1"}}""",
            """{"seq":1,"entity":"saved_message","id":"m-1","op":"upsert","row":{"messageId":"m-other","channelId":"ch-1","savedAt":"2026-12-15T10:00:00.000Z"}}""",
        ).forEach { bad ->
            assertNull(parseSyncChangesPage(syncChangesBody("c1.1.1", changes = listOf(bad))), bad)
        }

        val diagnostics = mutableListOf<String>()
        val page =
            parseSyncChangesPage(
                syncChangesBody(
                    cursor = "c1.2.1",
                    changes = listOf("""{"seq":2,"entity":"saved_message","id":"m-1","op":"reorder"}"""),
                    savedReset = """{"reason":"future_reason","snapshots":["saved"]}""",
                ),
                diagnostics = diagnostics::add,
            )!!
        assertEquals(RaftSyncChange.Resnapshot(2, "saved_message", "reorder", emptySet()), page.changes.single())
        assertEquals(RaftSyncSavedReset(reason = "future_reason", snapshots = listOf("saved")), page.savedReset)
        assertEquals(2, diagnostics.size)
    }

    // ---- Plan coalescing ------------------------------------------------------------------------

    @Test
    fun planCoalescesSavedMessageChangesByIdInSeqOrderAndClearsOnServerRemoved() {
        val changes =
            parseSyncChangesPage(
                syncChangesBody(
                    cursor = "c1.9.1",
                    changes =
                        listOf(
                            syncSavedMessageUpsert(5, "m-1", "ch-1", "2026-12-15T10:00:00.000Z"),
                            syncSavedMessageDelete(3, "m-2"),
                            syncSavedMessageDelete(8, "m-1"),
                            syncSavedMessageUpsert(7, "m-3", "ch-2", "2026-12-15T10:02:00.000Z"),
                        ),
                )
            )!!.changes
        val plan = changes.toSyncApplyPlan(savedReset = RaftSyncSavedReset("access_lost", listOf("saved")))
        assertFalse(plan.isEmpty)
        assertEquals(
            listOf(3L to "m-2", 7L to "m-3", 8L to "m-1"),
            plan.savedMessageChanges.map { it.seq to it.id },
        )
        assertIs<RaftSyncChange.SavedMessageDelete>(plan.savedMessageChanges[2])
        assertEquals("access_lost", plan.savedReset?.reason)

        val afterServerRemoved =
            (changes + RaftSyncChange.ScopeRemoved(9, RaftSyncScopeKind.Server, "server-1"))
                .toSyncApplyPlan(savedReset = RaftSyncSavedReset("access_lost", listOf("saved")))
        assertTrue(afterServerRemoved.savedMessageChanges.isEmpty())
        assertNull(afterServerRemoved.savedReset)
    }

    // ---- Engine & router dispatch ---------------------------------------------------------------

    @Test
    fun engineAndRouterDispatchSavedChangesSavedResetAndFullReset() = runTest {
        val cursors = RaftSyncCursorStore(SyncTestPreferences())
        cursors.write(syncTestScope, "c1.1.1")
        val targets = RecordingSavedSyncTargets()
        val router = RaftSyncChangesStoreRouter(targets)
        val api =
            ScriptedSyncChangesApi(
                syncPage(
                    syncChangesBody(
                        cursor = "c1.5.1",
                        changes =
                            listOf(
                                syncSavedMessageUpsert(4, "m-1", "ch-1", "2026-12-15T10:00:00.000Z"),
                                syncSavedMessageDelete(5, "m-2"),
                            ),
                        savedReset = """{"reason":"access_lost","snapshots":["saved"]}""",
                    )
                ),
                syncPage(
                    syncChangesBody(
                        cursor = "c1.9.1",
                        reset = """{"reason":"too_old","snapshots":["channels"]}""",
                    )
                ),
            )
        val engine = RaftSyncChangesEngine(api = api, cursors = cursors, sink = router)

        val first = assertIs<RaftSyncPullResult.Synced>(engine.pull(syncTestScope, "test"))
        assertEquals("access_lost", first.savedResetReason)
        assertEquals("c1.5.1", cursors.read(syncTestScope))
        assertEquals(1, targets.savedApplyCalls.size)
        val (serverId, changes, savedReset) = targets.savedApplyCalls.single()
        assertEquals("server-1", serverId)
        assertEquals(listOf("m-1", "m-2"), changes.map { it.id })
        assertEquals(RaftSyncSavedReset("access_lost", listOf("saved")), savedReset)
        assertTrue(targets.savedFullResets.isEmpty())

        val second = assertIs<RaftSyncPullResult.Synced>(engine.pull(syncTestScope, "test"))
        assertEquals("too_old", second.resetReason)
        assertEquals(listOf("server-1"), targets.savedFullResets)
    }

    @Test
    fun engineRoutesSavedResetEvenWhenChangesArrayIsEmpty() = runTest {
        val cursors = RaftSyncCursorStore(SyncTestPreferences())
        cursors.write(syncTestScope, "c1.1.1")
        val targets = RecordingSavedSyncTargets()
        val router = RaftSyncChangesStoreRouter(targets)
        val api =
            ScriptedSyncChangesApi(
                syncPage(
                    syncChangesBody(
                        cursor = "c1.2.1",
                        changes = emptyList(),
                        savedReset = """{"reason":"access_lost","snapshots":["saved"]}""",
                    )
                )
            )
        val engine = RaftSyncChangesEngine(api = api, cursors = cursors, sink = router)
        val result = assertIs<RaftSyncPullResult.Synced>(engine.pull(syncTestScope, "test"))
        assertEquals("access_lost", result.savedResetReason)
        assertEquals(1, targets.savedApplyCalls.size)
        assertTrue(targets.savedApplyCalls.single().second.isEmpty())
        assertEquals("access_lost", targets.savedApplyCalls.single().third?.reason)
    }

    // ---- Batch hydration API (GET channels/saved?ids=...) ---------------------------------------

    @Test
    fun realSavedRepositoryLoadByIdsDedupsCapsAt50AndParsesSavedEntries() = runTest {
        val recordedQueries = mutableListOf<List<Pair<String, String>>>()
        val recordedPaths = mutableListOf<String>()
        val network =
            object : RaftNetworkClient {
                override suspend fun request(
                    priority: DataRequestPriority,
                    path: String,
                    method: String,
                    query: List<Pair<String, String>>,
                    serverIdOverride: ServerId?,
                    bodyText: String?,
                ): HomeNetworkResponse {
                    recordedPaths += path
                    recordedQueries += query
                    return HomeNetworkResponse(
                        code = 200,
                        bodyText =
                            """{"saved":[{"messageId":"m-2","channelId":"ch-2","channelName":"dev","channelType":"channel","content":"Hydrated body","senderType":"user","senderId":"u-2","senderName":"Bob","createdAt":"2026-12-15T10:01:00.000Z","savedAt":"2026-12-15T10:05:00.000Z"}]}""",
                    )
                }
            }
        val repository = RealSavedRepository(InMemoryRaftAuthSessionStore(testSession()), network)

        // Empty list short-circuits without network.
        val empty = repository.loadByIds(ServerId("server-1"), listOf(" ", ""))
        assertEquals(DataResult.Content(emptyList()), empty)
        assertTrue(recordedPaths.isEmpty())

        // 60 IDs with duplicates and whitespace are deduped and capped at SAVED_MESSAGE_IDS_MAX (50).
        val requested = listOf(" m-2 ", "m-2") + (1..60).map { "m-$it" }
        val result = repository.loadByIds(ServerId("server-1"), requested)
        val content = assertIs<DataResult.Content<List<InboxItem>>>(result)
        assertEquals(listOf("channels/saved"), recordedPaths)
        val query = recordedQueries.single()
        assertEquals(listOf("ids"), query.map { it.first })
        val sentIds = query.single().second.split(",")
        assertEquals(SAVED_MESSAGE_IDS_MAX, sentIds.size)
        assertEquals("m-2", sentIds.first())
        assertEquals(1, content.data.size)
        assertEquals("saved:m-2", content.data.single().key)
        assertEquals("2026-12-15T10:05:00.000Z", content.data.single().savedAt)
        assertEquals("Hydrated body", content.data.single().lastMessagePreview)
    }

    // ---- SharedHomeSearchSavedStore incremental sync + hydration + resets -----------------------

    @Test
    fun storeAppliesIncrementalUpsertHydrationAskedNotReturnedDeleteAndResets() = runTest {
        val m1 = savedRowWithTime("m-1", "ch-1", "2026-12-15T10:00:00.000Z", "First saved")
        val m2 = savedRowWithTime("m-2", "ch-1", "2026-12-15T10:05:00.000Z", "Second saved")
        val m3 = savedRowWithTime("m-3", "ch-2", "2026-12-15T10:03:00.000Z", "Middle saved")
        val mReset = savedRowWithTime("m-reset", "ch-3", "2026-12-15T10:10:00.000Z", "After reset")

        val repo = ScriptedHydratingSavedRepository(initialSnapshots = ArrayDeque(listOf(listOf(m1), listOf(mReset), listOf(mReset))))
        repo.byIdResponses["m-2"] = m2
        repo.byIdResponses["m-3"] = m3
        // m-aged is intentionally NOT in byIdResponses -> asked-not-returned must delete it!

        val auth = InMemoryRaftAuthSessionStore(testSession())
        val store =
            SharedHomeSearchSavedStore(
                authStore = auth,
                savedRepository = repo,
                searchRepository = EmptySearchRepository,
                scope = this,
            )

        // Before snapshot loads, localSavedMessageIdsOrNull returns null (fallback to /saved/check).
        assertNull(store.localSavedMessageIdsOrNull(ServerId("server-1"), "user-1"))

        // 1. Open Saved -> loads initial snapshot [m-1] with hasMore = false.
        store.dispatch(SharedHomeSearchSavedIntent.OpenSaved)
        advanceUntilIdle()
        assertEquals(1, repo.loadInitialCalls)
        assertEquals(listOf("saved:m-1"), store.state.value.saved.items.map { it.key })
        assertEquals(1, store.state.value.saved.totalCount)
        assertEquals(setOf("m-1"), store.localSavedMessageIdsOrNull(ServerId("server-1"), "user-1"))

        // 2. Incremental upsert of m-2 (newest), m-3 (middle), and m-aged (aged out -> omitted by ?ids=).
        store.applySavedSyncChanges(
            serverId = "server-1",
            changes =
                listOf(
                    RaftSyncChange.SavedMessageUpsert(10, "m-3", RaftSyncSavedMessageRow("m-3", "ch-2", "2026-12-15T10:03:00.000Z")),
                    RaftSyncChange.SavedMessageUpsert(11, "m-2", RaftSyncSavedMessageRow("m-2", "ch-1", "2026-12-15T10:05:00.000Z")),
                    RaftSyncChange.SavedMessageUpsert(12, "m-aged", RaftSyncSavedMessageRow("m-aged", "ch-9", "2026-09-01T10:00:00.000Z")),
                ),
            savedReset = null,
        )
        advanceUntilIdle()

        // No full-page reload happened: hydrated via ?ids= in canonical order!
        assertEquals(1, repo.loadInitialCalls)
        assertEquals(listOf(listOf("m-2", "m-3", "m-aged")), repo.loadByIdsCalls)
        // Canonical order: savedAt DESC (m-2 @ 10:05, m-3 @ 10:03, m-1 @ 10:00); m-aged deleted!
        assertEquals(listOf("saved:m-2", "saved:m-3", "saved:m-1"), store.state.value.saved.items.map { it.key })
        assertEquals(3, store.state.value.saved.totalCount)
        assertEquals(setOf("m-1", "m-2", "m-3"), store.localSavedMessageIdsOrNull(ServerId("server-1"), "user-1"))

        // 3. Incremental delete of m-3 removes it immediately and updates totalCount without network call.
        store.applySavedSyncChanges(
            serverId = "server-1",
            changes = listOf(RaftSyncChange.SavedMessageDelete(13, "m-3")),
            savedReset = null,
        )
        advanceUntilIdle()
        assertEquals(1, repo.loadInitialCalls)
        assertEquals(listOf("saved:m-2", "saved:m-1"), store.state.value.saved.items.map { it.key })
        assertEquals(2, store.state.value.saved.totalCount)
        assertEquals(setOf("m-1", "m-2"), store.localSavedMessageIdsOrNull(ServerId("server-1"), "user-1"))

        // 4. savedReset (access_lost) marks needsSnapshot and triggers snapshot reload.
        store.applySavedSyncChanges(
            serverId = "server-1",
            changes = emptyList(),
            savedReset = RaftSyncSavedReset("access_lost", listOf("saved")),
        )
        assertNull(store.localSavedMessageIdsOrNull(ServerId("server-1"), "user-1"))
        advanceUntilIdle()
        assertEquals(2, repo.loadInitialCalls)
        assertEquals(listOf("saved:m-reset"), store.state.value.saved.items.map { it.key })
        assertEquals(1, store.state.value.saved.totalCount)
        assertEquals(setOf("m-reset"), store.localSavedMessageIdsOrNull(ServerId("server-1"), "user-1"))

        // 5. Full stream reset marks needsSnapshot and reloads snapshot when Saved is followed.
        store.onSavedFullReset("server-1")
        assertNull(store.localSavedMessageIdsOrNull(ServerId("server-1"), "user-1"))
        advanceUntilIdle()
        assertEquals(3, repo.loadInitialCalls)
        assertEquals(setOf("m-reset"), store.localSavedMessageIdsOrNull(ServerId("server-1"), "user-1"))

        store.clear()
    }

    @Test
    fun storeFallsBackToCheckWhenSnapshotHasMoreAndClearsOnServerSwitch() = runTest {
        val m1 = savedRowWithTime("m-1", "ch-1", "2026-12-15T10:00:00.000Z", "Page 1")
        val repo = ScriptedHydratingSavedRepository(initialSnapshots = ArrayDeque(listOf(listOf(m1))), initialHasMore = true)
        val auth = EventfulSavedAuthStore(InMemoryRaftAuthSessionStore(testSession()))
        val store =
            SharedHomeSearchSavedStore(
                authStore = auth,
                savedRepository = repo,
                searchRepository = EmptySearchRepository,
                scope = this,
            )

        store.dispatch(SharedHomeSearchSavedIntent.OpenSaved)
        advanceUntilIdle()
        // Snapshot had hasMore = true -> incomplete -> localSavedMessageIdsOrNull returns null so /saved/check is used.
        assertNull(store.localSavedMessageIdsOrNull(ServerId("server-1"), "user-1"))

        // Optimistic save/unsave updates local relation state cleanly.
        store.recordLocalSaveOptimistic(ServerId("server-1"), "user-1", MessageId("m-local"), ChannelId("ch-1"), "2026-12-15T10:09:00.000Z")
        assertTrue("m-local" in store.savedSyncStateOrNull(ServerId("server-1"), "user-1")!!.entries)
        store.recordLocalUnsaveOptimistic(ServerId("server-1"), "user-1", MessageId("m-local"))
        assertFalse("m-local" in store.savedSyncStateOrNull(ServerId("server-1"), "user-1")!!.entries)

        // Switching servers emits a session event and clears local saved relation state for the old server.
        auth.switchServer("server-2")
        advanceUntilIdle()
        assertNull(store.savedSyncStateOrNull(ServerId("server-1"), "user-1"))

        store.clear()
    }

    @Test
    fun parseSharedSavedItemsByIdsFlagsLegacyPaginatedListResponses() {
        val modern =
            parseSharedSavedItemsByIds(
                """{"saved":[{"messageId":"m-1","channelId":"ch-1","channelName":"general","channelType":"public","content":"hi","senderType":"user","senderId":"u-1","senderName":"Alice","createdAt":"2026-12-15T10:00:00Z","savedAt":"2026-12-15T10:01:00Z"}]}"""
            )
        assertNotNull(modern)
        assertFalse(modern.isLegacyListFallback)
        assertEquals(listOf("saved:m-1"), modern.items.map { it.key })

        val legacy =
            parseSharedSavedItemsByIds(
                """{"saved":[{"messageId":"m-1","channelId":"ch-1","channelName":"general","channelType":"public","content":"hi","senderType":"user","senderId":"u-1","senderName":"Alice","createdAt":"2026-12-15T10:00:00Z","savedAt":"2026-12-15T10:01:00Z"}],"hasMore":false,"total":1}"""
            )
        assertNotNull(legacy)
        assertTrue(legacy.isLegacyListFallback)
    }

    @Test
    fun savedStoreHydrationLegacyUnsupportedFallsBackToSnapshotWithoutDroppingId() = runTest {
        val m1 = savedRowWithTime("m-1", "ch-1", "2026-12-15T10:00:00Z", "first")
        val m2 = savedRowWithTime("m-2", "ch-2", "2026-12-15T10:05:00Z", "second")
        val repo =
            ScriptedHydratingSavedRepository(
                initialSnapshots = ArrayDeque(listOf(listOf(m1), listOf(m2, m1))),
            ).apply {
                loadByIdsError = ScreenError(code = "saved_by_ids_unsupported", retryable = false)
            }
        val auth = InMemoryRaftAuthSessionStore(testSession())
        val store =
            SharedHomeSearchSavedStore(
                authStore = auth,
                savedRepository = repo,
                searchRepository = EmptySearchRepository,
                scope = this,
            )

        store.dispatch(SharedHomeSearchSavedIntent.OpenSaved)
        advanceUntilIdle()
        assertEquals(1, repo.loadInitialCalls)

        store.applySavedSyncChanges(
            serverId = "server-1",
            changes =
                listOf(
                    RaftSyncChange.SavedMessageUpsert(
                        seq = 10L,
                        id = "m-2",
                        row = RaftSyncSavedMessageRow("m-2", "ch-2", "2026-12-15T10:05:00Z"),
                    )
                ),
            savedReset = null,
        )
        advanceUntilIdle()

        assertEquals(listOf(listOf("m-2")), repo.loadByIdsCalls)
        assertEquals(2, repo.loadInitialCalls)
        assertEquals(listOf("saved:m-2", "saved:m-1"), store.state.value.saved.items.map { it.key })
        assertEquals(setOf("m-1", "m-2"), store.localSavedMessageIdsOrNull(ServerId("server-1"), "user-1"))

        store.clear()
    }

    // ---- Test doubles ---------------------------------------------------------------------------

    private class EventfulSavedAuthStore(
        private val inner: InMemoryRaftAuthSessionStore,
    ) : RaftAuthSessionStore by inner, RaftAuthSessionEventSource {
        private val events = MutableSharedFlow<AuthSessionEvent>(extraBufferCapacity = 8)
        private var generation = 0L
        override val authSessionEvents: SharedFlow<AuthSessionEvent> = events.asSharedFlow()

        suspend fun switchServer(serverId: String) {
            inner.updateSelectedServer(serverId, null)
            events.emit(AuthSessionEvent.BindingMetadataChanged(++generation))
        }
    }

    private fun testSession(selectedServerId: String = "server-1"): StoredAuthSession =
        StoredAuthSession(
            user = StoredAuthUser(id = "user-1", email = "user@raft.build", displayName = "User"),
            accessToken = "access-token",
            refreshToken = "refresh-token",
            selectedServerId = selectedServerId,
            servers =
                listOf(
                    StoredAuthServer(id = "server-1", name = "S1", role = "member"),
                    StoredAuthServer(id = "server-2", name = "S2", role = "member"),
                ),
        )

    private fun savedRowWithTime(
        messageId: String,
        channelId: String,
        savedAt: String,
        preview: String,
    ): InboxItem =
        InboxItem(
            key = "saved:$messageId",
            kind = InboxItemKind.Channel,
            channelId = ChannelId(channelId),
            channelName = channelId,
            lastMessageId = MessageId(messageId),
            latestActivityMessageId = MessageId(messageId),
            explicitFocusMessageId = MessageId(messageId),
            lastMessagePreview = preview,
            lastMessageAt = savedAt,
            savedAt = savedAt,
        )

    private class ScriptedHydratingSavedRepository(
        private val initialSnapshots: ArrayDeque<List<InboxItem>>,
        private val initialHasMore: Boolean = false,
    ) : SavedRepository {
        var loadInitialCalls: Int = 0
        val loadByIdsCalls = mutableListOf<List<String>>()
        val byIdResponses = mutableMapOf<String, InboxItem>()
        var loadByIdsError: ScreenError? = null

        override suspend fun loadInitial(serverId: ServerId, limit: Int): DataResult<SavedSnapshot> {
            loadInitialCalls += 1
            val items = initialSnapshots.removeFirstOrNull() ?: emptyList()
            return DataResult.Content(
                SavedSnapshot(
                    server = ServerSummary(id = serverId, name = serverId.value),
                    items = items,
                    totalCount = items.size,
                    hasMore = initialHasMore,
                    nextOffset = items.size,
                )
            )
        }

        override suspend fun loadMore(serverId: ServerId, offset: Int, limit: Int): DataResult<SavedSnapshot> =
            DataResult.Empty(EmptyReason.NoInboxItems)

        override suspend fun loadByIds(
            serverId: ServerId,
            messageIds: List<String>,
            priority: DataRequestPriority,
        ): DataResult<List<InboxItem>> {
            loadByIdsCalls += messageIds
            loadByIdsError?.let { return DataResult.Error(it) }
            val found = messageIds.mapNotNull { byIdResponses[it] }
            return DataResult.Content(found)
        }

        override suspend fun saveMessage(serverId: ServerId, messageId: MessageId): DataResult<SavedMessageMutationResult> =
            DataResult.Content(SavedMessageMutationResult(messageId))

        override suspend fun unsaveMessage(serverId: ServerId, messageId: MessageId): DataResult<SavedMessageMutationResult> =
            DataResult.Content(SavedMessageMutationResult(messageId))
    }

    private class RecordingSavedSyncTargets : RaftSyncStoreTargets {
        val savedApplyCalls = mutableListOf<Triple<String, List<RaftSyncSavedMessageChange>, RaftSyncSavedReset?>>()
        val savedFullResets = mutableListOf<String>()

        override fun rosterServer(serverId: String): ServerSummary? = null

        override suspend fun supersedeRosterLoad(serverId: String, reason: String) = Unit

        override fun machineNames(serverId: String): Map<String, String> = emptyMap()

        override suspend fun applyRosterRows(
            serverId: String,
            upserts: List<build.raft.app.model.MemberProfile>,
            deletes: List<Pair<build.raft.app.model.MemberId, build.raft.app.model.MemberKind>>,
        ) = Unit

        override suspend fun applyMachineRows(serverId: String, upserts: List<ComputerSummary>, deletes: Set<String>) = Unit

        override fun refreshHome(serverId: String, reason: String) = Unit

        override fun refreshActivity(serverId: String, reason: String) = Unit

        override suspend fun applyRemoteDone(serverId: String, channelId: String, doneFrontierSeq: String?): ActivityRemoteDoneOutcome =
            ActivityRemoteDoneOutcome.Removed

        override suspend fun refreshChannelMembers(serverId: String, channelIds: Set<String>?, reason: String) =
            RaftSyncChannelMembersRefreshResult.AllSucceeded

        override suspend fun reloadRoster(serverId: String, reason: String) = RaftSyncSnapshotRead.Taken

        override suspend fun reloadMachines(serverId: String, reason: String) = RaftSyncSnapshotRead.Taken

        override suspend fun applyMessageRows(serverId: String, messages: List<build.raft.app.model.Message>) = Unit

        override suspend fun applySavedChanges(
            serverId: String,
            changes: List<RaftSyncSavedMessageChange>,
            savedReset: RaftSyncSavedReset?,
        ) {
            savedApplyCalls += Triple(serverId, changes, savedReset)
        }

        override suspend fun onSavedFullReset(serverId: String) {
            savedFullResets += serverId
        }
    }
}
