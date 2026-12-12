package build.raft.messagesync.core.js

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private inline fun <T> jsObj(block: dynamic.() -> Unit): T {
    val obj = js("({})")
    block(obj)
    return obj.unsafeCast<T>()
}

class JsMessageSyncExportsTest {
    @Test
    fun bigIntAboveSafeIntegerRoundTripsAcrossAllExports() {
        val seqA = 9_007_199_254_740_993L // 2^53 + 1
        val seqB = 9_007_199_254_740_994L // 2^53 + 2
        val seqHigh = 36_028_797_018_963_978L // ~2^55 + 10
        val seqMax = Long.MAX_VALUE // 2^63 - 1

        // 1. mergeMessageLattice preserves exact 64-bit seq as JS bigint
        val merged =
            mergeMessageLattice(
                stored = null,
                incoming = jsObj<MessageLatticeSnapshotInput> {
                    seq = seqA
                    content = "bigint payload"
                    bodyRevision = "18446744073709551615"
                },
            )
        assertEquals(seqA, merged.seq)
        assertEquals("bigint", js("typeof merged.seq"))
        assertEquals("9007199254740993", js("merged.seq.toString()"))

        // 2. evaluateMessageWindowSegment + mergeSyncSegments + deriveScopeCoverageSummary + planScopeGapFetch
        val seg1 =
            assertNotNull(
                evaluateMessageWindowSegment(
                    jsObj<MessageWindowProofInput> {
                        direction = "before"
                        coveredAfterSeq = seqA - 1L
                        coveredThroughSeq = seqB
                        completeThroughLatest = false
                        historyLimited = false
                    },
                ),
            )
        assertEquals(seqA, seg1.lowSeq)
        assertEquals(seqB, seg1.highSeq)
        assertEquals("bigint", js("typeof seg1.lowSeq"))

        val seg2 =
            jsObj<SyncMessageSegmentInput> {
                lowSeq = seqB + 1L
                highSeq = seqHigh
                reachesOldest = false
                headAtVerify = true
            }
        val coalesced = mergeSyncSegments(arrayOf(seg1.unsafeCast<SyncMessageSegmentInput>()), seg2)
        assertEquals(1, coalesced.size)
        assertEquals(seqA, coalesced[0].lowSeq)
        assertEquals(seqHigh, coalesced[0].highSeq)
        assertTrue(coalesced[0].headAtVerify)

        val summary =
            deriveScopeCoverageSummary(
                jsObj<ScopeCoverageSummaryInput> {
                    segments = coalesced.unsafeCast<Array<SyncMessageSegmentInput>>()
                    localCanonicalCount = 2
                    localPreviewCount = 0
                    historyLimited = false
                },
            )
        assertEquals(seqA, summary.lowestCoveredSeq)
        assertEquals(seqHigh, summary.highestCoveredSeq)

        val gapPlan =
            planScopeGapFetch(
                jsObj<ScopeGapPlanInput> {
                    segments = arrayOf(
                        jsObj<SyncMessageSegmentInput> {
                            lowSeq = seqA
                            highSeq = seqB
                            reachesOldest = false
                            headAtVerify = false
                        },
                        jsObj<SyncMessageSegmentInput> {
                            lowSeq = seqHigh
                            highSeq = seqMax
                            reachesOldest = false
                            headAtVerify = true
                        },
                    )
                    request = jsObj<ViewportGapRequestInput> {
                        kind = "older"
                        oldestLoadedSeq = seqHigh
                    }
                },
            )
        assertEquals("fetch_before", gapPlan.kind)
        assertEquals(seqHigh, gapPlan.beforeSeq)
        assertEquals(seqB, gapPlan.targetStopSeq)

        // 3. evaluateWholeWindowReplacement with > 2^53 seqs
        val prevRows = arrayOf(
            jsObj<MessageWindowRowSnapshotInput> {
                id = "m1"
                seq = seqA
                content = "one"
                bodyRevision = "1"
            },
        )
        val freshRows = arrayOf(
            jsObj<MessageWindowRowSnapshotInput> {
                id = "m1"
                seq = seqA
                content = "one"
                bodyRevision = "1"
            },
            jsObj<MessageWindowRowSnapshotInput> {
                id = "m2"
                seq = seqB
                content = "two"
                bodyRevision = "1"
            },
        )
        val replacement =
            evaluateWholeWindowReplacement(
                previous = prevRows,
                fresh = freshRows,
                proof = jsObj<MessageWindowProofInput> {
                    direction = "latest"
                    coveredAfterSeq = seqA - 1L
                    coveredThroughSeq = seqB
                    completeThroughLatest = true
                    historyLimited = false
                },
            )
        assertEquals("appended", replacement.diffKind)
        assertEquals(seqB, replacement.resultingWindow[1].seq)
        assertEquals("m2", replacement.appendedMessageIds[0])

        // 4. parseIso8601EpochMillisOrNull & extractInboxPreviewCandidates return bigint timestamps
        val parsedMs = assertNotNull(parseIso8601EpochMillisOrNull("2026-12-07T19:30:00.123Z"))
        assertEquals("bigint", js("typeof parsedMs"))
        val candidates =
            extractInboxPreviewCandidates(
                input = jsObj<InboxPreviewExtractInput> {
                    isThreadRow = false
                    isChannelOrDmRow = true
                    channelId = "ch-1"
                    channelScopeKind = "channel"
                    lastMessageId = "m-last"
                    lastMessagePreview = "latest text"
                    lastMessageBodyRevision = "7"
                },
                writtenAtMs = parsedMs,
            )
        assertEquals(1, candidates.size)
        assertEquals(parsedMs, candidates[0].preview.writtenAtMs)
        assertEquals("7", candidates[0].preview.bodyRevision)
    }

    @Test
    fun mergeMessageLatticeEdgeCasesThroughJsFacade() {
        // Terminal Action Card regression blocked (executed -> prepared with same confirmationVersion)
        val blocked =
            mergeMessageLattice(
                stored = jsObj<MessageLatticeSnapshotInput> {
                    seq = 9_007_199_254_740_999L
                    content = "Approve deploy?"
                    bodyRevision = "3"
                    cardRevision = "2"
                    actionCardState = "executed"
                    actionCardConfirmationVersion = 1
                    isSaved = true
                    isThreadFollowed = true
                    unreadReplyCount = 4
                    hasResolvedQuotes = true
                    hasExternalMentionSpans = true
                    hasAttachments = true
                },
                incoming = jsObj<MessageLatticeSnapshotInput> {
                    content = "Approve deploy?"
                    bodyRevision = "3"
                    cardRevision = "3"
                    actionCardState = "prepared"
                    actionCardConfirmationVersion = 1
                },
            )
        assertTrue(blocked.blockedActionCardRegression)
        assertTrue(blocked.preserveStoredActionCard)
        assertEquals("executed", blocked.actionCardState)
        assertEquals("2", blocked.cardRevision)
        assertEquals(true, blocked.isSaved)
        assertEquals(true, blocked.isThreadFollowed)
        assertEquals(4, blocked.unreadReplyCount)
        assertTrue(blocked.preserveStoredResolvedQuotes)
        assertTrue(blocked.preserveStoredExternalMentionSpans)
        assertTrue(blocked.preserveStoredAttachments)

        // Older cardRevision rejected while sticky/view-private fields remain intact
        val staleCard =
            mergeMessageLattice(
                stored = jsObj<MessageLatticeSnapshotInput> {
                    seq = 9_007_199_254_741_000L
                    content = "Card v10"
                    bodyRevision = "5"
                    cardRevision = "10"
                    actionCardState = "prepared"
                    delegatedBy = "assistant-1"
                    hasReactions = true
                },
                incoming = jsObj<MessageLatticeSnapshotInput> {
                    content = "Card v9"
                    bodyRevision = "5"
                    cardRevision = "9"
                    actionCardState = "prepared"
                },
            )
        assertTrue(staleCard.rejectedByOlderCardRevision)
        assertEquals("keep_stored", staleCard.decision.kind)
        assertEquals("Card v10", staleCard.content)
        assertEquals("10", staleCard.cardRevision)
        assertEquals("assistant-1", staleCard.delegatedBy)
        assertTrue(staleCard.preserveStoredReactions)

        // Body edit via room broadcast keeps view-private fields but invalidates quotes & mention spans
        val edited =
            mergeMessageLattice(
                stored = jsObj<MessageLatticeSnapshotInput> {
                    seq = 9_007_199_254_741_001L
                    content = "Original"
                    bodyRevision = "9"
                    isSaved = true
                    hiddenForMe = false
                    firstUnreadReplyMessageId = "r-1"
                    hasResolvedQuotes = true
                    hasExternalMentionSpans = true
                    hasForwardBundle = true
                },
                incoming = jsObj<MessageLatticeSnapshotInput> {
                    content = "Updated"
                    bodyRevision = "10"
                    editedAt = "2026-12-07T20:00:00Z"
                },
            )
        assertEquals("accept_incoming", edited.decision.kind)
        assertTrue(edited.bodyChanged)
        assertEquals("Updated", edited.content)
        assertEquals("10", edited.bodyRevision)
        assertEquals(true, edited.isSaved)
        assertEquals(false, edited.hiddenForMe)
        assertEquals("r-1", edited.firstUnreadReplyMessageId)
        assertTrue(edited.preserveStoredForwardBundle)
        assertFalse(edited.preserveStoredResolvedQuotes)
        assertFalse(edited.preserveStoredExternalMentionSpans)
    }

    @Test
    fun perMessageFactsThroughJsFacade() {
        // D3: a patch carrying an older bodyRevision and a new reaction keeps the edited body; the reaction lands.
        val olderBody =
            mergeMessageLattice(
                stored = jsObj<MessageLatticeSnapshotInput> {
                    seq = 9_007_199_254_741_002L
                    content = "edited text"
                    bodyRevision = "2"
                    hasReactions = true
                },
                incoming = jsObj<MessageLatticeSnapshotInput> {
                    seq = 9_007_199_254_741_003L
                    content = "original text"
                    bodyRevision = "1"
                    hasReactions = true
                },
            )
        assertEquals("edited text", olderBody.content)
        assertTrue(olderBody.keptHeldBodyForOlderRevision)
        assertFalse(olderBody.rejectedWholeCopy)
        assertFalse(olderBody.preserveStoredReactions)
        // D4: the held seq stays and the conflict is reported with exact bigint seqs.
        assertEquals(9_007_199_254_741_002L, olderBody.seq)
        val conflict = assertNotNull(olderBody.seqConflict)
        assertEquals(9_007_199_254_741_003L, conflict.incomingSeq)

        // D1 through the card facts; one-way optional keys; slice-checked spans.
        val card =
            mergeMessageLattice(
                stored = jsObj<MessageLatticeSnapshotInput> {
                    content = "Hi @Ann"
                    actionCard = jsObj<ActionCardFactsInput> {
                        state = "prepared"
                        optionalKeys = arrayOf("expiresAt")
                    }
                    externalMentionSpans = arrayOf(
                        jsObj<MentionSpanInput> {
                            id = "ext-ann"
                            label = "@Ann"
                            start = 3
                            end = 7
                        },
                    )
                },
                incoming = jsObj<MessageLatticeSnapshotInput> {
                    content = "Hi @Ann"
                    versionless = false
                    actionCard = jsObj<ActionCardFactsInput> {
                        state = "executed"
                        executedAt = "2026-12-12T10:00:00Z"
                    }
                },
            )
        assertEquals("take_incoming_with_held_optional_keys", card.actionCardOutcome)
        assertEquals(listOf("expiresAt"), card.heldActionCardOptionalKeys.toList())
        assertEquals(listOf("ext-ann"), card.externalMentionSpans?.map { it.id })
    }

    @Test
    fun loadingArbiterAndCascadeEvictionThroughJsFacade() {
        val loading =
            resolveThreadUnifiedLoadingState(
                jsObj<ThreadUnifiedLoadingInput> {
                    unifiedMessageStoreEnabled = true
                    silentFirstFrameCalibration = false
                    originLoading = true
                    replySkeletonLoading = true
                    olderLoading = true
                    newerLoading = true
                },
            )
        assertEquals("reply_skeleton", loading.activeSlot)
        assertEquals(1, loading.visibleLoadingPlaceholderCount)
        assertTrue(loading.showReplyLoadingSkeleton)
        assertFalse(loading.showOriginLoadingPlaceholder)

        val evicted =
            reconcileVisibleScopes(
                serverId = "srv-b",
                storedScopes = arrayOf(
                    jsObj<PartitionScopeDescriptorInput> {
                        serverId = "srv-a"
                        scopeKind = "channel"
                        scopeId = "ch-1"
                    },
                    jsObj<PartitionScopeDescriptorInput> {
                        serverId = "srv-b"
                        scopeKind = "channel"
                        scopeId = "ch-revoked"
                    },
                    jsObj<PartitionScopeDescriptorInput> {
                        serverId = "srv-b"
                        scopeKind = "thread"
                        scopeId = "th-1"
                        parentScopeId = "ch-revoked"
                    },
                ),
                authoritativeVisibleScopeIds = arrayOf("ch-visible"),
            )
        assertEquals(2, evicted.size)
        assertEquals("ch-revoked", evicted[0].scopeId)
        assertEquals("th-1", evicted[1].scopeId)
        assertEquals("th-old", staleThreadPreviewScopeIdToDelete("th-old", "th-new"))
        assertNull(staleThreadPreviewScopeIdToDelete("th-same", "th-same"))
    }
}
