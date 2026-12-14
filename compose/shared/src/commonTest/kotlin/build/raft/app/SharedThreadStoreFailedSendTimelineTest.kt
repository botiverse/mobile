package build.raft.app

import build.raft.app.SharedThreadStoreTest.Companion.basePayload
import build.raft.app.SharedThreadStoreTest.Companion.conversationSummary
import build.raft.app.SharedThreadStoreTest.Companion.message
import build.raft.app.SharedThreadStoreTest.Companion.messagesResponse
import build.raft.app.SharedThreadStoreTest.Companion.pageResponse
import build.raft.app.SharedThreadStoreTest.Companion.sampleSession
import build.raft.app.SharedThreadStoreTest.Companion.threadSnapshot
import build.raft.app.SharedThreadStoreTest.FakeThreadApi
import build.raft.app.SharedThreadStoreTestFakes.FakeConversationRepository
import build.raft.app.data.DataResult
import build.raft.app.data.EmptyReason
import build.raft.app.data.InMemoryRaftAuthSessionStore
import build.raft.app.data.InMemoryRaftKeyValueStore
import build.raft.app.data.RaftPendingOutboxStore
import build.raft.app.data.ScreenError
import build.raft.app.data.ThreadMessagesPage
import build.raft.app.data.ThreadPendingSendJournal
import build.raft.app.data.ThreadReplyCacheIdentitySnapshot
import build.raft.app.data.WireMessage
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.MessageNew
import build.raft.app.model.ThreadId
import build.raft.app.resolveThreadRouteIdentity
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.RaftThreadPendingSendContext
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.SharedThreadDataSource
import build.raft.app.thread.SharedThreadIntent
import build.raft.app.thread.SharedThreadMessageStore
import build.raft.app.thread.SharedThreadPayloadStore
import build.raft.app.thread.SharedThreadStore
import build.raft.app.thread.ThreadJumpArrival
import build.raft.app.thread.ThreadMessageDeliveryFailed
import build.raft.app.thread.ThreadMessageDeliverySending
import build.raft.app.thread.ThreadNewMessagesBelow
import build.raft.app.thread.ThreadTimelineSlice
import build.raft.app.thread.ThreadTransientLocalSendIdPrefix
import build.raft.app.thread.focusedMessageListItemIndex
import build.raft.app.thread.gapCatchUpAnchorMessageId
import build.raft.app.thread.lacksFocusedAnchor
import build.raft.app.thread.newestServerSeqOrNull
import build.raft.app.thread.preserveStableTimelineFrom
import build.raft.app.thread.reduceThreadNewMessagesBelow
import build.raft.app.thread.resolveThreadRouteIdentity
import build.raft.app.thread.takeUnlessWarmedConversationMisses
import build.raft.app.thread.toThreadTimelineSlice
import build.raft.app.thread.visibleReadMarkerKey
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A failed outgoing message stays on the timeline (with Retry) but is local-only: it must never act
 * as the server anchor of the newest edge, so newer realtime messages, gap catch-up pages and
 * re-entry loads keep landing and the list keeps following the tail (task #78).
 */
class SharedThreadStoreFailedSendTimelineTest {
    private fun failedLocal(id: String = "${ThreadTransientLocalSendIdPrefix}failed-1"): RaftThreadMessageItem =
        RaftThreadMessageItem(
            id = id,
            authorId = "u1",
            authorName = "Artin",
            isOwn = true,
            body = "failed body",
            threadChannelId = "channel-1",
            deliveryState = ThreadMessageDeliveryFailed,
            pendingSendErrorCode = "thread_send_network",
            pendingSendContext =
                RaftThreadPendingSendContext(
                    channelId = "channel-1",
                    body = "failed body",
                    asTask = false,
                    attachmentIds = emptyList(),
                    attachments = emptyList(),
                    mentionChannelId = "channel-1",
                    streamChannelId = "channel-1",
                    memberScopedMentions = false,
                    randomId = "random-failed-1",
                ),
        )

    private suspend fun TestScopeStore(
        api: FakeThreadApi,
        scope: kotlinx.coroutines.CoroutineScope,
    ): Pair<SharedThreadStore, GapRecoveryJobs> {
        val (store, jobs, _) = storeWithFailedSend(api, scope)
        return store to jobs
    }

    private suspend fun storeWithFailedSend(
        api: FakeThreadApi,
        scope: kotlinx.coroutines.CoroutineScope,
    ): Triple<SharedThreadStore, GapRecoveryJobs, SharedThreadDataSource> {
        val dataSource =
            testSharedThreadDataSource(
                networkApi = api,
                storeScope = scope,
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
            )
        val store = SharedThreadStore(dataSource = dataSource, scope = scope)
        val jobs = store.recordGapRecoveryJobs()
        store.accept(SharedThreadIntent.Start(basePayload().copy(canLoadMoreAfter = false)))
        val provenance = requireNotNull(dataSource.currentReplyCacheProvenance())
        val route = store.state.value.payload.resolveThreadRouteIdentity()
        val local = failedLocal()
        assertTrue(
            store.admitLocalSend(
                message = local.copy(deliveryState = ThreadMessageDeliverySending, pendingSendErrorCode = null),
                expectedProvenance = provenance,
                expectedRoute = route,
            ),
        )
        store.accept(
            SharedThreadIntent.ApplyLocalSendFailure(
                messageId = local.id,
                errorCode = "thread_send_network",
                errorMessage = null,
                expectedProvenance = provenance,
                expectedRoute = route,
            ),
        )
        return Triple(store, jobs, dataSource)
    }

    private fun api(): FakeThreadApi =
        FakeThreadApi(
            bodyText = messagesResponse("current body", id = "m10", seq = 10, historyLimited = false),
            newerBodyText = pageResponse(Triple("m10", 10L, "current body"), Triple("m11", 11L, "gap body")),
        )

    @Test
    fun adjacentRealtimeMessageShowsAboveTheFailedSend() = runTest {
        val (store, _) = TestScopeStore(api(), backgroundScope)

        store.accept(SharedThreadIntent.ApplyRealtimeEvent(MessageNew(message(id = "m11", seq = 11, body = "incoming"))))

        val ids = store.state.value.payload.messages.map { it.id }
        assertEquals(listOf("m10", "m11", "${ThreadTransientLocalSendIdPrefix}failed-1"), ids)
    }

    @Test
    fun retryAfterNewMessagesLandsTheSentMessageAfterThemAndDropsTheFailedRow() = runTest {
        val (store, _, dataSource) = storeWithFailedSend(api(), backgroundScope)
        store.accept(SharedThreadIntent.ApplyRealtimeEvent(MessageNew(message(id = "m11", seq = 11, body = "incoming"))))
        val localId = "${ThreadTransientLocalSendIdPrefix}failed-1"
        val provenance = requireNotNull(dataSource.currentReplyCacheProvenance())
        val route = store.state.value.payload.resolveThreadRouteIdentity()
        val failed = store.state.value.payload.messages.first { it.id == localId }
        assertTrue(
            store.admitLocalSend(
                message = failed.copy(deliveryState = ThreadMessageDeliverySending, pendingSendErrorCode = null),
                expectedProvenance = provenance,
                expectedRoute = route,
            ),
        )

        store.accept(
            SharedThreadIntent.ReplaceLocalSendWithSentPage(
                messageId = localId,
                page =
                    ThreadMessagesPage(
                        messages =
                            listOf(
                                WireMessage(
                                    id = "server-retry",
                                    channelId = "channel-1",
                                    senderType = "user",
                                    senderId = "u1",
                                    senderName = "Artin",
                                    messageType = "chat",
                                    content = "failed body",
                                    createdAt = "2026-05-19T16:02:00Z",
                                    seq = 12,
                                    randomId = "random-failed-1",
                                ),
                            ),
                        canLoadMoreBefore = null,
                        canLoadMoreAfter = null,
                    ),
                expectedProvenance = provenance,
                expectedRoute = route,
            ),
        )

        assertEquals(listOf("m10", "m11", "server-retry"), store.state.value.payload.messages.map { it.id })
    }

    @Test
    fun realtimeEchoWithTheSameRandomIdRetiresTheFailedRow() = runTest {
        val (store, _) = TestScopeStore(api(), backgroundScope)

        store.accept(
            SharedThreadIntent.ApplyRealtimeEvent(
                MessageNew(message(id = "m11", seq = 11, body = "failed body").copy(randomId = "random-failed-1")),
            ),
        )

        assertEquals(listOf("m10", "m11"), store.state.value.payload.messages.map { it.id })
    }

    @Test
    fun stableMergeKeepsAFailedShadowWithoutExactRandomIdProof() {
        val failed = failedLocal()
        val previous = slicePayload(server("m10", 10), failed)
        // Same author + body but no random-id echo (or a different one): still a retryable failure.
        val lookalike = server("m11", 11).copy(authorId = "u1", isOwn = true, body = "failed body")
        val otherSend = lookalike.copy(id = "m12", seq = 12, randomId = "random-other")

        val merged = slicePayload(server("m10", 10), lookalike, otherSend).preserveStableTimelineFrom(previous)

        assertEquals(listOf("m10", "m11", "m12", failed.id), merged.messages.map { it.id })
        assertEquals(ThreadMessageDeliveryFailed, merged.messages.last().deliveryState)
    }

    @Test
    fun gapCatchUpAnchorAndNewestServerSeqIgnoreLocalOnlyItems() = runTest {
        val (store, _) = TestScopeStore(api(), backgroundScope)
        val payload = store.state.value.payload

        assertEquals("m10", payload.gapCatchUpAnchorMessageId())
        assertEquals(10L, payload.newestServerSeqOrNull())
        assertNull(payload.copy(messages = payload.messages.filter { it.pendingSendContext != null }).gapCatchUpAnchorMessageId())
    }

    private fun server(id: String, seq: Long): RaftThreadMessageItem =
        RaftThreadMessageItem(id = id, authorId = "u2", authorName = "Bot", body = id, seq = seq)

    private fun slicePayload(vararg messages: RaftThreadMessageItem): RaftThreadScreenPayload =
        RaftThreadScreenPayload(
            instanceId = "i",
            sourceThreadId = "channel-1",
            status = "content",
            messages = messages.toList(),
        )

    private fun slice(vararg messages: RaftThreadMessageItem): ThreadTimelineSlice =
        RaftThreadScreenPayload(
            instanceId = "i",
            sourceThreadId = "channel-1",
            status = "content",
            messages = messages.toList(),
        ).toThreadTimelineSlice()

    @Test
    fun readMarkerKeyAdvancesPastAFailedSendPinnedAtTheTail() {
        val failed = failedLocal()
        val before = slice(server("m10", 10), failed).visibleReadMarkerKey("channel-1")
        val after = slice(server("m10", 10), server("m11", 11), failed).visibleReadMarkerKey("channel-1")

        assertEquals("channel-1:10:m10", before)
        assertEquals("channel-1:11:m11", after)
        // The rendered tail may be the failed row itself: it still resolves to the newest server row.
        assertEquals(after, slice(server("m10", 10), server("m11", 11), failed).visibleReadMarkerKey("channel-1", 2))
        // A timeline of only local rows keeps its old tail behavior.
        assertEquals("channel-1:no-seq:${failed.id}", slice(failed).visibleReadMarkerKey("channel-1"))
    }

    @Test
    fun newMessagesBelowCountsArrivalsLandingAboveAFailedSend() {
        val failedId = failedLocal().id
        fun rows(vararg ids: String) = (ids.toList() + failedId).map { ThreadJumpArrival(it, countable = it != failedId) }
        var state = reduceThreadNewMessagesBelow(ThreadNewMessagesBelow(), rows("m9", "m10"), awayFromBottom = true, canLoadMoreAfter = false)
        assertEquals(ThreadNewMessagesBelow(count = 0, lastMessageId = "m10"), state)

        state = reduceThreadNewMessagesBelow(state, rows("m9", "m10", "m11", "m12"), awayFromBottom = true, canLoadMoreAfter = false)

        assertEquals(ThreadNewMessagesBelow(count = 2, lastMessageId = "m12"), state)
    }

    @Test
    fun focusedOpenOnOldFailedSendSkipsServerContextFetchRestoresJournalAndFocusesLocalRow() = runTest {
        val dmChannelId = "dm-lagoon"
        val oldFailedId = "${ThreadTransientLocalSendIdPrefix}dm-lagoon-old-1"
        val journal = ThreadPendingSendJournal(outboxStore = RaftPendingOutboxStore(InMemoryRaftKeyValueStore()), nowMillis = { 1_000L })
        val dmRoutePayload =
            basePayload().copy(
                instanceId = "shared-shell-thread-$dmChannelId",
                surfaceKind = RaftThreadSurfaceKind.DirectMessage,
                channelKind = RaftThreadSurfaceKind.DirectMessage,
                sourceThreadId = dmChannelId,
                streamChannelId = dmChannelId,
                focusedMessageId = oldFailedId,
                focusedMessageRequestNonce = 42,
            )
        val dmRoute = dmRoutePayload.resolveThreadRouteIdentity()
        val provenance =
            ReplyCacheProvenance(
                environmentId = TestThreadEnvironmentId,
                principalId = "u1",
                serverId = "server-1",
                generation = 1L,
                authGeneration = 1L,
                selectionGeneration = 1L,
                bindingGeneration = 1L,
            )
        val oldFailedMessage =
            failedLocal(id = oldFailedId).copy(
                body = "你问我要日志",
                threadChannelId = dmChannelId,
                createdAtEpochMillis = 1_000L,
                deliveryState = ThreadMessageDeliverySending,
                pendingSendErrorCode = null,
                randomId = "rand-old-failed-1",
                pendingSendContext =
                    RaftThreadPendingSendContext(
                        channelId = dmChannelId,
                        body = "你问我要日志",
                        asTask = false,
                        attachmentIds = emptyList(),
                        attachments = emptyList(),
                        mentionChannelId = dmChannelId,
                        streamChannelId = dmChannelId,
                        memberScopedMentions = true,
                        randomId = "rand-old-failed-1",
                    ),
            )
        assertTrue(journal.persistSending(provenance, dmRoute, oldFailedMessage))
        assertTrue(journal.markFailed(provenance, dmRoute, oldFailedId, errorCode = "thread_send_network", errorMessage = "offline"))

        // 50 newer server messages arrived 3 days later (2026-05-19 >> createdAtEpochMillis = 1_000L).
        val newerMessages =
            (1..50).map { idx ->
                message(
                    threadId = dmChannelId,
                    channelId = dmChannelId,
                    id = "m$idx",
                    seq = idx.toLong(),
                    body = "newer message $idx",
                )
            }
        val dmConversation =
            conversationSummary(dmChannelId).copy(
                kind = ConversationKind.DirectMessage,
                channelId = ChannelId(dmChannelId),
                name = "Lagoon",
            )
        val repository =
            FakeConversationRepository(
                threadResult =
                    DataResult.Content(
                        threadSnapshot(
                            threadId = dmChannelId,
                            messages = newerMessages,
                            conversation = dmConversation,
                        ),
                    ),
                // If the store mistakenly asked the server for `messages/context/<localId>`, it would 404.
                messageContextResult =
                    DataResult.Error(
                        ScreenError(code = "conversation_http_404", serverCode = "message_not_found", retryable = false),
                    ),
            )
        val dataSource =
            testSharedThreadDataSource(
                networkApi = api(),
                storeScope = backgroundScope,
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                pendingSendJournal = journal,
                conversationRepository = repository,
                cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
            )
        val store = SharedThreadStore(dataSource = dataSource, scope = backgroundScope)

        // Canonical payload before restoring journal rows does not report lacking a local focus anchor.
        assertFalse(dmRoutePayload.copy(messages = emptyList()).lacksFocusedAnchor())

        store.accept(SharedThreadIntent.Start(dmRoutePayload))

        assertEquals(emptyList(), repository.getMessageContextRequests)
        assertEquals(listOf(ThreadId(dmChannelId)), repository.getThreadRequests)

        val payload = store.state.value.payload
        assertEquals("content", payload.status)
        assertEquals(51, payload.messages.size)
        // The 3-day-old failed send sits at index 0, above all 50 newer server messages.
        assertEquals(oldFailedId, payload.messages.first().id)
        assertEquals(ThreadMessageDeliveryFailed, payload.messages.first().deliveryState)
        assertEquals(oldFailedId, payload.focusedMessageId)
        assertEquals(42, payload.focusedMessageRequestNonce)
        assertFalse(payload.focusedTargetMissing)
        assertTrue(payload.toThreadTimelineSlice().focusedMessageListItemIndex() >= 0)
    }

    @Test
    fun applyRouteIntentForSecondFailedSendInSameConversationUpdatesFocusNonceAndRestoresFromJournal() = runTest {
        val dmChannelId = "dm-lagoon"
        val firstFailedId = "${ThreadTransientLocalSendIdPrefix}dm-lagoon-1"
        val secondFailedId = "${ThreadTransientLocalSendIdPrefix}dm-lagoon-2"
        val journal = ThreadPendingSendJournal(outboxStore = RaftPendingOutboxStore(InMemoryRaftKeyValueStore()), nowMillis = { 2_000L })
        val dmRoutePayload =
            basePayload().copy(
                instanceId = "shared-shell-thread-$dmChannelId",
                surfaceKind = RaftThreadSurfaceKind.DirectMessage,
                channelKind = RaftThreadSurfaceKind.DirectMessage,
                sourceThreadId = dmChannelId,
                streamChannelId = dmChannelId,
                focusedMessageId = firstFailedId,
                focusedMessageRequestNonce = 10,
            )
        val dmRoute = dmRoutePayload.resolveThreadRouteIdentity()
        val provenance =
            ReplyCacheProvenance(
                environmentId = TestThreadEnvironmentId,
                principalId = "u1",
                serverId = "server-1",
                generation = 1L,
                authGeneration = 1L,
                selectionGeneration = 1L,
                bindingGeneration = 1L,
            )
        fun persistFailed(localId: String, randomId: String, body: String, createdAt: Long) {
            val item =
                failedLocal(id = localId).copy(
                    body = body,
                    threadChannelId = dmChannelId,
                    createdAtEpochMillis = createdAt,
                    deliveryState = ThreadMessageDeliverySending,
                    pendingSendErrorCode = null,
                    randomId = randomId,
                    pendingSendContext =
                        RaftThreadPendingSendContext(
                            channelId = dmChannelId,
                            body = body,
                            asTask = false,
                            attachmentIds = emptyList(),
                            attachments = emptyList(),
                            mentionChannelId = dmChannelId,
                            streamChannelId = dmChannelId,
                            memberScopedMentions = true,
                            randomId = randomId,
                        ),
                )
            assertTrue(journal.persistSending(provenance, dmRoute, item))
            assertTrue(journal.markFailed(provenance, dmRoute, localId, errorCode = "thread_send_network", errorMessage = null))
        }
        persistFailed(firstFailedId, "rand-1", "你问我要日志", 1_000L)

        val dmConversation =
            conversationSummary(dmChannelId).copy(
                kind = ConversationKind.DirectMessage,
                channelId = ChannelId(dmChannelId),
                name = "Lagoon",
            )
        val repository =
            FakeConversationRepository(
                threadResult =
                    DataResult.Content(
                        threadSnapshot(
                            threadId = dmChannelId,
                            messages = listOf(message(threadId = dmChannelId, id = "m1", seq = 1, body = "latest")),
                            conversation = dmConversation,
                        ),
                    ),
            )
        val dataSource =
            testSharedThreadDataSource(
                networkApi = api(),
                storeScope = backgroundScope,
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                pendingSendJournal = journal,
                conversationRepository = repository,
                cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
            )
        val store = SharedThreadStore(dataSource = dataSource, scope = backgroundScope)
        store.accept(SharedThreadIntent.Start(dmRoutePayload))

        // Persist a second failed send into the journal and retarget the already-open conversation (dual-pane Drafts tap).
        persistFailed(secondFailedId, "rand-2", "要的", 2_000L)
        store.accept(
            SharedThreadIntent.ApplyRouteIntent(
                dmRoutePayload.copy(
                    focusedMessageId = secondFailedId,
                    focusedMessageRequestNonce = 11,
                ),
            ),
        )

        val payload = store.state.value.payload
        assertEquals(secondFailedId, payload.focusedMessageId)
        assertEquals(11, payload.focusedMessageRequestNonce)
        assertTrue(payload.messages.any { it.id == secondFailedId })
        assertTrue(payload.toThreadTimelineSlice().focusedMessageListItemIndex() >= 0)
    }

    @Test
    fun emptyConversationRefreshRetainsRestoredFailedLocalSendWithContentStatus() = runTest {
        val localId = "${ThreadTransientLocalSendIdPrefix}empty-chan-1"
        val journal = ThreadPendingSendJournal(outboxStore = RaftPendingOutboxStore(InMemoryRaftKeyValueStore()), nowMillis = { 1_000L })
        val routePayload =
            basePayload().copy(
                focusedMessageId = localId,
                focusedMessageRequestNonce = 5,
            )
        val route = routePayload.resolveThreadRouteIdentity()
        val provenance =
            ReplyCacheProvenance(
                environmentId = TestThreadEnvironmentId,
                principalId = "u1",
                serverId = "server-1",
                generation = 1L,
                authGeneration = 1L,
                selectionGeneration = 1L,
                bindingGeneration = 1L,
            )
        val local =
            failedLocal(id = localId).copy(
                deliveryState = ThreadMessageDeliverySending,
                pendingSendErrorCode = null,
            )
        assertTrue(journal.persistSending(provenance, route, local))
        assertTrue(journal.markFailed(provenance, route, localId, errorCode = "thread_send_network", errorMessage = null))

        val repository =
            FakeConversationRepository(
                threadResult = DataResult.Empty(EmptyReason.NoMessages),
            )
        val dataSource =
            testSharedThreadDataSource(
                networkApi = api(),
                storeScope = backgroundScope,
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                pendingSendJournal = journal,
                conversationRepository = repository,
                cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
            )
        val store = SharedThreadStore(dataSource = dataSource, scope = backgroundScope)
        store.accept(SharedThreadIntent.Start(routePayload))

        val payload = store.state.value.payload
        assertEquals(emptyList(), repository.getMessageContextRequests)
        assertEquals("content", payload.status)
        assertEquals(listOf(localId), payload.messages.map { it.id })
        assertEquals(localId, payload.focusedMessageId)
        assertEquals(5, payload.focusedMessageRequestNonce)
    }

    @Test
    fun emptyReplyThreadPreserveStableTimelineKeepsContentStatusAndWarmedLatestReusesForLocalFocus() {
        val failed = failedLocal()
        val previous = slicePayload(failed)
        val emptyReplyRefresh =
            RaftThreadScreenPayload(
                instanceId = "i",
                surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                sourceThreadId = "thread-1",
                streamChannelId = "thread-1",
                parentChannelId = "channel-1",
                parentMessageId = "parent-1",
                status = "empty",
                messages = emptyList(),
            )
        val merged = emptyReplyRefresh.preserveStableTimelineFrom(previous)
        assertEquals("content", merged.status)
        assertEquals(listOf(failed.id), merged.messages.map { it.id })

        val warmedLatest =
            DataResult.Content(
                slicePayload(server("m10", 10)).copy(canLoadMoreAfter = false),
            )
        val routeTargetingLocal =
            basePayload().copy(
                focusedMessageId = failed.id,
                focusedMessageRequestNonce = 9,
            )
        assertNotNull(warmedLatest.takeUnlessWarmedConversationMisses(routeTargetingLocal))
    }

    @Test
    fun dismissCrossGenerationFailedSendClearsFocusAndIgnoresStaleLaunchRouteIntentAndRefresh() = runTest {
        val dmChannelId = "dm-lagoon"
        val crossGenFailedId = "${ThreadTransientLocalSendIdPrefix}dm-lagoon-cross-gen"
        val journal = ThreadPendingSendJournal(outboxStore = RaftPendingOutboxStore(InMemoryRaftKeyValueStore()), nowMillis = { 1_000L })
        val launchRoutePayload =
            basePayload().copy(
                instanceId = "shared-shell-thread-$dmChannelId",
                surfaceKind = RaftThreadSurfaceKind.DirectMessage,
                channelKind = RaftThreadSurfaceKind.DirectMessage,
                sourceThreadId = dmChannelId,
                streamChannelId = dmChannelId,
                focusedMessageId = crossGenFailedId,
                focusedMessageRequestNonce = 77,
            )
        val dmRoute = launchRoutePayload.resolveThreadRouteIdentity()
        val olderProvenance =
            ReplyCacheProvenance(
                environmentId = TestThreadEnvironmentId,
                principalId = "u1",
                serverId = "server-1",
                generation = 1L,
                authGeneration = 1L,
                selectionGeneration = 1L,
                bindingGeneration = 1L,
            )
        val localFailed =
            failedLocal(id = crossGenFailedId).copy(
                body = "stale failed send",
                threadChannelId = dmChannelId,
                createdAtEpochMillis = 1_000L,
                deliveryState = ThreadMessageDeliverySending,
                pendingSendErrorCode = null,
                randomId = "rand-cross-gen-dismiss",
                pendingSendContext =
                    RaftThreadPendingSendContext(
                        channelId = dmChannelId,
                        body = "stale failed send",
                        asTask = false,
                        attachmentIds = emptyList(),
                        attachments = emptyList(),
                        mentionChannelId = dmChannelId,
                        streamChannelId = dmChannelId,
                        memberScopedMentions = true,
                        randomId = "rand-cross-gen-dismiss",
                    ),
            )
        assertTrue(journal.persistSending(olderProvenance, dmRoute, localFailed))
        assertTrue(journal.markFailed(olderProvenance, dmRoute, crossGenFailedId, errorCode = "thread_send_network", errorMessage = "offline"))

        val dmConversation =
            conversationSummary(dmChannelId).copy(
                kind = ConversationKind.DirectMessage,
                channelId = ChannelId(dmChannelId),
                name = "Lagoon",
            )
        val repository =
            FakeConversationRepository(
                threadResult =
                    DataResult.Content(
                        threadSnapshot(
                            threadId = dmChannelId,
                            messages = listOf(message(threadId = dmChannelId, channelId = dmChannelId, id = "m1", seq = 1, body = "server message")),
                            conversation = dmConversation,
                        ),
                    ),
            )
        val session = sampleSession()
        val dataSource =
            SharedThreadDataSource(
                networkApi = api(),
                sessionStore = InMemoryRaftAuthSessionStore(session),
                cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                pendingSendJournal = journal,
                conversationRepository = repository,
                messageStore = SharedThreadMessageStore(scope = backgroundScope),
                payloadStore = SharedThreadPayloadStore(scope = backgroundScope),
                replyCacheIdentityAuthority = {
                    ThreadReplyCacheIdentitySnapshot(
                        session = session,
                        environmentId = TestThreadEnvironmentId,
                        principalId = "u1",
                        serverId = "server-1",
                        authGeneration = 2L,
                        selectionGeneration = 3L,
                    )
                },
                threadParseDispatcher = backgroundScope.testDispatcher(),
            )
        val store = SharedThreadStore(dataSource = dataSource, scope = backgroundScope)

        store.accept(SharedThreadIntent.Start(launchRoutePayload))
        assertTrue(store.state.value.payload.messages.any { it.id == crossGenFailedId })
        assertEquals(crossGenFailedId, store.state.value.payload.focusedMessageId)

        // User long-presses the failed bubble and taps Delete inside the conversation.
        store.accept(SharedThreadIntent.DismissLocalFailedSend(crossGenFailedId))

        assertEquals(emptyList(), journal.listFailedSendsForServer(TestThreadEnvironmentId, "u1", "server-1"))
        assertEquals(listOf("m1"), store.state.value.payload.messages.map { it.id })
        assertNull(store.state.value.payload.focusedMessageId)

        // Subsequent recomposition passing the original launch routePayload + Refresh never re-focuses or resurrects it.
        store.accept(SharedThreadIntent.ApplyRouteIntent(launchRoutePayload))
        assertNull(store.state.value.payload.focusedMessageId)
        assertEquals(listOf("m1"), store.state.value.payload.messages.map { it.id })

        store.accept(SharedThreadIntent.Refresh)
        assertNull(store.state.value.payload.focusedMessageId)
        assertEquals(listOf("m1"), store.state.value.payload.messages.map { it.id })
    }

    @Test
    fun dismissingFailedSendFromDraftsPageStripsMountedConversationStoreViaChangeVersion() = runTest {
        val dmChannelId = "dm-lagoon"
        val failedId = "${ThreadTransientLocalSendIdPrefix}dm-lagoon-split-pane"
        val journal = ThreadPendingSendJournal(outboxStore = RaftPendingOutboxStore(InMemoryRaftKeyValueStore()), nowMillis = { 1_000L })
        val dmRoutePayload =
            basePayload().copy(
                instanceId = "shared-shell-thread-$dmChannelId",
                surfaceKind = RaftThreadSurfaceKind.DirectMessage,
                channelKind = RaftThreadSurfaceKind.DirectMessage,
                sourceThreadId = dmChannelId,
                streamChannelId = dmChannelId,
                focusedMessageId = failedId,
                focusedMessageRequestNonce = 12,
            )
        val dmRoute = dmRoutePayload.resolveThreadRouteIdentity()
        val olderProvenance =
            ReplyCacheProvenance(
                environmentId = TestThreadEnvironmentId,
                principalId = "u1",
                serverId = "server-1",
                generation = 1L,
                authGeneration = 1L,
                selectionGeneration = 1L,
                bindingGeneration = 1L,
            )
        val item =
            failedLocal(id = failedId).copy(
                body = "split pane failed",
                threadChannelId = dmChannelId,
                createdAtEpochMillis = 1_000L,
                deliveryState = ThreadMessageDeliverySending,
                pendingSendErrorCode = null,
                randomId = "rand-split-pane",
                pendingSendContext =
                    RaftThreadPendingSendContext(
                        channelId = dmChannelId,
                        body = "split pane failed",
                        streamChannelId = dmChannelId,
                        mentionChannelId = dmChannelId,
                        randomId = "rand-split-pane",
                    ),
            )
        assertTrue(journal.persistSending(olderProvenance, dmRoute, item))
        assertTrue(journal.markFailed(olderProvenance, dmRoute, failedId, errorCode = "thread_send_network", errorMessage = null))

        val dmConversation =
            conversationSummary(dmChannelId).copy(
                kind = ConversationKind.DirectMessage,
                channelId = ChannelId(dmChannelId),
                name = "Lagoon",
            )
        val repository =
            FakeConversationRepository(
                threadResult =
                    DataResult.Content(
                        threadSnapshot(
                            threadId = dmChannelId,
                            messages = listOf(message(threadId = dmChannelId, channelId = dmChannelId, id = "m1", seq = 1, body = "latest")),
                            conversation = dmConversation,
                        ),
                    ),
            )
        val dataSource =
            testSharedThreadDataSource(
                networkApi = api(),
                storeScope = backgroundScope,
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                pendingSendJournal = journal,
                conversationRepository = repository,
                cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
            )
        val store = SharedThreadStore(dataSource = dataSource, scope = backgroundScope)
        store.accept(SharedThreadIntent.Start(dmRoutePayload))
        assertEquals(listOf(failedId, "m1"), store.state.value.payload.messages.map { it.id })
        assertEquals(failedId, store.state.value.payload.focusedMessageId)

        // Dismiss directly from Drafts while the conversation store is mounted beside it.
        val dismissed = journal.dismissFailedSendForServer(TestThreadEnvironmentId, "u1", "server-1", failedId)
        assertEquals(1, dismissed.size)
        testScheduler.runCurrent()

        assertEquals(listOf("m1"), store.state.value.payload.messages.map { it.id })
        assertNull(store.state.value.payload.focusedMessageId)
    }
}
