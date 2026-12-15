@file:OptIn(
    build.raft.app.RaftCoreInternalApi::class,
    kotlinx.coroutines.ExperimentalCoroutinesApi::class,
)

package build.raft.app

import build.raft.app.SharedThreadStoreTest.Companion.basePayload
import build.raft.app.SharedThreadStoreTest.Companion.message
import build.raft.app.SharedThreadStoreTest.Companion.sampleSession
import build.raft.app.SharedThreadStoreTest.Companion.threadSnapshot
import build.raft.app.SharedThreadStoreTest.FakeThreadApi
import build.raft.app.SharedThreadStoreTestFakes.FakeConversationRepository
import build.raft.app.data.DataResult
import build.raft.app.data.EmptyReason
import build.raft.app.data.InboxItem
import build.raft.app.data.InMemoryRaftAuthSessionStore
import build.raft.app.data.SavedMessageStatusSnapshot
import build.raft.app.data.SavedStatusRepository
import build.raft.app.data.ThreadActionCard
import build.raft.app.data.ThreadActionCardHandledBy
import build.raft.app.data.ThreadActionCardQuestion
import build.raft.app.data.ThreadReplySummariesSnapshot
import build.raft.app.data.toMessageMetadata
import build.raft.app.model.ChannelId
import build.raft.app.model.ExternalMentionSpan
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MessageDelegatedBy
import build.raft.app.model.MessageId
import build.raft.app.model.MessageNew
import build.raft.app.model.MessageReaction
import build.raft.app.model.MessageUpdated
import build.raft.app.model.ServerId
import build.raft.app.model.SyncResumeResponse
import build.raft.app.network.sync.ReplyPreview
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.SharedThreadDataSource
import build.raft.app.thread.SharedThreadIntent
import build.raft.app.thread.SharedThreadStore
import build.raft.app.thread.preserveStableTimelineFrom
import build.raft.app.thread.threadActionCard
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest

/**
 * #wg-mobile-feedback:#378 Step 4: routes secondary timeline hydration (path H:
 * `ThreadSecondaryHydration`) and realtime folding (path F: `ThreadRealtimeFolding` `direct_latest`
 * and `in_flight_gap`) through `:message-sync-core` behind `mobile_thread_merge_sync_core_v0`,
 * while keeping `ThreadHeldFactsMerge.Legacy` as the default and completely untouched when OFF.
 */
class ThreadHydrationAndFoldSyncCoreMergeTest {
    private val friday = MessageDelegatedBy(id = "agent-friday", name = "Friday")
    private val annSpan = ExternalMentionSpan(id = "ext-ann", label = "@Ann", start = 3, end = 7)
    private val retractedAt = "2026-12-14T10:15:00Z"

    private val askedPresentation =
        """
        {"catalog":"action-card.v1","icon":"message",
         "title":{"key":"actionCard.text.raw","text":{"en":"{t}"},"params":{"t":"Pick a slot"}},
         "spec":{"root":"root","elements":{"root":{"type":"Stack","props":{},"children":[]}}}}
        """.trimIndent()

    private val answeredPresentation =
        """
        {"catalog":"action-card.v1","icon":"message",
         "title":{"key":"actionCard.text.raw","text":{"en":"{t}"},"params":{"t":"Pick a slot"}},
         "spec":{"root":"root","elements":{"root":{"type":"Stack","props":{},"children":[]}}},
         "result":{"root":"root","elements":{"root":{"type":"Stack","props":{},"children":[]}}}}
        """.trimIndent()

    private val handledByMaya =
        ThreadActionCardHandledBy(
            messageId = "m-answer",
            userId = "u-maya",
            handle = "maya",
        )

    private val fullQuestionOpen =
        ThreadActionCard(
            type = "question:ask",
            state = "prepared",
            confirmationVersion = null,
            sourceServerId = "server-1",
            requestId = "req-1",
            requesterAgentId = "agent-1",
            presentationCardJson = askedPresentation,
            questions = listOf(ThreadActionCardQuestion(kind = "single_choice", options = 2, widestOptionColumns = 10)),
            questionHasPages = true,
            questionAsksAnyone = false,
            questionAddresseeUserId = "u-maya",
            questionAddresseeHandle = "maya",
            questionExpiresInMinutes = 15,
        )

    private val fullQuestionAnswered =
        fullQuestionOpen.copy(
            state = "executed",
            executedAt = "2026-12-14T10:00:00Z",
            closedAt = "2026-12-14T10:00:01Z",
            handledBy = handledByMaya,
            presentationCardJson = answeredPresentation,
        )

    private class FakeSavedStatusRepository(
        private val savedIds: Set<MessageId>,
    ) : SavedStatusRepository {
        val checkedMessageIds: MutableList<List<MessageId>> = mutableListOf()

        override suspend fun checkSavedMessages(
            serverId: ServerId,
            messageIds: List<MessageId>,
        ): DataResult<SavedMessageStatusSnapshot> {
            checkedMessageIds += messageIds
            return DataResult.Content(SavedMessageStatusSnapshot(savedIds))
        }
    }

    private fun storeWithRepository(
        scope: CoroutineScope,
        repository: FakeConversationRepository,
        syncCoreEnabled: Boolean,
        savedStatusRepository: SavedStatusRepository? = null,
        flagChecks: MutableList<String?> = mutableListOf(),
        logs: MutableList<String> = mutableListOf(),
    ): Pair<SharedThreadDataSource, SharedThreadStore> {
        val dataSource =
            testSharedThreadDataSource(
                storeScope = scope,
                networkApi = FakeThreadApi(),
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                conversationRepository = repository,
                savedStatusRepository = savedStatusRepository,
                isThreadMergeSyncCoreEnabled = { serverId ->
                    flagChecks += serverId
                    syncCoreEnabled
                },
            )
        val store =
            SharedThreadStore(
                dataSource = dataSource,
                scope = scope,
                diagnosticsLogger = { line -> logs += line },
            )
        return dataSource to store
    }

    @Test
    fun secondaryHydrationAddsReplySummariesAndSavedWhilePreservingHeldFacts() = runTest {
        data class SecondaryOutcome(
            val m1: RaftThreadMessageItem,
            val m2: RaftThreadMessageItem,
            val m3: RaftThreadMessageItem,
            val flagChecksDuringSecondary: List<String?>,
        )

        suspend fun runSecondary(syncCoreEnabled: Boolean): SecondaryOutcome {
            val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
            val m1Initial =
                message(id = "m1", seq = 10, body = "Hi @Ann v1").copy(
                    bodyRevision = 1L,
                    metadata =
                        fullQuestionOpen.toMessageMetadata() +
                            mapOf("messageCard.revision" to "1", "messageCard.card" to "card-v1"),
                    threadChannelId = null,
                )
            val m2Initial = message(id = "m2", seq = 11, body = "still live")
            val m3Initial = message(id = "m3", seq = 12, body = "parent row", replyCount = 0, threadChannelId = null)

            val summariesStarted = CompletableDeferred<Unit>()
            val releaseSummaries = CompletableDeferred<Unit>()
            val repository =
                FakeConversationRepository(
                    threadResult = DataResult.Content(threadSnapshot(messages = listOf(m1Initial, m2Initial, m3Initial))),
                    threadReplySummariesResult =
                        DataResult.Content(
                            ThreadReplySummariesSnapshot(
                                threads =
                                    listOf(
                                        InboxItem(
                                            key = "thread:m3",
                                            kind = InboxItemKind.Thread,
                                            channelId = ChannelId("reply-tc-3"),
                                            channelName = "reply thread",
                                            threadChannelId = ChannelId("reply-tc-3"),
                                            parentChannelId = ChannelId("channel-1"),
                                            parentMessageId = MessageId("m3"),
                                            replyCount = 4,
                                            unreadCount = 1,
                                            firstUnreadMessageId = MessageId("reply-4"),
                                            latestReplies =
                                                listOf(
                                                    ReplyPreview(
                                                        messageId = "reply-4",
                                                        seq = 4,
                                                        content = "latest reply",
                                                        senderId = "u2",
                                                        senderType = "human",
                                                        senderName = "cindy",
                                                        senderAvatarUrl = null,
                                                        createdAt = "2026-12-14T10:10:00Z",
                                                        senderDisplayName = "Cindy",
                                                    ),
                                                ),
                                        ),
                                    ),
                                followedThreadKeys = setOf("thread:m3"),
                            ),
                        ),
                ).also {
                    it.threadReplySummariesStarted = summariesStarted
                    it.releaseThreadReplySummaries = releaseSummaries
                }
            val savedRepo = FakeSavedStatusRepository(savedIds = setOf(MessageId("m1")))
            val flagChecks = mutableListOf<String?>()
            val logs = mutableListOf<String>()
            val (_, store) =
                storeWithRepository(
                    scope = scope,
                    repository = repository,
                    syncCoreEnabled = syncCoreEnabled,
                    savedStatusRepository = savedRepo,
                    flagChecks = flagChecks,
                    logs = logs,
                )

            try {
                store.accept(SharedThreadIntent.Start(basePayload()))
                summariesStarted.await()

                // While secondary hydration is suspended (holding stale `beforeFetch` copies),
                // advance held facts via realtime events: newer edited body, answered card, newer
                // messageCard revision, delegated label + external mention spans, and a retraction on m2.
                store.accept(
                    SharedThreadIntent.ApplyRealtimeEvent(
                        MessageUpdated(
                            message(id = "m1", seq = 10, body = "Hi @Ann v2").copy(
                                bodyRevision = 2L,
                                editedAt = "2026-12-14T10:05:00Z",
                                delegatedBy = friday,
                                externalMentionSpans = listOf(annSpan),
                                metadata =
                                    fullQuestionAnswered.toMessageMetadata() +
                                        mapOf("messageCard.revision" to "2", "messageCard.card" to "card-v2"),
                            ),
                        ),
                    ),
                )
                store.accept(
                    SharedThreadIntent.ApplyRealtimeEvent(
                        MessageUpdated(
                            message(id = "m2", seq = 11, body = "retracted").copy(
                                deletedAt = retractedAt,
                                deletedBy = "u-retractor",
                            ),
                        ),
                    ),
                )

                val flagChecksBeforeRelease = flagChecks.size
                releaseSummaries.complete(Unit)
                testScheduler.advanceUntilIdle()

                assertTrue(
                    logs.any { "thread_secondary_refresh_result" in it && "emitted=true" in it },
                    "secondary hydration should emit projection update: $logs",
                )
                val rows = store.state.value.payload.messages
                return SecondaryOutcome(
                    m1 = rows.first { it.id == "m1" },
                    m2 = rows.first { it.id == "m2" },
                    m3 = rows.first { it.id == "m3" },
                    flagChecksDuringSecondary = flagChecks.drop(flagChecksBeforeRelease),
                )
            } finally {
                releaseSummaries.complete(Unit)
                store.clear()
                scope.cancel()
            }
        }

        for (syncCoreEnabled in listOf(false, true)) {
            val outcome = runSecondary(syncCoreEnabled = syncCoreEnabled)
            assertEquals(
                listOf("server-1"),
                outcome.flagChecksDuringSecondary,
                "secondary hydration queries flag once with provenance serverId (syncCoreEnabled=$syncCoreEnabled)",
            )
            assertTrue(outcome.m1.isSaved, "saved projection lands (syncCoreEnabled=$syncCoreEnabled)")
            assertEquals("Hi @Ann v2", outcome.m1.body)
            assertEquals(2L, outcome.m1.bodyRevision)
            assertEquals("executed", outcome.m1.threadActionCard()?.state)
            assertEquals("2026-12-14T10:00:00Z", outcome.m1.threadActionCard()?.executedAt)
            assertNotNull(outcome.m1.threadActionCard()?.presentationCard?.result)
            assertEquals("2", outcome.m1.metadata["messageCard.revision"])
            assertEquals(friday, outcome.m1.delegatedBy)
            assertEquals(listOf(annSpan), outcome.m1.externalMentionSpans)
            assertEquals(retractedAt, outcome.m2.deletedAt)
            assertEquals("u-retractor", outcome.m2.deletedBy)
            assertEquals(4, outcome.m3.replyCount)
            assertEquals(1, outcome.m3.unreadReplyCount)
            assertTrue(outcome.m3.isThreadFollowed)
            assertEquals("reply-tc-3", outcome.m3.threadChannelId)
        }
    }

    @Test
    fun secondaryHydrationSavedOnlyPreservesMaterializedThreadChannelIdUnderSyncCoreVsLegacy() = runTest {
        data class SavedOnlyOutcome(
            val m1: RaftThreadMessageItem,
            val flagChecksDuringSecondary: List<String?>,
        )

        suspend fun runSavedOnly(syncCoreEnabled: Boolean): SavedOnlyOutcome {
            val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
            val m1Initial =
                message(id = "m1", seq = 10, body = "body v1").copy(
                    bodyRevision = 1L,
                    metadata = fullQuestionOpen.toMessageMetadata(),
                    threadChannelId = null,
                )
            val summariesStarted = CompletableDeferred<Unit>()
            val releaseSummaries = CompletableDeferred<Unit>()
            val repository =
                FakeConversationRepository(
                    threadResult = DataResult.Content(threadSnapshot(messages = listOf(m1Initial))),
                    // Summaries unavailable -> `replySummaries == null`, so secondary hydration
                    // takes the non-rebaseline branch (`withAcceptedThreadRepliesProjection(emptyMap(), latest)`)
                    // before `preserveStableTimelineFrom(latest, heldFacts = heldFacts)`.
                    threadReplySummariesResult = DataResult.Empty(EmptyReason.NoMessages),
                ).also {
                    it.threadReplySummariesStarted = summariesStarted
                    it.releaseThreadReplySummaries = releaseSummaries
                }
            val savedRepo = FakeSavedStatusRepository(savedIds = setOf(MessageId("m1")))
            val flagChecks = mutableListOf<String?>()
            val (_, store) =
                storeWithRepository(
                    scope = scope,
                    repository = repository,
                    syncCoreEnabled = syncCoreEnabled,
                    savedStatusRepository = savedRepo,
                    flagChecks = flagChecks,
                )

            try {
                store.accept(SharedThreadIntent.Start(basePayload()))
                summariesStarted.await()

                // While secondary hydration is suspended with stale `beforeFetch` (`threadChannelId = null`),
                // a live update materializes `threadChannelId = "reply-tc-1"` (with `inlineReplies == null`),
                // plus newer edited body and answered card.
                store.accept(
                    SharedThreadIntent.ApplyRealtimeEvent(
                        MessageUpdated(
                            message(id = "m1", seq = 10, body = "body v2").copy(
                                bodyRevision = 2L,
                                editedAt = "2026-12-14T10:05:00Z",
                                threadChannelId = ChannelId("reply-tc-1"),
                                metadata = fullQuestionAnswered.toMessageMetadata(),
                            ),
                        ),
                    ),
                )

                val flagChecksBeforeRelease = flagChecks.size
                releaseSummaries.complete(Unit)
                testScheduler.advanceUntilIdle()

                return SavedOnlyOutcome(
                    m1 = store.state.value.payload.messages.first { it.id == "m1" },
                    flagChecksDuringSecondary = flagChecks.drop(flagChecksBeforeRelease),
                )
            } finally {
                releaseSummaries.complete(Unit)
                store.clear()
                scope.cancel()
            }
        }

        val legacy = runSavedOnly(syncCoreEnabled = false)
        assertEquals(listOf("server-1"), legacy.flagChecksDuringSecondary)
        assertTrue(legacy.m1.isSaved, "flag OFF still applies saved projection")
        assertEquals("body v2", legacy.m1.body)
        assertEquals("executed", legacy.m1.threadActionCard()?.state)
        assertNull(
            legacy.m1.threadChannelId,
            "flag OFF keeps Legacy behavior untouched (beforeFetch null threadChannelId wins in 3-way projection when inlineReplies is null)",
        )

        val syncCore = runSavedOnly(syncCoreEnabled = true)
        assertEquals(listOf("server-1"), syncCore.flagChecksDuringSecondary)
        assertTrue(syncCore.m1.isSaved, "flag ON applies saved projection")
        assertEquals("body v2", syncCore.m1.body)
        assertEquals("executed", syncCore.m1.threadActionCard()?.state)
        assertEquals(
            "reply-tc-1",
            syncCore.m1.threadChannelId,
            "flag ON routes ThreadSecondaryHydration patch through SyncCore so materialized threadChannelId is preserved",
        )
    }

    @Test
    fun realtimeFoldingDirectLatestRespectsFeatureFlagOffVsOn() = runTest {
        data class FoldOutcome(
            val m1Seq: RaftThreadMessageItem,
            val m2BigIntCard: RaftThreadMessageItem,
            val m3OlderBody: RaftThreadMessageItem,
            val m4Retracted: RaftThreadMessageItem,
            val m5TerminalCard: RaftThreadMessageItem,
            val flagCheckCountDuringEvents: Int,
        )

        suspend fun runRealtimeFolds(syncCoreEnabled: Boolean): FoldOutcome {
            val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
            val initialMessages =
                listOf(
                    message(id = "m1", seq = 10, body = "immutable seq row"),
                    message(id = "m2", seq = 11, body = "bigint card row").copy(
                        metadata = mapOf("messageCard.revision" to "3000000000", "messageCard.card" to "newer-bigint-card"),
                    ),
                    message(id = "m3", seq = 12, body = "edited body v2").copy(
                        bodyRevision = 2L,
                        editedAt = "2026-12-14T10:05:00Z",
                    ),
                    message(id = "m4", seq = 13, body = "retracted").copy(
                        deletedAt = retractedAt,
                        deletedBy = "u-retractor",
                    ),
                    message(id = "m5", seq = 14, body = "answered card row").copy(
                        metadata = fullQuestionAnswered.toMessageMetadata(),
                    ),
                )
            val repository =
                FakeConversationRepository(
                    threadResult = DataResult.Content(threadSnapshot(messages = initialMessages)),
                )
            val flagChecks = mutableListOf<String?>()
            val logs = mutableListOf<String>()
            val (_, store) =
                storeWithRepository(
                    scope = scope,
                    repository = repository,
                    syncCoreEnabled = syncCoreEnabled,
                    flagChecks = flagChecks,
                    logs = logs,
                )

            try {
                store.accept(SharedThreadIntent.Start(basePayload()))
                testScheduler.advanceUntilIdle()
                val checksBeforeEvents = flagChecks.size

                // 1. D4 seq immutability on direct_latest + reaction landing.
                store.accept(
                    SharedThreadIntent.ApplyRealtimeEvent(
                        MessageUpdated(
                            message(id = "m1", seq = 99, body = "immutable seq row").copy(
                                reactions = listOf(MessageReaction(emoji = "🎉", count = 1, reactorIds = listOf("u2"))),
                            ),
                        ),
                    ),
                )

                // 2. Bigint messageCard.revision (> Int.MAX_VALUE) older revision refusal.
                store.accept(
                    SharedThreadIntent.ApplyRealtimeEvent(
                        MessageUpdated(
                            message(id = "m2", seq = 11, body = "bigint card row").copy(
                                metadata = mapOf("messageCard.revision" to "2999999999", "messageCard.card" to "stale-bigint-card"),
                            ),
                        ),
                    ),
                )

                // 3. Older bodyRevision keeps held body while landing live reaction.
                store.accept(
                    SharedThreadIntent.ApplyRealtimeEvent(
                        MessageUpdated(
                            message(id = "m3", seq = 12, body = "stale body v1").copy(
                                bodyRevision = 1L,
                                reactions = listOf(MessageReaction(emoji = "👍", count = 1, reactorIds = listOf("u3"))),
                            ),
                        ),
                    ),
                )

                // 4. Retraction + deletedBy stickiness against stale un-retracted update.
                store.accept(
                    SharedThreadIntent.ApplyRealtimeEvent(
                        MessageUpdated(
                            message(id = "m4", seq = 13, body = "stale un-retracted body").copy(
                                deletedAt = null,
                                deletedBy = null,
                                reactions = listOf(MessageReaction(emoji = "🔥", count = 1, reactorIds = listOf("u4"))),
                            ),
                        ),
                    ),
                )

                // 5. Same-state terminal answered question:ask card lacking one-way optional keys
                // (`closedAt`, `handledBy`): SyncCore restores them via `TakeIncomingWithHeldOptionalKeys`,
                // while Legacy leaves them dropped.
                store.accept(
                    SharedThreadIntent.ApplyRealtimeEvent(
                        MessageUpdated(
                            message(id = "m5", seq = 14, body = "answered card row").copy(
                                metadata =
                                    fullQuestionOpen.copy(
                                        state = "executed",
                                        executedAt = "2026-12-14T10:00:00Z",
                                        closedAt = null,
                                        handledBy = null,
                                        presentationCardJson = answeredPresentation,
                                    ).toMessageMetadata(),
                            ),
                        ),
                    ),
                )

                assertTrue(
                    logs.any { "thread_realtime_apply_result" in it && "source=direct_latest" in it },
                    "expected direct_latest fold log: $logs",
                )
                val rows = store.state.value.payload.messages
                return FoldOutcome(
                    m1Seq = rows.first { it.id == "m1" },
                    m2BigIntCard = rows.first { it.id == "m2" },
                    m3OlderBody = rows.first { it.id == "m3" },
                    m4Retracted = rows.first { it.id == "m4" },
                    m5TerminalCard = rows.first { it.id == "m5" },
                    flagCheckCountDuringEvents = flagChecks.size - checksBeforeEvents,
                )
            } finally {
                store.clear()
                scope.cancel()
            }
        }

        val legacy = runRealtimeFolds(syncCoreEnabled = false)
        assertEquals(5, legacy.flagCheckCountDuringEvents, "each applyRealtimeEvent reads flag once")
        assertEquals(99L, legacy.m1Seq.seq, "flag OFF keeps Legacy incoming-seq behavior")
        assertEquals(listOf("🎉"), legacy.m1Seq.reactions.map { it.emoji })
        assertEquals("2999999999", legacy.m2BigIntCard.metadata["messageCard.revision"], "flag OFF keeps Legacy toIntOrNull cardRevision behavior")
        assertEquals("edited body v2", legacy.m3OlderBody.body)
        assertEquals(listOf("👍"), legacy.m3OlderBody.reactions.map { it.emoji })
        assertEquals(retractedAt, legacy.m4Retracted.deletedAt)
        assertEquals("u-retractor", legacy.m4Retracted.deletedBy)
        assertTrue(legacy.m4Retracted.reactions.isEmpty())
        assertEquals("executed", legacy.m5TerminalCard.threadActionCard()?.state)
        assertNull(legacy.m5TerminalCard.threadActionCard()?.closedAt, "flag OFF keeps Legacy behavior without one-way optional card keys")
        assertNull(legacy.m5TerminalCard.threadActionCard()?.handledBy)

        val syncCore = runRealtimeFolds(syncCoreEnabled = true)
        assertEquals(5, syncCore.flagCheckCountDuringEvents, "each applyRealtimeEvent reads flag once")
        assertEquals(10L, syncCore.m1Seq.seq, "flag ON enforces D4 held seq immutability on realtime fold")
        assertEquals(listOf("🎉"), syncCore.m1Seq.reactions.map { it.emoji }, "flag ON still lands live reaction")
        assertEquals("3000000000", syncCore.m2BigIntCard.metadata["messageCard.revision"], "flag ON enforces bigint messageCard.revision")
        assertEquals("newer-bigint-card", syncCore.m2BigIntCard.metadata["messageCard.card"])
        assertEquals("edited body v2", syncCore.m3OlderBody.body)
        assertEquals(listOf("👍"), syncCore.m3OlderBody.reactions.map { it.emoji })
        assertEquals(retractedAt, syncCore.m4Retracted.deletedAt, "flag ON preserves held retraction")
        assertEquals("u-retractor", syncCore.m4Retracted.deletedBy, "flag ON preserves sticky deletedBy")
        assertTrue(syncCore.m4Retracted.reactions.isEmpty())
        assertEquals("executed", syncCore.m5TerminalCard.threadActionCard()?.state)
        assertEquals("2026-12-14T10:00:00Z", syncCore.m5TerminalCard.threadActionCard()?.executedAt)
        assertEquals("2026-12-14T10:00:01Z", syncCore.m5TerminalCard.threadActionCard()?.closedAt, "flag ON restores one-way closedAt via SyncCore")
        assertEquals(handledByMaya, syncCore.m5TerminalCard.threadActionCard()?.handledBy, "flag ON restores one-way handledBy via SyncCore")
        assertNotNull(syncCore.m5TerminalCard.threadActionCard()?.presentationCard?.result)
    }

    @Test
    fun realtimeFoldingInFlightGapRespectsFeatureFlagOffVsOn() = runTest {
        data class InFlightGapOutcome(
            val messages: List<RaftThreadMessageItem>,
            val flagChecksDuringInFlightGap: List<String?>,
            val logs: List<String>,
        )

        suspend fun runInFlightGap(syncCoreEnabled: Boolean): InFlightGapOutcome {
            val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
            val initialMessages =
                listOf(
                    message(id = "m1", seq = 10, body = "Hi @Ann v2").copy(
                        bodyRevision = 2L,
                        editedAt = "2026-12-14T10:05:00Z",
                        delegatedBy = friday,
                        externalMentionSpans = listOf(annSpan),
                        metadata =
                            fullQuestionAnswered.toMessageMetadata() +
                                mapOf("messageCard.revision" to "2", "messageCard.card" to "card-v2"),
                    ),
                    message(id = "m2", seq = 11, body = "retracted").copy(
                        deletedAt = retractedAt,
                        deletedBy = "u-retractor",
                    ),
                )
            val gapStarted = CompletableDeferred<Unit>()
            val releaseGap = CompletableDeferred<Unit>()
            val repository =
                FakeConversationRepository(
                    threadResult = DataResult.Content(threadSnapshot(messages = initialMessages)),
                ).also {
                    it.latestStarted = gapStarted
                    it.releaseLatest = releaseGap
                    it.latestResult =
                        DataResult.Content(
                            threadSnapshot(
                                messages =
                                    listOf(
                                        initialMessages[0],
                                        initialMessages[1],
                                        message(id = "m12", seq = 12, body = "missing seq 12"),
                                        message(id = "m13", seq = 13, body = "trigger seq 13"),
                                    ),
                            ),
                        )
                }
            val flagChecks = mutableListOf<String?>()
            val logs = mutableListOf<String>()
            val (_, store) =
                storeWithRepository(
                    scope = scope,
                    repository = repository,
                    syncCoreEnabled = syncCoreEnabled,
                    flagChecks = flagChecks,
                    logs = logs,
                )

            try {
                store.accept(SharedThreadIntent.Start(basePayload()))
                testScheduler.advanceUntilIdle()

                // Trigger gap recovery (seq 13 > 11 + 1); catch-up suspends on `releaseGap`.
                val triggerJob =
                    scope.launch {
                        store.accept(
                            SharedThreadIntent.ApplyRealtimeEvent(
                                MessageNew(message(id = "m13", seq = 13, body = "trigger seq 13")),
                            ),
                        )
                    }
                gapStarted.await()

                val checksBeforeInFlightGap = flagChecks.size
                // Deliver a gapped SyncResumeResponse while recovery is in flight -> hits
                // `ThreadRealtimeFolding.kt:471` (`source=in_flight_gap`).
                store.accept(
                    SharedThreadIntent.ApplyRealtimeEvent(
                        SyncResumeResponse(
                            messages =
                                listOf(
                                    message(id = "m1", seq = 10, body = "Hi @Ann v1").copy(
                                        bodyRevision = 1L,
                                        metadata =
                                            fullQuestionOpen.toMessageMetadata() +
                                                mapOf("messageCard.revision" to "1", "messageCard.card" to "card-v1"),
                                    ),
                                    message(id = "m2", seq = 11, body = "stale un-retracted").copy(
                                        deletedAt = null,
                                        deletedBy = null,
                                    ),
                                    message(id = "m15", seq = 15, body = "folded during gap"),
                                ),
                            currentSeq = 15L,
                            hasMore = false,
                        ),
                    ),
                )
                val checksDuringInFlightGap = flagChecks.drop(checksBeforeInFlightGap)
                val snapshotDuringGap = store.state.value.payload.messages

                releaseGap.complete(Unit)
                triggerJob.join()
                testScheduler.advanceUntilIdle()

                return InFlightGapOutcome(
                    messages = snapshotDuringGap,
                    flagChecksDuringInFlightGap = checksDuringInFlightGap,
                    logs = logs.toList(),
                )
            } finally {
                releaseGap.complete(Unit)
                store.clear()
                scope.cancel()
            }
        }

        for (syncCoreEnabled in listOf(false, true)) {
            val outcome = runInFlightGap(syncCoreEnabled = syncCoreEnabled)
            assertTrue(
                outcome.logs.any { "thread_realtime_apply_result" in it && "source=in_flight_gap" in it },
                "expected in_flight_gap fold log (syncCoreEnabled=$syncCoreEnabled): ${outcome.logs}",
            )
            assertEquals(
                listOf("server-1"),
                outcome.flagChecksDuringInFlightGap,
                "in_flight_gap fold queries flag once with serverId (syncCoreEnabled=$syncCoreEnabled)",
            )
            assertTrue(
                outcome.messages.any { it.id == "m15" && it.body == "folded during gap" },
                "gapped SyncResumeResponse row should fold onto timeline (syncCoreEnabled=$syncCoreEnabled)",
            )
            val m1 = outcome.messages.first { it.id == "m1" }
            assertEquals("Hi @Ann v2", m1.body)
            assertEquals(2L, m1.bodyRevision)
            assertEquals("executed", m1.threadActionCard()?.state)
            assertEquals("2", m1.metadata["messageCard.revision"])
            assertEquals(friday, m1.delegatedBy)
            assertEquals(listOf(annSpan), m1.externalMentionSpans)
            val m2 = outcome.messages.first { it.id == "m2" }
            assertEquals(retractedAt, m2.deletedAt)
            assertEquals("u-retractor", m2.deletedBy)
        }
    }

    @Test
    fun preserveStableTimelineFromDefaultRemainsLegacyPerSection8() {
        // §8 / Tenny Change #1: Step 4 MUST NOT flip the default of preserveStableTimelineFrom
        // to SyncCore and MUST NOT remove Legacy (both wait for Step 6).
        val held =
            RaftThreadScreenPayload(
                title = "#general",
                status = "content",
                messages =
                    listOf(
                        RaftThreadMessageItem(
                            id = "m1",
                            seq = 10L,
                            authorId = "u1",
                            authorName = "Alice",
                            body = "edited v2",
                            bodyRevision = 2L,
                            editedAt = "2026-12-14T10:05:00Z",
                            timestampLabel = "10:05",
                            metadata = mapOf("messageCard.revision" to "2", "messageCard.card" to "newer"),
                        ),
                    ),
            )
        val staleIncoming =
            held.copy(
                messages =
                    listOf(
                        held.messages.single().copy(
                            seq = 99L,
                            body = "stale v1",
                            bodyRevision = 1L,
                            editedAt = null,
                            metadata = mapOf("messageCard.revision" to "1", "messageCard.card" to "older"),
                        ),
                    ),
            )

        val defaultMerged = staleIncoming.preserveStableTimelineFrom(previous = held)
        assertFalse(defaultMerged.messages.single().body == "edited v2", "default heldFacts must remain Legacy until Step 6")
        assertEquals("stale v1", defaultMerged.messages.single().body)
        assertEquals("1", defaultMerged.messages.single().metadata["messageCard.revision"])
        assertEquals(99L, defaultMerged.messages.single().seq)
    }
}
