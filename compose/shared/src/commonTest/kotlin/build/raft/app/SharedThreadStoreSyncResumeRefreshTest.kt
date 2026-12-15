@file:OptIn(
    build.raft.app.RaftCoreInternalApi::class,
    kotlinx.coroutines.ExperimentalCoroutinesApi::class,
)

package build.raft.app

import build.raft.app.SharedThreadStoreTest.Companion.basePayload
import build.raft.app.SharedThreadStoreTest.Companion.message
import build.raft.app.SharedThreadStoreTest.Companion.messagesResponse
import build.raft.app.SharedThreadStoreTest.Companion.sampleSession
import build.raft.app.data.DataResult
import build.raft.app.data.InMemoryRaftAuthSessionStore
import build.raft.app.data.SharedRealtimeDomainEventOwner
import build.raft.app.data.ThreadActionCard
import build.raft.app.data.ThreadActionCardHandledBy
import build.raft.app.data.ThreadActionCardQuestion
import build.raft.app.data.realtime.SyncResumeHeldConversation
import build.raft.app.data.realtime.SyncResumeRefreshCoordinator
import build.raft.app.data.realtime.SyncResumeRefreshHost
import build.raft.app.data.toMessageMetadata
import build.raft.app.model.Message
import build.raft.app.model.MessageReaction
import build.raft.app.model.SyncResumeResponse
import build.raft.app.thread.SharedThreadIntent
import build.raft.app.thread.SharedThreadPayloadStore
import build.raft.app.thread.SharedThreadPrewarmJoinOutcome
import build.raft.app.thread.SharedThreadStore
import build.raft.app.thread.ThreadHeldFactsMerge
import build.raft.app.thread.isRetracted
import build.raft.app.thread.threadActionCard
import build.raft.app.thread.toRaftThreadMessageItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Store-level tests for `#wg-mobile-sync:#536` (`slock#19142` / `#19146`, `#triage:#853`):
 * - `SyncResumeResponse.updated` rows applied in place (edits, reactions, retractions, action cards)
 *   for both [ThreadHeldFactsMerge.Legacy] and [ThreadHeldFactsMerge.SyncCore].
 * - `refreshUnavailable` / partial-fit / first no-horizon fallback refreshes held rows in place
 *   from the latest page without clobbering deep scrolled-up lists or cancelling in-flight jumps.
 * - [SharedThreadPayloadStore] connect in-place gap marks lifted only on covered lists, blocking
 *   stale ready-prewarm reuse on uncovered / `refreshUnavailable` conversations.
 * - Flag OFF performs zero extra HTTP reads.
 */
class SharedThreadStoreSyncResumeRefreshTest {
    private fun uuid(code: String, seq: Long): String =
        "00000000-0000-4000-800$code-${seq.toString().padStart(12, '0')}"

    private fun pageJson(vararg rows: String): String =
        """{"historyLimited":false,"messages":[${rows.joinToString(",")}]}"""

    private fun messageJson(
        id: String,
        seq: Long,
        content: String,
        channelId: String = "channel-1",
        editedAt: String? = null,
        deletedAt: String? = null,
        reactionsJson: String = "[]",
    ): String {
        val editedField = editedAt?.let { ""","editedAt":"$it"""" }.orEmpty()
        val deletedField = deletedAt?.let { ""","deletedAt":"$it"""" }.orEmpty()
        return """
            {
              "id": "$id",
              "channelId": "$channelId",
              "seq": $seq,
              "senderType": "user",
              "senderId": "u1",
              "senderName": "Artin",
              "messageType": "chat",
              "content": "$content",
              "createdAt": "2026-12-15T00:00:00Z",
              "reactions": $reactionsJson
              $editedField
              $deletedField
            }
        """.trimIndent()
    }

    @Test
    fun updatedRowsApplyInPlaceForEditsReactionsRetractionsAndActionCardsInBothMergeModes() = runTest {
        for (syncCoreEnabled in listOf(false, true)) {
            coroutineScope {
                val scopeJob = SupervisorJob()
                val scope = CoroutineScope(coroutineContext + scopeJob)
                val id1 = uuid("a", 1)
                val id5 = uuid("a", 5)
                val id9 = uuid("a", 9)
                val idCard = uuid("a", 11)
                val unheldId = uuid("a", 99)
                val initialCard =
                    ThreadActionCard(
                        type = "question:ask",
                        state = "prepared",
                        confirmationVersion = 1,
                        sourceServerId = "server-1",
                        requestId = "req-1",
                        questions = listOf(ThreadActionCardQuestion(kind = "single_choice", options = 2, widestOptionColumns = 10)),
                    )
                val executedCard =
                    initialCard.copy(
                        state = "executed",
                        confirmationVersion = 2,
                        executedAt = "2026-12-15T01:05:00Z",
                        handledBy = ThreadActionCardHandledBy(messageId = "m-ans", userId = "u2", handle = "bob"),
                    )
                val api =
                    SharedThreadStoreTest.FakeThreadApi(
                        bodyText =
                            pageJson(
                                messageJson(id1, 1L, "older row"),
                                messageJson(id5, 5L, "original m5"),
                                messageJson(id9, 9L, "original m9"),
                                messageJson(idCard, 11L, "card prompt"),
                            ),
                    )
                val store =
                    SharedThreadStore(
                        dataSource =
                            testSharedThreadDataSource(
                                networkApi = api,
                                storeScope = scope,
                                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                                cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                                isThreadMergeSyncCoreEnabled = { syncCoreEnabled },
                            ),
                        scope = scope,
                    )
                store.accept(SharedThreadIntent.Start(basePayload().copy(canLoadMoreAfter = false)))
                store.accept(SharedThreadIntent.FocusMessage(id5))
                // Seed initial action card on idCard so we verify in-place card update.
                store.accept(
                    SharedThreadIntent.ApplyRealtimeEvent(
                        build.raft.app.model.MessageUpdated(
                            message(id = idCard, seq = 11L, body = "card prompt").copy(
                                metadata = initialCard.toMessageMetadata()
                            )
                        )
                    )
                )

                val editedM5 =
                    message(id = id5, seq = 5L, body = "m5 edited").copy(
                        editedAt = "2026-12-15T01:02:00Z",
                        reactions = listOf(MessageReaction(emoji = "👍", count = 1, reactorIds = listOf("u2"), reactorNames = listOf("Bob"))),
                    )
                val retractedM9 =
                    message(id = id9, seq = 9L, body = "").copy(
                        deletedAt = "2026-12-15T01:03:00Z",
                    )
                val updatedCard =
                    message(id = idCard, seq = 11L, body = "card prompt").copy(
                        metadata = executedCard.toMessageMetadata(),
                    )
                val strayUnheld = message(id = unheldId, seq = 99L, body = "not held in this window")

                store.accept(
                    SharedThreadIntent.ApplyRealtimeEvent(
                        SyncResumeResponse(
                            messages = emptyList(),
                            currentSeq = 11L,
                            hasMore = false,
                            horizon = "1300",
                            updated = listOf(editedM5, retractedM9, updatedCard, strayUnheld),
                        )
                    )
                )

                val payload = store.state.value.payload
                assertEquals(
                    listOf(id1, id5, id9, idCard),
                    payload.messages.map { it.id },
                    "older rows stay, unheld updated row is not appended (syncCore=$syncCoreEnabled)",
                )
                assertEquals(id5, payload.focusedMessageId, "focused anchor stays untouched")
                val row5 = payload.messages.first { it.id == id5 }
                assertEquals("m5 edited", row5.body)
                assertEquals("2026-12-15T01:02:00Z", row5.editedAt)
                assertEquals(1, row5.reactions.size)
                assertEquals("👍", row5.reactions.single().emoji)
                val row9 = payload.messages.first { it.id == id9 }
                assertTrue(row9.isRetracted, "retracted row updated in place (syncCore=$syncCoreEnabled)")
                val rowCard = payload.messages.first { it.id == idCard }
                assertEquals("executed", rowCard.threadActionCard()?.state, "action card updated in place (syncCore=$syncCoreEnabled)")
                assertEquals(0, api.catchUpCalls, "no fallback HTTP read when updated succeeded")
                scopeJob.cancelAndJoin()
            }
        }
    }

    @Test
    fun refreshUnavailableRefreshesHeldRowsInPlaceWithoutClobberingDeepListOrCancellingFocus() = runTest {
        coroutineScope {
            val scopeJob = SupervisorJob()
            val scope = CoroutineScope(coroutineContext + scopeJob)
            val id1 = uuid("a", 1)
            val id5 = uuid("a", 5)
            val id9 = uuid("a", 9)
            val id12 = uuid("a", 12)
            val api =
                SharedThreadStoreTest.FakeThreadApi(
                    bodyText =
                        pageJson(
                            messageJson(id1, 1L, "older row m1"),
                            messageJson(id5, 5L, "m5 original"),
                            messageJson(id9, 9L, "m9 original"),
                        ),
                )
            api.catchUpBodyTexts.addLast(
                pageJson(
                    messageJson(id5, 5L, "m5 edited on server", editedAt = "2026-12-15T01:10:00Z"),
                    messageJson(
                        id9,
                        9L,
                        "m9 original",
                        reactionsJson = """[{"emoji":"🎉","count":1,"reactorIds":["u2"],"reactorNames":["Bob"]}]""",
                    ),
                    messageJson(id12, 12L, "newer row not held in scrolled window"),
                )
            )
            val store =
                SharedThreadStore(
                    dataSource =
                        testSharedThreadDataSource(
                            networkApi = api,
                            storeScope = scope,
                            sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                            cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                        ),
                    scope = scope,
                )
            val launchedJobs = mutableListOf<Job>()
            store.onRefreshHeldRowsLaunchedForTest = { launchedJobs += it }
            store.accept(SharedThreadIntent.Start(basePayload().copy(canLoadMoreAfter = false)))
            store.accept(SharedThreadIntent.FocusMessage(id1))
            store.setViewportFollowsLatest(false)

            store.accept(
                SharedThreadIntent.ApplyRealtimeEvent(
                    SyncResumeResponse(
                        messages = emptyList(),
                        currentSeq = 12L,
                        hasMore = false,
                        horizon = "1300",
                        refreshUnavailable = true,
                        refreshHeldRowsConversationIds = setOf("channel-1"),
                    )
                )
            )
            assertEquals(1, launchedJobs.size, "fallback launches one in-place held-row refresh")
            launchedJobs.forEach { it.join() }

            val payload = store.state.value.payload
            assertEquals(1, api.catchUpCalls)
            assertEquals(0, api.messageSyncCalls)
            assertEquals(
                listOf(id1, id5, id9),
                payload.messages.map { it.id },
                "older row stays and latest page's unheld row m12 is NOT added here",
            )
            assertEquals("m5 edited on server", payload.messages.first { it.id == id5 }.body)
            assertEquals("🎉", payload.messages.first { it.id == id9 }.reactions.single().emoji)
            assertEquals(id1, payload.focusedMessageId, "focused/jump anchor is not cancelled")
            assertEquals("idle", payload.newerMessagesStatus, "window load status is not claimed")
            scopeJob.cancelAndJoin()
        }
    }

    @Test
    fun payloadStoreConnectGapMarksLiftOnlyForCoveredListsAndBlockStalePrewarmReuse() = runTest {
        coroutineScope {
            val scopeJob = SupervisorJob()
            val scope = CoroutineScope(coroutineContext + scopeJob)
            val payloadStore = SharedThreadPayloadStore(scope)
            val serverId = "server-1"
            val ownerScopeId = sharedThreadTimelineOwnerScopeId(TestThreadEnvironmentId, "u1", serverId)
            val openId = "channel-open"
            val coveredId = "channel-c"
            val uncoveredId = "channel-d"
            val msgCId = uuid("c", 37)
            val msgDId = uuid("d", 20)

            val payloadC =
                basePayload().copy(
                    sourceThreadId = coveredId,
                    streamChannelId = coveredId,
                    messages =
                        listOf(
                            message(threadId = coveredId, id = msgCId, seq = 37L, body = "before edit")
                                .toRaftThreadMessageItem("u1")
                        ),
                )
            val payloadD =
                basePayload().copy(
                    sourceThreadId = uncoveredId,
                    streamChannelId = uncoveredId,
                    messages =
                        listOf(
                            message(threadId = uncoveredId, id = msgDId, seq = 20L, body = "row in D")
                                .toRaftThreadMessageItem("u1")
                        ),
                )
            // Prewarm both C and D so both have fresh ready prewarms.
            assertIsContent(payloadStore.prewarm(serverId, coveredId, ownerScopeId) { DataResult.Content(payloadC) })
            assertIsContent(payloadStore.prewarm(serverId, uncoveredId, ownerScopeId) { DataResult.Content(payloadD) })
            assertTrue(payloadStore.hasFreshReadyPrewarm(serverId, coveredId, ownerScopeId))
            assertTrue(payloadStore.hasFreshReadyPrewarm(serverId, uncoveredId, ownerScopeId))

            // Connect marks all non-visible loaded lists (C and D).
            payloadStore.holdLoadedConversationsForConnect(serverId, visibleConversationIds = setOf(openId))
            assertTrue(payloadStore.hasConnectInPlaceGap(serverId, coveredId, ownerScopeId))
            assertTrue(payloadStore.hasConnectInPlaceGap(serverId, uncoveredId, ownerScopeId))
            assertFalse(payloadStore.hasFreshReadyPrewarm(serverId, coveredId, ownerScopeId))
            assertFalse(payloadStore.hasFreshReadyPrewarm(serverId, uncoveredId, ownerScopeId))

            // Resume vouches for C (with an edited row) and does NOT cover D.
            val editedC =
                message(threadId = coveredId, id = msgCId, seq = 37L, body = "edited in C").copy(
                    editedAt = "2026-12-15T01:05:00Z",
                )
            payloadStore.applyUpdatedRowsToCachedConversations(
                serverId = serverId,
                updated = listOf(editedC),
                currentUserId = "u1",
                heldFacts = ThreadHeldFactsMerge.Legacy,
            )
            payloadStore.settleConnectInPlaceGapsAfterResume(
                serverId = serverId,
                complete = true,
                coveredConversationIds = setOf(openId, coveredId),
            )

            assertFalse(payloadStore.hasConnectInPlaceGap(serverId, coveredId, ownerScopeId), "covered C mark lifted")
            assertTrue(payloadStore.hasConnectInPlaceGap(serverId, uncoveredId, ownerScopeId), "uncovered D keeps mark")
            assertTrue(payloadStore.hasFreshReadyPrewarm(serverId, coveredId, ownerScopeId), "covered C ready prewarm restored")
            assertFalse(payloadStore.hasFreshReadyPrewarm(serverId, uncoveredId, ownerScopeId), "uncovered D forces network reread")
            val cachedC = payloadStore.get(serverId, coveredId, TestThreadEnvironmentId, "u1", ownerScopeId)
            assertNotNull(cachedC)
            assertEquals("edited in C", cachedC.messages.single().body)
            val joinD = payloadStore.joinOrConsumePrewarmWithOutcome(serverId, uncoveredId, ownerScopeId)
            assertEquals(SharedThreadPrewarmJoinOutcome.None, joinD.outcome, "uncovered D must not consume stale prewarm")

            // A fresh network load clears D's connect gap mark.
            payloadStore.clearConversationStale(serverId, uncoveredId, ownerScopeId)
            assertFalse(payloadStore.hasConnectInPlaceGap(serverId, uncoveredId, ownerScopeId))
            scopeJob.cancelAndJoin()
        }
    }

    @Test
    fun endToEndOwnerAndStoreRespectsFlagOffZeroReadsAndFlagOnRefreshUnavailable() = runTest {
        coroutineScope {
            val scopeJob = SupervisorJob()
            val scope = CoroutineScope(coroutineContext + scopeJob)
            val serverId = "server-1"
            val msgId = uuid("a", 10)
            val payloadStore = SharedThreadPayloadStore(scope)
            val api =
                SharedThreadStoreTest.FakeThreadApi(
                    bodyText = messagesResponse("initial body", id = msgId, seq = 10L, historyLimited = false),
                )
            api.catchUpBodyTexts.addLast(pageJson(messageJson(msgId, 10L, "refreshed body")))
            val store =
                SharedThreadStore(
                    dataSource =
                        testSharedThreadDataSource(
                            networkApi = api,
                            storeScope = scope,
                            sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                            cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                            payloadStore = payloadStore,
                        ),
                    scope = scope,
                )
            val launchedJobs = mutableListOf<Job>()
            store.onRefreshHeldRowsLaunchedForTest = { launchedJobs += it }
            store.accept(SharedThreadIntent.Start(basePayload().copy(canLoadMoreAfter = false)))

            var flagEnabled = false
            val coordinator =
                SyncResumeRefreshCoordinator(
                    host =
                        object : SyncResumeRefreshHost {
                            override fun isEnabled(serverId: String): Boolean = flagEnabled
                            override fun snapshotHeldConversations(serverId: String): List<SyncResumeHeldConversation> =
                                payloadStore.snapshotHeldConversations(serverId, setOf("channel-1"))
                            override fun visibleConversationIds(serverId: String): Set<String> = setOf("channel-1")
                            override fun holdLoadedConversationsForConnect(serverId: String, visibleConversationIds: Set<String>) =
                                payloadStore.holdLoadedConversationsForConnect(serverId, visibleConversationIds)
                            override fun settleLoadedConversationsAfterResume(
                                serverId: String,
                                complete: Boolean,
                                coveredConversationIds: Set<String>?,
                            ) = payloadStore.settleConnectInPlaceGapsAfterResume(serverId, complete, coveredConversationIds)
                            override fun applyUpdatedRowsToCachedConversations(serverId: String, updated: List<Message>) =
                                payloadStore.applyUpdatedRowsToCachedConversations(serverId, updated, "u1")
                        }
                )
            val owner = SharedRealtimeDomainEventOwner(syncResumeRefresh = coordinator)
            val delivered = mutableListOf<SyncResumeResponse>()
            owner.registerActiveThreadSink { _, event ->
                if (event is SyncResumeResponse) delivered += event
            }

            // 1. Flag OFF: zero refreshIds, zero extra reads even on refreshUnavailable or no-horizon.
            assertTrue(coordinator.prepareResume(serverId, withHorizon = false).isEmpty())
            owner.accept(serverId, SyncResumeResponse(messages = emptyList(), currentSeq = 10L, hasMore = false, refreshUnavailable = true))
            store.accept(SharedThreadIntent.ApplyRealtimeEvent(delivered.last()))
            assertEquals(0, launchedJobs.size)
            assertEquals(0, api.catchUpCalls)
            assertEquals("initial body", store.state.value.payload.messages.single().body)

            // 2. Flag ON: live open store's held message UUID is selected, and refreshUnavailable refreshes in place.
            flagEnabled = true
            val refreshIds = coordinator.prepareResume(serverId, withHorizon = true)
            assertEquals(listOf(msgId), refreshIds, "open SharedThreadStore registered its live held message")
            owner.accept(
                serverId,
                SyncResumeResponse(
                    messages = emptyList(),
                    currentSeq = 10L,
                    hasMore = false,
                    horizon = "1300",
                    refreshUnavailable = true,
                ),
            )
            store.accept(SharedThreadIntent.ApplyRealtimeEvent(delivered.last()))
            assertEquals(1, launchedJobs.size)
            launchedJobs.forEach { it.join() }
            assertEquals(1, api.catchUpCalls)
            assertEquals("refreshed body", store.state.value.payload.messages.single().body)
            scopeJob.cancelAndJoin()
        }
    }

    private fun <T> assertIsContent(result: DataResult<T>) {
        assertTrue(result is DataResult.Content, "expected Content, got $result")
    }
}
