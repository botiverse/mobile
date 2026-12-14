package build.raft.app.data

import build.raft.app.ConversationOpenResolution
import build.raft.app.HomeMessageOpenRequest
import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.TO_ANSWER_MENU_ACTION_CLOSE_CARD
import build.raft.app.TO_ANSWER_MENU_ACTION_COPY_LINK
import build.raft.app.TO_ANSWER_MENU_ACTION_OPEN
import build.raft.app.ToAnswerOpenCoordinator
import build.raft.app.ToAnswerPluralCategory
import build.raft.app.adaptiveDetailThreadId
import build.raft.app.canCloseToAnswerItem
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.MessageId
import build.raft.app.model.ServerId
import build.raft.app.model.ToAnswerChangeKind
import build.raft.app.model.ToAnswerChanged
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import build.raft.app.resolveFromChannelPlace
import build.raft.app.toAnswerDaysLeft
import build.raft.app.toAnswerMessagePermalink
import build.raft.app.toAnswerPluralCategory
import build.raft.app.toAnswerRowMenuActionIds
import build.raft.app.toAnswerSelectedMessageId
import build.raft.app.toHomeMessageOpenRequest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit tests for Activity's "To answer" API parser, [SharedToAnswerStore], deadline/plural helpers,
 * and conversation open routing (parity with web `packages/web/tests/toAnswerStore.test.ts`,
 * botiverse/slock #17252 / #17261).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ToAnswerStoreTest {
    private val baseNowMs = requireNotNull(parseRaftTimestampEpochMillisOrNull("2026-11-27T10:05:00.000Z"))

    private class FakeToAnswerApi : RaftToAnswerApi {
        val calls = mutableListOf<ServerId>()
        val priorities = mutableListOf<DataRequestPriority>()
        private val queue = ArrayDeque<suspend () -> DataResult<ToAnswerListResponse>>()

        fun enqueue(response: ToAnswerListResponse) {
            queue.addLast { DataResult.Content(response) }
        }

        fun enqueueError(code: String = "network") {
            queue.addLast { DataResult.Error(ScreenError(code = code, retryable = true, traceId = null)) }
        }

        fun enqueueSuspend(handler: suspend () -> DataResult<ToAnswerListResponse>) {
            queue.addLast(handler)
        }

        override suspend fun listToAnswer(serverId: ServerId): DataResult<ToAnswerListResponse> =
            listToAnswer(serverId, DataRequestPriority.Foreground)

        override suspend fun listToAnswer(
            serverId: ServerId,
            priority: DataRequestPriority,
        ): DataResult<ToAnswerListResponse> {
            calls += serverId
            priorities += priority
            val next = queue.removeFirstOrNull() ?: return DataResult.Content(ToAnswerListResponse(emptyList(), 0))
            return next()
        }
    }

    private fun item(
        messageId: String,
        kind: ToAnswerCardKind = ToAnswerCardKind.Question,
        addressee: ToAnswerAddressee = ToAnswerAddressee.You,
        conversation: ToAnswerConversation = ToAnswerConversation(id = "chan-1", type = "channel", name = "proj-mobile"),
        requester: ToAnswerRequester? = ToAnswerRequester(ToAnswerRequesterType.Agent, "agent-1", "Lagoon"),
        text: String? = "Where should a push land?",
        moreQuestions: Int = 0,
        requestTitle: ActionCardSpecMsg? = null,
        createdAt: String = "2026-11-27T10:00:00.000Z",
        expiresAt: String? = null,
    ): ToAnswerItem =
        ToAnswerItem(
            messageId = messageId,
            kind = kind,
            addressee = addressee,
            conversation = conversation,
            requester = requester,
            text = text,
            moreQuestions = moreQuestions,
            requestTitle = requestTitle,
            createdAt = createdAt,
            expiresAt = expiresAt,
        )

    @Test
    fun parseToAnswerListResponseParsesQuestionConfirmRequestAndDropsMalformedRows() {
        val body =
            """
            {
              "items": [
                {
                  "messageId": "m-q",
                  "kind": "question",
                  "addressee": "you",
                  "conversation": { "id": "ch-1", "type": "channel", "name": "proj-mobile" },
                  "requester": { "type": "agent", "id": "agent-1", "name": "Lagoon" },
                  "text": "Where should a push land?",
                  "moreQuestions": 2,
                  "createdAt": "2026-11-27T10:00:00.000Z",
                  "expiresAt": null
                },
                {
                  "messageId": "m-req",
                  "kind": "request",
                  "addressee": "anyone",
                  "conversation": {
                    "id": "th-1",
                    "type": "thread",
                    "name": "thread-1",
                    "parent": { "id": "ch-2", "type": "private", "name": "ops" },
                    "parentMessageId": "p-1"
                  },
                  "requester": null,
                  "text": "Need read access to repo",
                  "moreQuestions": 0,
                  "request": {
                    "title": {
                      "key": "actionCard.request.grantAccess",
                      "text": {
                        "en": "Approve {app} access",
                        "zh-cn": "批准 {app} 权限"
                      },
                      "params": {
                        "app": "GitHub"
                      }
                    }
                  },
                  "createdAt": "2026-11-27T09:30:00.000Z",
                  "expiresAt": "2026-12-02T10:05:00.000Z"
                },
                {
                  "messageId": "",
                  "kind": "confirm",
                  "addressee": "you",
                  "conversation": { "id": "ch-1", "type": "channel", "name": "bad" },
                  "createdAt": "2026-11-27T09:00:00.000Z"
                }
              ],
              "count": 250,
              "capped": true
            }
            """.trimIndent()

        val parsed = assertNotNull(parseToAnswerListResponse(body))
        assertEquals(250, parsed.count)
        assertTrue(parsed.capped)
        assertEquals(2, parsed.items.size)

        val q = parsed.items[0]
        assertEquals("m-q", q.messageId)
        assertEquals(ToAnswerCardKind.Question, q.kind)
        assertEquals(ToAnswerAddressee.You, q.addressee)
        assertEquals("Lagoon", q.requester?.name)
        assertEquals(ToAnswerRequesterType.Agent, q.requester?.type)
        assertEquals(2, q.moreQuestions)
        assertNull(q.requestTitle)

        val req = parsed.items[1]
        assertEquals("m-req", req.messageId)
        assertEquals(ToAnswerCardKind.Request, req.kind)
        assertEquals(ToAnswerAddressee.Anyone, req.addressee)
        assertNull(req.requester)
        assertEquals("ch-2", req.conversation.parent?.id)
        assertEquals("private", req.conversation.parent?.type)
        assertEquals("p-1", req.conversation.parentMessageId)
        assertEquals("Need read access to repo", req.text)
        assertEquals("2026-12-02T10:05:00.000Z", req.expiresAt)
        val titleMsg = assertNotNull(req.requestTitle)
        assertEquals("Approve GitHub access", renderActionCardMsgText(titleMsg, "en"))
        assertEquals("批准 GitHub 权限", renderActionCardMsgText(titleMsg, "zh-cn"))

        assertNull(parseToAnswerListResponse("not-json"))
        assertNull(parseToAnswerListResponse("""{"count":0}"""))
    }

    @Test
    fun parseToAnswerListResponseParsesJointConversationCanonicalIdAndNormalizesRedundantValues() {
        val body =
            """
            {
              "items": [
                {
                  "messageId": "m-joint-task",
                  "kind": "question",
                  "addressee": "you",
                  "conversation": {
                    "id": "task-conv-local",
                    "type": "task",
                    "name": "task-7",
                    "parent": { "id": "chan-local", "type": "channel", "name": "design" },
                    "canonicalId": "task-conv-canonical"
                  },
                  "createdAt": "2026-12-09T11:00:00.000Z"
                },
                {
                  "messageId": "m-joint-thread",
                  "kind": "confirm",
                  "addressee": "anyone",
                  "conversation": {
                    "id": "thread-local",
                    "type": "thread",
                    "name": "thread-abc",
                    "parent": { "id": "chan-local", "type": "channel", "name": "design" },
                    "parentMessageId": "msg-joint-root",
                    "canonicalId": "  thread-canonical  "
                  },
                  "createdAt": "2026-12-09T11:01:00.000Z"
                },
                {
                  "messageId": "m-same-id",
                  "kind": "question",
                  "addressee": "you",
                  "conversation": {
                    "id": "chan-1",
                    "type": "channel",
                    "name": "proj-mobile",
                    "canonicalId": "chan-1"
                  },
                  "createdAt": "2026-12-09T11:02:00.000Z"
                },
                {
                  "messageId": "m-blank-id",
                  "kind": "question",
                  "addressee": "you",
                  "conversation": {
                    "id": "chan-2",
                    "type": "channel",
                    "name": "general",
                    "canonicalId": "   "
                  },
                  "createdAt": "2026-12-09T11:03:00.000Z"
                }
              ],
              "count": 4
            }
            """.trimIndent()

        val parsed = assertNotNull(parseToAnswerListResponse(body))
        assertEquals(4, parsed.items.size)
        assertEquals("task-conv-canonical", parsed.items[0].conversation.canonicalId)
        assertEquals("thread-canonical", parsed.items[1].conversation.canonicalId)
        assertEquals("msg-joint-root", parsed.items[1].conversation.parentMessageId)
        assertNull(parsed.items[2].conversation.canonicalId, "canonicalId equal to local id is omitted")
        assertNull(parsed.items[3].conversation.canonicalId, "blank canonicalId is omitted")
    }

    @Test
    fun flagOffNeverFetchesAndIgnoresRealtimeEvents() = runTest {
        val api = FakeToAnswerApi()
        val store =
            SharedToAnswerStore(
                api = api,
                scope = this,
                isFlagEnabled = { false },
                nowEpochMillis = { baseNowMs + testScheduler.currentTime },
            )

        store.load("srv-1")
        store.loadNow("srv-1")
        store.onToAnswerChanged(
            "srv-1",
            ToAnswerChanged(ServerId("srv-1"), MessageId("m1"), ToAnswerChangeKind.Opened),
        )
        store.onRealtimeReconnected("srv-1")
        advanceTimeBy(TO_ANSWER_REFETCH_DEBOUNCE_MS * 2)
        runCurrent()

        assertTrue(api.calls.isEmpty(), "flag off must never fetch GET /api/actions/to-answer")
        assertEquals(ToAnswerStatus.Idle, store.state.value.status)
    }

    @Test
    fun loadFillsListAndEventsForUnloadedOrOtherServerDoNothing() = runTest {
        val api = FakeToAnswerApi()
        val store =
            SharedToAnswerStore(
                api = api,
                scope = this,
                nowEpochMillis = { baseNowMs + testScheduler.currentTime },
            )

        store.onToAnswerChanged(
            "srv-1",
            ToAnswerChanged(ServerId("srv-1"), MessageId("m1"), ToAnswerChangeKind.Opened),
        )
        advanceTimeBy(TO_ANSWER_REFETCH_DEBOUNCE_MS * 2)
        runCurrent()
        assertTrue(api.calls.isEmpty(), "never loaded: no refetch")

        api.enqueue(ToAnswerListResponse(items = listOf(item("m2"), item("m1")), count = 2))
        store.loadNow("srv-1")
        assertEquals(listOf(ServerId("srv-1")), api.calls)
        assertEquals(listOf("m2", "m1"), store.state.value.items.map { it.messageId })
        assertEquals(2, store.state.value.count)
        assertEquals(ToAnswerStatus.Loaded, store.state.value.status)

        // Event for another server does nothing.
        store.onToAnswerChanged(
            "srv-2",
            ToAnswerChanged(ServerId("srv-2"), MessageId("m1"), ToAnswerChangeKind.Ended, state = "executed", byName = "Andy"),
        )
        assertTrue(store.state.value.ended.isEmpty())
        assertEquals(2, store.state.value.count)
    }

    @Test
    fun endedDropsCountAtOnceLingersForTwoSecondsThenRemovesRow() = runTest {
        val api = FakeToAnswerApi()
        api.enqueue(ToAnswerListResponse(items = listOf(item("m2"), item("m1")), count = 2))
        val store =
            SharedToAnswerStore(
                api = api,
                scope = this,
                nowEpochMillis = { baseNowMs + testScheduler.currentTime },
            )

        store.loadNow("srv-1")
        val endedEvent =
            ToAnswerChanged(
                serverId = ServerId("srv-1"),
                messageId = MessageId("m1"),
                change = ToAnswerChangeKind.Ended,
                state = "executed",
                byUserId = "u-andy",
                byName = "AndyLok",
            )
        store.onToAnswerChanged("srv-1", endedEvent)

        assertEquals(
            mapOf("m1" to ToAnswerEnded(state = "executed", byUserId = "u-andy", byName = "AndyLok")),
            store.state.value.ended,
        )
        assertEquals(1, store.state.value.count)
        assertEquals(2, store.state.value.items.size, "row stays visible during 2s linger")

        // Duplicate ended event is a no-op.
        store.onToAnswerChanged("srv-1", endedEvent)
        assertEquals(1, store.state.value.count)

        advanceTimeBy(TO_ANSWER_ENDED_LINGER_MS)
        runCurrent()

        assertEquals(listOf("m2"), store.state.value.items.map { it.messageId })
        assertTrue(store.state.value.ended.isEmpty())
        assertEquals(1, store.state.value.count)
    }

    @Test
    fun openedBurstAndReconnectCoalesceIntoOneDebouncedRefetch() = runTest {
        val api = FakeToAnswerApi()
        api.enqueue(ToAnswerListResponse(items = listOf(item("m1")), count = 1))
        api.enqueue(ToAnswerListResponse(items = listOf(item("m3"), item("m1")), count = 2))
        val store =
            SharedToAnswerStore(
                api = api,
                scope = this,
                nowEpochMillis = { baseNowMs + testScheduler.currentTime },
            )

        store.loadNow("srv-1")
        store.onToAnswerChanged("srv-1", ToAnswerChanged(ServerId("srv-1"), MessageId("m3"), ToAnswerChangeKind.Opened))
        store.onToAnswerChanged("srv-1", ToAnswerChanged(ServerId("srv-1"), MessageId("m4"), ToAnswerChangeKind.Opened))
        store.onRealtimeReconnected("srv-1")

        advanceTimeBy(TO_ANSWER_REFETCH_DEBOUNCE_MS)
        runCurrent()

        assertEquals(2, api.calls.size, "burst of opened + reconnect folds into one re-read")
        assertEquals(listOf("m3", "m1"), store.state.value.items.map { it.messageId })
        assertEquals(2, store.state.value.count)
    }

    @Test
    fun countUsesServerCountBeyondItemCapAndSubtractsEndedRows() = runTest {
        val api = FakeToAnswerApi()
        api.enqueue(ToAnswerListResponse(items = listOf(item("m2"), item("m1")), count = 250, capped = true))
        val store =
            SharedToAnswerStore(
                api = api,
                scope = this,
                nowEpochMillis = { baseNowMs + testScheduler.currentTime },
            )

        store.loadNow("srv-1")
        assertEquals(250, store.state.value.count)
        assertTrue(store.state.value.capped)

        store.onToAnswerChanged(
            "srv-1",
            ToAnswerChanged(ServerId("srv-1"), MessageId("m1"), ToAnswerChangeKind.Ended, state = "withdrawn"),
        )
        assertEquals(249, store.state.value.count)
        advanceTimeBy(TO_ANSWER_ENDED_LINGER_MS)
        runCurrent()
        assertEquals(249, store.state.value.count)
        assertEquals(listOf("m2"), store.state.value.items.map { it.messageId })
    }

    @Test
    fun inFlightReadStartedBeforeRowEndedDoesNotResurrectRowAfterLinger() = runTest {
        val api = FakeToAnswerApi()
        val slowRead = CompletableDeferred<DataResult<ToAnswerListResponse>>()
        api.enqueue(ToAnswerListResponse(items = listOf(item("m1"), item("m2")), count = 2))
        api.enqueueSuspend { slowRead.await() }
        api.enqueue(ToAnswerListResponse(items = listOf(item("m2")), count = 1))
        val store =
            SharedToAnswerStore(
                api = api,
                scope = this,
                nowEpochMillis = { baseNowMs + testScheduler.currentTime },
            )

        store.loadNow("srv-1")
        val pending = launch { store.loadNow("srv-1") }
        runCurrent()

        store.onToAnswerChanged(
            "srv-1",
            ToAnswerChanged(ServerId("srv-1"), MessageId("m1"), ToAnswerChangeKind.Ended, state = "executed", byName = "Andy"),
        )
        advanceTimeBy(TO_ANSWER_ENDED_LINGER_MS)
        runCurrent()
        assertEquals(listOf("m2"), store.state.value.items.map { it.messageId })

        slowRead.complete(DataResult.Content(ToAnswerListResponse(items = listOf(item("m1"), item("m2")), count = 2)))
        pending.join()

        assertEquals(listOf("m2"), store.state.value.items.map { it.messageId }, "stale read must not resurrect ended row")
        assertEquals(1, store.state.value.count)

        // A read started after the row ended accepts server truth again.
        store.loadNow("srv-1")
        assertEquals(listOf("m2"), store.state.value.items.map { it.messageId })
        assertEquals(1, store.state.value.count)
    }

    @Test
    fun deadlineExpiryEndsRequestRowsOnlyAndKeepsSoftExpiredQuestions() = runTest {
        val api = FakeToAnswerApi()
        api.enqueue(
            ToAnswerListResponse(
                items =
                    listOf(
                        item("m1", kind = ToAnswerCardKind.Request, expiresAt = "2026-11-27T10:06:00.000Z"),
                        item("m2"),
                        item("m3", kind = ToAnswerCardKind.Question, expiresAt = "2026-11-27T10:06:00.000Z"),
                        item("m4", kind = ToAnswerCardKind.Confirm, expiresAt = "2026-11-27T10:06:00.000Z"),
                    ),
                count = 4,
            )
        )
        api.enqueueError("network")
        api.enqueueError("network")
        val store =
            SharedToAnswerStore(
                api = api,
                scope = this,
                nowEpochMillis = { baseNowMs + testScheduler.currentTime },
            )

        store.loadNow("srv-1")
        advanceTimeBy(60_000L)
        runCurrent()

        // Request card expires locally; question and confirm cards stay open (soft expiry, slock #18039).
        assertEquals(mapOf("m1" to ToAnswerEnded(state = "expired")), store.state.value.ended)
        assertEquals(3, store.state.value.count)

        // Failed re-read keeps loaded rows.
        store.loadNow("srv-1")
        assertEquals(ToAnswerStatus.Loaded, store.state.value.status)
        assertTrue(store.state.value.items.any { it.messageId == "m2" })
        assertTrue(store.state.value.items.any { it.messageId == "m3" })
        assertTrue(store.state.value.items.any { it.messageId == "m4" })

        advanceTimeBy(TO_ANSWER_ENDED_LINGER_MS)
        runCurrent()
        assertEquals(listOf("m2", "m3", "m4"), store.state.value.items.map { it.messageId })

        // Failed first read after reset reports Failed.
        store.clear()
        store.loadNow("srv-1")
        assertEquals(ToAnswerStatus.Failed, store.state.value.status)
        assertEquals("network", store.state.value.errorCode)
    }

    @Test
    fun reconnectDoesNotRefetchInactiveServer() = runTest {
        val api = FakeToAnswerApi()
        api.enqueue(ToAnswerListResponse(items = listOf(item("m1")), count = 1))
        var activeServer = "srv-1"
        val store =
            SharedToAnswerStore(
                api = api,
                scope = this,
                isServerActive = { it == activeServer },
                nowEpochMillis = { baseNowMs + testScheduler.currentTime },
            )

        store.loadNow("srv-1")
        activeServer = "srv-2"
        store.onRealtimeReconnected("srv-1")
        advanceTimeBy(TO_ANSWER_REFETCH_DEBOUNCE_MS * 2)
        runCurrent()

        assertEquals(1, api.calls.size, "server the user left must not be refetched on reconnect")
    }

    @Test
    fun runtimeFlagOffServerResetAndClearCancelAllPendingTimersCleanly() = runTest {
        val api = FakeToAnswerApi()
        var enabled = true
        api.enqueue(
            ToAnswerListResponse(
                items =
                    listOf(
                        item("m1", kind = ToAnswerCardKind.Request, expiresAt = "2026-11-27T10:15:00.000Z"),
                        item("m2"),
                    ),
                count = 2,
            )
        )
        val store =
            SharedToAnswerStore(
                api = api,
                scope = this,
                isFlagEnabled = { enabled },
                nowEpochMillis = { baseNowMs + testScheduler.currentTime },
            )

        store.loadNow("srv-1")
        // Arm all three timer families at once: expiry (10m), linger (2s), and debounced refetch (500ms).
        store.onToAnswerChanged(
            "srv-1",
            ToAnswerChanged(ServerId("srv-1"), MessageId("m2"), ToAnswerChangeKind.Ended, state = "withdrawn"),
        )
        store.onToAnswerChanged(
            "srv-1",
            ToAnswerChanged(ServerId("srv-1"), MessageId("m3"), ToAnswerChangeKind.Opened),
        )

        // Turning flag off at runtime clears state and cancels every pending timer cleanly
        // (returning from runTest without advancing time proves zero uncompleted coroutines).
        enabled = false
        store.onFlagStateChanged("srv-1", enabled = false)
        assertEquals(SharedToAnswerState(), store.state.value)
        assertEquals(1, api.calls.size)
    }

    @Test
    fun daysLeftAndPluralCategoriesMatchLocaleContracts() {
        assertNull(toAnswerDaysLeft(null, baseNowMs))
        assertNull(toAnswerDaysLeft("2026-11-27T10:05:00.000Z", baseNowMs))
        assertEquals(1, toAnswerDaysLeft("2026-11-27T10:06:00.000Z", baseNowMs))
        assertEquals(5, toAnswerDaysLeft("2026-12-02T10:05:00.000Z", baseNowMs))

        assertEquals(ToAnswerPluralCategory.One, toAnswerPluralCategory(1, "en"))
        assertEquals(ToAnswerPluralCategory.Other, toAnswerPluralCategory(2, "en"))
        assertEquals(ToAnswerPluralCategory.Other, toAnswerPluralCategory(0, "en"))
        assertEquals(ToAnswerPluralCategory.One, toAnswerPluralCategory(1, "ru"))
        assertEquals(ToAnswerPluralCategory.One, toAnswerPluralCategory(21, "ru"))
        assertEquals(ToAnswerPluralCategory.Few, toAnswerPluralCategory(2, "ru"))
        assertEquals(ToAnswerPluralCategory.Few, toAnswerPluralCategory(24, "ru"))
        assertEquals(ToAnswerPluralCategory.Many, toAnswerPluralCategory(5, "ru"))
        assertEquals(ToAnswerPluralCategory.Many, toAnswerPluralCategory(11, "ru"))
        assertEquals(ToAnswerPluralCategory.Many, toAnswerPluralCategory(12, "ru"))
    }

    @Test
    fun toHomeMessageOpenRequestRoutesChannelDmThreadAndTaskAtCardMessageId() {
        val dir = SharedConversationDirectoryState()

        val channelResolution = item("m-chan").toHomeMessageOpenRequest("srv-1", dir)
        val channelReq = assertIs<ConversationOpenResolution.Resolved>(channelResolution).request
        assertEquals(ConversationKind.Channel, channelReq.conversationIdentity.kind)
        assertEquals(ChannelId("chan-1"), channelReq.conversationIdentity.channelId)
        assertEquals("m-chan", channelReq.anchorMessageId)

        val dmResolution =
            item("m-dm", conversation = ToAnswerConversation("dm-1", "dm", "alice"))
                .toHomeMessageOpenRequest("srv-1", dir)
        val dmReq = assertIs<ConversationOpenResolution.Resolved>(dmResolution).request
        assertEquals(ConversationKind.DirectMessage, dmReq.conversationIdentity.kind)
        assertEquals(ChannelId("dm-1"), dmReq.conversationIdentity.channelId)
        assertEquals("m-dm", dmReq.anchorMessageId)

        val threadResolution =
            item(
                "m-thread",
                conversation =
                    ToAnswerConversation(
                        id = "thread-1",
                        type = "thread",
                        name = "thread-1",
                        parent = ToAnswerConversationParent("chan-2", "channel", "wg-mobile-sync"),
                        parentMessageId = "p-1",
                    ),
            ).toHomeMessageOpenRequest("srv-1", dir)
        val threadReq = assertIs<ConversationOpenResolution.Resolved>(threadResolution).request
        assertEquals(ConversationKind.Thread, threadReq.conversationIdentity.kind)
        assertEquals(ChannelId("chan-2"), threadReq.conversationIdentity.thread?.parentChannelId)
        assertEquals(MessageId("p-1"), threadReq.conversationIdentity.thread?.parentMessageId)
        assertEquals(ChannelId("thread-1"), threadReq.conversationIdentity.thread?.streamChannelId)
        assertEquals("m-thread", threadReq.anchorMessageId)

        val taskResolution =
            item(
                "m-task",
                conversation =
                    ToAnswerConversation(
                        id = "task-conv-1",
                        type = "task",
                        name = "task-conv-1",
                        parent = ToAnswerConversationParent("chan-3", "channel", "triage"),
                    ),
            ).toHomeMessageOpenRequest("srv-1", dir)
        val taskReq = assertIs<ConversationOpenResolution.Resolved>(taskResolution).request
        assertEquals(ConversationKind.Task, taskReq.conversationIdentity.kind)
        assertEquals(ChannelId("task-conv-1"), taskReq.conversationIdentity.channelId)
        assertEquals("m-task", taskReq.anchorMessageId)
    }

    @Test
    fun endRowMarksLocallyClosedDropsCountAndRemovesAfterLinger() = runTest {
        val api = FakeToAnswerApi()
        api.enqueue(ToAnswerListResponse(items = listOf(item("m1"), item("m2")), count = 2))
        val store =
            SharedToAnswerStore(
                api = api,
                scope = this,
                nowEpochMillis = { baseNowMs + testScheduler.currentTime },
            )

        store.loadNow("srv-1")
        store.endRow("m1", ToAnswerEnded(state = "closed"))
        assertEquals(mapOf("m1" to ToAnswerEnded(state = "closed")), store.state.value.ended)
        assertEquals(1, store.state.value.count)
        assertEquals(2, store.state.value.items.size, "row lingers so it fades out cleanly")

        // A later realtime event for the same row is ignored (whichever arrived first wins).
        store.onToAnswerChanged(
            "srv-1",
            ToAnswerChanged(ServerId("srv-1"), MessageId("m1"), ToAnswerChangeKind.Ended, state = "closed", byName = "Ada"),
        )
        assertEquals(1, store.state.value.count)

        advanceTimeBy(TO_ANSWER_ENDED_LINGER_MS)
        runCurrent()
        assertEquals(listOf("m2"), store.state.value.items.map { it.messageId })
        assertTrue(store.state.value.ended.isEmpty())
    }

    @Test
    fun toAnswerRowMenuEligibilityAndPermalinksMatchWebContract() {
        val question = item("11111111-1111-4111-8111-111111111111", kind = ToAnswerCardKind.Question)
        val confirm = item("22222222-2222-4222-8222-222222222222", kind = ToAnswerCardKind.Confirm)
        val request = item("33333333-3333-4333-8333-333333333333", kind = ToAnswerCardKind.Request)

        assertTrue(canCloseToAnswerItem(question))
        assertTrue(canCloseToAnswerItem(confirm))
        assertFalse(canCloseToAnswerItem(request))

        assertEquals(
            listOf(TO_ANSWER_MENU_ACTION_OPEN, TO_ANSWER_MENU_ACTION_COPY_LINK, TO_ANSWER_MENU_ACTION_CLOSE_CARD),
            toAnswerRowMenuActionIds(question, ended = null, closeWaiting = false, closing = false, hasCopyLink = true, hasCloseCard = true),
        )
        assertEquals(
            listOf(TO_ANSWER_MENU_ACTION_OPEN, TO_ANSWER_MENU_ACTION_COPY_LINK),
            toAnswerRowMenuActionIds(request, ended = null, closeWaiting = false, closing = false, hasCopyLink = true, hasCloseCard = true),
        )
        // Already ended, waiting for Undo, or closing hides Close card.
        assertEquals(
            listOf(TO_ANSWER_MENU_ACTION_OPEN, TO_ANSWER_MENU_ACTION_COPY_LINK),
            toAnswerRowMenuActionIds(question, ended = ToAnswerEnded("closed"), closeWaiting = false, closing = false, hasCopyLink = true, hasCloseCard = true),
        )
        assertEquals(
            listOf(TO_ANSWER_MENU_ACTION_OPEN, TO_ANSWER_MENU_ACTION_COPY_LINK),
            toAnswerRowMenuActionIds(question, ended = null, closeWaiting = true, closing = false, hasCopyLink = true, hasCloseCard = true),
        )
        assertEquals(
            listOf(TO_ANSWER_MENU_ACTION_OPEN, TO_ANSWER_MENU_ACTION_COPY_LINK),
            toAnswerRowMenuActionIds(question, ended = null, closeWaiting = false, closing = true, hasCopyLink = true, hasCloseCard = true),
        )

        val chanId = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
        val dmId = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"
        val threadId = "cccccccc-cccc-4ccc-8ccc-cccccccccccc"
        val parentMsgId = "dddddddd-dddd-4ddd-8ddd-dddddddddddd"
        val taskConvId = "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee"

        val chanItem =
            question.copy(conversation = ToAnswerConversation(id = chanId, type = "channel", name = "proj-mobile"))
        assertEquals(
            "https://app.raft.build/s/acme/channel/$chanId?msg=${question.messageId}",
            toAnswerMessagePermalink("acme", chanItem, "https://app.raft.build"),
        )

        val dmItem =
            question.copy(conversation = ToAnswerConversation(id = dmId, type = "dm", name = "ava"))
        assertEquals(
            "https://app.raft.build/s/acme/dm/$dmId?msg=${question.messageId}",
            toAnswerMessagePermalink("acme", dmItem, "https://app.raft.build"),
        )

        val threadInChannel =
            question.copy(
                conversation =
                    ToAnswerConversation(
                        id = threadId,
                        type = "thread",
                        name = "thread-1",
                        parent = ToAnswerConversationParent(id = chanId, type = "channel", name = "wg"),
                        parentMessageId = parentMsgId,
                    ),
            )
        assertEquals(
            "https://app.raft.build/s/acme/channel/$chanId?msg=${question.messageId}&thread=$chanId%3A$parentMsgId",
            toAnswerMessagePermalink("acme", threadInChannel, "https://app.raft.build"),
        )

        val threadInDm =
            question.copy(
                conversation =
                    ToAnswerConversation(
                        id = threadId,
                        type = "thread",
                        name = "thread-2",
                        parent = ToAnswerConversationParent(id = dmId, type = "dm", name = "ava"),
                        parentMessageId = parentMsgId,
                    ),
            )
        assertEquals(
            "https://app.raft.build/s/acme/dm/$dmId?msg=${question.messageId}&thread=$dmId%3A$parentMsgId",
            toAnswerMessagePermalink("acme", threadInDm, "https://app.raft.build"),
        )

        val taskItem =
            question.copy(
                conversation =
                    ToAnswerConversation(
                        id = taskConvId,
                        type = "task",
                        name = "task-1",
                        parent = ToAnswerConversationParent(id = chanId, type = "channel", name = "triage"),
                    ),
            )
        assertEquals(
            "https://app.raft.build/s/acme/channel/$taskConvId?msg=${question.messageId}",
            toAnswerMessagePermalink("acme", taskItem, "https://app.raft.build"),
        )
    }

    @Test
    fun freshnessCatchUpRunsSilentlyAtBackgroundRetriesAfterFailureAndDrainsWhenVisible() = runTest {
        val api = FakeToAnswerApi()
        val freshness = MutableSharedFlow<RaftFreshnessEvent>(extraBufferCapacity = 16)
        var nowMs = 1_000L
        var liveToken: Long? = null
        val store =
            SharedToAnswerStore(
                api = api,
                scope = backgroundScope,
                freshness = freshness,
                monotonicNowMillis = { nowMs },
                liveConnectionToken = { liveToken },
            )
        val observer = Any()

        // Initial Foreground load succeeds.
        api.enqueue(ToAnswerListResponse(items = listOf(item("m-1")), count = 1))
        store.observeFreshness(observer, serverId = "srv-1", visible = true)
        store.loadNow("srv-1")
        runCurrent()
        assertEquals(listOf(DataRequestPriority.Foreground), api.priorities)
        assertEquals(listOf("m-1"), store.state.value.items.map { it.messageId })

        // Foreground within 10 s coalesce window after successful load is skipped.
        nowMs = 5_000L
        freshness.tryEmit(RaftFreshnessEvent(RaftFreshnessTrigger.Foreground))
        runCurrent()
        assertEquals(1, api.calls.size)

        // Past 10 s window: silent Foreground catch-up fails -> keeps rows, does NOT consume window.
        nowMs = 20_000L
        api.enqueueError("network")
        freshness.tryEmit(RaftFreshnessEvent(RaftFreshnessTrigger.Foreground))
        runCurrent()
        assertEquals(2, api.calls.size)
        assertEquals(DataRequestPriority.Background, api.priorities.last())
        assertEquals(ToAnswerStatus.Loaded, store.state.value.status)
        assertEquals(listOf("m-1"), store.state.value.items.map { it.messageId })

        // NetworkRestored 1 s later retries immediately and updates rows silently.
        nowMs = 21_000L
        api.enqueue(ToAnswerListResponse(items = listOf(item("m-1"), item("m-2")), count = 2))
        freshness.tryEmit(RaftFreshnessEvent(RaftFreshnessTrigger.NetworkRestored))
        runCurrent()
        assertEquals(3, api.calls.size)
        assertEquals(DataRequestPriority.Background, api.priorities.last())
        assertEquals(listOf("m-1", "m-2"), store.state.value.items.map { it.messageId })

        // Reconnect while hidden is held and drains when visible again; direct onRealtimeReconnected does not double-fire.
        store.observeFreshness(observer, serverId = "srv-1", visible = false)
        nowMs = 22_000L
        api.enqueue(ToAnswerListResponse(items = listOf(item("m-3")), count = 1))
        freshness.tryEmit(RaftFreshnessEvent(RaftFreshnessTrigger.Reconnect, serverId = "srv-1", transportEpoch = 2L))
        store.onRealtimeReconnected("srv-1")
        advanceTimeBy(TO_ANSWER_REFETCH_DEBOUNCE_MS + 100L)
        runCurrent()
        assertEquals(3, api.calls.size, "held while hidden and not duplicated by onRealtimeReconnected")

        store.observeFreshness(observer, serverId = "srv-1", visible = true)
        runCurrent()
        assertEquals(4, api.calls.size, "drained silently on becoming visible")
        assertEquals(DataRequestPriority.Background, api.priorities.last())
        assertEquals(listOf("m-3"), store.state.value.items.map { it.messageId })

        // Connected live socket skips Foreground within 60 s, then fires when socket token changes.
        liveToken = 99L
        nowMs = 40_000L
        api.enqueue(ToAnswerListResponse(items = listOf(item("m-4")), count = 1))
        freshness.tryEmit(RaftFreshnessEvent(RaftFreshnessTrigger.Foreground))
        runCurrent()
        assertEquals(5, api.calls.size, "first catch-up stamps liveToken=99")
        nowMs = 60_000L
        freshness.tryEmit(RaftFreshnessEvent(RaftFreshnessTrigger.Foreground))
        runCurrent()
        assertEquals(5, api.calls.size, "skipped while socket stayed up < 60 s")

        store.stopObservingFreshness(observer)
        store.clear()
    }

    @Test
    fun storeOpenedTracksActiveRowClearsOnServerSwitchExplicitClearAndEndedRemoval() = runTest {
        val api = FakeToAnswerApi()
        api.enqueue(ToAnswerListResponse(items = listOf(item("m1"), item("m2")), count = 2))
        val store =
            SharedToAnswerStore(
                api = api,
                scope = this,
                nowEpochMillis = { baseNowMs + testScheduler.currentTime },
            )

        store.loadNow("srv-1")
        assertNull(store.state.value.opened)

        // Setting opened for another server is ignored.
        store.setOpened("srv-other", "m1", "chan-1")
        assertNull(store.state.value.opened)

        store.setOpened("srv-1", "m1", "chan-1")
        assertEquals(ToAnswerOpened(messageId = "m1", threadId = "chan-1"), store.state.value.opened)

        // Same-server refresh preserves opened highlight.
        api.enqueue(ToAnswerListResponse(items = listOf(item("m1"), item("m2")), count = 2))
        store.loadNow("srv-1")
        assertEquals(ToAnswerOpened(messageId = "m1", threadId = "chan-1"), store.state.value.opened)

        // Ending and removing the opened row clears opened after linger.
        store.endRow("m1", ToAnswerEnded(state = "closed"))
        assertEquals(ToAnswerOpened(messageId = "m1", threadId = "chan-1"), store.state.value.opened)
        advanceTimeBy(TO_ANSWER_ENDED_LINGER_MS)
        runCurrent()
        assertNull(store.state.value.opened)

        // Explicit clearOpened drops highlight; switching servers resets it as well.
        store.setOpened("srv-1", "m2", "chan-1")
        assertEquals(ToAnswerOpened(messageId = "m2", threadId = "chan-1"), store.state.value.opened)
        store.clearOpened()
        assertNull(store.state.value.opened)

        store.setOpened("srv-1", "m2", "chan-1")
        api.enqueue(ToAnswerListResponse(items = listOf(item("m3")), count = 1))
        store.loadNow("srv-2")
        assertNull(store.state.value.opened)
    }

    @Test
    fun toAnswerSelectedMessageIdMatchesWideDetailPaneDistinguishesSameChannelAndClearsOnNarrowOrArtifact() {
        val rows =
            listOf(
                item("m1", conversation = ToAnswerConversation("chan-1", "channel", "proj-mobile")),
                item("m2", conversation = ToAnswerConversation("chan-1", "channel", "proj-mobile")),
                item("m3", conversation = ToAnswerConversation("dm-1", "dm", "ava")),
            )
        val openedM1 = ToAnswerOpened(messageId = "m1", threadId = "chan-1")
        val openedM2 = ToAnswerOpened(messageId = "m2", threadId = "chan-1")

        // Wide layout: highlights only the exact opened card even when two cards share chan-1.
        assertEquals(
            "m1",
            toAnswerSelectedMessageId(rows, openedM1, externalSelectedThreadId = "chan-1", externalSelectionOwned = true),
        )
        assertEquals(
            "m2",
            toAnswerSelectedMessageId(rows, openedM2, externalSelectedThreadId = "chan-1", externalSelectionOwned = true),
        )

        // Different conversation open in detail pane clears highlight.
        assertNull(
            toAnswerSelectedMessageId(rows, openedM1, externalSelectedThreadId = "chan-9", externalSelectionOwned = true),
        )
        // Closed detail pane (null threadId) clears highlight.
        assertNull(
            toAnswerSelectedMessageId(rows, openedM1, externalSelectedThreadId = null, externalSelectionOwned = true),
        )
        // Open Artifact in detail pane clears highlight.
        assertNull(
            toAnswerSelectedMessageId(
                rows,
                openedM1,
                externalSelectedThreadId = "chan-1",
                externalSelectedArtifactId = "pt_alpha",
                externalSelectionOwned = true,
            ),
        )
        // Narrow/phone layout never shows split-pane highlight.
        assertNull(
            toAnswerSelectedMessageId(rows, openedM1, externalSelectedThreadId = "chan-1", externalSelectionOwned = false),
        )
        // Card no longer in list returns null.
        assertNull(
            toAnswerSelectedMessageId(
                rows,
                ToAnswerOpened(messageId = "m-gone", threadId = "chan-1"),
                externalSelectedThreadId = "chan-1",
                externalSelectionOwned = true,
            ),
        )
    }

    @Test
    fun toAnswerResolveFromChannelPlaceHandlesThreadWithoutParentDmThreadTaskAndUnknownFallback() {
        val dmDir =
            SharedConversationDirectoryState(
                projectionsByCanonicalId =
                    mapOf(
                        "dm-parent" to
                            SharedConversationDirectoryProjection(
                                serverId = "srv-1",
                                canonicalChannelId = "dm-parent",
                                aliases = setOf("dm-parent"),
                                conversationKind = ConversationKind.DirectMessage,
                                surfaceKind = RaftThreadSurfaceKind.DirectMessage,
                                channelKind = RaftThreadSurfaceKind.DirectMessage,
                                title = "Ava",
                            ),
                    ),
            )

        // Task without parent resolves immediately via toHomeMessageOpenRequest.
        val taskNoParent =
            item("m-task", conversation = ToAnswerConversation(id = "task-conv-9", type = "task", name = "task-9", parent = null))
        val taskReq = assertIs<ConversationOpenResolution.Resolved>(taskNoParent.toHomeMessageOpenRequest("srv-1", dmDir)).request
        assertEquals(ConversationKind.Task, taskReq.conversationIdentity.kind)
        assertEquals(ChannelId("task-conv-9"), taskReq.conversationIdentity.channelId)
        assertEquals("m-task", taskReq.anchorMessageId)
        assertEquals("task-conv-9", taskReq.adaptiveDetailThreadId())

        // DM-parent thread WITH parent resolves synchronously with DirectMessage parent surface.
        val dmThreadWithParent =
            item(
                "m-dm-thread",
                conversation =
                    ToAnswerConversation(
                        id = "thread-dm-1",
                        type = "thread",
                        name = "thread-dm-1",
                        parent = ToAnswerConversationParent("dm-parent", "dm", "Ava"),
                        parentMessageId = "p-dm-1",
                    ),
            )
        val dmThreadReq = assertIs<ConversationOpenResolution.Resolved>(dmThreadWithParent.toHomeMessageOpenRequest("srv-1", dmDir)).request
        assertEquals(ConversationKind.Thread, dmThreadReq.conversationIdentity.kind)
        assertEquals(ChannelId("dm-parent"), dmThreadReq.conversationIdentity.thread?.parentChannelId)
        assertEquals(MessageId("p-dm-1"), dmThreadReq.conversationIdentity.thread?.parentMessageId)
        assertEquals(RaftThreadSurfaceKind.DirectMessage, dmThreadReq.conversationIdentity.thread?.parentSurfaceKind)
        assertEquals("thread-dm-1", dmThreadReq.adaptiveDetailThreadId())

        // Thread WITHOUT parent is Pending synchronously, then resolves via GET /channels/:id (DM thread).
        val threadNoParent =
            item("m-t-orphan", conversation = ToAnswerConversation(id = "thread-2", type = "thread", name = "thread-2"))
        assertIs<ConversationOpenResolution.Pending>(threadNoParent.toHomeMessageOpenRequest("srv-1", dmDir))
        val dmPlace =
            RaftDraftChannelPlace(
                id = "thread-2",
                type = "thread",
                parentChannelId = "dm-parent",
                parentMessageId = "p-2",
            )
        val resolvedDmThread =
            assertIs<ConversationOpenResolution.Resolved>(
                threadNoParent.resolveFromChannelPlace(dmPlace, "srv-1", dmDir),
            ).request
        assertEquals(ConversationKind.Thread, resolvedDmThread.conversationIdentity.kind)
        assertEquals(ChannelId("dm-parent"), resolvedDmThread.conversationIdentity.thread?.parentChannelId)
        assertEquals(MessageId("p-2"), resolvedDmThread.conversationIdentity.thread?.parentMessageId)
        assertEquals(ChannelId("thread-2"), resolvedDmThread.conversationIdentity.thread?.streamChannelId)
        assertEquals(RaftThreadSurfaceKind.DirectMessage, resolvedDmThread.conversationIdentity.thread?.parentSurfaceKind)
        assertEquals("m-t-orphan", resolvedDmThread.anchorMessageId)
        assertEquals("thread-2", resolvedDmThread.adaptiveDetailThreadId())

        // Failed lookup for a parentless thread stays Pending (never misroutes onto bare Channel).
        assertIs<ConversationOpenResolution.Pending>(
            threadNoParent.resolveFromChannelPlace(null, "srv-1", dmDir),
        )

        // Unknown conversation type falls back to GET /channels/:id and resolves task / DM / channel cleanly.
        val unknownType =
            item("m-unk", conversation = ToAnswerConversation(id = "task-conv-7", type = "unknown", name = "task-7"))
        assertIs<ConversationOpenResolution.Pending>(unknownType.toHomeMessageOpenRequest("srv-1", dmDir))
        val taskFromPlace =
            assertIs<ConversationOpenResolution.Resolved>(
                unknownType.resolveFromChannelPlace(
                    RaftDraftChannelPlace(id = "task-conv-7", type = "task", parentChannelId = "chan-1", taskId = "task-7"),
                    "srv-1",
                    dmDir,
                ),
            ).request
        assertEquals(ConversationKind.Task, taskFromPlace.conversationIdentity.kind)
        assertEquals(ChannelId("task-conv-7"), taskFromPlace.conversationIdentity.channelId)
        assertEquals("m-unk", taskFromPlace.anchorMessageId)
    }

    @Test
    fun toAnswerOpenCoordinatorFallsBackToChannelLookupAndFencesStaleAnswers() = runTest {
        var currentServerId = "srv-1"
        var currentSelection: Pair<String?, String?> = null to null
        val pendingLookup = CompletableDeferred<RaftDraftChannelPlace?>()
        val resolvedCalls = mutableListOf<Triple<String, String, HomeMessageOpenRequest>>()
        val pendingCalls = mutableListOf<Pair<String, String>>()
        val lookupCalls = mutableListOf<Pair<String, String>>()

        val coordinator =
            ToAnswerOpenCoordinator(
                scope = this,
                currentServerId = { currentServerId },
                currentConversationDirectory = { SharedConversationDirectoryState() },
                currentDetailSelection = { currentSelection },
                loadChannelPlace = { serverId, channelId ->
                    lookupCalls += serverId to channelId
                    pendingLookup.await()
                },
                onResolved = { item, serverId, request ->
                    resolvedCalls += Triple(item.messageId, serverId, request)
                    currentSelection = request.adaptiveDetailThreadId() to null
                },
                onPending = { item, reason ->
                    pendingCalls += item.messageId to reason
                },
            )

        // Press 1: parentless thread triggers async lookup; while in flight, user opens channel card m1.
        val parentlessThread =
            item("m-thread", conversation = ToAnswerConversation(id = "thread-slow", type = "thread", name = "thread-slow"))
        val channelCard =
            item("m-chan", conversation = ToAnswerConversation(id = "chan-1", type = "channel", name = "proj-mobile"))

        coordinator.open(parentlessThread)
        runCurrent()
        assertEquals(listOf("srv-1" to "thread-slow"), lookupCalls)
        assertTrue(resolvedCalls.isEmpty())

        coordinator.open(channelCard)
        assertEquals(listOf("m-chan"), resolvedCalls.map { it.first })

        // Late answer for thread-slow must be dropped and never hijack chan-1.
        pendingLookup.complete(
            RaftDraftChannelPlace(
                id = "thread-slow",
                type = "thread",
                parentChannelId = "chan-2",
                parentMessageId = "p-slow",
            ),
        )
        runCurrent()
        assertEquals(listOf("m-chan"), resolvedCalls.map { it.first })
        assertTrue(pendingCalls.isEmpty())

        // Fresh coordinator where detail selection changes externally while lookup is in flight -> dropped.
        val secondLookup = CompletableDeferred<RaftDraftChannelPlace?>()
        val secondResolved = mutableListOf<String>()
        currentSelection = "chan-1" to null
        val fencedBySelection =
            ToAnswerOpenCoordinator(
                scope = this,
                currentServerId = { currentServerId },
                currentConversationDirectory = { SharedConversationDirectoryState() },
                currentDetailSelection = { currentSelection },
                loadChannelPlace = { _, _ -> secondLookup.await() },
                onResolved = { item, _, _ -> secondResolved += item.messageId },
                onPending = { _, _ -> },
            )
        fencedBySelection.open(parentlessThread)
        runCurrent()
        currentSelection = "chan-9" to null
        secondLookup.complete(
            RaftDraftChannelPlace(id = "thread-slow", type = "thread", parentChannelId = "chan-2", parentMessageId = "p-slow"),
        )
        runCurrent()
        assertTrue(secondResolved.isEmpty(), "late lookup must not open once another conversation opened in the detail pane")

        // Unfenced lookup succeeds and opens the resolved thread at m-thread.
        val thirdResolved = mutableListOf<HomeMessageOpenRequest>()
        val unfenced =
            ToAnswerOpenCoordinator(
                scope = this,
                currentServerId = { currentServerId },
                currentConversationDirectory = { SharedConversationDirectoryState() },
                currentDetailSelection = { currentSelection },
                loadChannelPlace = { _, _ ->
                    RaftDraftChannelPlace(id = "thread-slow", type = "thread", parentChannelId = "chan-2", parentMessageId = "p-slow")
                },
                onResolved = { _, _, request -> thirdResolved += request },
                onPending = { _, _ -> },
            )
        unfenced.open(parentlessThread)
        runCurrent()
        assertEquals(1, thirdResolved.size)
        assertEquals(ConversationKind.Thread, thirdResolved.single().conversationIdentity.kind)
        assertEquals(ChannelId("chan-2"), thirdResolved.single().conversationIdentity.thread?.parentChannelId)
        assertEquals(MessageId("p-slow"), thirdResolved.single().conversationIdentity.thread?.parentMessageId)
        assertEquals("m-thread", thirdResolved.single().anchorMessageId)
    }

    @Test
    fun loadWithSurfaceUpdatingMarksVisibilityRefreshingOnlyOverLoadedRows() = runTest {
        val api = FakeToAnswerApi()
        val firstGate = CompletableDeferred<DataResult<ToAnswerListResponse>>()
        val returnGate = CompletableDeferred<DataResult<ToAnswerListResponse>>()
        val silentGate = CompletableDeferred<DataResult<ToAnswerListResponse>>()
        api.enqueueSuspend { firstGate.await() }
        api.enqueueSuspend { returnGate.await() }
        api.enqueueSuspend { silentGate.await() }
        val store = SharedToAnswerStore(api = api, scope = backgroundScope)

        // First cold load must not set visibilityRefreshing even when surfaceUpdating = true.
        store.load("srv-1", surfaceUpdating = true)
        runCurrent()
        assertTrue(store.state.value.loading)
        assertFalse(store.state.value.visibilityRefreshing)
        firstGate.complete(DataResult.Content(ToAnswerListResponse(listOf(item("m-1")), 1)))
        runCurrent()
        assertTrue(store.state.value.loaded)
        assertFalse(store.state.value.visibilityRefreshing)

        // Return-to-Activity reload over already-loaded rows sets visibilityRefreshing until settled.
        store.load("srv-1", surfaceUpdating = true)
        runCurrent()
        assertTrue(store.state.value.visibilityRefreshing)
        returnGate.complete(DataResult.Content(ToAnswerListResponse(listOf(item("m-1")), 1)))
        runCurrent()
        assertFalse(store.state.value.visibilityRefreshing)

        // Default load(serverId) without surfaceUpdating stays silent in the header.
        store.load("srv-1")
        runCurrent()
        assertFalse(store.state.value.visibilityRefreshing)
        silentGate.complete(DataResult.Content(ToAnswerListResponse(listOf(item("m-1")), 1)))
        runCurrent()
        assertFalse(store.state.value.visibilityRefreshing)
    }
}
