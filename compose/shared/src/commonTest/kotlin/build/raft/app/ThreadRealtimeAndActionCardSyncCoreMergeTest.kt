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
import build.raft.app.data.InMemoryRaftAuthSessionStore
import build.raft.app.data.ThreadActionCard
import build.raft.app.data.ThreadActionCardHandledBy
import build.raft.app.data.ThreadActionCardQuestion
import build.raft.app.data.toMessageMetadata
import build.raft.app.model.ExternalMentionSpan
import build.raft.app.model.MessageDelegatedBy
import build.raft.app.model.MessageNew
import build.raft.app.model.MessageReaction
import build.raft.app.model.MessageUpdated
import build.raft.app.model.SyncResumeResponse
import build.raft.app.thread.RaftThreadAttachmentItem
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.RaftThreadReactionItem
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.SharedThreadDataSource
import build.raft.app.thread.SharedThreadIntent
import build.raft.app.thread.SharedThreadStore
import build.raft.app.thread.ThreadHeldFactsMerge
import build.raft.app.thread.ThreadMergeSyncCoreLogTag
import build.raft.app.thread.ThreadMessageDeliverySending
import build.raft.app.thread.ThreadTransientLocalSendIdPrefix
import build.raft.app.thread.applyRealtimeEvent
import build.raft.app.thread.mergeRealtimeUpdate
import build.raft.app.thread.threadActionCard
import build.raft.app.thread.toRaftThreadPayload
import build.raft.app.thread.withActionCard
import build.raft.messagesync.core.MessageSeqConflict
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest

/**
 * #wg-mobile-feedback:#378 Step 5: routes realtime updates (U: [mergeRealtimeUpdate]), realtime
 * new / SyncResume message merges (N: `applyRealtimeMessages`), and action-card answer commits
 * (A: [withActionCard]) through `:message-sync-core` behind `mobile_thread_merge_sync_core_v0`,
 * enforcing Decision D4 (`seq` immutable once known + structured conflict trace) while keeping
 * [ThreadHeldFactsMerge.Legacy] as the default and 100% untouched when OFF.
 */
class ThreadRealtimeAndActionCardSyncCoreMergeTest {
    private val friday = MessageDelegatedBy(id = "agent-friday", name = "Friday")
    private val thumbsUp = RaftThreadReactionItem(emoji = "👍", count = 1, reactorIds = listOf("u2"))
    private val party = RaftThreadReactionItem(emoji = "🎉", count = 1, reactorIds = listOf("u3"))
    private val planAttachment = RaftThreadAttachmentItem(id = "att-1", name = "plan.pdf", mimeType = "application/pdf", commentCount = 2)
    private val t1 = "2026-12-15T01:00:00Z"
    private val t2 = "2026-12-15T01:05:00Z"
    private val t3 = "2026-12-15T01:10:00Z"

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

    private fun openCard(
        state: String = "prepared",
        confirmationVersion: Int? = 1,
        expiresAt: String? = "2026-12-20T00:00:00Z",
        requesterUserId: String? = "u1",
    ) = ThreadActionCard(
        type = "question:ask",
        state = state,
        confirmationVersion = confirmationVersion,
        sourceServerId = "server-1",
        requestId = "req-1",
        requesterUserId = requesterUserId,
        expiresAt = expiresAt,
        presentationCardJson = askedPresentation,
        questions = listOf(ThreadActionCardQuestion(kind = "single_choice", options = 2, widestOptionColumns = 10)),
    )

    private fun executedCard(
        confirmationVersion: Int? = 1,
        executedAt: String? = t2,
        includeResult: Boolean = true,
        includeOptionalKeys: Boolean = true,
    ) = ThreadActionCard(
        type = "question:ask",
        state = "executed",
        confirmationVersion = confirmationVersion,
        executedAt = executedAt,
        sourceServerId = if (includeOptionalKeys) "server-1" else null,
        requestId = "req-1",
        requesterUserId = if (includeOptionalKeys) "u1" else null,
        expiresAt = if (includeOptionalKeys) "2026-12-20T00:00:00Z" else null,
        closedAt = if (includeOptionalKeys) t2 else null,
        handledBy = if (includeOptionalKeys) handledByMaya else null,
        presentationCardJson = if (includeResult) answeredPresentation else askedPresentation,
        questions = listOf(ThreadActionCardQuestion(kind = "single_choice", options = 2, widestOptionColumns = 10)),
    )

    private fun row(
        id: String = "m1",
        seq: Long? = 10L,
        body: String = "Hi @Ann",
        bodyRevision: Long? = null,
        editedAt: String? = null,
        deletedAt: String? = null,
        deletedBy: String? = null,
        delegatedBy: MessageDelegatedBy? = null,
        spans: List<ExternalMentionSpan> = emptyList(),
        reactions: List<RaftThreadReactionItem> = emptyList(),
        attachments: List<RaftThreadAttachmentItem> = emptyList(),
        metadata: Map<String, String> = emptyMap(),
    ) = RaftThreadMessageItem(
        id = id,
        authorId = "u1",
        authorName = "Alice",
        authorKind = "human",
        timestampLabel = t1,
        seq = seq,
        body = body,
        bodyRevision = bodyRevision,
        editedAt = editedAt,
        deletedAt = deletedAt,
        deletedBy = deletedBy,
        delegatedBy = delegatedBy,
        externalMentionSpans = spans,
        reactions = reactions,
        attachments = attachments,
        metadata = metadata,
    )

    private fun storeWithRepository(
        scope: CoroutineScope,
        repository: FakeConversationRepository,
        syncCoreEnabled: Boolean,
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
    fun syncResumeAndMessageNewDuplicateIdReplacesWithNewerAndRejectsOlderUnderSyncCore() = runTest {
        data class ResumeOutcome(
            val mUpgraded: RaftThreadMessageItem,
            val mProtected: RaftThreadMessageItem,
            val mLargeCardRev: RaftThreadMessageItem,
            val mLocalUnchanged: RaftThreadMessageItem,
        )

        suspend fun runScenario(syncCoreEnabled: Boolean): ResumeOutcome {
            val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
            val initialMessages =
                listOf(
                    // Will receive a NEWER body + answered card on SyncResume.
                    message(id = "m-upgrade", seq = 10, body = "draft v1").copy(
                        bodyRevision = 1L,
                        metadata = openCard("prepared").toMessageMetadata(),
                    ),
                    // Already holds NEWER body + executed card; SyncResume brings STALE body + frozen card + new reaction.
                    message(id = "m-protect", seq = 11, body = "final v2").copy(
                        bodyRevision = 2L,
                        editedAt = t2,
                        metadata = executedCard(confirmationVersion = 1).toMessageMetadata(),
                    ),
                    // Holds messageCard.revision > Int.MAX_VALUE; SyncResume brings higher revision, then older revision.
                    message(id = "m-card-rev", seq = 12, body = "card").copy(
                        metadata = mapOf("messageCard.revision" to "3000000001", "messageCard.card" to "v3000000001"),
                    ),
                )
            val repository =
                FakeConversationRepository(
                    threadResult = DataResult.Content(threadSnapshot(messages = initialMessages)),
                )
            val (_, store) = storeWithRepository(scope, repository, syncCoreEnabled = syncCoreEnabled)
            try {
                store.accept(SharedThreadIntent.Start(basePayload()))
                val localSend =
                    row(id = "${ThreadTransientLocalSendIdPrefix}local-1", seq = null, body = "local draft")
                        .copy(deliveryState = ThreadMessageDeliverySending)
                val baseWithLocal = store.state.value.payload.copy(messages = store.state.value.payload.messages + localSend)

                // Direct check on local-send exclusion in applyRealtimeEvent(SyncResumeResponse).
                val afterLocalResume =
                    baseWithLocal.applyRealtimeEvent(
                        event =
                            SyncResumeResponse(
                                messages =
                                    listOf(
                                        message(id = localSend.id, seq = 99, body = "mutated by server"),
                                    ),
                                currentSeq = 99L,
                                hasMore = false,
                            ),
                        currentUserId = "u1",
                        heldFacts = if (syncCoreEnabled) ThreadHeldFactsMerge.SyncCore else ThreadHeldFactsMerge.Legacy,
                    )
                val mLocal = afterLocalResume.messages.single { it.id == localSend.id }

                // Store-level SyncResume with duplicate-id rows:
                // 1) m-upgrade gets newer bodyRevision=2 + executed card
                // 2) m-protect gets stale bodyRevision=1 + stale frozen card + new reaction
                // 3) m-card-rev gets newer big-int cardRevision=3000000005
                store.accept(
                    SharedThreadIntent.ApplyRealtimeEvent(
                        SyncResumeResponse(
                            messages =
                                listOf(
                                    message(id = "m-upgrade", seq = 10, body = "edited v2").copy(
                                        bodyRevision = 2L,
                                        editedAt = t2,
                                        metadata = executedCard(confirmationVersion = 1).toMessageMetadata(),
                                    ),
                                    message(id = "m-protect", seq = 11, body = "stale v1").copy(
                                        bodyRevision = 1L,
                                        metadata = openCard("frozen", confirmationVersion = 1).toMessageMetadata(),
                                        reactions = listOf(MessageReaction(emoji = "🎉", count = 1, reactorIds = listOf("u3"))),
                                    ),
                                    message(id = "m-card-rev", seq = 12, body = "card").copy(
                                        metadata = mapOf("messageCard.revision" to "3000000005", "messageCard.card" to "v3000000005"),
                                    ),
                                ),
                            currentSeq = 12L,
                            hasMore = false,
                        ),
                    ),
                )
                // Follow-up duplicate MessageNew with OLDER big-int cardRevision=3000000002 must not downgrade.
                store.accept(
                    SharedThreadIntent.ApplyRealtimeEvent(
                        MessageNew(
                            message(id = "m-card-rev", seq = 12, body = "stale card").copy(
                                metadata = mapOf("messageCard.revision" to "3000000002", "messageCard.card" to "v3000000002"),
                            ),
                        ),
                    ),
                )

                val messages = store.state.value.payload.messages
                return ResumeOutcome(
                    mUpgraded = messages.single { it.id == "m-upgrade" },
                    mProtected = messages.single { it.id == "m-protect" },
                    mLargeCardRev = messages.single { it.id == "m-card-rev" },
                    mLocalUnchanged = mLocal,
                )
            } finally {
                scope.cancel()
            }
        }

        val off = runScenario(syncCoreEnabled = false)
        val on = runScenario(syncCoreEnabled = true)

        // Flag ON (SyncCore): closes N/SyncResume gap in rows 5, 6, 7 while rejecting stale copies.
        assertEquals("edited v2", on.mUpgraded.body)
        assertEquals(2L, on.mUpgraded.bodyRevision)
        assertEquals("executed", on.mUpgraded.threadActionCard()?.state)
        assertEquals(t2, on.mUpgraded.threadActionCard()?.executedAt)

        assertEquals("final v2", on.mProtected.body)
        assertEquals(2L, on.mProtected.bodyRevision)
        assertEquals("executed", on.mProtected.threadActionCard()?.state, "stale frozen card must never reopen executed")
        assertEquals(listOf("🎉"), on.mProtected.reactions.map { it.emoji }, "D3: reaction still lands on older-body resume copy")

        assertEquals("3000000005", on.mLargeCardRev.metadata["messageCard.revision"])
        assertEquals("v3000000005", on.mLargeCardRev.metadata["messageCard.card"])
        assertEquals("local draft", on.mLocalUnchanged.body)
        assertEquals(ThreadMessageDeliverySending, on.mLocalUnchanged.deliveryState)

        // Flag OFF (Legacy): held copy unconditionally wins on duplicate id (exact pre-Step-5 behavior).
        assertEquals("draft v1", off.mUpgraded.body)
        assertEquals("prepared", off.mUpgraded.threadActionCard()?.state)
        assertEquals("3000000001", off.mLargeCardRev.metadata["messageCard.revision"])
        assertEquals("local draft", off.mLocalUnchanged.body)
    }

    @Test
    fun d4SeqImmutableOnceKnownPositiveOnlyFillAndEmitsStructuredConflictTrace() = runBlocking {
        // 1. Direct unit check of D4 positive-only fill + platform log warning sink.
        val platformLogs = mutableListOf<Triple<String, String, String>>()
        installRaftPlatformLogSink { level, tag, msg -> platformLogs += Triple(level, tag, msg) }
        try {
            val heldNoSeq = row(id = "m-fill", seq = null, body = "hello")
            assertEquals(null, heldNoSeq.mergeRealtimeUpdate(row(id = "m-fill", seq = 0L), heldFacts = ThreadHeldFactsMerge.SyncCore).seq)
            assertEquals(null, heldNoSeq.mergeRealtimeUpdate(row(id = "m-fill", seq = -7L), heldFacts = ThreadHeldFactsMerge.SyncCore).seq)
            assertEquals(42L, heldNoSeq.mergeRealtimeUpdate(row(id = "m-fill", seq = 42L), heldFacts = ThreadHeldFactsMerge.SyncCore).seq)

            val heldSeq10 = row(id = "m-d4", seq = 10L, body = "hello")
            // Absent incoming seq keeps held seq without emitting a conflict.
            val callbackConflicts = mutableListOf<Pair<String, MessageSeqConflict>>()
            val absentSeq =
                heldSeq10.mergeRealtimeUpdate(
                    update = row(id = "m-d4", seq = null, body = "hello edited"),
                    heldFacts = ThreadHeldFactsMerge.SyncCore,
                    onSeqConflict = { id, c -> callbackConflicts += id to c },
                )
            assertEquals(10L, absentSeq.seq)
            assertEquals("hello edited", absentSeq.body)
            assertTrue(callbackConflicts.isEmpty(), "absent incoming seq must not emit conflict")

            // Differing positive incoming seq keeps held seq AND emits both callback and platform warning.
            val conflicting =
                heldSeq10.mergeRealtimeUpdate(
                    update = row(id = "m-d4", seq = 99L, body = "hello v2"),
                    heldFacts = ThreadHeldFactsMerge.SyncCore,
                    onSeqConflict = { id, c -> callbackConflicts += id to c },
                )
            assertEquals(10L, conflicting.seq)
            assertEquals("hello v2", conflicting.body)
            assertEquals(listOf("m-d4" to MessageSeqConflict(heldSeq = 10L, incomingSeq = 99L)), callbackConflicts)

            // Legacy (flag OFF) preserves incoming-wins seq and emits no conflict.
            val legacyConflicts = mutableListOf<Pair<String, MessageSeqConflict>>()
            val legacyMerged =
                heldSeq10.mergeRealtimeUpdate(
                    update = row(id = "m-d4", seq = 99L, body = "hello v2"),
                    heldFacts = ThreadHeldFactsMerge.Legacy,
                    onSeqConflict = { id, c -> legacyConflicts += id to c },
                )
            assertEquals(99L, legacyMerged.seq)
            assertTrue(legacyConflicts.isEmpty())

            flushRaftPlatformLogsForTest()
        } finally {
            installRaftPlatformLogSink(null)
        }

        val seqConflictWarns =
            platformLogs.filter { (level, tag, msg) ->
                level == "warn" && tag == ThreadMergeSyncCoreLogTag && msg.startsWith("thread_merge_seq_conflict ")
            }
        assertEquals(
            1,
            seqConflictWarns.size,
            "expected exactly one platform warn for D4 seq conflict, got $platformLogs",
        )
        assertEquals(
            "thread_merge_seq_conflict messageId=m-d4 heldSeq=10 incomingSeq=99",
            seqConflictWarns.single().third,
        )
    }

    @Test
    fun storeRealtimeUpdateAndSyncResumeEmitD4DiagnosticsTraceWhenFlagEnabled() = runTest {
        suspend fun runD4StoreCheck(syncCoreEnabled: Boolean): Pair<Long?, List<String>> {
            val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
            val repository =
                FakeConversationRepository(
                    threadResult = DataResult.Content(threadSnapshot(messages = listOf(message(id = "m1", seq = 10, body = "initial")))),
                )
            val logs = mutableListOf<String>()
            val (_, store) = storeWithRepository(scope, repository, syncCoreEnabled = syncCoreEnabled, logs = logs)
            try {
                store.accept(SharedThreadIntent.Start(basePayload()))
                store.accept(
                    SharedThreadIntent.ApplyRealtimeEvent(
                        MessageUpdated(message(id = "m1", seq = 77, body = "updated")),
                    ),
                )
                store.accept(
                    SharedThreadIntent.ApplyRealtimeEvent(
                        SyncResumeResponse(
                            messages = listOf(message(id = "m1", seq = 88, body = "resumed")),
                            currentSeq = 88L,
                            hasMore = false,
                        ),
                    ),
                )
                val seq = store.state.value.payload.messages.single { it.id == "m1" }.seq
                return seq to logs.filter { it.startsWith("thread_merge_seq_conflict ") }
            } finally {
                scope.cancel()
            }
        }

        val (legacySeq, legacyConflicts) = runD4StoreCheck(syncCoreEnabled = false)
        val (syncCoreSeq, syncCoreConflicts) = runD4StoreCheck(syncCoreEnabled = true)

        assertEquals(10L, syncCoreSeq, "SyncCore keeps immutable held seq=10")
        assertEquals(
            listOf(
                "thread_merge_seq_conflict threadId=channel-1 messageId=m1 heldSeq=10 incomingSeq=77",
                "thread_merge_seq_conflict threadId=channel-1 messageId=m1 heldSeq=10 incomingSeq=88",
            ),
            syncCoreConflicts,
        )

        assertEquals(77L, legacySeq, "Legacy MessageUpdated takes incoming seq=77; Legacy SyncResume keeps held copy")
        assertTrue(legacyConflicts.isEmpty(), "Legacy must emit no D4 conflict trace")
    }

    @Test
    fun mergeRealtimeUpdateSyncCoreKeepsReactionOverlayRetractionAndActivityPreviewSemantics() {
        val held =
            row(
                id = "m1",
                seq = 10L,
                body = "edited body @Ann",
                bodyRevision = 2L,
                editedAt = t2,
                delegatedBy = friday,
                spans = listOf(ExternalMentionSpan(id = "ext-ann", label = "@Ann", start = 12, end = 16)),
                reactions = listOf(thumbsUp, party),
                attachments = listOf(planAttachment),
                metadata = mapOf("messageCard.revision" to "5", "messageCard.card" to "r5"),
            )

        // 1. Removing the last reaction via reactionUpdate = emptyList() succeeds under SyncCore.
        val lastReactionRemoved =
            held.mergeRealtimeUpdate(
                update = row(id = "m1", seq = 10L, body = ""),
                reactionUpdate = emptyList(),
                preserveExistingReactions = false,
                heldFacts = ThreadHeldFactsMerge.SyncCore,
            )
        assertEquals(emptyList(), lastReactionRemoved.reactions)
        assertEquals("edited body @Ann", lastReactionRemoved.body)
        assertEquals(listOf(planAttachment), lastReactionRemoved.attachments)

        // 2. preserveExistingReactions = true protects in-flight user tap.
        val preserved =
            held.mergeRealtimeUpdate(
                update = row(id = "m1", seq = 10L, body = "", reactions = emptyList()),
                reactionUpdate = emptyList(),
                preserveExistingReactions = true,
                heldFacts = ThreadHeldFactsMerge.SyncCore,
            )
        assertEquals(listOf(thumbsUp, party), preserved.reactions)

        // 3. Refused whole copy (older cardRevision) must NOT apply reactionUpdate.
        val refusedOlderCard =
            held.mergeRealtimeUpdate(
                update =
                    row(
                        id = "m1",
                        seq = 10L,
                        body = "stale card",
                        metadata = mapOf("messageCard.revision" to "4", "messageCard.card" to "r4"),
                    ),
                reactionUpdate = emptyList(),
                heldFacts = ThreadHeldFactsMerge.SyncCore,
            )
        assertSame(held, refusedOlderCard)
        assertEquals(listOf(thumbsUp, party), refusedOlderCard.reactions)

        // 4. D3: older bodyRevision keeps held body/spans while letting reactionUpdate land.
        val olderBodyWithReaction =
            held.mergeRealtimeUpdate(
                update = row(id = "m1", seq = 10L, body = "stale body", bodyRevision = 1L),
                reactionUpdate = listOf(party, thumbsUp),
                heldFacts = ThreadHeldFactsMerge.SyncCore,
            )
        assertEquals("edited body @Ann", olderBodyWithReaction.body)
        assertEquals(2L, olderBodyWithReaction.bodyRevision)
        assertEquals(listOf(thumbsUp, party), olderBodyWithReaction.reactions, "orderedLike preserves held reaction order")

        // 5. Retraction with blank body + non-empty reactionUpdate clears body, reactions, attachments, spans.
        val retracted =
            held.mergeRealtimeUpdate(
                update = row(id = "m1", seq = 10L, body = "", deletedAt = t3, deletedBy = "owner"),
                reactionUpdate = listOf(thumbsUp),
                preserveExistingReactions = true,
                heldFacts = ThreadHeldFactsMerge.SyncCore,
            )
        assertEquals(t3, retracted.deletedAt)
        assertEquals("owner", retracted.deletedBy)
        assertEquals("", retracted.body)
        assertEquals(emptyList(), retracted.reactions)
        assertEquals(emptyList(), retracted.attachments)
        assertEquals(emptyList(), retracted.externalMentionSpans)

        // 6. Activity preview truncated flag: cleared by accepted full body, kept on sparse blank body or rejected older body.
        val truncatedSeed =
            row(id = "m-seed", seq = 20L, body = "cut preview…", bodyRevision = 2L, editedAt = t2).copy(
                activityPreviewSeed = true,
                activityPreviewTruncated = true,
            )
        val afterSparse =
            truncatedSeed.mergeRealtimeUpdate(
                update = row(id = "m-seed", seq = 20L, body = ""),
                heldFacts = ThreadHeldFactsMerge.SyncCore,
            )
        assertTrue(afterSparse.activityPreviewTruncated)
        val afterOlderBody =
            truncatedSeed.mergeRealtimeUpdate(
                update = row(id = "m-seed", seq = 20L, body = "old body", bodyRevision = 1L),
                heldFacts = ThreadHeldFactsMerge.SyncCore,
            )
        assertTrue(afterOlderBody.activityPreviewTruncated, "rejected older body must not clear truncated flag")
        assertEquals("cut preview…", afterOlderBody.body)
        val afterFullBody =
            truncatedSeed.mergeRealtimeUpdate(
                update = row(id = "m-seed", seq = 20L, body = "full canonical text", bodyRevision = 2L, editedAt = t2),
                heldFacts = ThreadHeldFactsMerge.SyncCore,
            )
        assertFalse(afterFullBody.activityPreviewTruncated)
        assertFalse(afterFullBody.activityPreviewSeed)
        assertEquals("full canonical text", afterFullBody.body)
    }

    @Test
    fun staleFrozenCardNeverReopensExecutedCardAndWithActionCardRoutesThroughMergeActionCardFacts() = runTest {
        val heldExecuted = row(id = "m-card", seq = 10L, metadata = executedCard(confirmationVersion = 1).toMessageMetadata())
        val payloadWithExecuted =
            RaftThreadScreenPayload(
                sourceThreadId = "channel-1",
                status = "content",
                messages = listOf(heldExecuted),
                originMessage = heldExecuted,
            )

        // 1. Stale `frozen` card cannot reopen `executed` on mergeRealtimeUpdate or withActionCard under SyncCore.
        val staleFrozen = openCard(state = "frozen", confirmationVersion = 1)
        val rtMerged =
            heldExecuted.mergeRealtimeUpdate(
                update = row(id = "m-card", seq = 10L, metadata = staleFrozen.toMessageMetadata()),
                heldFacts = ThreadHeldFactsMerge.SyncCore,
            )
        assertEquals("executed", rtMerged.threadActionCard()?.state)

        val cardKeepHeld = payloadWithExecuted.withActionCard("m-card", staleFrozen, heldFacts = ThreadHeldFactsMerge.SyncCore)
        assertEquals("executed", cardKeepHeld.messages.single().threadActionCard()?.state)
        assertEquals("executed", cardKeepHeld.originMessage?.threadActionCard()?.state)

        // 2. Same terminal state without executedAt/result keeps held card (#6746).
        val rebuiltWithoutServerProof =
            executedCard(confirmationVersion = 1, executedAt = null, includeResult = false, includeOptionalKeys = false)
        val keptProof =
            payloadWithExecuted.withActionCard("m-card", rebuiltWithoutServerProof, heldFacts = ThreadHeldFactsMerge.SyncCore)
        assertEquals(t2, keptProof.messages.single().threadActionCard()?.executedAt)
        assertNotNull(keptProof.messages.single().threadActionCard()?.presentationCard?.result)

        // 3. Reopen with strictly higher confirmationVersion takes incoming and clears terminal closedAt/handledBy.
        val reopenedCard = openCard(state = "prepared", confirmationVersion = 2)
        val reopened = payloadWithExecuted.withActionCard("m-card", reopenedCard, heldFacts = ThreadHeldFactsMerge.SyncCore)
        assertEquals("prepared", reopened.messages.single().threadActionCard()?.state)
        assertEquals(2, reopened.messages.single().threadActionCard()?.confirmationVersion)
        assertNull(reopened.messages.single().threadActionCard()?.closedAt)
        assertNull(reopened.messages.single().threadActionCard()?.handledBy)

        // 4. TakeIncomingWithHeldOptionalKeys: advancing open -> executed preserves one-way optional keys
        //    (expiresAt, requesterUserId, sourceServerId) when incoming omits them under SyncCore,
        //    while Legacy (flag OFF) keeps exact pre-Step-5 behavior.
        suspend fun runApplyActionCardStore(syncCoreEnabled: Boolean): Pair<ThreadActionCard?, List<String?>> {
            val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
            val initial =
                message(id = "m-card", seq = 10, body = "question").copy(
                    metadata = openCard(state = "prepared", confirmationVersion = 1).toMessageMetadata(),
                )
            val repository = FakeConversationRepository(threadResult = DataResult.Content(threadSnapshot(messages = listOf(initial))))
            val flagChecks = mutableListOf<String?>()
            val (_, store) = storeWithRepository(scope, repository, syncCoreEnabled = syncCoreEnabled, flagChecks = flagChecks)
            try {
                store.accept(SharedThreadIntent.Start(basePayload()))
                val checksBefore = flagChecks.size
                val minimalExecuted =
                    executedCard(
                        confirmationVersion = 1,
                        executedAt = t2,
                        includeResult = true,
                        includeOptionalKeys = false,
                    )
                store.accept(SharedThreadIntent.ApplyActionCard("m-card", minimalExecuted))
                // Follow-up stale frozen card via ApplyActionCard must be ignored.
                store.accept(SharedThreadIntent.ApplyActionCard("m-card", openCard(state = "frozen", confirmationVersion = 1)))
                val finalCard = store.state.value.payload.messages.single { it.id == "m-card" }.threadActionCard()
                return finalCard to flagChecks.drop(checksBefore)
            } finally {
                scope.cancel()
            }
        }

        val (legacyCard, legacyChecks) = runApplyActionCardStore(syncCoreEnabled = false)
        val (syncCoreCard, syncCoreChecks) = runApplyActionCardStore(syncCoreEnabled = true)

        assertEquals(listOf("server-1", "server-1"), syncCoreChecks, "one flag lookup per ApplyActionCard")
        assertEquals(listOf("server-1", "server-1"), legacyChecks)
        assertEquals("executed", syncCoreCard?.state)
        assertEquals("2026-12-20T00:00:00Z", syncCoreCard?.expiresAt, "SyncCore preserves held one-way expiresAt")
        assertEquals("u1", syncCoreCard?.requesterUserId, "SyncCore preserves held one-way requesterUserId")
        assertEquals("server-1", syncCoreCard?.sourceServerId, "SyncCore preserves held one-way sourceServerId")

        assertEquals("executed", legacyCard?.state)
        assertNull(legacyCard?.expiresAt, "Legacy keeps exact pre-Step-5 behavior when flag OFF")
        assertNull(legacyCard?.requesterUserId, "Legacy keeps exact pre-Step-5 behavior when flag OFF")
    }

    @Test
    fun inFlightRealtimeFoldDuringRefreshUsesSameHeldFactsAndLogsD4Conflict() = runTest {
        suspend fun runInFlightFold(syncCoreEnabled: Boolean): Triple<RaftThreadMessageItem, List<String>, Int> {
            val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
            val initial =
                message(id = "m1", seq = 10, body = "v2 body").copy(
                    bodyRevision = 2L,
                    editedAt = t2,
                    metadata = executedCard(confirmationVersion = 1).toMessageMetadata(),
                )
            val refreshStarted = CompletableDeferred<Unit>()
            val releaseRefresh = CompletableDeferred<Unit>()
            val repository =
                FakeConversationRepository(
                    threadResult = DataResult.Content(threadSnapshot(messages = listOf(initial))),
                )
            val flagChecks = mutableListOf<String?>()
            val logs = mutableListOf<String>()
            val (_, store) = storeWithRepository(scope, repository, syncCoreEnabled = syncCoreEnabled, flagChecks = flagChecks, logs = logs)
            try {
                store.accept(SharedThreadIntent.Start(basePayload()))
                repository.getThreadStarted = refreshStarted
                repository.releaseGetThread = releaseRefresh
                val checksBeforeRefresh = flagChecks.size
                val refreshJob = scope.launch { store.accept(SharedThreadIntent.Refresh) }
                refreshStarted.await()

                // Live MessageUpdated arrives mid-flight with conflicting seq=55, older bodyRevision=1,
                // stale frozen card, and a new reaction.
                store.accept(
                    SharedThreadIntent.ApplyRealtimeEvent(
                        MessageUpdated(
                            message(id = "m1", seq = 55, body = "stale v1").copy(
                                bodyRevision = 1L,
                                metadata = openCard("frozen", confirmationVersion = 1).toMessageMetadata(),
                                reactions = listOf(MessageReaction(emoji = "🎉", count = 1, reactorIds = listOf("u3"))),
                            ),
                        ),
                    ),
                )
                releaseRefresh.complete(Unit)
                refreshJob.join()

                val m1 = store.state.value.payload.messages.single { it.id == "m1" }
                return Triple(
                    m1,
                    logs.filter { it.startsWith("thread_merge_seq_conflict ") },
                    flagChecks.size - checksBeforeRefresh,
                )
            } finally {
                scope.cancel()
            }
        }

        val (legacyM1, legacyConflicts, _) = runInFlightFold(syncCoreEnabled = false)
        val (syncCoreM1, syncCoreConflicts, _) = runInFlightFold(syncCoreEnabled = true)

        assertEquals(10L, syncCoreM1.seq)
        assertEquals("v2 body", syncCoreM1.body)
        assertEquals("executed", syncCoreM1.threadActionCard()?.state)
        assertEquals(listOf("🎉"), syncCoreM1.reactions.map { it.emoji })
        assertTrue(
            syncCoreConflicts.any { it == "thread_merge_seq_conflict threadId=channel-1 messageId=m1 heldSeq=10 incomingSeq=55" },
            "expected D4 trace during in-flight fold, got $syncCoreConflicts",
        )

        assertEquals(55L, legacyM1.seq, "Legacy preserves incoming-wins seq when flag OFF")
        assertTrue(legacyConflicts.isEmpty())
    }

    @Test
    fun step5EntryPointsDefaultToLegacyPerPlanSection8() {
        val held = row(id = "m1", seq = 10L, body = "held", metadata = openCard("prepared").toMessageMetadata())
        val incomingSeqConflict = row(id = "m1", seq = 99L, body = "updated")
        // mergeRealtimeUpdate defaults to Legacy (incoming seq wins).
        assertEquals(99L, held.mergeRealtimeUpdate(incomingSeqConflict).seq)

        // withActionCard defaults to Legacy (drops omitted one-way optional keys).
        val payload = RaftThreadScreenPayload(sourceThreadId = "channel-1", status = "content", messages = listOf(held))
        val applied = payload.withActionCard("m1", executedCard(includeOptionalKeys = false))
        assertNull(applied.messages.single().threadActionCard()?.expiresAt)

        // applyRealtimeEvent defaults to Legacy (duplicate-id SyncResume keeps held copy).
        val resumed =
            payload.applyRealtimeEvent(
                event =
                    SyncResumeResponse(
                        messages =
                            listOf(
                                message(id = "m1", seq = 10L, body = "newer resume").copy(
                                    metadata = executedCard().toMessageMetadata(),
                                ),
                            ),
                        currentSeq = 10L,
                        hasMore = false,
                    ),
                currentUserId = "u1",
            )
        assertEquals("held", resumed.messages.single().body)
        assertEquals("prepared", resumed.messages.single().threadActionCard()?.state)

        // toRaftThreadPayload defaults to Legacy (parentConversationMessagePatch uses Legacy mergeRealtimeUpdate).
        val focusedBase =
            basePayload().copy(
                focusedMessageId = "m1",
                parentChannelId = null,
            )
        val snapshot =
            threadSnapshot(
                messages = listOf(message(id = "m1", seq = 10L, body = "row")),
                parentMessage = message(id = "m1", seq = 99L, body = "patch"),
            )
        val mappedDefault = snapshot.toRaftThreadPayload(focusedBase, currentUserId = "u1")
        assertEquals(99L, mappedDefault.messages.single().seq)
        val mappedSyncCore =
            snapshot.toRaftThreadPayload(focusedBase, currentUserId = "u1", heldFacts = ThreadHeldFactsMerge.SyncCore)
        assertEquals(10L, mappedSyncCore.messages.single().seq)
    }
}
