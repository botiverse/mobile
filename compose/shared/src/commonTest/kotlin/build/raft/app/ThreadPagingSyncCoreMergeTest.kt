@file:OptIn(
    build.raft.app.RaftCoreInternalApi::class,
    kotlinx.coroutines.ExperimentalCoroutinesApi::class,
)

package build.raft.app

import build.raft.app.SharedThreadStoreTest.Companion.basePayload
import build.raft.app.SharedThreadStoreTest.Companion.message
import build.raft.app.SharedThreadStoreTest.Companion.messagesResponse
import build.raft.app.SharedThreadStoreTest.Companion.sampleSession
import build.raft.app.SharedThreadStoreTest.Companion.threadSnapshot
import build.raft.app.SharedThreadStoreTest.FakeThreadApi
import build.raft.app.SharedThreadStoreTestFakes.FakeConversationRepository
import build.raft.app.data.DataResult
import build.raft.app.data.InMemoryRaftAuthSessionStore
import build.raft.app.data.ThreadActionCard
import build.raft.app.data.ThreadActionCardQuestion
import build.raft.app.data.toMessageMetadata
import build.raft.app.model.ExternalMentionSpan
import build.raft.app.model.ForwardMessageBundle
import build.raft.app.model.ForwardMessageItem
import build.raft.app.model.MessageDelegatedBy
import build.raft.app.model.MessageNew
import build.raft.app.model.MessageReaction
import build.raft.app.model.MessageUpdated
import build.raft.app.network.sync.CANONICAL_V2_UNPROJECTED_QUESTION_CARD_METADATA_KEYS
import build.raft.app.network.sync.CanonicalConversationContextV2
import build.raft.app.network.sync.CanonicalMessageEnvelopeV2
import build.raft.app.network.sync.CanonicalMessageNodeV2
import build.raft.app.network.sync.CanonicalMessageV2Segment
import build.raft.app.network.sync.CanonicalMessageV2SegmentSource
import build.raft.app.network.sync.DurablePartitionKey
import build.raft.app.network.sync.PersistedCursor
import build.raft.app.network.sync.SyncScopeId
import build.raft.app.network.sync.SyncScopeKey
import build.raft.app.network.sync.ThreadDurableLastKnownFrame
import build.raft.app.network.sync.ThreadDurableLastKnownReader
import build.raft.app.network.sync.ThreadDurableTimelineAnchor
import build.raft.app.network.sync.ThreadDurableTimelinePage
import build.raft.app.network.sync.TopLevelScopeRefV2
import build.raft.app.thread.RaftThreadAttachmentItem
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.RaftThreadPendingSendContext
import build.raft.app.thread.RaftThreadReactionItem
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.SharedThreadDataSource
import build.raft.app.thread.SharedThreadIntent
import build.raft.app.thread.SharedThreadStore
import build.raft.app.thread.ThreadHeldFactsMerge
import build.raft.app.thread.ThreadIncomingCopy
import build.raft.app.thread.ThreadMessageDeliveryFailed
import build.raft.app.thread.ThreadMessageDeliverySending
import build.raft.app.thread.ThreadTransientLocalSendIdPrefix
import build.raft.app.thread.mergePagedMessages
import build.raft.app.thread.threadActionCard
import build.raft.app.thread.withIncomingCopiesThroughSyncCore
import build.raft.app.thread.withNewerServerCopiesFrom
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
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest

/**
 * #wg-mobile-feedback:#378 Step 3: routes older paging merges (path P: `ThreadPaging` +
 * `withNewerServerCopiesFrom` + `mergePagedMessages`) through `:message-sync-core` behind
 * `mobile_thread_merge_sync_core_v0`, while keeping strict flag-OFF (`Legacy`) invariance.
 */
class ThreadPagingSyncCoreMergeTest {
    private val friday = MessageDelegatedBy(id = "agent-friday", name = "Friday")
    private val annSpan = ExternalMentionSpan(id = "ext-ann", label = "@Ann", start = 3, end = 7)
    private val retractedPlaceholder = "This message was retracted by its sender."
    private val retractedAt = "2026-12-14T10:15:00Z"
    private val attachment =
        RaftThreadAttachmentItem(
            id = "att-1",
            name = "spec.pdf",
            mimeType = "application/pdf",
            commentCount = 3,
        )
    private val thumbsUp = RaftThreadReactionItem(emoji = "👍", count = 2, reactorIds = listOf("u2", "u3"))
    private val party = RaftThreadReactionItem(emoji = "🎉", count = 1, reactorIds = listOf("u4"))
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
        deletedAt: String? = null,
        deletedBy: String? = null,
        hiddenForMe: Boolean = false,
        metadata: Map<String, String> = emptyMap(),
        delegatedBy: MessageDelegatedBy? = null,
        spans: List<ExternalMentionSpan> = emptyList(),
        reactions: List<RaftThreadReactionItem> = emptyList(),
        attachments: List<RaftThreadAttachmentItem> = emptyList(),
        forwardBundle: ForwardMessageBundle? = null,
    ) = RaftThreadMessageItem(
        id = id,
        authorId = "u1",
        authorName = "Artin",
        authorKind = "human",
        timestampLabel = "16:00",
        seq = seq,
        body = body,
        bodyRevision = bodyRevision,
        editedAt = editedAt,
        deletedAt = deletedAt,
        deletedBy = deletedBy,
        hiddenForMe = hiddenForMe,
        metadata = metadata,
        delegatedBy = delegatedBy,
        externalMentionSpans = spans,
        reactions = reactions,
        attachments = attachments,
        forwardBundle = forwardBundle,
    )

    private fun payloadOf(
        messages: List<RaftThreadMessageItem>,
        canLoadMoreBefore: Boolean = true,
        canLoadMoreAfter: Boolean = false,
    ) = RaftThreadScreenPayload(
        sourceThreadId = "channel-1",
        status = "content",
        canLoadMoreBefore = canLoadMoreBefore,
        canLoadMoreAfter = canLoadMoreAfter,
        olderMessagesStatus = "loading",
        newerMessagesStatus = "idle",
        messages = messages,
    )

    private fun RaftThreadMessageItem.assertRetracted(case: String) {
        assertEquals(retractedAt, deletedAt, "$case: deletedAt")
        assertEquals("u1", deletedBy, "$case: deletedBy")
        assertEquals(retractedPlaceholder, body, "$case: placeholder body")
        assertEquals(emptyList(), attachments, "$case: attachments cleared")
        assertEquals(emptyList(), reactions, "$case: reactions cleared")
        assertEquals(emptyList(), externalMentionSpans, "$case: externalMentionSpans cleared")
        assertNull(forwardBundle, "$case: forwardBundle cleared")
    }

    private fun assertAnsweredQuestionMetadataIntact(item: RaftThreadMessageItem) {
        val card = assertNotNull(item.threadActionCard(), "row ${item.id} must keep action card")
        assertEquals("executed", card.state)
        assertEquals("2026-12-14T10:00:00Z", card.executedAt)
        assertEquals("u-maya", card.questionAddresseeUserId)
        assertEquals("maya", card.questionAddresseeHandle)
        assertEquals(15, card.questionExpiresInMinutes)
        assertTrue(card.questionHasPages)
        assertEquals(1, card.questions.size)
        for (key in CANONICAL_V2_UNPROJECTED_QUESTION_CARD_METADATA_KEYS - "actionCard.questionAsksAnyone") {
            assertTrue(key in item.metadata, "row ${item.id} lost V2-unprojected key $key")
        }
    }

    private fun envelope(
        id: String,
        seq: Long,
        body: String,
    ): CanonicalMessageEnvelopeV2 =
        CanonicalMessageEnvelopeV2(
            fact =
                CanonicalMessageNodeV2(
                    id = id,
                    seq = seq,
                    senderType = "user",
                    senderId = "u1",
                    content = body,
                    messageType = "chat",
                    createdAt = "2026-05-19T16:${(seq / 60).toString().padStart(2, '0')}:${(seq % 60).toString().padStart(2, '0')}Z",
                    senderName = "Artin",
                ),
            context = CanonicalConversationContextV2.TopLevel(TopLevelScopeRefV2.Channel("server-1", "channel-1")),
        )

    private class FakeDurableOlderReader(
        private val initialEnvelopes: List<CanonicalMessageEnvelopeV2>,
        private val olderPageEnvelopes: List<CanonicalMessageEnvelopeV2>,
        private val oldestSeq: Long,
        private val newestSeq: Long,
        private val reachesOldest: Boolean = true,
        private val timelineReadsEnabled: Boolean = true,
    ) : ThreadDurableLastKnownReader {
        val readTimelineAnchors = mutableListOf<ThreadDurableTimelineAnchor>()

        override val supportsTimelineReads: Boolean
            get() = timelineReadsEnabled

        override suspend fun read(partition: DurablePartitionKey, channelId: SyncScopeId): ThreadDurableLastKnownFrame =
            ThreadDurableLastKnownFrame(
                scope = SyncScopeKey(partition, channelId, "channel"),
                envelopes = (initialEnvelopes + olderPageEnvelopes).distinctBy { it.fact.id }.sortedByDescending { it.fact.seq },
                cursor = PersistedCursor(newestSeq, oldestSeq, newestSeq, hasLoadedOldest = reachesOldest, epoch = "epoch-v2"),
            )

        override suspend fun readTimeline(
            partition: DurablePartitionKey,
            channelId: SyncScopeId,
            anchor: ThreadDurableTimelineAnchor,
            touchUserAccess: Boolean,
        ): ThreadDurableTimelinePage {
            readTimelineAnchors += anchor
            val scope = SyncScopeKey(partition, channelId, "channel")
            val cursor = PersistedCursor(newestSeq, oldestSeq, newestSeq, hasLoadedOldest = reachesOldest, epoch = "epoch-v2")
            val segment =
                CanonicalMessageV2Segment(
                    lowSeq = oldestSeq,
                    highSeq = newestSeq,
                    reachesOldest = reachesOldest,
                    headAtVerify = true,
                    verifiedAtMs = 1_000L,
                    source = CanonicalMessageV2SegmentSource.Latest,
                )
            return when (anchor) {
                is ThreadDurableTimelineAnchor.Before ->
                    ThreadDurableTimelinePage(
                        scope = scope,
                        envelopes = olderPageEnvelopes,
                        cursor = cursor,
                        segments = listOf(segment),
                        hasOlderStored = !reachesOldest,
                        hasNewerStored = true,
                        reachesOldest = reachesOldest,
                        reachesHead = false,
                        insideProvenSegment = true,
                    )
                else ->
                    ThreadDurableTimelinePage(
                        scope = scope,
                        envelopes = initialEnvelopes,
                        cursor = cursor,
                        segments = listOf(segment),
                        hasOlderStored = olderPageEnvelopes.isNotEmpty(),
                        hasNewerStored = false,
                        reachesOldest = olderPageEnvelopes.isEmpty() && reachesOldest,
                        reachesHead = true,
                        insideProvenSegment = true,
                    )
            }
        }
    }

    @Test
    fun durablePageRowWithoutDelegatedLabelSpansOrCardPreservesHeldFactsUnderSyncCore() {
        val heldDurableOverlap =
            row(
                id = "m-20",
                seq = 20L,
                body = "Hi @Ann",
                delegatedBy = friday,
                spans = listOf(annSpan),
                metadata =
                    mapOf(
                        "messageCard.card" to """{"header":"v2"}""",
                        "messageCard.revision" to "2",
                    ),
                reactions = listOf(thumbsUp),
                attachments = listOf(attachment),
            )
        // Durable SQLite facts never persist delegatedBy, externalMentionSpans, or messageCard.*
        // metadata (§1.2 row 3 / §3 Step 3).
        val durablePageOverlap =
            row(
                id = "m-20",
                seq = 20L,
                body = "Hi @Ann",
                delegatedBy = null,
                spans = emptyList(),
                metadata = emptyMap(),
                reactions = emptyList(),
                attachments = emptyList(),
            )
        val durableOlderRow = row(id = "m-19", seq = 19L, body = "older durable row")

        val merged =
            payloadOf(messages = listOf(heldDurableOverlap), canLoadMoreBefore = true, canLoadMoreAfter = true)
                .mergePagedMessages(
                    pageMessages = listOf(durableOlderRow, durablePageOverlap),
                    before = true,
                    pageSize = 30,
                    rawServerRowCount = 2,
                    heldFacts = ThreadHeldFactsMerge.SyncCore,
                )

        assertEquals(listOf("m-19", "m-20"), merged.messages.map { it.id })
        assertFalse(merged.canLoadMoreBefore, "rawServerRowCount=2 < 30 closes older paging")
        assertTrue(merged.canLoadMoreAfter, "before=true must preserve canLoadMoreAfter")
        assertEquals("idle", merged.olderMessagesStatus)

        val kept = merged.messages.single { it.id == "m-20" }
        assertSame(heldDurableOverlap, kept, "unchanged sparse durable copy reuses held instance")
        assertEquals(friday, kept.delegatedBy)
        assertEquals(listOf(annSpan), kept.externalMentionSpans)
        assertEquals("2", kept.metadata["messageCard.revision"])
        assertEquals("""{"header":"v2"}""", kept.metadata["messageCard.card"])
        assertEquals(listOf(thumbsUp), kept.reactions)
        assertEquals(listOf(attachment), kept.attachments)
    }

    @Test
    fun mergePagedMessagesSyncCoreEnforcesBidirectionalRetractionTombstones() {
        for (before in listOf(true, false)) {
            val dir = if (before) "before=true" else "before=false"

            // Direction 1 (@Tenny #378 msg=8b103640): held row is retracted (deletion tombstone),
            // incoming page carries an older un-retracted copy -> stays retracted and reuses held row.
            val heldRetracted =
                row(
                    id = "m-retracted-held",
                    seq = 41L,
                    body = retractedPlaceholder,
                    deletedAt = retractedAt,
                    deletedBy = "u1",
                    delegatedBy = friday,
                )
            val staleUnretractedPageCopy =
                row(
                    id = "m-retracted-held",
                    seq = 41L,
                    body = "Hi @Ann original text",
                    bodyRevision = 5L,
                    metadata = mapOf("messageCard.revision" to "9", "messageCard.card" to """{"header":"stale"}"""),
                    delegatedBy = friday,
                    spans = listOf(annSpan),
                    reactions = listOf(thumbsUp),
                    attachments = listOf(attachment),
                    forwardBundle = forwardBundle,
                )

            // Direction 2 (@Tenny #378 msg=8b103640): held row is un-retracted, incoming page
            // carries a retraction tombstone -> becomes retracted with attachments/reactions/spans/forwardBundle cleared.
            val heldLive =
                row(
                    id = "m-retracted-incoming",
                    seq = 42L,
                    body = "Hi @Ann live text",
                    bodyRevision = 5L,
                    delegatedBy = friday,
                    spans = listOf(annSpan),
                    reactions = listOf(thumbsUp),
                    attachments = listOf(attachment),
                    forwardBundle = forwardBundle,
                )
            val incomingRetractionPageCopy =
                row(
                    id = "m-retracted-incoming",
                    seq = 42L,
                    body = retractedPlaceholder,
                    deletedAt = retractedAt,
                    deletedBy = "u1",
                    delegatedBy = friday,
                )

            // Bonus D2 check: one-way hiddenForMe tombstones in both directions.
            val heldHidden =
                row(
                    id = "m-hidden-held",
                    seq = 43L,
                    body = "",
                    hiddenForMe = true,
                )
            val staleUnhiddenPageCopy =
                row(
                    id = "m-hidden-held",
                    seq = 43L,
                    body = "should never resurrect",
                    hiddenForMe = false,
                    reactions = listOf(thumbsUp),
                    attachments = listOf(attachment),
                )
            val heldVisible =
                row(
                    id = "m-hidden-incoming",
                    seq = 44L,
                    body = "visible before delete-for-me",
                    delegatedBy = friday,
                    reactions = listOf(thumbsUp),
                    attachments = listOf(attachment),
                )
            val incomingHiddenPageCopy =
                row(
                    id = "m-hidden-incoming",
                    seq = 44L,
                    body = "",
                    hiddenForMe = true,
                )

            val adjacentPageRow = row(id = if (before) "m-40" else "m-45", seq = if (before) 40L else 45L, body = "neighbor")

            val merged =
                payloadOf(
                    messages = listOf(heldRetracted, heldLive, heldHidden, heldVisible),
                    canLoadMoreBefore = true,
                    canLoadMoreAfter = true,
                ).mergePagedMessages(
                    pageMessages =
                        listOf(
                            staleUnretractedPageCopy,
                            incomingRetractionPageCopy,
                            staleUnhiddenPageCopy,
                            incomingHiddenPageCopy,
                            adjacentPageRow,
                        ),
                    before = before,
                    pageSize = 30,
                    heldFacts = ThreadHeldFactsMerge.SyncCore,
                )

            val keptRetracted = merged.messages.single { it.id == "m-retracted-held" }
            assertSame(heldRetracted, keptRetracted, "$dir: held tombstone must refuse older un-retracted page copy")
            keptRetracted.assertRetracted("$dir held retracted + un-retracted page")

            val nowRetracted = merged.messages.single { it.id == "m-retracted-incoming" }
            nowRetracted.assertRetracted("$dir live held + retracted page")
            assertEquals(friday, nowRetracted.delegatedBy, "$dir: delegatedBy stays on retracted row")

            val keptHidden = merged.messages.single { it.id == "m-hidden-held" }
            assertTrue(keptHidden.hiddenForMe, "$dir: held hiddenForMe stays hidden")
            assertEquals("", keptHidden.body, "$dir: held hiddenForMe keeps blank placeholder")
            assertEquals(emptyList(), keptHidden.attachments)
            assertEquals(emptyList(), keptHidden.reactions)

            val nowHidden = merged.messages.single { it.id == "m-hidden-incoming" }
            assertTrue(nowHidden.hiddenForMe, "$dir: incoming hiddenForMe hides live held row")
            assertEquals("", nowHidden.body)
            assertNull(nowHidden.delegatedBy)
            assertEquals(emptyList(), nowHidden.attachments)
            assertEquals(emptyList(), nowHidden.reactions)
        }
    }

    @Test
    fun syncCoreIncomingCopiesVsLegacyNewerServerCopiesAndLocalSendExclusion() {
        val heldCard =
            row(
                id = "m-card",
                seq = 10L,
                body = "card body",
                metadata = mapOf("messageCard.revision" to "3", "messageCard.card" to """{"header":"r3"}"""),
                reactions = listOf(thumbsUp),
            )
        val heldEditedOpenCard =
            row(
                id = "m-open",
                seq = 11L,
                body = "edited body",
                bodyRevision = 2L,
                editedAt = "2026-12-14T10:05:00Z",
                metadata = ThreadActionCard(type = "question:ask", state = "frozen").toMessageMetadata(),
            )
        val sendingLocal =
            row(id = "${ThreadTransientLocalSendIdPrefix}1", seq = 0L, body = "typed")
                .copy(seq = null, deliveryState = ThreadMessageDeliverySending)
        val failedLocal =
            row(id = "${ThreadTransientLocalSendIdPrefix}2", seq = 0L, body = "failed")
                .copy(
                    seq = null,
                    deliveryState = ThreadMessageDeliveryFailed,
                    pendingSendContext = RaftThreadPendingSendContext(channelId = "channel-1", body = "failed", randomId = "rid-f"),
                )

        // 1. Local sends and unchanged rows keep exact list identity under both Legacy and SyncCore.
        val localList = listOf(sendingLocal, failedLocal)
        val localIncoming = listOf(sendingLocal.copy(body = "mutated"), failedLocal.copy(body = "mutated"))
        assertSame(localList, localList.withNewerServerCopiesFrom(localIncoming))
        assertSame(localList, localList.withIncomingCopiesThroughSyncCore(localIncoming, ThreadIncomingCopy.SparsePatch))

        val unchangedList = listOf(heldCard)
        assertSame(unchangedList, unchangedList.withNewerServerCopiesFrom(listOf(heldCard.copy())))
        assertSame(unchangedList, unchangedList.withIncomingCopiesThroughSyncCore(listOf(heldCard.copy()), ThreadIncomingCopy.SparsePatch))

        // 2. Newer card revision replaces held card; sparse empty reactions keep held reactions (D5).
        val newerCardPage =
            listOf(
                row(
                    id = "m-card",
                    seq = 10L,
                    body = "card body",
                    metadata = mapOf("messageCard.revision" to "4", "messageCard.card" to """{"header":"r4"}"""),
                    reactions = emptyList(),
                ),
            )
        for ((label, upgraded) in listOf(
            "Legacy" to listOf(heldCard).withNewerServerCopiesFrom(newerCardPage).single(),
            "SyncCore" to listOf(heldCard).withIncomingCopiesThroughSyncCore(newerCardPage, ThreadIncomingCopy.SparsePatch).single(),
        )) {
            assertEquals("4", upgraded.metadata["messageCard.revision"], "mode=$label")
            assertEquals("""{"header":"r4"}""", upgraded.metadata["messageCard.card"], "mode=$label")
            assertEquals(listOf(thumbsUp), upgraded.reactions, "mode=$label keeps sparse held reactions (D5)")
        }

        // 3. Older card revision never replaces newer held card under both Legacy and SyncCore.
        val olderCardPage =
            listOf(
                row(
                    id = "m-card",
                    seq = 10L,
                    body = "stale body",
                    metadata = mapOf("messageCard.revision" to "2", "messageCard.card" to """{"header":"r2"}"""),
                    reactions = listOf(party),
                ),
            )
        for ((label, mergeFn) in listOf<Pair<String, (List<RaftThreadMessageItem>) -> List<RaftThreadMessageItem>>>(
            "Legacy" to { held -> held.withNewerServerCopiesFrom(olderCardPage) },
            "SyncCore" to { held -> held.withIncomingCopiesThroughSyncCore(olderCardPage, ThreadIncomingCopy.SparsePatch) },
        )) {
            val keptList = listOf(heldCard)
            val result = mergeFn(keptList)
            assertSame(keptList, result, "mode=$label must refuse older card revision and reuse list")
            assertEquals("3", result.single().metadata["messageCard.revision"], "mode=$label")
        }

        // 4. Older bodyRevision + stale open card (`frozen` -> `prepared`) with a new reaction:
        //    SyncCore keeps held body/editedAt + held `frozen` card while accepting the reaction (D3);
        //    Legacy preserves its exact pre-Step-3 behavior (mergeRealtimeUpdate overwrites open card).
        val staleOlderBodyPage =
            listOf(
                row(
                    id = "m-open",
                    seq = 11L,
                    body = "stale body",
                    bodyRevision = 1L,
                    metadata = ThreadActionCard(type = "question:ask", state = "prepared").toMessageMetadata(),
                    reactions = listOf(party),
                ),
            )
        val syncCoreOpen = listOf(heldEditedOpenCard).withIncomingCopiesThroughSyncCore(staleOlderBodyPage, ThreadIncomingCopy.SparsePatch).single()
        assertEquals("edited body", syncCoreOpen.body)
        assertEquals(2L, syncCoreOpen.bodyRevision)
        assertEquals("2026-12-14T10:05:00Z", syncCoreOpen.editedAt)
        assertEquals("frozen", syncCoreOpen.threadActionCard()?.state, "SyncCore blocks older-body open-card downgrade")
        assertEquals(listOf(party), syncCoreOpen.reactions, "SyncCore D3 lets fresh reaction land")

        val legacyOpen = listOf(heldEditedOpenCard).withNewerServerCopiesFrom(staleOlderBodyPage).single()
        assertEquals("edited body", legacyOpen.body)
        assertEquals("prepared", legacyOpen.threadActionCard()?.state, "Legacy stays 100% unchanged when flag OFF")
    }

    @Test
    fun loadOlderNetworkRespectsFeatureFlagOffVsOnAndProtectsHeldFacts() = runTest {
        // Build a 30-row initial snapshot so `canLoadMoreBefore = true` organically on Start.
        suspend fun runOrganicNetworkLoadOlder(syncCoreEnabled: Boolean): List<RaftThreadMessageItem> {
            val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
            val filler = (13L..39L).map { seq -> message(id = "m$seq", seq = seq, body = "row $seq") }
            val initialMessages =
                listOf(
                    message(id = "m10", seq = 10, body = "edited body").copy(
                        bodyRevision = 2L,
                        editedAt = "2026-12-14T10:05:00Z",
                        metadata = ThreadActionCard(type = "question:ask", state = "frozen").toMessageMetadata(),
                    ),
                    message(id = "m11", seq = 11, body = "Hi @Ann").copy(
                        delegatedBy = friday,
                        externalMentionSpans = listOf(annSpan),
                        metadata = fullQuestionAnswered.toMessageMetadata(),
                    ),
                    message(id = "m12", seq = 12, body = "card row").copy(
                        metadata = mapOf("messageCard.revision" to "5", "messageCard.card" to """{"header":"v5"}"""),
                    ),
                ) + filler
            val repository =
                FakeConversationRepository(
                    threadResult = DataResult.Content(threadSnapshot(messages = initialMessages).copy(canLoadMoreBefore = true)),
                    olderResult =
                        DataResult.Content(
                            threadSnapshot(
                                messages =
                                    listOf(
                                        message(id = "m9", seq = 9, body = "older page row"),
                                        message(id = "m10", seq = 10, body = "stale body").copy(
                                            bodyRevision = 1L,
                                            metadata = ThreadActionCard(type = "question:ask", state = "prepared").toMessageMetadata(),
                                            reactions = listOf(MessageReaction(emoji = "🎉", count = 1, reactorIds = listOf("u4"))),
                                        ),
                                        message(id = "m11", seq = 11, body = "Hi @Ann").copy(
                                            metadata = fullQuestionOpen.toMessageMetadata(),
                                        ),
                                        message(id = "m12", seq = 12, body = "card row").copy(
                                            metadata = mapOf("messageCard.revision" to "4", "messageCard.card" to """{"header":"v4"}"""),
                                        ),
                                    ),
                            ),
                        ),
                )
            val dataSource =
                testSharedThreadDataSource(
                    storeScope = backgroundScope,
                    networkApi = FakeThreadApi(),
                    sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                    cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                    conversationRepository = repository,
                    isThreadMergeSyncCoreEnabled = { syncCoreEnabled },
                )
            val store = SharedThreadStore(dataSource = dataSource, scope = scope)
            store.accept(SharedThreadIntent.Start(basePayload()))
            assertTrue(store.state.value.payload.canLoadMoreBefore, "30-row initial snapshot enables LoadOlder")

            store.accept(SharedThreadIntent.LoadOlder)
            assertEquals(listOf(10L), repository.olderRequests.map { it.second })
            val result = store.state.value.payload.messages
            scope.cancel()
            return result
        }

        val syncCoreMessages = runOrganicNetworkLoadOlder(syncCoreEnabled = true)
        assertEquals("m9", syncCoreMessages.first().id)
        val syncM10 = syncCoreMessages.single { it.id == "m10" }
        assertEquals("edited body", syncM10.body)
        assertEquals(2L, syncM10.bodyRevision)
        assertEquals("2026-12-14T10:05:00Z", syncM10.editedAt)
        assertEquals("frozen", syncM10.threadActionCard()?.state, "flag ON protects open card on older-body paging copy")
        assertEquals(listOf("🎉"), syncM10.reactions.map { it.emoji })

        val syncM11 = syncCoreMessages.single { it.id == "m11" }
        assertAnsweredQuestionMetadataIntact(syncM11)
        assertEquals(friday, syncM11.delegatedBy)
        assertEquals(listOf(annSpan), syncM11.externalMentionSpans)

        val syncM12 = syncCoreMessages.single { it.id == "m12" }
        assertEquals("5", syncM12.metadata["messageCard.revision"])
        assertEquals("""{"header":"v5"}""", syncM12.metadata["messageCard.card"])

        // Flag OFF: strict Legacy invariance (Legacy mergeRealtimeUpdate overwrites open frozen -> prepared).
        val legacyMessages = runOrganicNetworkLoadOlder(syncCoreEnabled = false)
        assertEquals("m9", legacyMessages.first().id)
        val legacyM10 = legacyMessages.single { it.id == "m10" }
        assertEquals("edited body", legacyM10.body)
        assertEquals("prepared", legacyM10.threadActionCard()?.state, "flag OFF preserves exact Legacy behavior")
        assertAnsweredQuestionMetadataIntact(legacyMessages.single { it.id == "m11" })
        assertEquals("5", legacyMessages.single { it.id == "m12" }.metadata["messageCard.revision"])
    }

    @Test
    fun loadOlderDurableStandInAndProvenLocalSegmentPreserveHeldFactsUnderSyncCore() = runTest {
        // 1. Offline durable stand-in (`loadOlderFromDurableStandIn`) with flag ON and OFF.
        for (syncCoreEnabled in listOf(true, false)) {
            val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
            val initialEnvelopes = (31L..60L).map { seq -> envelope(id = "v2-$seq", seq = seq, body = "Hi @Ann") }
            // Include an overlapping durable row (`v2-31`) lacking delegatedBy, spans, and messageCard.*
            // plus genuinely older durable rows `v2-1..v2-30`.
            val olderEnvelopes =
                (1L..30L).map { seq -> envelope(id = "v2-$seq", seq = seq, body = "durable older $seq") } +
                    envelope(id = "v2-31", seq = 31L, body = "Hi @Ann")
            val reader =
                FakeDurableOlderReader(
                    initialEnvelopes = initialEnvelopes,
                    olderPageEnvelopes = olderEnvelopes,
                    oldestSeq = 1L,
                    newestSeq = 60L,
                    reachesOldest = true,
                )
            val dataSource =
                testSharedThreadDataSource(
                    storeScope = backgroundScope,
                    networkApi = FakeThreadApi(failChannelMessages = true),
                    sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                    cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                    durableLastKnownReader = reader,
                    isThreadMergeSyncCoreEnabled = { syncCoreEnabled },
                )
            val store = SharedThreadStore(dataSource = dataSource, scope = scope)
            store.accept(SharedThreadIntent.Start(basePayload()))
            assertTrue(store.state.value.payload.durableLastKnown)
            assertTrue(store.state.value.payload.canLoadMoreBefore)

            // Hydrate `v2-31` in memory via realtime `message:updated` with delegatedBy,
            // external mention spans, and a messageCard.
            store.accept(
                SharedThreadIntent.ApplyRealtimeEvent(
                    MessageUpdated(
                        message(id = "v2-31", seq = 31, body = "Hi @Ann").copy(
                            delegatedBy = friday,
                            externalMentionSpans = listOf(annSpan),
                            metadata = mapOf("messageCard.revision" to "2", "messageCard.card" to """{"header":"r2"}"""),
                        ),
                    ),
                ),
            )
            val beforeOlder = store.state.value.payload.messages.single { it.id == "v2-31" }
            assertEquals(friday, beforeOlder.delegatedBy, "syncCore=$syncCoreEnabled pre-check delegatedBy")
            assertEquals(listOf(annSpan), beforeOlder.externalMentionSpans, "syncCore=$syncCoreEnabled pre-check spans")
            assertEquals("2", beforeOlder.metadata["messageCard.revision"], "syncCore=$syncCoreEnabled pre-check messageCard")

            store.accept(SharedThreadIntent.LoadOlder)
            val paged = store.state.value.payload
            assertTrue(paged.durableLastKnown)
            assertEquals("v2-1", paged.messages.first().id)
            val kept31 = paged.messages.single { it.id == "v2-31" }
            assertEquals(friday, kept31.delegatedBy, "syncCore=$syncCoreEnabled durable stand-in keeps delegatedBy")
            assertEquals(listOf(annSpan), kept31.externalMentionSpans, "syncCore=$syncCoreEnabled durable stand-in keeps spans")
            assertEquals("2", kept31.metadata["messageCard.revision"], "syncCore=$syncCoreEnabled durable stand-in keeps messageCard.revision")
            assertEquals("""{"header":"r2"}""", kept31.metadata["messageCard.card"], "syncCore=$syncCoreEnabled durable stand-in keeps messageCard.card")
            scope.cancel()
        }

        // 2. Online proven local segment (`loadOlderFromProvenLocalSegment`) with flag ON:
        //    0 network older calls; overlapping durable row without label/spans/messageCard keeps held facts.
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val networkInitial =
            listOf(
                message(id = "v2-31", seq = 31, body = "Hi @Ann").copy(
                    delegatedBy = friday,
                    externalMentionSpans = listOf(annSpan),
                    metadata = mapOf("messageCard.revision" to "2", "messageCard.card" to """{"header":"r2"}"""),
                ),
            ) + (32L..60L).map { seq -> message(id = "v2-$seq", seq = seq, body = "body $seq") }
        val repository =
            FakeConversationRepository(
                threadResult = DataResult.Content(threadSnapshot(messages = networkInitial).copy(canLoadMoreBefore = true)),
            )
        val olderEnvelopes =
            (1L..30L).map { seq -> envelope(id = "v2-$seq", seq = seq, body = "proven local $seq") } +
                envelope(id = "v2-31", seq = 31L, body = "Hi @Ann")
        val reader =
            FakeDurableOlderReader(
                initialEnvelopes = (31L..60L).map { seq -> envelope(id = "v2-$seq", seq = seq, body = "body $seq") },
                olderPageEnvelopes = olderEnvelopes,
                oldestSeq = 1L,
                newestSeq = 60L,
                reachesOldest = true,
            )
        val dataSource =
            testSharedThreadDataSource(
                storeScope = backgroundScope,
                networkApi = FakeThreadApi(),
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                conversationRepository = repository,
                durableLastKnownReader = reader,
                isThreadMergeSyncCoreEnabled = { true },
            )
        val store = SharedThreadStore(dataSource = dataSource, scope = scope)
        store.accept(SharedThreadIntent.Start(basePayload()))
        assertFalse(store.state.value.payload.durableLastKnown)
        assertTrue(store.state.value.payload.canLoadMoreBefore)

        store.accept(SharedThreadIntent.LoadOlder)
        assertTrue(repository.olderRequests.isEmpty(), "proven local segment must satisfy LoadOlder without network")
        val paged = store.state.value.payload
        assertEquals("v2-1", paged.messages.first().id)
        val kept31 = paged.messages.single { it.id == "v2-31" }
        assertEquals(friday, kept31.delegatedBy, "proven local segment keeps held delegatedBy")
        assertEquals(listOf(annSpan), kept31.externalMentionSpans, "proven local segment keeps held externalMentionSpans")
        assertEquals("2", kept31.metadata["messageCard.revision"], "proven local segment keeps held messageCard.revision")
        assertEquals("""{"header":"r2"}""", kept31.metadata["messageCard.card"], "proven local segment keeps held messageCard.card")

        val cached = requireNotNull(dataSource.cachedPayload("channel-1"))
        assertEquals("v2-1", cached.messages.first().id)
        assertEquals("2", cached.messages.single { it.id == "v2-31" }.metadata["messageCard.revision"])
        scope.cancel()
    }

    @Test
    fun loadOlderRebasedCacheWriteUsesSingleHeldFactsDecisionPerOperation() = runTest {
        suspend fun runRebasedLoadOlder(
            initialSyncCoreEnabled: Boolean,
            flipFlagDuringSuspension: Boolean = false,
        ): List<String> {
            val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
            var flag = initialSyncCoreEnabled
            val api =
                FakeThreadApi(
                    bodyText = messagesResponse("current body", id = "m10", seq = 10, historyLimited = true),
                    olderBodyText = messagesResponse("older body", id = "m9", seq = 9, historyLimited = false),
                )
            val dataSource =
                testSharedThreadDataSource(
                    storeScope = backgroundScope,
                    networkApi = api,
                    sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                    cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                    isThreadMergeSyncCoreEnabled = { flag },
                )
            val store = SharedThreadStore(dataSource = dataSource, scope = scope)
            store.accept(SharedThreadIntent.Start(basePayload()))

            val olderStarted = CompletableDeferred<Unit>()
            val releaseOlder = CompletableDeferred<Unit>()
            api.beforeMessagesStarted = olderStarted
            api.releaseBeforeMessages = releaseOlder
            val loadOlderJob = launch { store.accept(SharedThreadIntent.LoadOlder) }
            olderStarted.await()

            // Arm the gate so `cacheCanonicalPayload(merged)` suspends after `heldFacts` is computed.
            val gate = IdentityCaptureGate(dataSource)
            gate.arm()
            releaseOlder.complete(Unit)
            gate.reached.await()

            if (flipFlagDuringSuspension) {
                flag = !initialSyncCoreEnabled
            }
            // Contiguous live row (`seq = 11` right after `m10`) lands during suspension.
            store.accept(SharedThreadIntent.ApplyRealtimeEvent(MessageNew(message(id = "m11", seq = 11, body = "live 11"))))
            gate.release.complete(Unit)
            loadOlderJob.join()

            val screenIds = store.state.value.payload.messages.map { it.id }
            assertTrue("m9" in screenIds && "m11" in screenIds, "screen must contain both older page and live row: $screenIds")
            val cachedIds = requireNotNull(dataSource.cachedPayload("channel-1")).messages.map { it.id }
            scope.cancel()
            return cachedIds
        }

        // Single heldFacts computed once per loadOlder: flipping the flag mid-operation cannot split
        // the merge mode from the rebased cache write decision.
        val syncCoreCachedIds = runRebasedLoadOlder(initialSyncCoreEnabled = true, flipFlagDuringSuspension = true)
        assertTrue("m9" in syncCoreCachedIds, "SyncCore cache has older page row: $syncCoreCachedIds")
        assertTrue("m11" in syncCoreCachedIds, "SyncCore rebased cache retains landed live row: $syncCoreCachedIds")

        val legacyCachedIds = runRebasedLoadOlder(initialSyncCoreEnabled = false)
        assertTrue("m9" in legacyCachedIds, "Legacy cache has older page row: $legacyCachedIds")
        assertFalse("m11" in legacyCachedIds, "Legacy flag-OFF keeps pre-Step-1 cache behavior: $legacyCachedIds")
    }
}
