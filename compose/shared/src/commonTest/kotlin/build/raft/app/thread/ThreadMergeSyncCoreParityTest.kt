package build.raft.app.thread

import build.raft.app.data.ThreadActionCard
import build.raft.app.data.toMessageMetadata
import build.raft.app.model.ExternalMentionSpan
import build.raft.app.model.MessageDelegatedBy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * #378 step 0: the safety net for moving the thread screen's merge paths onto message-sync-core
 * (steps 1-5; deleted in step 6). Every case runs today's screen helpers and the new adapter
 * ([mergedThroughSyncCore]) over the same held and incoming copies and compares the message facts
 * (rows 1-10 of the plan's field table):
 * - [ThreadIncomingCopy.FullRead] against the refresh chain (`preserveStableTimelineFrom`:
 *   delegated labels, mention spans, retractions, ended action cards);
 * - [ThreadIncomingCopy.SparsePatch] against `mergeRealtimeUpdate`.
 * Where a decision deliberately changes today's result, the case names the facts that differ and
 * why; the test checks that they really differ, so the list stays true.
 */
class ThreadMergeSyncCoreParityTest {
    private val friday = MessageDelegatedBy(id = "agent-friday", name = "Friday")
    private val jarvis = MessageDelegatedBy(id = "agent-jarvis", name = "Jarvis")
    private val ann = ExternalMentionSpan(id = "ext-ann", label = "@Ann", start = 3, end = 7)
    private val thumbsUp = RaftThreadReactionItem(emoji = "👍", count = 1, reactorIds = listOf("user-b"))
    private val party = RaftThreadReactionItem(emoji = "🎉", count = 1, reactorIds = listOf("user-c"))
    private val plan = RaftThreadAttachmentItem(id = "att-1", name = "plan.pdf", mimeType = "application/pdf")
    private val placeholder = "This message was retracted by its sender."
    private val t1 = "2026-12-12T01:00:00Z"
    private val t2 = "2026-12-12T02:00:00Z"

    private fun row(
        body: String = "Hi @Ann",
        seq: Long? = 100,
        bodyRevision: Long? = null,
        editedAt: String? = null,
        deletedAt: String? = null,
        deletedBy: String? = null,
        delegatedBy: MessageDelegatedBy? = null,
        spans: List<ExternalMentionSpan> = emptyList(),
        reactions: List<RaftThreadReactionItem> = emptyList(),
        attachments: List<RaftThreadAttachmentItem> = emptyList(),
        metadata: Map<String, String> = emptyMap(),
        systemSubtype: String? = null,
    ) = RaftThreadMessageItem(
        id = "m-1",
        authorId = "user-a",
        authorName = "Ann",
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
        systemSubtype = systemSubtype,
    )

    private fun card(
        state: String,
        executedAt: String? = null,
        confirmationVersion: Int? = 1,
        expiresAt: String? = null,
        requesterUserId: String? = null,
    ) = ThreadActionCard(
        type = "question:ask",
        state = state,
        executedAt = executedAt,
        confirmationVersion = confirmationVersion,
        expiresAt = expiresAt,
        requesterUserId = requesterUserId,
    ).toMessageMetadata()

    private class Case(
        val name: String,
        val held: RaftThreadMessageItem,
        val incoming: RaftThreadMessageItem,
        /** Facts the adapter deliberately decides differently from the refresh chain, and why. */
        val fullReadChanges: Map<String, String> = emptyMap(),
        /** Facts the adapter deliberately decides differently from `mergeRealtimeUpdate`, and why. */
        val sparseChanges: Map<String, String> = emptyMap(),
    )

    private val corpus: List<Case> =
        listOf(
            Case("identical copies", row(), row()),
            Case("a new reaction", row(), row(reactions = listOf(thumbsUp))),
            Case(
                "row 1: an older live copy of a retracted message",
                held = row(body = placeholder, deletedAt = t2, deletedBy = "owner"),
                incoming = row(body = "the original words", reactions = listOf(thumbsUp), attachments = listOf(plan)),
                sparseChanges = mapOf("body" to "row 1: a stale live patch no longer brings the retracted words back"),
            ),
            Case(
                "row 1: an incoming retraction",
                held = row(body = "live words", reactions = listOf(thumbsUp), attachments = listOf(plan)),
                incoming = row(body = placeholder, deletedAt = t2, deletedBy = "author"),
            ),
            Case(
                "row 2: a message hidden for me and a copy that is not",
                held = row(body = "words").asHiddenForMePlaceholder(),
                incoming = row(body = "words", reactions = listOf(thumbsUp)),
            ),
            Case(
                "row 3: a copy without the delegated label",
                held = row(delegatedBy = friday),
                incoming = row(),
            ),
            Case(
                "row 3: a copy with another delegated label",
                held = row(delegatedBy = friday),
                incoming = row(delegatedBy = jarvis),
            ),
            Case(
                "row 4: a copy without spans, same body",
                held = row(spans = listOf(ann)),
                incoming = row(),
            ),
            Case(
                "row 4: an edit without spans",
                held = row(spans = listOf(ann), bodyRevision = 1),
                incoming = row(body = "Hi all", bodyRevision = 2, editedAt = t2),
            ),
            Case(
                "row 7 (D3): an older body revision with a new reaction",
                held = row(body = "edited", bodyRevision = 2, editedAt = t2, reactions = listOf(thumbsUp)),
                incoming = row(body = "original", bodyRevision = 1, reactions = listOf(thumbsUp, party)),
                fullReadChanges =
                    mapOf(
                        "body" to "D3: a refresh copy read before the edit keeps the edited text (refresh gains row 7)",
                        "bodyRevision" to "D3",
                        "editedAt" to "D3",
                    ),
            ),
            Case(
                "row 5: an open copy of an executed card",
                held = row(metadata = card("executed", executedAt = t2)),
                incoming = row(metadata = card("prepared")),
            ),
            Case(
                "row 5 (#6746): the same executed state without executedAt",
                held = row(metadata = card("executed", executedAt = t2)),
                incoming = row(metadata = card("executed")),
            ),
            Case(
                "row 5 (D1): a reopen with a higher confirmationVersion",
                held = row(metadata = card("executed", executedAt = t2, confirmationVersion = 1)),
                incoming = row(metadata = card("prepared", confirmationVersion = 2)),
            ),
            Case(
                "row 5 (D1): a reopen with a version over a card served without one",
                held = row(metadata = card("executed", executedAt = t2, confirmationVersion = null)),
                incoming = row(metadata = card("prepared", confirmationVersion = 2)),
                fullReadChanges = mapOf("metadata" to "D1: an absent version is 1 (slock default), so version 2 reopens the card"),
                sparseChanges = mapOf("metadata" to "D1: an absent version is 1 (slock default), so version 2 reopens the card"),
            ),
            Case(
                "row 5: a newer card that omits one-way optional keys",
                held = row(metadata = card("prepared", expiresAt = "2026-12-20T00:00:00Z", requesterUserId = "user-a")),
                incoming = row(metadata = card("executed", executedAt = t2)),
                fullReadChanges = mapOf("metadata" to "row 5: the canonical store's one-way optional card keys"),
                sparseChanges = mapOf("metadata" to "row 5: the canonical store's one-way optional card keys"),
            ),
            Case(
                "row 6: an older message card revision",
                held = row(metadata = mapOf("messageCard.revision" to "5", "messageCard.card" to "held")),
                incoming =
                    row(
                        metadata = mapOf("messageCard.revision" to "4", "messageCard.card" to "older"),
                        reactions = listOf(party),
                    ),
                fullReadChanges =
                    mapOf(
                        "metadata" to "row 6: refresh gains RFC 082 (an older card revision is refused whole)",
                        "reactions" to "row 6: the refused copy brings nothing",
                    ),
            ),
            Case(
                "row 8 (D4): a copy with another seq",
                held = row(seq = 100),
                incoming = row(seq = 101),
                fullReadChanges = mapOf("seq" to "D4: seq is immutable once known (the conflict is traced)"),
                sparseChanges = mapOf("seq" to "D4: seq is immutable once known (the conflict is traced)"),
            ),
            Case(
                "row 8: a copy with another system subtype",
                held = row(systemSubtype = "worker.ended"),
                incoming = row(systemSubtype = "worker.started"),
                fullReadChanges = mapOf("systemSubtype" to "row 8: systemSubtype is immutable once known (the store's rule)"),
                sparseChanges = mapOf("systemSubtype" to "row 8: systemSubtype is immutable once known (the store's rule)"),
            ),
            Case(
                "row 10: an attachment comment count of 0",
                held = row(attachments = listOf(plan.copy(commentCount = 2))),
                incoming = row(attachments = listOf(plan)),
                fullReadChanges = mapOf("attachments" to "row 10: refresh gains the known comment count rule"),
            ),
        )

    private fun RaftThreadMessageItem.facts(): Map<String, Any?> =
        mapOf(
            "seq" to seq,
            "body" to body,
            "bodyRevision" to bodyRevision,
            "editedAt" to editedAt,
            "deletedAt" to deletedAt,
            "deletedBy" to deletedBy,
            "hiddenForMe" to hiddenForMe,
            "delegatedBy" to delegatedBy,
            "externalMentionSpans" to externalMentionSpans,
            "metadata" to metadata,
            "systemSubtype" to systemSubtype,
            "threadChannelId" to threadChannelId,
            "reactions" to reactions,
            "attachments" to attachments,
            "forwardBundle" to forwardBundle,
            "commentRef" to commentRef,
            "resolvedQuotes" to resolvedQuotes,
            "quoteStatuses" to quoteStatuses,
        )

    /** Today's refresh chain for one row (`preserveStableTimelineFrom`). */
    private fun refreshChain(held: RaftThreadMessageItem, incoming: RaftThreadMessageItem): RaftThreadMessageItem {
        val known = listOf(held)
        return listOf(incoming)
            .withKnownDelegatedLabelsFrom(known)
            .withKnownExternalMentionSpansFrom(known)
            .withKnownRetractionsFrom(known)
            .withKnownActionCardsFrom(known)
            .single()
    }

    private fun assertParity(
        case: Case,
        path: String,
        legacy: RaftThreadMessageItem,
        adapter: RaftThreadMessageItem,
        changes: Map<String, String>,
    ) {
        val legacyFacts = legacy.facts()
        val adapterFacts = adapter.facts()
        for ((fact, value) in legacyFacts) {
            if (fact in changes) {
                assertNotEquals(value, adapterFacts[fact], "${case.name} [$path]: $fact is listed as changed (${changes[fact]})")
            } else {
                assertEquals(value, adapterFacts[fact], "${case.name} [$path]: $fact")
            }
        }
    }

    @Test
    fun fullReadMatchesTheRefreshChainExceptTheListedDecisions() {
        for (case in corpus) {
            assertParity(
                case,
                "full read",
                legacy = refreshChain(case.held, case.incoming),
                adapter = case.held.mergedThroughSyncCore(case.incoming, ThreadIncomingCopy.FullRead),
                changes = case.fullReadChanges,
            )
        }
    }

    @Test
    fun sparsePatchMatchesTheRealtimeMergeExceptTheListedDecisions() {
        for (case in corpus) {
            assertParity(
                case,
                "sparse patch",
                legacy = case.held.mergeRealtimeUpdate(case.incoming),
                adapter = case.held.mergedThroughSyncCore(case.incoming, ThreadIncomingCopy.SparsePatch),
                changes = case.sparseChanges,
            )
        }
    }

    @Test
    fun theHeldInstanceStaysWhenCoreChangesNothing() {
        val held = row(delegatedBy = friday, spans = listOf(ann), reactions = listOf(thumbsUp), metadata = card("executed", executedAt = t2))
        // An equal copy, and a durable-like copy without the label and spans: core keeps every held fact.
        for (incoming in listOf(held.copy(), held.copy(delegatedBy = null, externalMentionSpans = emptyList()))) {
            for (kind in ThreadIncomingCopy.entries) {
                assertSame(held, held.mergedThroughSyncCore(incoming, kind), "$kind")
            }
        }
        val heldList = listOf(held, row().copy(id = "m-2"))
        val incomingList = heldList.map { it.copy() }
        val merged = incomingList.withHeldFactsThroughSyncCore(heldList, ThreadIncomingCopy.FullRead)
        heldList.indices.forEach { index -> assertSame(heldList[index], merged[index]) }
        val unrelated = listOf(row().copy(id = "m-9"))
        assertSame(unrelated, unrelated.withHeldFactsThroughSyncCore(heldList, ThreadIncomingCopy.FullRead))
    }

    @Test
    fun theIncomingInstanceIsTakenWholeWhenItCarriesEveryHeldFact() {
        val held = row(delegatedBy = friday, spans = listOf(ann))
        val incoming = held.copy(reactions = listOf(thumbsUp), isSaved = true)
        assertSame(incoming, held.mergedThroughSyncCore(incoming, ThreadIncomingCopy.FullRead))
    }

    @Test
    fun localSendRowsNeverGoThroughCore() {
        val held = row(seq = null).copy(deliveryState = ThreadMessageDeliverySending, randomId = "mobile-1")
        val incoming = row(seq = 7)
        assertSame(incoming, held.mergedThroughSyncCore(incoming, ThreadIncomingCopy.FullRead))
        assertSame(held, held.mergedThroughSyncCore(incoming, ThreadIncomingCopy.SparsePatch))
        val incomingList = listOf(incoming)
        assertSame(incomingList, incomingList.withHeldFactsThroughSyncCore(listOf(held), ThreadIncomingCopy.FullRead))
    }

    @Test
    fun everyListedChangeNamesAFact() {
        val facts = row().facts().keys
        corpus.forEach { case ->
            (case.fullReadChanges.keys + case.sparseChanges.keys).forEach { fact ->
                assertTrue(fact in facts, "${case.name}: unknown fact $fact")
            }
        }
    }
}
