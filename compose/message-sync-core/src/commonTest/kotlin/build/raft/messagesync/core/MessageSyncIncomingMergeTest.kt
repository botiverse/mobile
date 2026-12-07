package build.raft.messagesync.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MessageSyncIncomingMergeTest {
    @Test
    fun terminalActionCardNeverRegressesWithoutReconfirmationBump() {
        val terminalStates = listOf("executed", "closed", "withdrawn", "expired", "declined")
        val nonTerminalStates = listOf("prepared", "frozen")
        for (terminal in terminalStates) {
            assertTrue(isTerminalActionCardState(terminal), "Expected $terminal to be terminal")
            for (open in nonTerminalStates) {
                assertFalse(isTerminalActionCardState(open), "Expected $open to be non-terminal")
                assertTrue(
                    isRegressingActionCardState(storedState = terminal, incomingState = open),
                    "Expected $terminal -> $open to be blocked as regression",
                )
                val merged =
                    mergeMessageLattice(
                        stored = MessageLatticeSnapshot(
                            seq = 9_007_199_254_740_993L,
                            content = "Card message",
                            bodyRevision = "4",
                            cardRevision = "2",
                            actionCardState = terminal,
                            actionCardConfirmationVersion = 1,
                        ),
                        incoming = MessageLatticeSnapshot(
                            seq = 9_007_199_254_740_993L,
                            content = "Card message",
                            bodyRevision = "4",
                            cardRevision = "3",
                            actionCardState = open,
                            actionCardConfirmationVersion = 1,
                        ),
                    )
                assertTrue(merged.blockedActionCardRegression, "$terminal -> $open must flag regression")
                assertTrue(merged.preserveStoredActionCard, "$terminal -> $open must preserve stored card")
                assertEquals(terminal, merged.actionCardState)
                assertEquals("2", merged.cardRevision)
            }
        }
    }

    @Test
    fun terminalActionCardAllowsReconfirmationWithStrictlyHigherConfirmationVersion() {
        assertFalse(
            isRegressingActionCardState(
                storedState = "executed",
                incomingState = "prepared",
                storedConfirmationVersion = 1,
                incomingConfirmationVersion = 2,
            ),
        )
        val merged =
            mergeMessageLattice(
                stored = MessageLatticeSnapshot(
                    seq = 42L,
                    content = "Approval card",
                    bodyRevision = "5",
                    cardRevision = "2",
                    actionCardState = "executed",
                    actionCardConfirmationVersion = 1,
                ),
                incoming = MessageLatticeSnapshot(
                    seq = 42L,
                    content = "Approval card",
                    bodyRevision = "5",
                    cardRevision = "3",
                    actionCardState = "prepared",
                    actionCardConfirmationVersion = 2,
                ),
            )
        assertFalse(merged.blockedActionCardRegression)
        assertFalse(merged.preserveStoredActionCard)
        assertEquals("prepared", merged.actionCardState)
        assertEquals("3", merged.cardRevision)
        assertEquals(2, merged.actionCardConfirmationVersion)
    }

    @Test
    fun cardRevisionAndBodyRevisionPrecedenceEnforcesMonotonicity() {
        // Older cardRevision with same/missing bodyRevision rejects whole update.
        val olderCard =
            mergeMessageLattice(
                stored = MessageLatticeSnapshot(
                    seq = 36_028_797_018_963_978L,
                    content = "Current body",
                    bodyRevision = "10",
                    cardRevision = "10",
                    actionCardState = "prepared",
                    isSaved = true,
                    replyCount = 7,
                ),
                incoming = MessageLatticeSnapshot(
                    seq = 36_028_797_018_963_978L,
                    content = "Stale body",
                    bodyRevision = "10",
                    cardRevision = "9",
                    actionCardState = "prepared",
                    isSaved = false,
                    replyCount = 2,
                ),
            )
        assertTrue(olderCard.rejectedByOlderCardRevision)
        assertEquals(MessageVersionMergeDecision.KeepStored, olderCard.versionDecision)
        assertTrue(olderCard.preserveStoredActionCard)
        assertEquals("Current body", olderCard.content)
        assertEquals("10", olderCard.cardRevision)
        assertEquals(true, olderCard.isSaved)
        assertEquals(7, olderCard.replyCount)

        // Strictly newer bodyRevision + older cardRevision advances body while preserving newer card.
        val newerBodyOlderCard =
            mergeMessageLattice(
                stored = MessageLatticeSnapshot(
                    seq = 36_028_797_018_963_978L,
                    content = "Body v10",
                    bodyRevision = "10",
                    cardRevision = "5",
                    actionCardState = "executed",
                ),
                incoming = MessageLatticeSnapshot(
                    seq = 36_028_797_018_963_978L,
                    content = "Body v11",
                    bodyRevision = "11",
                    cardRevision = "4",
                    actionCardState = "prepared",
                ),
            )
        assertTrue(newerBodyOlderCard.rejectedByOlderCardRevision)
        assertTrue(newerBodyOlderCard.bodyChanged)
        assertEquals("Body v11", newerBodyOlderCard.content)
        assertEquals("11", newerBodyOlderCard.bodyRevision)
        assertTrue(newerBodyOlderCard.preserveStoredActionCard)
        assertEquals("5", newerBodyOlderCard.cardRevision)
        assertEquals("executed", newerBodyOlderCard.actionCardState)

        // Sparse PartialRealtime card update with higher cardRevision advances card without regressing canonical body.
        val sparseCardUpdate =
            mergeMessageLattice(
                stored = MessageLatticeSnapshot(
                    seq = 100L,
                    content = "Canonical full body",
                    bodyRevision = "18446744073709551614",
                    cardRevision = "0",
                    actionCardState = "prepared",
                    completeness = MessageFactCompleteness.CanonicalFull,
                ),
                incoming = MessageLatticeSnapshot(
                    content = null,
                    bodyRevision = null,
                    cardRevision = "1",
                    actionCardState = "executed",
                    completeness = MessageFactCompleteness.PartialRealtime,
                ),
            )
        assertFalse(sparseCardUpdate.rejectedByOlderCardRevision)
        assertFalse(sparseCardUpdate.blockedActionCardRegression)
        assertFalse(sparseCardUpdate.preserveStoredActionCard)
        assertFalse(sparseCardUpdate.bodyChanged)
        assertEquals("Canonical full body", sparseCardUpdate.content)
        assertEquals("18446744073709551614", sparseCardUpdate.bodyRevision)
        assertEquals("1", sparseCardUpdate.cardRevision)
        assertEquals("executed", sparseCardUpdate.actionCardState)
    }

    @Test
    fun stickyAndViewPrivateFieldsPreservedAcrossSparsePatchesAndBodyEdits() {
        val stored =
            MessageLatticeSnapshot(
                seq = 9_007_199_254_740_995L,
                content = "Hello @alice",
                bodyRevision = "1",
                createdAt = "2026-12-07T10:00:00Z",
                updatedAt = "2026-12-07T10:00:00Z",
                authorId = "user-1",
                threadId = "thread-temp-1",
                isSaved = true,
                isThreadFollowed = true,
                hiddenForMe = false,
                replyCount = 4,
                unreadReplyCount = 2,
                firstUnreadReplyMessageId = "reply-3",
                delegatedBy = "agent-helper",
                hasReactions = true,
                hasAttachments = true,
                hasResolvedQuotes = true,
                hasExternalMentionSpans = true,
                hasForwardBundle = true,
                hasCommentRef = true,
                hasTaskMetadata = true,
            )

        // Same-body sparse patch: preserves ALL sticky/view-private fields AND quotes/mention spans.
        val sameBodyPatch =
            mergeMessageLattice(
                stored = stored,
                incoming = MessageLatticeSnapshot(
                    content = "Hello @alice",
                    bodyRevision = "1",
                    createdAt = "2026-12-07T10:05:00Z",
                    authorId = "different-actor-id",
                    threadId = "thread-materialized-9",
                ),
            )
        assertFalse(sameBodyPatch.bodyChanged)
        assertEquals(9_007_199_254_740_995L, sameBodyPatch.seq)
        assertEquals("2026-12-07T10:00:00Z", sameBodyPatch.createdAt)
        assertEquals("user-1", sameBodyPatch.authorId)
        assertFalse(sameBodyPatch.acceptIncomingAuthorPresentation)
        assertEquals("thread-materialized-9", sameBodyPatch.threadId)
        assertEquals("thread-temp-1", sameBodyPatch.stalePreviewThreadIdToDelete)
        assertFalse(sameBodyPatch.needsFullHydration)
        assertEquals(true, sameBodyPatch.isSaved)
        assertEquals(true, sameBodyPatch.isThreadFollowed)
        assertEquals(false, sameBodyPatch.hiddenForMe)
        assertEquals(4, sameBodyPatch.replyCount)
        assertEquals(2, sameBodyPatch.unreadReplyCount)
        assertEquals("reply-3", sameBodyPatch.firstUnreadReplyMessageId)
        assertEquals("agent-helper", sameBodyPatch.delegatedBy)
        assertTrue(sameBodyPatch.preserveStoredReactions)
        assertTrue(sameBodyPatch.preserveStoredAttachments)
        assertTrue(sameBodyPatch.preserveStoredResolvedQuotes)
        assertTrue(sameBodyPatch.preserveStoredExternalMentionSpans)
        assertTrue(sameBodyPatch.preserveStoredForwardBundle)
        assertTrue(sameBodyPatch.preserveStoredCommentRef)
        assertTrue(sameBodyPatch.preserveStoredTaskMetadata)

        // Body-editing broadcast omitting quotes & mention spans: preserves view-private & attachments,
        // but clears stale body-coupled resolvedQuotes and externalMentionSpans (slock#17299).
        val editedBroadcast =
            mergeMessageLattice(
                stored = stored,
                incoming = MessageLatticeSnapshot(
                    content = "Edited body without mention",
                    bodyRevision = "2",
                    editedAt = "2026-12-07T10:06:00Z",
                    updatedAt = "2026-12-07T10:06:00Z",
                ),
            )
        assertTrue(editedBroadcast.bodyChanged)
        assertEquals("Edited body without mention", editedBroadcast.content)
        assertEquals("2", editedBroadcast.bodyRevision)
        assertEquals(true, editedBroadcast.isSaved)
        assertEquals(true, editedBroadcast.isThreadFollowed)
        assertEquals(2, editedBroadcast.unreadReplyCount)
        assertEquals("reply-3", editedBroadcast.firstUnreadReplyMessageId)
        assertEquals("agent-helper", editedBroadcast.delegatedBy)
        assertTrue(editedBroadcast.preserveStoredReactions)
        assertTrue(editedBroadcast.preserveStoredAttachments)
        assertTrue(editedBroadcast.preserveStoredForwardBundle)
        assertTrue(editedBroadcast.preserveStoredCommentRef)
        assertTrue(editedBroadcast.preserveStoredTaskMetadata)
        assertFalse(editedBroadcast.preserveStoredResolvedQuotes)
        assertFalse(editedBroadcast.preserveStoredExternalMentionSpans)
    }

    @Test
    fun tombstoneDominatesNonRetractedUpdatesIncludingHigherCardRevision() {
        val retracted =
            mergeMessageLattice(
                stored = MessageLatticeSnapshot(
                    seq = 500L,
                    content = "",
                    deletedAt = "2026-12-07T11:00:00Z",
                    bodyRevision = "3",
                    cardRevision = "1",
                    actionCardState = "prepared",
                ),
                incoming = MessageLatticeSnapshot(
                    seq = 500L,
                    content = "Attempted resurrection",
                    deletedAt = null,
                    bodyRevision = "99",
                    cardRevision = "99",
                    actionCardState = "executed",
                ),
            )
        assertEquals(MessageVersionMergeDecision.KeepStored, retracted.versionDecision)
        assertEquals("2026-12-07T11:00:00Z", retracted.deletedAt)
        assertEquals("", retracted.content)
        assertTrue(retracted.preserveStoredActionCard)
        assertEquals("1", retracted.cardRevision)

        // Incoming tombstone wins even over an active message with a higher cardRevision.
        val incomingRetract =
            mergeMessageLattice(
                stored = MessageLatticeSnapshot(
                    seq = 501L,
                    content = "Live message",
                    bodyRevision = "5",
                    cardRevision = "5",
                    actionCardState = "executed",
                ),
                incoming = MessageLatticeSnapshot(
                    seq = 501L,
                    content = "",
                    deletedAt = "2026-12-07T12:00:00Z",
                    cardRevision = "4",
                ),
            )
        assertTrue(incomingRetract.versionDecision is MessageVersionMergeDecision.AcceptIncoming)
        assertFalse(incomingRetract.rejectedByOlderCardRevision)
        assertEquals("2026-12-07T12:00:00Z", incomingRetract.deletedAt)
        assertNull(incomingRetract.stalePreviewThreadIdToDelete)
    }

    @Test
    fun nonNegativeDecimalRevisionComparisonHandlesZeroAndUint64() {
        assertEquals("0", normalizeNonNegativeDecimalRevision("0"))
        assertEquals("0", normalizeNonNegativeDecimalRevision("000"))
        assertEquals("42", normalizeNonNegativeDecimalRevision(" 0042 "))
        assertNull(normalizeNonNegativeDecimalRevision("-1"))
        assertNull(normalizeNonNegativeDecimalRevision(""))
        assertNull(normalizeNonNegativeDecimalRevision("12a"))
        assertTrue(compareNonNegativeDecimalRevision("0", "1") < 0)
        assertTrue(compareNonNegativeDecimalRevision("10", "9") > 0)
        assertTrue(compareNonNegativeDecimalRevision("18446744073709551615", "9007199254740993") > 0)
    }
}
