@file:OptIn(build.raft.app.RaftCoreInternalApi::class)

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
import build.raft.app.data.ThreadActionCardQuestion
import build.raft.app.data.toMessageMetadata
import build.raft.app.model.Attachment
import build.raft.app.model.AttachmentId
import build.raft.app.model.ExternalMentionSpan
import build.raft.app.model.ForwardMessageBundle
import build.raft.app.model.ForwardMessageItem
import build.raft.app.model.MessageDelegatedBy
import build.raft.app.model.MessageNew
import build.raft.app.model.MessageReaction
import build.raft.app.network.sync.CANONICAL_V2_UNPROJECTED_QUESTION_CARD_METADATA_KEYS
import build.raft.app.thread.RaftThreadAttachmentItem
import build.raft.app.thread.RaftThreadMessageCommentRef
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.RaftThreadPendingSendContext
import build.raft.app.thread.RaftThreadReactionItem
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.SharedThreadDataSource
import build.raft.app.thread.SharedThreadIntent
import build.raft.app.thread.SharedThreadStore
import build.raft.app.thread.ThreadHeldFactsMerge
import build.raft.app.thread.ThreadMessageDeliveryFailed
import build.raft.app.thread.ThreadMessageDeliverySending
import build.raft.app.thread.ThreadNewerPageLoadOutcome
import build.raft.app.thread.ThreadTransientLocalSendIdPrefix
import build.raft.app.thread.mergePagedMessages
import build.raft.app.thread.threadActionCard
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest

/**
 * #wg-mobile-feedback:#378 Step 2: routes gap catch-up and newer-page merges (path G:
 * `ThreadRealtimeGapRecovery` + `mergePagedMessages`) through `:message-sync-core` behind
 * `mobile_thread_merge_sync_core_v0`, while preserving strict flag-OFF (`Legacy`) invariance.
 */
class ThreadGapCatchUpSyncCoreMergeTest {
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

    private val fullQuestionOpen =
        ThreadActionCard(
            type = "question:ask",
            state = "prepared",
            confirmationVersion = null,
            sourceServerId = "srv-1",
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
            executedByUserName = "Maya",
            presentationCardJson = answeredPresentation,
        )

    private val friday = MessageDelegatedBy(id = "agent-friday", name = "Friday")
    private val annSpan = ExternalMentionSpan(id = "ext-ann", label = "@Ann", start = 3, end = 7)
    private val domainAttachment =
        Attachment(
            id = AttachmentId("att-1"),
            name = "spec.pdf",
            mimeType = "application/pdf",
            sizeLabel = "12 KB",
        )
    private val domainThumbsUp =
        MessageReaction(emoji = "👍", count = 1, reactorIds = listOf("u2"))
    private val domainParty =
        MessageReaction(emoji = "🎉", count = 1, reactorIds = listOf("u3"))
    private val forwardBundle =
        ForwardMessageBundle(
            title = "Forwarded",
            messages =
                listOf(
                    ForwardMessageItem(
                        id = "orig-1",
                        authorId = "u1",
                        authorName = "Artin",
                        body = "bundled note",
                    ),
                ),
        )
    private val commentRef =
        RaftThreadMessageCommentRef(
            attachmentId = "att-1",
            filename = "spec.pdf",
        )

    private class IdentityCaptureGate(private val dataSource: SharedThreadDataSource) {
        val reached = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()

        fun arm(skip: Int = 0) {
            var remaining = skip
            dataSource.onReplyCacheIdentitySourceCapturedForTest = {
                if (remaining > 0) {
                    remaining -= 1
                } else {
                    dataSource.onReplyCacheIdentitySourceCapturedForTest = null
                    reached.complete(Unit)
                    release.await()
                }
            }
        }
    }

    private fun row(
        id: String,
        seq: Long,
        body: String = "Hi @Ann",
        bodyRevision: Long? = null,
        editedAt: String? = null,
        metadata: Map<String, String> = emptyMap(),
        delegatedBy: MessageDelegatedBy? = null,
        spans: List<ExternalMentionSpan> = emptyList(),
        reactions: List<RaftThreadReactionItem> = emptyList(),
        attachments: List<RaftThreadAttachmentItem> = emptyList(),
        forwardBundle: ForwardMessageBundle? = null,
        commentRef: RaftThreadMessageCommentRef? = null,
        randomId: String? = null,
        isOwn: Boolean = false,
    ) = RaftThreadMessageItem(
        id = id,
        authorId = "u1",
        authorName = "Artin",
        authorKind = "human",
        isOwn = isOwn,
        timestampLabel = "16:00",
        seq = seq,
        body = body,
        bodyRevision = bodyRevision,
        editedAt = editedAt,
        metadata = metadata,
        delegatedBy = delegatedBy,
        externalMentionSpans = spans,
        reactions = reactions,
        attachments = attachments,
        forwardBundle = forwardBundle,
        commentRef = commentRef,
        randomId = randomId,
    )

    private fun payloadOf(
        messages: List<RaftThreadMessageItem>,
        canLoadMoreBefore: Boolean = true,
        canLoadMoreAfter: Boolean = true,
    ) = RaftThreadScreenPayload(
        sourceThreadId = "channel-1",
        status = "content",
        canLoadMoreBefore = canLoadMoreBefore,
        canLoadMoreAfter = canLoadMoreAfter,
        olderMessagesStatus = "idle",
        newerMessagesStatus = "loading",
        messages = messages,
    )

    private fun storeWithRepository(
        scope: CoroutineScope,
        repository: FakeConversationRepository,
        syncCoreEnabled: Boolean,
        logs: MutableList<String> = mutableListOf(),
    ): Pair<SharedThreadDataSource, SharedThreadStore> {
        val dataSource =
            testSharedThreadDataSource(
                storeScope = scope,
                networkApi = FakeThreadApi(),
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                conversationRepository = repository,
                isThreadMergeSyncCoreEnabled = { syncCoreEnabled },
            )
        val store = SharedThreadStore(dataSource = dataSource, scope = scope, diagnosticsLogger = logs::add)
        return dataSource to store
    }

    private fun assertAnsweredQuestionMetadataIntact(row: RaftThreadMessageItem) {
        val card = assertNotNull(row.threadActionCard(), "row ${row.id} must keep action card")
        assertEquals("executed", card.state)
        assertEquals("2026-12-14T10:00:00Z", card.executedAt)
        assertEquals("u-maya", card.questionAddresseeUserId)
        assertEquals("maya", card.questionAddresseeHandle)
        assertEquals(15, card.questionExpiresInMinutes)
        assertTrue(card.questionHasPages)
        assertEquals(1, card.questions.size)
        for (key in CANONICAL_V2_UNPROJECTED_QUESTION_CARD_METADATA_KEYS - "actionCard.questionAsksAnyone") {
            assertTrue(key in row.metadata, "row ${row.id} lost V2-unprojected key $key")
        }
    }

    @Test
    fun mergePagedMessagesSyncCorePreservesSparseStickyFactsSendEchoesAndWindowFlags() {
        val heldUnchanged = row(id = "m-1", seq = 1L, body = "untouched")
        val heldSticky =
            row(
                id = "m-2",
                seq = 2L,
                body = "Hi @Ann",
                delegatedBy = friday,
                spans = listOf(annSpan),
                reactions = listOf(RaftThreadReactionItem(emoji = "👍", count = 1, reactorIds = listOf("u2"))),
                attachments = listOf(RaftThreadAttachmentItem(id = "att-1", name = "spec.pdf", mimeType = "application/pdf", commentCount = 3)),
                forwardBundle = forwardBundle,
                commentRef = commentRef,
                metadata = fullQuestionAnswered.toMessageMetadata(),
            )
        val heldEdited =
            row(
                id = "m-3",
                seq = 3L,
                body = "edited body",
                bodyRevision = 2L,
                editedAt = "2026-12-14T10:05:00Z",
                metadata = ThreadActionCard(type = "question:ask", state = "frozen").toMessageMetadata(),
            )
        val heldCard =
            row(
                id = "m-4",
                seq = 4L,
                body = "card row",
                metadata = mapOf("messageCard.revision" to "5", "messageCard.card" to "newer-card"),
                reactions = listOf(RaftThreadReactionItem(emoji = "👍", count = 1, reactorIds = listOf("u2"))),
            )
        val echoedLocalSend =
            RaftThreadMessageItem(
                id = "${ThreadTransientLocalSendIdPrefix}echoed",
                authorId = "u1",
                authorName = "Artin",
                authorKind = "human",
                isOwn = true,
                timestampLabel = "16:01",
                body = "just sent",
                deliveryState = ThreadMessageDeliverySending,
                pendingSendContext = RaftThreadPendingSendContext(channelId = "channel-1", body = "just sent", randomId = "rid-echo"),
                randomId = "rid-echo",
            )
        val retainedFailedSend =
            RaftThreadMessageItem(
                id = "${ThreadTransientLocalSendIdPrefix}failed",
                authorId = "u1",
                authorName = "Artin",
                authorKind = "human",
                isOwn = true,
                timestampLabel = "16:02",
                body = "still failed",
                deliveryState = ThreadMessageDeliveryFailed,
                pendingSendContext = RaftThreadPendingSendContext(channelId = "channel-1", body = "still failed", randomId = "rid-failed"),
                randomId = "rid-failed",
            )

        val page =
            listOf(
                heldUnchanged.copy(),
                // Sparse copy: omits delegatedBy, spans, reactions, attachments, forwardBundle, commentRef,
                // and carries a stale open question:ask card (`confirmationVersion == null`).
                row(
                    id = "m-2",
                    seq = 2L,
                    body = "Hi @Ann",
                    metadata = fullQuestionOpen.toMessageMetadata(),
                ),
                // Older body revision + stale prepared card, with a new reaction that should land (D3).
                row(
                    id = "m-3",
                    seq = 3L,
                    body = "stale body",
                    bodyRevision = 1L,
                    metadata = ThreadActionCard(type = "question:ask", state = "prepared").toMessageMetadata(),
                    reactions = listOf(RaftThreadReactionItem(emoji = "🎉", count = 1, reactorIds = listOf("u3"))),
                ),
                // Older messageCard.revision -> refused whole.
                row(
                    id = "m-4",
                    seq = 4L,
                    body = "card row",
                    metadata = mapOf("messageCard.revision" to "4", "messageCard.card" to "older-card"),
                    reactions = listOf(RaftThreadReactionItem(emoji = "🔥", count = 1, reactorIds = listOf("u4"))),
                ),
                // Canonical echo for `echoedLocalSend`.
                row(id = "m-5", seq = 5L, body = "just sent", randomId = "rid-echo", isOwn = true),
            )

        val merged =
            payloadOf(
                messages = listOf(heldUnchanged, heldSticky, heldEdited, heldCard, echoedLocalSend, retainedFailedSend),
                canLoadMoreBefore = true,
                canLoadMoreAfter = true,
            ).mergePagedMessages(
                pageMessages = page,
                before = false,
                pageSize = 30,
                rawServerRowCount = 5,
                heldFacts = ThreadHeldFactsMerge.SyncCore,
            )

        assertTrue(merged.canLoadMoreBefore, "before=false must preserve canLoadMoreBefore")
        assertFalse(merged.canLoadMoreAfter, "rawServerRowCount=5 < 30 clears canLoadMoreAfter")
        assertEquals("idle", merged.newerMessagesStatus)
        assertEquals(listOf("m-1", "m-2", "m-3", "m-4", "m-5", retainedFailedSend.id), merged.messages.map { it.id })
        assertSame(heldUnchanged, merged.messages.first { it.id == "m-1" }, "unchanged row reuses held instance")
        assertSame(retainedFailedSend, merged.messages.first { it.id == retainedFailedSend.id }, "failed local send stays untouched")

        val mergedSticky = merged.messages.first { it.id == "m-2" }
        assertEquals(friday, mergedSticky.delegatedBy)
        assertEquals(listOf(annSpan), mergedSticky.externalMentionSpans)
        assertEquals(listOf("👍"), mergedSticky.reactions.map { it.emoji })
        assertEquals(listOf("att-1" to 3), mergedSticky.attachments.map { it.id to it.commentCount })
        assertEquals(forwardBundle, mergedSticky.forwardBundle)
        assertEquals(commentRef, mergedSticky.commentRef)
        assertAnsweredQuestionMetadataIntact(mergedSticky)

        val mergedEdited = merged.messages.first { it.id == "m-3" }
        assertEquals("edited body", mergedEdited.body)
        assertEquals(2L, mergedEdited.bodyRevision)
        assertEquals("2026-12-14T10:05:00Z", mergedEdited.editedAt)
        assertEquals("frozen", mergedEdited.threadActionCard()?.state)
        assertEquals(listOf("🎉"), mergedEdited.reactions.map { it.emoji })

        val mergedCard = merged.messages.first { it.id == "m-4" }
        assertEquals("5", mergedCard.metadata["messageCard.revision"])
        assertEquals("newer-card", mergedCard.metadata["messageCard.card"])
        assertEquals(listOf("👍"), mergedCard.reactions.map { it.emoji })
    }

    @Test
    fun gapCatchUpMergeAtNewestEdgePreservesAnsweredCardBodyCardRevisionAndSparseFactsUnderSyncCore() = runTest {
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val logs = mutableListOf<String>()

        val initialQuestionRow =
            message(id = "m10", seq = 10, body = "Hi @Ann").copy(
                metadata = fullQuestionAnswered.toMessageMetadata(),
                delegatedBy = friday,
                externalMentionSpans = listOf(annSpan),
                reactions = listOf(domainThumbsUp),
                attachments = listOf(domainAttachment),
            )
        val initialEditedRow =
            message(id = "m11", seq = 11, body = "edited body").copy(
                bodyRevision = 2L,
                editedAt = "2026-12-14T10:05:00Z",
                metadata = ThreadActionCard(type = "question:ask", state = "frozen").toMessageMetadata(),
            )
        val initialCardRow =
            message(id = "m12", seq = 12, body = "card row").copy(
                metadata = mapOf("messageCard.revision" to "5", "messageCard.card" to "newer-card"),
                reactions = listOf(domainThumbsUp),
            )

        val repository =
            FakeConversationRepository(
                threadResult = DataResult.Content(threadSnapshot(messages = listOf(initialQuestionRow, initialEditedRow, initialCardRow))),
            )
        val (_, store) = storeWithRepository(scope, repository, syncCoreEnabled = true, logs = logs)
        store.accept(SharedThreadIntent.Start(basePayload().copy(canLoadMoreAfter = false)))
        store.setViewportFollowsLatest(true)

        // Catch-up 1 (`MergeAtNewestEdge`: anchor `m12` is on the page):
        // - `m10` carries a stale `prepared` question card (`confirmationVersion == null`) and omits sticky aggregates.
        // - `m11` carries an older `bodyRevision = 1` + stale `prepared` card + new reaction `🎉`.
        // - `m12` carries an older `messageCard.revision = 4`.
        // - `m13` is a new arrival.
        repository.latestResult =
            DataResult.Content(
                threadSnapshot(
                    messages =
                        listOf(
                            message(id = "m10", seq = 10, body = "Hi @Ann").copy(
                                metadata = fullQuestionOpen.toMessageMetadata(),
                            ),
                            message(id = "m11", seq = 11, body = "stale body").copy(
                                bodyRevision = 1L,
                                metadata = ThreadActionCard(type = "question:ask", state = "prepared").toMessageMetadata(),
                                reactions = listOf(domainParty),
                            ),
                            message(id = "m12", seq = 12, body = "card row").copy(
                                metadata = mapOf("messageCard.revision" to "4", "messageCard.card" to "older-card"),
                                reactions = listOf(domainParty),
                            ),
                            message(id = "m13", seq = 13, body = "new arrival"),
                        ),
                ),
            )
        store.accept(SharedThreadIntent.RefreshLatestAfterVisibleMaxSeq)

        assertTrue(logs.any { "thread_gap_catchup" in it && "decision=merge" in it }, logs.toString())
        val afterFirst = store.state.value.payload.messages
        assertEquals(listOf("m10", "m11", "m12", "m13"), afterFirst.map { it.id })

        val m10AfterFirst = afterFirst.first { it.id == "m10" }
        assertAnsweredQuestionMetadataIntact(m10AfterFirst)
        assertEquals(friday, m10AfterFirst.delegatedBy, "SparsePatch on G keeps held delegatedBy")
        assertEquals(listOf(annSpan), m10AfterFirst.externalMentionSpans, "SparsePatch on G keeps held mention spans")
        assertEquals(listOf("👍"), m10AfterFirst.reactions.map { it.emoji }, "SparsePatch on G keeps held reactions")
        assertEquals(listOf("att-1"), m10AfterFirst.attachments.map { it.id }, "SparsePatch on G keeps held attachments")

        val m11AfterFirst = afterFirst.first { it.id == "m11" }
        assertEquals("edited body", m11AfterFirst.body)
        assertEquals(2L, m11AfterFirst.bodyRevision)
        assertEquals("2026-12-14T10:05:00Z", m11AfterFirst.editedAt)
        assertEquals("frozen", m11AfterFirst.threadActionCard()?.state)
        assertEquals(listOf("🎉"), m11AfterFirst.reactions.map { it.emoji })

        val m12AfterFirst = afterFirst.first { it.id == "m12" }
        assertEquals("5", m12AfterFirst.metadata["messageCard.revision"])
        assertEquals("newer-card", m12AfterFirst.metadata["messageCard.card"])
        assertEquals(listOf("👍"), m12AfterFirst.reactions.map { it.emoji })

        // Catch-up 2 (`MergeAtNewestEdge`, anchor `m13` on page): older same-state `executed` copy
        // without `executedAt`/result (`confirmationVersion == null`) keeps held `executedAt` + V2-unprojected keys.
        val rebuiltExecutedWithoutResult =
            fullQuestionOpen.copy(state = "executed", executedAt = null, presentationCardJson = askedPresentation)
        repository.latestResult =
            DataResult.Content(
                threadSnapshot(
                    messages =
                        listOf(
                            message(id = "m10", seq = 10, body = "Hi @Ann").copy(
                                metadata = rebuiltExecutedWithoutResult.toMessageMetadata(),
                            ),
                            message(id = "m13", seq = 13, body = "new arrival"),
                            message(id = "m14", seq = 14, body = "second arrival"),
                        ),
                ),
            )
        store.accept(SharedThreadIntent.RefreshLatestAfterVisibleMaxSeq)

        val m10AfterSecond = store.state.value.payload.messages.first { it.id == "m10" }
        assertAnsweredQuestionMetadataIntact(m10AfterSecond)
        assertEquals(friday, m10AfterSecond.delegatedBy)
        scope.cancel()
    }

    @Test
    fun gapCatchUpReplaceWithLatestPagePreservesAnsweredCardBodyAndCardRevisionUnderSyncCore() = runTest {
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val logs = mutableListOf<String>()

        // Initial screen holds only `m10` (anchor).
        val repository =
            FakeConversationRepository(
                threadResult = DataResult.Content(threadSnapshot(messages = listOf(message(id = "m10", seq = 10, body = "old anchor")))),
            )
        val (_, store) = storeWithRepository(scope, repository, syncCoreEnabled = true, logs = logs)
        store.accept(SharedThreadIntent.Start(basePayload().copy(canLoadMoreAfter = false)))
        store.setViewportFollowsLatest(true)

        // Start a large-gap catch-up (anchor `m10` will NOT be on the returned page -> `ReplaceWithLatestPage`),
        // and pause it while newer realtime rows land on screen for `m50`, `m51`, `m52`.
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        repository.latestStarted = started
        repository.releaseLatest = release
        repository.latestResult =
            DataResult.Content(
                threadSnapshot(
                    messages =
                        listOf(
                            message(id = "m49", seq = 49, body = "gap row 49"),
                            // Stale `prepared` question card (`confirmationVersion == null`).
                            message(id = "m50", seq = 50, body = "Hi @Ann").copy(
                                metadata = fullQuestionOpen.toMessageMetadata(),
                            ),
                            // Stale body revision 1 + stale `prepared` card + new reaction `🎉`.
                            message(id = "m51", seq = 51, body = "stale 51").copy(
                                bodyRevision = 1L,
                                metadata = ThreadActionCard(type = "question:ask", state = "prepared").toMessageMetadata(),
                                reactions = listOf(domainParty),
                            ),
                            // Stale messageCard.revision = 4.
                            message(id = "m52", seq = 52, body = "card 52").copy(
                                metadata = mapOf("messageCard.revision" to "4", "messageCard.card" to "older-card"),
                                reactions = listOf(domainParty),
                            ),
                            message(id = "m53", seq = 53, body = "gap row 53"),
                        ),
                ),
            )

        val catchUpJob = launch { store.accept(SharedThreadIntent.RefreshLatestAfterVisibleMaxSeq) }
        started.await()

        // Realtime delivers newer copies of m50, m51, m52 while catch-up is in flight.
        store.accept(
            SharedThreadIntent.ApplyRealtimeEvent(
                MessageNew(
                    message(id = "m50", seq = 50, body = "Hi @Ann").copy(
                        metadata = fullQuestionAnswered.toMessageMetadata(),
                        delegatedBy = friday,
                        externalMentionSpans = listOf(annSpan),
                    ),
                ),
            ),
        )
        store.accept(
            SharedThreadIntent.ApplyRealtimeEvent(
                MessageNew(
                    message(id = "m51", seq = 51, body = "edited 51").copy(
                        bodyRevision = 2L,
                        editedAt = "2026-12-14T10:05:00Z",
                        metadata = ThreadActionCard(type = "question:ask", state = "frozen").toMessageMetadata(),
                    ),
                ),
            ),
        )
        store.accept(
            SharedThreadIntent.ApplyRealtimeEvent(
                MessageNew(
                    message(id = "m52", seq = 52, body = "card 52").copy(
                        metadata = mapOf("messageCard.revision" to "5", "messageCard.card" to "newer-card"),
                        reactions = listOf(domainThumbsUp),
                    ),
                ),
            ),
        )

        release.complete(Unit)
        catchUpJob.join()

        assertTrue(logs.any { "thread_gap_catchup" in it && "decision=replace" in it }, logs.toString())
        val messages = store.state.value.payload.messages
        assertEquals(listOf("m49", "m50", "m51", "m52", "m53"), messages.map { it.id })

        val m50 = messages.first { it.id == "m50" }
        assertAnsweredQuestionMetadataIntact(m50)
        assertEquals(friday, m50.delegatedBy)
        assertEquals(listOf(annSpan), m50.externalMentionSpans)

        val m51 = messages.first { it.id == "m51" }
        assertEquals("edited 51", m51.body)
        assertEquals(2L, m51.bodyRevision)
        assertEquals("2026-12-14T10:05:00Z", m51.editedAt)
        assertEquals("frozen", m51.threadActionCard()?.state)
        assertEquals(listOf("🎉"), m51.reactions.map { it.emoji })

        val m52 = messages.first { it.id == "m52" }
        assertEquals("5", m52.metadata["messageCard.revision"])
        assertEquals("newer-card", m52.metadata["messageCard.card"])
        assertEquals(listOf("👍"), m52.reactions.map { it.emoji })

        // Second ReplaceWithLatestPage: anchor `m53` absent from page, `m50` arrives as same-state
        // `executed` without `executedAt`/result (`confirmationVersion == null`).
        val rebuiltExecutedWithoutResult =
            fullQuestionOpen.copy(state = "executed", executedAt = null, presentationCardJson = askedPresentation)
        repository.latestStarted = null
        repository.releaseLatest = null
        repository.latestResult =
            DataResult.Content(
                threadSnapshot(
                    messages =
                        listOf(
                            message(id = "m50", seq = 50, body = "Hi @Ann").copy(
                                metadata = rebuiltExecutedWithoutResult.toMessageMetadata(),
                            ),
                            message(id = "m60", seq = 60, body = "newer page row"),
                        ),
                ),
            )
        store.accept(SharedThreadIntent.RefreshLatestAfterVisibleMaxSeq)

        val m50AfterRebuilt = store.state.value.payload.messages.first { it.id == "m50" }
        assertAnsweredQuestionMetadataIntact(m50AfterRebuilt)
        scope.cancel()
    }

    @Test
    fun gapCatchUpRespectsFeatureFlagOffVsOnForBothMergeAndReplace() = runTest {
        suspend fun runMergeAtNewestEdge(syncCoreEnabled: Boolean): RaftThreadMessageItem {
            val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
            val logs = mutableListOf<String>()
            val initialRow =
                message(id = "m10", seq = 10, body = "edited body").copy(
                    bodyRevision = 2L,
                    editedAt = "2026-12-14T10:05:00Z",
                    metadata = ThreadActionCard(type = "question:ask", state = "frozen").toMessageMetadata(),
                )
            val repository =
                FakeConversationRepository(
                    threadResult = DataResult.Content(threadSnapshot(messages = listOf(initialRow))),
                )
            val (_, store) = storeWithRepository(scope, repository, syncCoreEnabled = syncCoreEnabled, logs = logs)
            store.accept(SharedThreadIntent.Start(basePayload().copy(canLoadMoreAfter = false)))
            store.setViewportFollowsLatest(true)

            repository.latestResult =
                DataResult.Content(
                    threadSnapshot(
                        messages =
                            listOf(
                                message(id = "m10", seq = 11, body = "stale body").copy(
                                    bodyRevision = 1L,
                                    metadata = ThreadActionCard(type = "question:ask", state = "prepared").toMessageMetadata(),
                                ),
                                message(id = "m12", seq = 12, body = "new arrival"),
                            ),
                    ),
                )
            store.accept(SharedThreadIntent.RefreshLatestAfterVisibleMaxSeq)
            assertTrue(logs.any { "decision=merge" in it }, logs.toString())
            val row = store.state.value.payload.messages.first { it.id == "m10" }
            scope.cancel()
            return row
        }

        val legacyMerged = runMergeAtNewestEdge(syncCoreEnabled = false)
        assertEquals(11L, legacyMerged.seq, "flag OFF preserves legacy mergeRealtimeUpdate incoming-seq behavior")
        assertEquals("prepared", legacyMerged.threadActionCard()?.state, "flag OFF preserves legacy open-card overwrite")

        val syncCoreMerged = runMergeAtNewestEdge(syncCoreEnabled = true)
        assertEquals(10L, syncCoreMerged.seq, "flag ON enforces D4 immutable held seq on MergeAtNewestEdge")
        assertEquals("frozen", syncCoreMerged.threadActionCard()?.state, "flag ON keeps held frozen card on older body")
        assertEquals("edited body", syncCoreMerged.body)

        suspend fun runReplaceWithLatestPage(syncCoreEnabled: Boolean): List<RaftThreadMessageItem> {
            val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
            val logs = mutableListOf<String>()
            val repository =
                FakeConversationRepository(
                    threadResult = DataResult.Content(threadSnapshot(messages = listOf(message(id = "m10", seq = 10, body = "anchor")))),
                )
            val (_, store) = storeWithRepository(scope, repository, syncCoreEnabled = syncCoreEnabled, logs = logs)
            store.accept(SharedThreadIntent.Start(basePayload().copy(canLoadMoreAfter = false)))
            store.setViewportFollowsLatest(true)

            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            repository.latestStarted = started
            repository.releaseLatest = release
            repository.latestResult =
                DataResult.Content(
                    threadSnapshot(
                        messages =
                            listOf(
                                message(id = "m50", seq = 50, body = "stale body").copy(bodyRevision = 1L),
                                message(id = "m51", seq = 51, body = "card row").copy(
                                    metadata = mapOf("messageCard.revision" to "4", "messageCard.card" to "older-card"),
                                ),
                            ),
                    ),
                )
            val job = launch { store.accept(SharedThreadIntent.RefreshLatestAfterVisibleMaxSeq) }
            started.await()
            store.accept(
                SharedThreadIntent.ApplyRealtimeEvent(
                    MessageNew(
                        message(id = "m50", seq = 50, body = "edited body").copy(
                            bodyRevision = 2L,
                            editedAt = "2026-12-14T10:05:00Z",
                        ),
                    ),
                ),
            )
            store.accept(
                SharedThreadIntent.ApplyRealtimeEvent(
                    MessageNew(
                        message(id = "m51", seq = 51, body = "card row").copy(
                            metadata = mapOf("messageCard.revision" to "5", "messageCard.card" to "newer-card"),
                        ),
                    ),
                ),
            )
            release.complete(Unit)
            job.join()

            assertTrue(logs.any { "decision=replace" in it }, logs.toString())
            val rows = store.state.value.payload.messages
            scope.cancel()
            return rows
        }

        val legacyReplaced = runReplaceWithLatestPage(syncCoreEnabled = false)
        assertEquals("stale body", legacyReplaced.first { it.id == "m50" }.body, "flag OFF preserves legacy ReplaceWithLatestPage behavior")
        assertEquals("4", legacyReplaced.first { it.id == "m51" }.metadata["messageCard.revision"])

        val syncCoreReplaced = runReplaceWithLatestPage(syncCoreEnabled = true)
        assertEquals("edited body", syncCoreReplaced.first { it.id == "m50" }.body, "flag ON preserves newer body on ReplaceWithLatestPage")
        assertEquals("5", syncCoreReplaced.first { it.id == "m51" }.metadata["messageCard.revision"])
    }

    @Test
    fun loadNewerRespectsFeatureFlagOffVsOn() = runTest {
        suspend fun runLoadNewer(syncCoreEnabled: Boolean): RaftThreadMessageItem {
            val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
            val initialRow =
                message(id = "m10", seq = 10, body = "edited body").copy(
                    bodyRevision = 2L,
                    editedAt = "2026-12-14T10:05:00Z",
                    delegatedBy = friday,
                    metadata = ThreadActionCard(type = "question:ask", state = "frozen").toMessageMetadata(),
                )
            val repository =
                FakeConversationRepository(
                    threadResult = DataResult.Content(threadSnapshot(messages = listOf(initialRow))),
                    newerResult =
                        DataResult.Content(
                            threadSnapshot(
                                messages =
                                    listOf(
                                        message(id = "m10", seq = 11, body = "stale body").copy(
                                            bodyRevision = 1L,
                                            metadata = ThreadActionCard(type = "question:ask", state = "prepared").toMessageMetadata(),
                                        ),
                                        message(id = "m12", seq = 12, body = "newer row"),
                                    ),
                            ),
                        ),
                )
            val (_, store) = storeWithRepository(scope, repository, syncCoreEnabled = syncCoreEnabled)
            store.accept(SharedThreadIntent.Start(basePayload().copy(canLoadMoreAfter = true)))
            store.accept(SharedThreadIntent.SetPagingAvailability(canLoadMoreBefore = false, canLoadMoreAfter = true))
            assertEquals(ThreadNewerPageLoadOutcome.Applied(listOf("m12")), store.loadNewer())
            val row = store.state.value.payload.messages.first { it.id == "m10" }
            scope.cancel()
            return row
        }

        val legacy = runLoadNewer(syncCoreEnabled = false)
        assertEquals(11L, legacy.seq, "flag OFF keeps legacy loadNewer incoming-seq behavior")
        assertEquals("prepared", legacy.threadActionCard()?.state)
        assertEquals(friday, legacy.delegatedBy)

        val syncCore = runLoadNewer(syncCoreEnabled = true)
        assertEquals(10L, syncCore.seq, "flag ON routes loadNewer through SyncCore (D4 held seq)")
        assertEquals("frozen", syncCore.threadActionCard()?.state, "flag ON keeps held frozen card on older body")
        assertEquals("edited body", syncCore.body)
        assertEquals(friday, syncCore.delegatedBy)
    }

    @Test
    fun rebasedGapCatchUpPreservesHeldFactsOnScreenAndInMemoryCacheUnderSyncCore() = runTest {
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val repository =
            FakeConversationRepository(
                threadResult =
                    DataResult.Content(
                        threadSnapshot(
                            messages =
                                listOf(
                                    message(id = "m10", seq = 10, body = "Hi @Ann").copy(
                                        metadata = fullQuestionOpen.toMessageMetadata(),
                                        delegatedBy = friday,
                                    ),
                                ),
                        ),
                    ),
            )
        repository.latestResult =
            DataResult.Content(
                threadSnapshot(
                    messages =
                        listOf(
                            // Stale prepared question card omitting delegatedBy on the catch-up page.
                            message(id = "m10", seq = 10, body = "Hi @Ann").copy(
                                metadata = fullQuestionOpen.toMessageMetadata(),
                            ),
                            message(id = "m12", seq = 12, body = "gap row"),
                        ),
                ),
            )
        val (dataSource, store) = storeWithRepository(scope, repository, syncCoreEnabled = true)
        store.accept(SharedThreadIntent.Start(basePayload().copy(canLoadMoreAfter = false)))
        store.setViewportFollowsLatest(true)

        // Arm the fetch gate first so we only pause on `cacheCanonicalPayload(next, ...)` after the
        // catch-up response has arrived, then answer the action card while suspended to trigger rebase.
        val latestStarted = CompletableDeferred<Unit>()
        val releaseLatest = CompletableDeferred<Unit>()
        repository.latestStarted = latestStarted
        repository.releaseLatest = releaseLatest
        val catchUpJob = launch { store.accept(SharedThreadIntent.RefreshLatestAfterVisibleMaxSeq) }
        latestStarted.await()

        val gate = IdentityCaptureGate(dataSource)
        gate.arm()
        releaseLatest.complete(Unit)
        gate.reached.await()

        store.accept(SharedThreadIntent.ApplyActionCard(messageId = "m10", card = fullQuestionAnswered))
        gate.release.complete(Unit)
        catchUpJob.join()

        val screenMessages = store.state.value.payload.messages
        assertEquals(listOf("m10", "m12"), screenMessages.map { it.id })
        val screenM10 = screenMessages.first { it.id == "m10" }
        assertAnsweredQuestionMetadataIntact(screenM10)
        assertEquals(friday, screenM10.delegatedBy)

        val cached = requireNotNull(dataSource.cachedPayload("channel-1")) { "rebased SyncCore gap catch-up must cache canonical payload" }
        assertEquals(listOf("m10", "m12"), cached.messages.map { it.id })
        val cachedM10 = cached.messages.first { it.id == "m10" }
        assertAnsweredQuestionMetadataIntact(cachedM10)
        assertEquals(friday, cachedM10.delegatedBy)
        scope.cancel()
    }
}
