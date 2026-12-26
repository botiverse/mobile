@file:OptIn(build.raft.app.RaftCoreInternalApi::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package build.raft.app.data

import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MessageId
import build.raft.app.model.ServerId
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import build.raft.app.isActivityPinDragActive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SharedActivityPinsStoreTest {

    private class FakeMemoryPreferences : SharedPreferenceStore {
        private val map = mutableMapOf<String, String>()
        override fun getString(key: String): String? = map[key]
        override fun putString(key: String, value: String?) {
            if (value == null) map.remove(key) else map[key] = value
        }
    }

    private class FakeActivityPinsRepository : ActivityPinsRepository {
        var listHandler: suspend (ServerId, DataRequestPriority) -> DataResult<List<ActivityPinRow>> =
            { _, _ -> DataResult.Content(emptyList()) }
        var pinHandler: suspend (ServerId, ActivityPinRef) -> DataResult<Unit> =
            { _, _ -> DataResult.Content(Unit) }
        var unpinHandler: suspend (ServerId, ActivityPinRef) -> DataResult<Unit> =
            { _, _ -> DataResult.Content(Unit) }
        var reorderHandler: suspend (ServerId, List<ActivityPinRef>) -> DataResult<Unit> =
            { _, _ -> DataResult.Content(Unit) }

        val listCalls = mutableListOf<ServerId>()
        val pinCalls = mutableListOf<Pair<ServerId, ActivityPinRef>>()
        val unpinCalls = mutableListOf<Pair<ServerId, ActivityPinRef>>()
        val reorderCalls = mutableListOf<Pair<ServerId, List<ActivityPinRef>>>()

        override suspend fun listPins(
            serverId: ServerId,
            priority: DataRequestPriority,
        ): DataResult<List<ActivityPinRow>> {
            listCalls += serverId
            return listHandler(serverId, priority)
        }

        override suspend fun pin(serverId: ServerId, ref: ActivityPinRef): DataResult<Unit> {
            pinCalls += serverId to ref
            return pinHandler(serverId, ref)
        }

        override suspend fun unpin(serverId: ServerId, ref: ActivityPinRef): DataResult<Unit> {
            unpinCalls += serverId to ref
            return unpinHandler(serverId, ref)
        }

        override suspend fun reorder(serverId: ServerId, pins: List<ActivityPinRef>): DataResult<Unit> {
            reorderCalls += serverId to pins
            return reorderHandler(serverId, pins)
        }
    }

    private fun channelItem(
        id: String,
        name: String = id,
        unread: Int = 0,
        markedUnread: Boolean = false,
    ): InboxItem =
        InboxItem(
            key = "channel:$id",
            kind = InboxItemKind.Channel,
            channelId = ChannelId(id),
            channelName = name,
            channelKind = ConversationKind.Channel,
            unreadCount = unread,
            markedUnread = markedUnread,
        )

    private fun threadItem(
        threadId: String,
        parentChannelId: String = "ch-parent",
        unread: Int = 0,
        following: Boolean = true,
    ): InboxItem =
        InboxItem(
            key = threadPinKey(threadId),
            kind = InboxItemKind.Thread,
            channelId = ChannelId(parentChannelId),
            channelName = "general",
            channelKind = ConversationKind.Channel,
            threadChannelId = ChannelId(threadId),
            parentChannelId = ChannelId(parentChannelId),
            parentChannelName = "general",
            parentMessageId = MessageId("msg-$threadId"),
            parentMessagePreview = "Thread $threadId",
            unreadCount = unread,
            isFollowing = following,
        )

    private fun objectItem(
        objectId: String,
        objectKind: String = "artifact",
        unread: Int = 0,
    ): InboxItem =
        InboxItem(
            key = "object:$objectKind:$objectId",
            kind = InboxItemKind.Object,
            channelId = ChannelId("obj-$objectId"),
            channelName = "Artifact $objectId",
            unreadCount = unread,
            activityObject =
                ActivityObjectRow(
                    objectKind = objectKind,
                    objectId = objectId,
                    title = "Artifact $objectId",
                    homeKind = "channel",
                    homeLabel = "#general",
                ),
        )

    private fun pinRowOf(item: InboxItem, placeholder: Boolean = false): ActivityPinRow =
        ActivityPinRow(key = item.key, item = item, placeholder = placeholder)

    @Test
    fun parseActivityPinsResponseDecodesLiveRowsPlaceholdersAndSkipsUnknownKinds() {
        val body =
            """
            {
              "pins": [
                {
                  "kind": "conversation",
                  "id": "ch-live",
                  "position": 0,
                  "pinnedAt": "2026-12-20T10:00:00Z",
                  "item": {
                    "kind": "channel",
                    "channelId": "ch-live",
                    "channelName": "general",
                    "channelType": "channel",
                    "unreadCount": 3,
                    "hasMention": false
                  },
                  "place": {
                    "kind": "channel",
                    "channelId": "ch-live",
                    "channelType": "channel",
                    "title": "general"
                  }
                },
                {
                  "kind": "conversation",
                  "id": "ch-quiet",
                  "position": 1,
                  "pinnedAt": "2026-12-20T09:00:00Z",
                  "item": null,
                  "place": {
                    "kind": "channel",
                    "channelId": "ch-quiet",
                    "channelName": "ops-quiet",
                    "channelType": "private"
                  }
                },
                {
                  "kind": "conversation",
                  "id": "th-task",
                  "position": 2,
                  "pinnedAt": "2026-12-20T08:00:00Z",
                  "item": null,
                  "place": {
                    "kind": "task",
                    "threadChannelId": "th-task",
                    "title": "Ship Activity Pins",
                    "parentChannelId": "ch-proj",
                    "parentChannelName": "proj-chat",
                    "parentChannelType": "channel",
                    "taskId": "task-78",
                    "taskNumber": 78,
                    "taskStatus": "in_progress"
                  }
                },
                {
                  "kind": "artifact",
                  "id": "art-quiet",
                  "position": 3,
                  "pinnedAt": "2026-12-20T07:30:00Z",
                  "item": null,
                  "place": {
                    "kind": "object",
                    "objectKind": "artifact",
                    "objectId": "art-quiet",
                    "summary": {
                      "id": "art-quiet",
                      "url": "https://raft.build/a/art-quiet",
                      "title": "Q4 Launch Plan",
                      "kind": "markdown",
                      "version": 2,
                      "pinned": false,
                      "latestVersion": 2,
                      "author": {
                        "type": "user",
                        "id": "user-1",
                        "name": "kirby",
                        "displayName": "Kirby"
                      },
                      "createdAt": "2026-10-01T00:00:00Z",
                      "updatedAt": "2026-10-02T00:00:00Z",
                      "commentCount": 0,
                      "home": {
                        "kind": "server"
                      }
                    }
                  }
                },
                {
                  "kind": "future_kind",
                  "id": "x-1",
                  "position": 4,
                  "pinnedAt": "2026-12-20T07:00:00Z",
                  "item": null,
                  "place": null
                }
              ]
            }
            """.trimIndent()

        val rows = assertNotNull(parseActivityPinsResponse(body))
        assertEquals(4, rows.size)

        assertEquals("channel:ch-live", rows[0].key)
        assertFalse(rows[0].placeholder)
        assertEquals(3, rows[0].item.unreadCount)

        assertEquals("channel:ch-quiet", rows[1].key)
        assertTrue(rows[1].placeholder)
        assertEquals(InboxItemKind.Channel, rows[1].item.kind)
        assertEquals(ConversationKind.Channel, rows[1].item.channelKind)
        assertEquals("private", rows[1].item.channelType)
        assertEquals("ops-quiet", rows[1].item.channelName)
        assertEquals(0, rows[1].item.unreadCount)
        // Placeholders never borrow pinnedAt as a message timestamp (#triage:#1033).
        assertNull(rows[1].item.lastMessageAt)
        assertNull(rows[1].item.latestActivityAt)

        assertEquals("thread:th-task", rows[2].key)
        assertTrue(rows[2].placeholder)
        assertEquals(InboxItemKind.Thread, rows[2].item.kind)
        assertEquals(ChannelId("th-task"), rows[2].item.threadChannelId)
        assertEquals(78, rows[2].item.taskNumber)
        assertEquals(TaskStatus.InProgress, rows[2].item.taskStatus)
        assertEquals(TaskId("task-78"), rows[2].item.taskConversation?.taskId)
        assertNull(rows[2].item.lastMessageAt)
        assertNull(rows[2].item.latestActivityAt)

        assertEquals("object:artifact:art-quiet", rows[3].key)
        assertTrue(rows[3].placeholder)
        assertEquals(InboxItemKind.Object, rows[3].item.kind)
        assertEquals("Q4 Launch Plan", rows[3].item.activityObject?.title)
        assertEquals("", rows[3].item.lastMessageAt)
        assertEquals("", rows[3].item.latestActivityAt)
        assertEquals("", rows[3].item.activityObject?.eventAt)
    }

    @Test
    fun activityPinRefOfCoversConversationsAndObjectsAndExcludesNonPinnableKinds() {
        assertEquals(
            ActivityPinRef(kind = ACTIVITY_PIN_CONVERSATION_KIND, id = "ch-1"),
            activityPinRefOf(channelItem("ch-1")),
        )
        assertEquals(
            ActivityPinRef(kind = ACTIVITY_PIN_CONVERSATION_KIND, id = "th-1"),
            activityPinRefOf(threadItem("th-1")),
        )
        assertEquals(
            ActivityPinRef(kind = "artifact", id = "art-9"),
            activityPinRefOf(objectItem("art-9")),
        )
        assertNull(
            activityPinRefOf(
                InboxItem(
                    key = "mention:m1",
                    kind = InboxItemKind.MentionAction,
                    channelId = ChannelId("ch-1"),
                    channelName = "general",
                )
            )
        )
        assertNull(
            activityPinRefOf(
                InboxItem(
                    key = "system:s1",
                    kind = InboxItemKind.System,
                    channelId = ChannelId("ch-1"),
                    channelName = "general",
                )
            )
        )
    }

    @Test
    fun loadSkipsWhenFlagOffAndResetsOnFlagOffOrServerSwitch() = runTest {
        var flagEnabled = false
        val repo = FakeActivityPinsRepository()
        repo.listHandler = { _, _ -> DataResult.Content(listOf(pinRowOf(channelItem("ch-1")))) }
        val store =
            SharedActivityPinsStore(
                repository = repo,
                scope = backgroundScope,
                isFlagEnabled = { flagEnabled },
            )

        store.loadNow("srv-1")
        assertTrue(repo.listCalls.isEmpty())
        assertEquals(ActivityPinsStatus.Idle, store.state.value.status)

        flagEnabled = true
        store.loadNow("srv-1")
        assertEquals(listOf(ServerId("srv-1")), repo.listCalls)
        assertEquals(ActivityPinsStatus.Loaded, store.state.value.status)
        assertEquals(listOf("channel:ch-1"), store.state.value.pins.map { it.key })

        // Turning flag off resets the store cleanly.
        flagEnabled = false
        store.onFlagStateChanged("srv-1", enabled = false)
        assertEquals(ActivityPinsStatus.Idle, store.state.value.status)
        assertTrue(store.state.value.pins.isEmpty())
        assertNull(store.state.value.serverId)

        // Switching servers replaces state and isolates per server.
        flagEnabled = true
        repo.listHandler = { serverId, _ ->
            if (serverId.value == "srv-2") DataResult.Content(listOf(pinRowOf(channelItem("ch-2"))))
            else DataResult.Content(listOf(pinRowOf(channelItem("ch-1"))))
        }
        store.loadNow("srv-1")
        assertEquals(listOf("channel:ch-1"), store.state.value.pins.map { it.key })
        store.loadNow("srv-2")
        assertEquals("srv-2", store.state.value.serverId)
        assertEquals(listOf("channel:ch-2"), store.state.value.pins.map { it.key })

        store.clear()
        assertEquals(ActivityPinsStatus.Idle, store.state.value.status)
        assertNull(store.state.value.serverId)
        assertTrue(store.state.value.pins.isEmpty())
    }

    @Test
    fun serializedWriteQueueDropsOverlappingReadAndRefetchesOnceSettled() = runTest {
        val repo = FakeActivityPinsRepository()
        val firstPinGate = CompletableDeferred<Unit>()
        val staleReadGate = CompletableDeferred<Unit>()
        var listAttempt = 0
        repo.listHandler = { _, _ ->
            listAttempt += 1
            when (listAttempt) {
                1 -> DataResult.Content(listOf(pinRowOf(channelItem("ch-1"))))
                2 -> {
                    // This read starts before the pin write settles and returns stale data.
                    staleReadGate.await()
                    DataResult.Content(listOf(pinRowOf(channelItem("ch-stale"))))
                }
                else -> DataResult.Content(listOf(pinRowOf(channelItem("ch-2")), pinRowOf(channelItem("ch-1"))))
            }
        }
        repo.pinHandler = { _, _ ->
            firstPinGate.await()
            DataResult.Content(Unit)
        }
        val store = SharedActivityPinsStore(repository = repo, scope = backgroundScope)
        store.loadNow("srv-1")

        // Start a pin write (in flight) and an overlapping read concurrently.
        val pinDeferred = async { store.pinRow("srv-1", channelItem("ch-2")) }
        runCurrent()
        assertEquals(listOf("channel:ch-2", "channel:ch-1"), store.state.value.pins.map { it.key })

        val readJob = launch { store.loadNow("srv-1", priority = DataRequestPriority.Background) }
        runCurrent()

        // Stale read completes while write is still in flight -> must be dropped!
        staleReadGate.complete(Unit)
        runCurrent()
        assertEquals(listOf("channel:ch-2", "channel:ch-1"), store.state.value.pins.map { it.key })

        // Write settles -> triggers debounced refetch which applies the settled server list.
        firstPinGate.complete(Unit)
        assertEquals(PinActivityOutcome.Pinned, pinDeferred.await())
        readJob.join()
        advanceTimeBy(ACTIVITY_PINS_REFETCH_DEBOUNCE_MS + 10L)
        advanceUntilIdle()
        assertEquals(3, listAttempt)
        assertEquals(listOf("channel:ch-2", "channel:ch-1"), store.state.value.pins.map { it.key })
    }

    @Test
    fun debouncedRefetchCoalescesRealtimeEventsAndReconnect() = runTest {
        val repo = FakeActivityPinsRepository()
        repo.listHandler = { _, _ -> DataResult.Content(listOf(pinRowOf(channelItem("ch-1")))) }
        val store = SharedActivityPinsStore(repository = repo, scope = backgroundScope)
        store.loadNow("srv-1")
        assertEquals(1, repo.listCalls.size)

        store.onActivityPinsUpdated("srv-1")
        advanceTimeBy(100L)
        store.onActivityPinsUpdated("srv-1")
        advanceTimeBy(100L)
        store.onRealtimeReconnected("srv-1")
        // Not fired yet because each trigger reset the 300ms debounce timer.
        assertEquals(1, repo.listCalls.size)

        advanceTimeBy(ACTIVITY_PINS_REFETCH_DEBOUNCE_MS + 10L)
        advanceUntilIdle()
        assertEquals(2, repo.listCalls.size)
    }

    @Test
    fun pinRowAndPinThreadSupportOptimisticInsertCapRollbackAndAwaitedKeys() = runTest {
        val repo = FakeActivityPinsRepository()
        val autoFollowed = mutableListOf<Pair<String, String>>()
        repo.listHandler = { _, _ -> DataResult.Content(listOf(pinRowOf(channelItem("ch-1")))) }
        val store =
            SharedActivityPinsStore(
                repository = repo,
                scope = backgroundScope,
                onThreadAutoFollowed = { sid, tid -> autoFollowed += sid to tid },
            )
        store.loadNow("srv-1")

        // Pinning an unfollowed thread row triggers onThreadAutoFollowed on success.
        val unfollowedThread = threadItem("th-unfollowed", following = false)
        assertEquals(PinActivityOutcome.Pinned, store.pinRow("srv-1", unfollowedThread))
        assertEquals(listOf("srv-1" to "th-unfollowed"), autoFollowed)
        assertTrue(store.state.value.isThreadPinned("th-unfollowed"))

        // Pinning from an open thread not yet in Activity adds to awaitedKeys immediately.
        val pinGate = CompletableDeferred<Unit>()
        repo.pinHandler = { _, _ ->
            pinGate.await()
            DataResult.Content(Unit)
        }
        val pinThreadDeferred = async { store.pinThread("srv-1", "th-open-only") }
        runCurrent()
        assertTrue(store.state.value.isThreadPinned("th-open-only"))
        assertTrue("thread:th-open-only" in store.state.value.awaitedKeys)
        pinGate.complete(Unit)
        assertEquals(PinActivityOutcome.Pinned, pinThreadDeferred.await())

        // 409 activity_pins_full maps to PinActivityOutcome.Full and rolls back optimistic pin.
        repo.pinHandler = { _, _ ->
            DataResult.Error(ScreenError(code = "http_409", serverCode = ACTIVITY_PINS_ERROR_FULL, retryable = false))
        }
        assertEquals(PinActivityOutcome.Full, store.pinRow("srv-1", channelItem("ch-overflow")))
        assertFalse(store.state.value.isPinnedKey("channel:ch-overflow"))
    }

    @Test
    fun unpinRowRestoresOriginalIndexOnFailure() = runTest {
        val repo = FakeActivityPinsRepository()
        val c1 = channelItem("ch-1")
        val c2 = channelItem("ch-2")
        val c3 = channelItem("ch-3")
        repo.listHandler = { _, _ -> DataResult.Content(listOf(pinRowOf(c1), pinRowOf(c2), pinRowOf(c3))) }
        repo.unpinHandler = { _, _ -> DataResult.Error(ScreenError(code = "http_500", retryable = true)) }
        val store = SharedActivityPinsStore(repository = repo, scope = backgroundScope)
        store.loadNow("srv-1")

        val ok = store.unpinRow("srv-1", c2)
        assertFalse(ok)
        assertEquals(listOf("channel:ch-1", "channel:ch-2", "channel:ch-3"), store.state.value.pins.map { it.key })
    }

    @Test
    fun reorderPreservesHiddenPinsAndRollsBackToSettledOrderOnFailure() = runTest {
        val repo = FakeActivityPinsRepository()
        val rows = (1..6).map { pinRowOf(channelItem("ch-$it")) }
        repo.listHandler = { _, _ -> DataResult.Content(rows) }
        val store = SharedActivityPinsStore(repository = repo, scope = backgroundScope)
        store.loadNow("srv-1")

        // Reordering only the first 3 visible pins preserves pins 4..6 in place.
        assertTrue(store.reorder("srv-1", listOf("channel:ch-3", "channel:ch-1", "channel:ch-2")))
        assertEquals(
            listOf("channel:ch-3", "channel:ch-1", "channel:ch-2", "channel:ch-4", "channel:ch-5", "channel:ch-6"),
            store.state.value.pins.map { it.key },
        )
        assertEquals(6, repo.reorderCalls.last().second.size)

        // Failing reorder rolls back to the last settled order.
        repo.reorderHandler = { _, _ -> DataResult.Error(ScreenError(code = "http_500", retryable = true)) }
        assertFalse(store.reorder("srv-1", listOf("channel:ch-6", "channel:ch-3", "channel:ch-1")))
        assertEquals(
            listOf("channel:ch-3", "channel:ch-1", "channel:ch-2", "channel:ch-4", "channel:ch-5", "channel:ch-6"),
            store.state.value.pins.map { it.key },
        )
    }

    @Test
    fun rememberPinForUndoReinsertsAtOriginalIndexAndReordersWhenNotFirst() = runTest {
        val repo = FakeActivityPinsRepository()
        val c1 = channelItem("ch-1")
        val obj = objectItem("art-1")
        val c3 = channelItem("ch-3")
        repo.listHandler = { _, _ -> DataResult.Content(listOf(pinRowOf(c1), pinRowOf(obj), pinRowOf(c3))) }
        val store = SharedActivityPinsStore(repository = repo, scope = backgroundScope)
        store.loadNow("srv-1")

        val restore = assertNotNull(store.rememberPinForUndo("srv-1", obj))
        // Simulate Done removing the pin locally.
        store.onLocalDoneCommitted("srv-1", obj.key)
        assertEquals(listOf("channel:ch-1", "channel:ch-3"), store.state.value.pins.map { it.key })

        // Undo re-inserts at index 1 and sends PUT pin + PUT order (since index > 0).
        restore()
        runCurrent()
        assertEquals(listOf("channel:ch-1", obj.key, "channel:ch-3"), store.state.value.pins.map { it.key })
        assertEquals(listOf(ServerId("srv-1") to ActivityPinRef("artifact", "art-1")), repo.pinCalls)
        assertEquals(1, repo.reorderCalls.size)
        assertEquals(
            listOf(
                ActivityPinRef(ACTIVITY_PIN_CONVERSATION_KIND, "ch-1"),
                ActivityPinRef("artifact", "art-1"),
                ActivityPinRef(ACTIVITY_PIN_CONVERSATION_KIND, "ch-3"),
            ),
            repo.reorderCalls.single().second,
        )
    }

    @Test
    fun localDoneUnfollowOverlayReadAndMarkAllReadKeepPinsInSync() = runTest {
        val repo = FakeActivityPinsRepository()
        val c1 = channelItem("ch-1", unread = 4)
        val t1 = threadItem("th-1", unread = 2)
        repo.listHandler = { _, _ -> DataResult.Content(listOf(pinRowOf(c1), pinRowOf(t1))) }
        val store = SharedActivityPinsStore(repository = repo, scope = backgroundScope)
        store.loadNow("srv-1")

        // Overlay updates unread count from newer Activity inbox items.
        store.overlayInboxItems("srv-1", listOf(c1.copy(unreadCount = 7)))
        assertEquals(7, store.state.value.pins.first { it.key == c1.key }.item.unreadCount)

        // Local read clears unread and returns a working rollback.
        val undoRead = assertNotNull(store.applyLocalRead("srv-1", c1.key, read = true))
        assertEquals(0, store.state.value.pins.first { it.key == c1.key }.item.unreadCount)
        undoRead()
        assertEquals(7, store.state.value.pins.first { it.key == c1.key }.item.unreadCount)

        // Mark all read zeroes all pins and rollback restores them.
        val undoAll = assertNotNull(store.applyMarkAllRead("srv-1"))
        assertEquals(listOf(0, 0), store.state.value.pins.map { it.item.unreadCount })
        undoAll()
        assertEquals(listOf(7, 2), store.state.value.pins.map { it.item.unreadCount })

        // Unfollow removes the thread pin.
        store.onLocalThreadUnfollowed("srv-1", "th-1")
        assertEquals(listOf("channel:ch-1"), store.state.value.pins.map { it.key })

        // Done removes the remaining pin.
        store.onLocalDoneCommitted("srv-1", "channel:ch-1")
        assertTrue(store.state.value.pins.isEmpty())
    }

    @Test
    fun collapsedPreferenceAndFilterFallbackPersistPerServer() {
        val prefs = FakeMemoryPreferences()
        val collapsedRepo = ActivityPinsCollapsedRepository(prefs)
        assertFalse(collapsedRepo.read("srv-1"))
        collapsedRepo.write("srv-1", true)
        assertTrue(collapsedRepo.read("srv-1"))
        assertFalse(collapsedRepo.read("srv-2"))
        collapsedRepo.write("srv-1", false)
        assertFalse(collapsedRepo.read("srv-1"))

        val filterRepo = ActivityFilterPreferenceRepository(prefs)
        filterRepo.write("srv-1", InboxFilter.Pinned)
        assertEquals(InboxFilter.Pinned, filterRepo.read("srv-1", activityPinsEnabled = false))
        assertEquals(InboxFilter.All, filterRepo.read("srv-1", activityPinsEnabled = true))
        assertEquals(
            ActivityFilterChoice.Inbox(InboxFilter.All),
            shownActivityFilterChoice(
                inboxFilter = InboxFilter.Pinned,
                toAnswerChosen = false,
                toAnswerEnabled = false,
                activityPinsEnabled = true,
            ),
        )
    }

    @Test
    fun taskConversationHeaderNoteFollowedLocallyUpdatesWithoutNetworkCall() = runTest {
        var followNetworkCalls = 0
        val vm =
            TaskConversationHeaderViewModel(
                conversationChannelId = ChannelId("task-conv-1"),
                loadRef = { DataResult.Empty(EmptyReason.NoTasks) },
                follow = {
                    followNetworkCalls += 1
                    DataResult.Content(ThreadActionResult(threadChannelId = it, changed = true))
                },
                unfollow = { DataResult.Content(ThreadActionResult(threadChannelId = it, changed = true)) },
                scopeOverride = backgroundScope,
            )
        val ref =
            TaskConversationChannelRef(
                taskId = TaskId("t-1"),
                parentChannelId = ChannelId("ch-1"),
                conversationChannelId = ChannelId("task-conv-1"),
            )
        val task =
            TaskSummary(
                id = TaskId("t-1"),
                title = "Pin task",
                status = TaskStatus.InProgress,
                updatedAtLabel = "",
                conversationFollowed = false,
            )
        vm.seed(ref, task)
        assertEquals(false, vm.state.value.followed(task.conversationFollowed))

        vm.noteFollowedLocally()
        assertEquals(true, vm.state.value.followed(task.conversationFollowed))
        assertEquals(true, vm.state.value.lastSeenTask?.conversationFollowed)
        assertEquals(0, followNetworkCalls)
    }

    @Test
    fun stationaryHoldDoesNotActivatePinDragUntilMovementOrSwap() {
        val initial = listOf("a", "b")
        assertFalse(isActivityPinDragActive(dragging = false, liftedOffset = 0f, order = initial, orderAtLift = null))
        assertFalse(isActivityPinDragActive(dragging = true, liftedOffset = 0f, order = initial, orderAtLift = initial))
        assertFalse(isActivityPinDragActive(dragging = true, liftedOffset = 0.5f, order = initial, orderAtLift = initial))
        assertTrue(isActivityPinDragActive(dragging = true, liftedOffset = 2f, order = initial, orderAtLift = initial))
        assertTrue(isActivityPinDragActive(dragging = true, liftedOffset = -2f, order = initial, orderAtLift = initial))
        assertTrue(isActivityPinDragActive(dragging = true, liftedOffset = 0f, order = listOf("b", "a"), orderAtLift = initial))
    }
}
