package build.raft.messagesync.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * Replays every language-agnostic JSON test vector in `message-sync-vectors/*.vectors.json`
 * against `:message-sync-core` on every target (Android host JVM & iOS simulator).
 */
class MessageSyncVectorsTest {
    private val json = Json { ignoreUnknownKeys = false }

    private fun JsonObject.strOrNull(key: String): String? =
        this[key]?.takeUnless { it is JsonNull }?.jsonPrimitive?.content

    private fun JsonObject.boolOrDefault(key: String, default: Boolean = false): Boolean =
        this[key]?.takeUnless { it is JsonNull }?.jsonPrimitive?.booleanOrNull ?: default

    private fun JsonObject.intOrNull(key: String): Int? =
        this[key]?.takeUnless { it is JsonNull }?.jsonPrimitive?.intOrNull

    private fun JsonObject.longOrNull(key: String): Long? =
        this[key]?.takeUnless { it is JsonNull }?.jsonPrimitive?.longOrNull

    private fun rootVector(): JsonObject {
        val raw = assertNotNull(
            MESSAGE_SYNC_VECTOR_FILES["message-sync-phase1b.vectors.json"],
            "message-sync-phase1b.vectors.json missing",
        )
        val root = json.parseToJsonElement(raw).jsonObject
        assertEquals(1, root.getValue("schemaVersion").jsonPrimitive.int)
        return root
    }

    @Test
    fun replayLoadingArbiterVectors() {
        val cases = rootVector().getValue("loadingArbiterCases").jsonArray
        assertTrue(cases.isNotEmpty())
        cases.forEach { elem ->
            val obj = elem.jsonObject
            val id = obj.getValue("id").jsonPrimitive.content
            val input = obj.getValue("input").jsonObject
            val expected = obj.getValue("expected").jsonObject

            val silent = shouldUseSilentFirstFrameCalibration(
                unifiedMessageStoreEnabled = input.getValue("unifiedMessageStoreEnabled").jsonPrimitive.boolean,
                durableLastKnown = input.getValue("durableLastKnown").jsonPrimitive.boolean,
                durableReachedOldest = input.getValue("durableReachedOldest").jsonPrimitive.boolean,
                mainLoadFailed = input.getValue("mainLoadFailed").jsonPrimitive.boolean,
                localReplyCount = input.getValue("localReplyCount").jsonPrimitive.int,
                knownReplyCount = input.intOrNull("knownReplyCount"),
                hasTruncatedLocalReply = input.getValue("hasTruncatedLocalReply").jsonPrimitive.boolean,
                originReady = input.getValue("originReady").jsonPrimitive.boolean,
                focusedAtLatestReply = input.boolOrDefault("focusedAtLatestReply", false),
            )
            assertEquals(expected.getValue("silentFirstFrameCalibration").jsonPrimitive.boolean, silent, "$id: silentFirstFrameCalibration")

            val decision = resolveThreadUnifiedLoadingState(
                unifiedMessageStoreEnabled = input.getValue("unifiedMessageStoreEnabled").jsonPrimitive.boolean,
                silentFirstFrameCalibration = silent,
                originLoading = input.getValue("originLoading").jsonPrimitive.boolean,
                replySkeletonLoading = input.getValue("replySkeletonLoading").jsonPrimitive.boolean,
                olderLoading = input.getValue("olderLoading").jsonPrimitive.boolean,
                newerLoading = input.getValue("newerLoading").jsonPrimitive.boolean,
                previousActiveSlot = ThreadUnifiedLoadingSlot.fromWire(input.strOrNull("previousActiveSlot")),
            )
            assertEquals(expected.strOrNull("activeSlot"), decision.activeSlot?.wire, "$id: activeSlot")
            assertEquals(expected.getValue("visibleLoadingPlaceholderCount").jsonPrimitive.int, decision.visibleLoadingPlaceholderCount, "$id: visibleLoadingPlaceholderCount")
            assertEquals(expected.getValue("showOriginLoadingPlaceholder").jsonPrimitive.boolean, decision.showOriginLoadingPlaceholder, "$id: showOriginLoadingPlaceholder")
            assertEquals(expected.getValue("showReplyLoadingSkeleton").jsonPrimitive.boolean, decision.showReplyLoadingSkeleton, "$id: showReplyLoadingSkeleton")
            assertEquals(expected.getValue("showOlderLoadingIndicator").jsonPrimitive.boolean, decision.showOlderLoadingIndicator, "$id: showOlderLoadingIndicator")
            assertEquals(expected.getValue("showNewerLoadingIndicator").jsonPrimitive.boolean, decision.showNewerLoadingIndicator, "$id: showNewerLoadingIndicator")
        }
    }

    @Test
    fun replayVersionFirstMergeVectors() {
        val cases = rootVector().getValue("versionFirstMergeCases").jsonArray
        assertTrue(cases.isNotEmpty())
        cases.forEach { elem ->
            val obj = elem.jsonObject
            val id = obj.getValue("id").jsonPrimitive.content
            val stored = obj["stored"]?.takeUnless { it is JsonNull }?.jsonObject?.toSnapshot()
            val incoming = obj.getValue("incoming").jsonObject.toSnapshot()
            val decision = evaluateVersionFirstMerge(stored, incoming)
            val expectedName = obj.getValue("expectedDecision").jsonPrimitive.content
            val actualName = when (decision) {
                MessageVersionMergeDecision.KeepStored -> "KeepStored"
                is MessageVersionMergeDecision.AcceptIncoming -> "AcceptIncoming"
                MessageVersionMergeDecision.KeepStoredBodyMarkNeedsFullHydration -> "KeepStoredBodyMarkNeedsFullHydration"
                MessageVersionMergeDecision.ReplaceDisplayedBodyWithPreviewAndHydrate -> "ReplaceDisplayedBodyWithPreviewAndHydrate"
                is MessageVersionMergeDecision.MergeSameVersion -> "MergeSameVersion"
            }
            assertEquals(expectedName, actualName, "$id: decision")
            if (decision is MessageVersionMergeDecision.AcceptIncoming) {
                obj["expectedDeletePreview"]?.jsonPrimitive?.booleanOrNull?.let {
                    assertEquals(it, decision.deletePreview, "$id: deletePreview")
                }
                obj["expectedNeedsFullHydration"]?.jsonPrimitive?.booleanOrNull?.let {
                    assertEquals(it, decision.needsFullHydration, "$id: needsFullHydration")
                }
            }
        }
    }

    @Test
    fun replayInboxRevisionIsolationVectors() {
        val cases = rootVector().getValue("inboxRevisionIsolationCases").jsonArray
        assertTrue(cases.isNotEmpty())
        cases.forEach { elem ->
            val obj = elem.jsonObject
            val id = obj.getValue("id").jsonPrimitive.content
            val input = obj.getValue("input").jsonObject
            val replies = input["latestReplies"]?.jsonArray.orEmpty().map { replyElem ->
                val r = replyElem.jsonObject
                ReplyPreviewExtractInput(
                    messageId = r.getValue("messageId").jsonPrimitive.content,
                    content = r.getValue("content").jsonPrimitive.content,
                    bodyRevision = r.strOrNull("bodyRevision"),
                    truncated = r.boolOrDefault("truncated", false),
                    attachmentCount = r.intOrNull("attachmentCount") ?: 0,
                )
            }
            val extracted = extractInboxPreviewCandidates(
                input = InboxPreviewExtractInput(
                    isThreadRow = input.boolOrDefault("isThreadRow", false),
                    isChannelOrDmRow = input.boolOrDefault("isChannelOrDmRow", false),
                    threadChannelId = input.strOrNull("threadChannelId"),
                    parentChannelId = input.strOrNull("parentChannelId"),
                    parentScopeKind = input.strOrNull("parentScopeKind"),
                    parentMessageId = input.strOrNull("parentMessageId"),
                    parentMessagePreview = input.strOrNull("parentMessagePreview"),
                    parentMessageBodyRevision = input.strOrNull("parentMessageBodyRevision"),
                    latestActivityMessageId = input.strOrNull("latestActivityMessageId"),
                    latestActivityPreview = input.strOrNull("latestActivityPreview"),
                    latestActivityBodyRevision = input.strOrNull("latestActivityBodyRevision"),
                    latestReplies = replies,
                ),
                writtenAtMs = 1_700_000_000_000L,
            )
            val expectedList = obj.getValue("expectedPreviews").jsonArray
            assertEquals(expectedList.size, extracted.size, "$id: preview count")
            expectedList.forEachIndexed { idx, expElem ->
                val exp = expElem.jsonObject
                val actual = extracted[idx]
                assertEquals(exp.getValue("scopeKind").jsonPrimitive.content, actual.scopeKind, "$id[$idx]: scopeKind")
                assertEquals(exp.getValue("scopeId").jsonPrimitive.content, actual.scopeId, "$id[$idx]: scopeId")
                assertEquals(exp.getValue("id").jsonPrimitive.content, actual.preview.id, "$id[$idx]: id")
                assertEquals(exp.strOrNull("bodyRevision"), actual.preview.bodyRevision, "$id[$idx]: bodyRevision")
                assertEquals(exp.getValue("content").jsonPrimitive.content, actual.preview.content, "$id[$idx]: content")
            }
        }
    }

    @Test
    fun replayThreadIdEvolutionVectors() {
        val cases = rootVector().getValue("threadIdEvolutionCases").jsonArray
        assertTrue(cases.isNotEmpty())
        cases.forEach { elem ->
            val obj = elem.jsonObject
            val id = obj.getValue("id").jsonPrimitive.content
            val outcome = evaluateThreadIdNonBodyEvolution(
                storedThreadId = obj.strOrNull("storedThreadId"),
                incomingThreadId = obj.strOrNull("incomingThreadId"),
            )
            assertEquals(obj.strOrNull("expectedEffectiveThreadId"), outcome.effectiveThreadId, "$id: effectiveThreadId")
            assertEquals(obj.strOrNull("expectedStalePreviewThreadIdToDelete"), outcome.stalePreviewThreadIdToDelete, "$id: stalePreviewThreadIdToDelete")
            assertEquals(obj.getValue("expectedNeedsFullHydration").jsonPrimitive.boolean, outcome.needsFullHydration, "$id: needsFullHydration")
            assertEquals(
                obj.strOrNull("expectedStalePreviewThreadIdToDelete"),
                staleThreadPreviewScopeIdToDelete(obj.strOrNull("storedThreadId"), obj.strOrNull("incomingThreadId")),
                "$id: staleThreadPreviewScopeIdToDelete",
            )
        }
    }

    @Test
    fun replayScopeEvictionVectors() {
        val cases = rootVector().getValue("scopeEvictionCases").jsonArray
        assertTrue(cases.isNotEmpty())
        cases.forEach { elem ->
            val obj = elem.jsonObject
            val id = obj.getValue("id").jsonPrimitive.content
            val storedScopes = obj.getValue("storedScopes").jsonArray.map { s ->
                val so = s.jsonObject
                PartitionScopeDescriptor(
                    serverId = so.getValue("serverId").jsonPrimitive.content,
                    scopeKind = so.getValue("scopeKind").jsonPrimitive.content,
                    scopeId = so.getValue("scopeId").jsonPrimitive.content,
                    parentScopeId = so.strOrNull("parentScopeId"),
                )
            }
            val visible = obj.getValue("authoritativeVisibleScopeIds").jsonArray.mapTo(LinkedHashSet()) { it.jsonPrimitive.content }
            val evicted = reconcileVisibleScopes(
                serverId = obj.getValue("reconcileServerId").jsonPrimitive.content,
                storedScopes = storedScopes,
                authoritativeVisibleScopeIds = visible,
            )
            val expectedEvictedIds = obj.getValue("expectedEvictedScopeIds").jsonArray.map { it.jsonPrimitive.content }.toSet()
            assertEquals(expectedEvictedIds, evicted.map { it.scopeId }.toSet(), "$id: evicted scope IDs")
        }
    }

    @Test
    fun replayHistoryWindowVectors() {
        val cases = rootVector().getValue("historyWindowCases").jsonArray
        assertTrue(cases.isNotEmpty())
        cases.forEach { elem ->
            val obj = elem.jsonObject
            val id = obj.getValue("id").jsonPrimitive.content
            val direction = MessageWindowDirection.entries.first { it.wire == obj.getValue("direction").jsonPrimitive.content }
            val segment = assertNotNull(
                evaluateMessageWindowSegment(
                    MessageWindowProof(
                        direction = direction,
                        coveredAfterSeq = obj.longOrNull("coveredAfterSeq"),
                        coveredThroughSeq = obj.longOrNull("coveredThroughSeq"),
                        completeThroughLatest = obj.getValue("completeThroughLatest").jsonPrimitive.boolean,
                        historyLimited = obj.getValue("historyLimited").jsonPrimitive.boolean,
                        serverHistoryCutoffIso = obj.strOrNull("serverHistoryCutoffIso"),
                    ),
                ),
                "$id: expected non-null segment",
            )
            assertEquals(obj.getValue("expectedReachesOldest").jsonPrimitive.boolean, segment.reachesOldest, "$id: reachesOldest")
            assertEquals(obj.getValue("expectedHeadAtVerify").jsonPrimitive.boolean, segment.headAtVerify, "$id: headAtVerify")
            val behind = isMessageBehindServerHistoryCutoff(
                messageCreatedAtIso = obj.strOrNull("messageCreatedAtIso"),
                historyLimited = obj.getValue("historyLimited").jsonPrimitive.boolean,
                serverHistoryCutoffIso = obj.strOrNull("serverHistoryCutoffIso"),
            )
            assertEquals(obj.getValue("expectedBehindServerCutoff").jsonPrimitive.boolean, behind, "$id: behindServerCutoff")
        }
    }

    private fun JsonObject.toSnapshot(): MessageVersionSnapshot =
        MessageVersionSnapshot(
            deletedAt = strOrNull("deletedAt"),
            bodyRevision = strOrNull("bodyRevision"),
            editedAt = strOrNull("editedAt"),
            updatedAt = strOrNull("updatedAt"),
            content = strOrNull("content") ?: "",
            completeness = MessageFactCompleteness.valueOf(strOrNull("completeness") ?: "CanonicalFull"),
            truncated = boolOrDefault("truncated", false),
        )
}
