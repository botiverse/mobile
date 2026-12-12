package build.raft.messagesync.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/**
 * Replays `message-sync-incoming-merge.v1.vectors.json` (the per-message merge rules of the thread
 * merge plan, #378 step 0) against [mergeMessageLattice] on the JVM, iOS and Node. Web replays the
 * same file. Each case checks only the result fields its `expected` names; an unknown key fails.
 */
class MessageSyncIncomingMergeVectorsTest {
    private val json = Json { ignoreUnknownKeys = false }

    private fun rootVector(): JsonObject {
        val raw =
            assertNotNull(
                MESSAGE_SYNC_VECTOR_FILES["message-sync-incoming-merge.v1.vectors.json"],
                "message-sync-incoming-merge.v1.vectors.json missing",
            )
        val root = json.parseToJsonElement(raw).jsonObject
        assertEquals(1, root.getValue("schemaVersion").jsonPrimitive.int)
        return root
    }

    @Test
    fun replayIncomingMergeVectors() {
        val cases = rootVector().getValue("incomingMergeCases").jsonArray
        assertTrue(cases.size >= 10, "expected one or more cases per field rule")
        cases.forEach { element ->
            val case = element.jsonObject
            val id = case.getValue("id").jsonPrimitive.content
            val result =
                mergeMessageLattice(
                    stored = case.getValue("stored").jsonObject.toSnapshot(id),
                    incoming = case.getValue("incoming").jsonObject.toSnapshot(id),
                )
            case.getValue("expected").jsonObject.forEach { (key, expected) ->
                assertEquals(expected.expectedValue(key), result.actualValue(key, id), "$id: $key")
            }
        }
    }

    private fun JsonObject.toSnapshot(id: String): MessageLatticeSnapshot {
        keys.forEach { key -> if (key !in SnapshotKeys) fail("$id: unknown snapshot key $key") }
        return MessageLatticeSnapshot(
            seq = long("seq"),
            content = str("content"),
            bodyRevision = str("bodyRevision"),
            cardRevision = str("cardRevision"),
            editedAt = str("editedAt"),
            updatedAt = str("updatedAt"),
            deletedAt = str("deletedAt"),
            createdAt = str("createdAt"),
            authorId = str("authorId"),
            threadId = str("threadId"),
            completeness = completeness(str("completeness")),
            truncated = bool("truncated") ?: false,
            versionless = bool("versionless"),
            isSaved = bool("isSaved"),
            isThreadFollowed = bool("isThreadFollowed"),
            hiddenForMe = bool("hiddenForMe"),
            replyCount = int("replyCount"),
            delegatedBy = str("delegatedBy"),
            hasReactions = bool("hasReactions") ?: false,
            hasAttachments = bool("hasAttachments") ?: false,
            hasResolvedQuotes = bool("hasResolvedQuotes") ?: false,
            hasExternalMentionSpans = bool("hasExternalMentionSpans") ?: false,
            hasForwardBundle = bool("hasForwardBundle") ?: false,
            hasCommentRef = bool("hasCommentRef") ?: false,
            hasTaskMetadata = bool("hasTaskMetadata") ?: false,
            deletedBy = str("deletedBy"),
            systemSubtype = str("systemSubtype"),
            actionCard = obj("actionCard")?.toActionCardFacts(),
            externalMentionSpans = this["externalMentionSpans"]?.takeUnless { it is JsonNull }?.toSpans(),
            attachmentCommentCounts =
                obj("attachmentCommentCounts")?.mapValues { (_, count) -> count.jsonPrimitive.int },
        )
    }

    private fun JsonObject.toActionCardFacts(): ActionCardFacts =
        ActionCardFacts(
            state = str("state"),
            confirmationVersion = int("confirmationVersion"),
            executedAt = str("executedAt"),
            hasResult = bool("hasResult") ?: false,
            optionalKeys = this["optionalKeys"]?.jsonArray?.map { it.jsonPrimitive.content }?.toSet().orEmpty(),
        )

    private fun JsonElement.toSpans(): List<MentionSpanFact> =
        jsonArray.map { span ->
            val o = span.jsonObject
            MentionSpanFact(
                id = o.getValue("id").jsonPrimitive.content,
                label = o.getValue("label").jsonPrimitive.content,
                start = o.getValue("start").jsonPrimitive.int,
                end = o.getValue("end").jsonPrimitive.int,
            )
        }

    /** The expected JSON value as the comparable Kotlin value [actualValue] returns for [key]. */
    private fun JsonElement.expectedValue(key: String): Any? {
        if (this is JsonNull) return null
        return when (key) {
            "seq" -> jsonPrimitive.long
            "actionCardConfirmationVersion", "replyCount" -> jsonPrimitive.int
            "externalMentionSpans" -> toSpans()
            "attachmentCommentCounts" -> jsonObject.mapValues { (_, v) -> v.jsonPrimitive.int }
            "heldActionCardOptionalKeys" -> jsonArray.map { it.jsonPrimitive.content }.toSet()
            "seqConflict" ->
                MessageSeqConflict(
                    heldSeq = jsonObject.getValue("heldSeq").jsonPrimitive.long,
                    incomingSeq = jsonObject.getValue("incomingSeq").jsonPrimitive.long,
                )
            in BooleanResultKeys -> jsonPrimitive.boolean
            else -> jsonPrimitive.content
        }
    }

    private fun MessageLatticeMergeResult.actualValue(key: String, id: String): Any? =
        when (key) {
            "decision" -> versionDecision.wireKind()
            "content" -> content
            "bodyRevision" -> bodyRevision
            "cardRevision" -> cardRevision
            "editedAt" -> editedAt
            "deletedAt" -> deletedAt
            "deletedBy" -> deletedBy
            "seq" -> seq
            "seqConflict" -> seqConflict
            "authorId" -> authorId
            "systemSubtype" -> systemSubtype
            "hiddenForMe" -> hiddenForMe
            "delegatedBy" -> delegatedBy
            "actionCardState" -> actionCardState
            "actionCardConfirmationVersion" -> actionCardConfirmationVersion
            "actionCardOutcome" -> actionCardOutcome.wireName()
            "heldActionCardOptionalKeys" -> heldActionCardOptionalKeys
            "externalMentionSpans" -> externalMentionSpans
            "attachmentCommentCounts" -> attachmentCommentCounts
            "rejectedWholeCopy" -> rejectedWholeCopy
            "keptHeldBodyForOlderRevision" -> keptHeldBodyForOlderRevision
            "rejectedByOlderCardRevision" -> rejectedByOlderCardRevision
            "blockedActionCardRegression" -> blockedActionCardRegression
            "olderSameStateActionCard" -> olderSameStateActionCard
            "acceptIncomingAuthorPresentation" -> acceptIncomingAuthorPresentation
            "preserveStoredActionCard" -> preserveStoredActionCard
            "preserveStoredReactions" -> preserveStoredReactions
            "preserveStoredAttachments" -> preserveStoredAttachments
            "preserveStoredResolvedQuotes" -> preserveStoredResolvedQuotes
            "preserveStoredForwardBundle" -> preserveStoredForwardBundle
            "preserveStoredCommentRef" -> preserveStoredCommentRef
            else -> fail("$id: unknown expected key $key")
        }

    private fun MessageVersionMergeDecision.wireKind(): String =
        when (this) {
            MessageVersionMergeDecision.KeepStored -> "keep_stored"
            is MessageVersionMergeDecision.AcceptIncoming -> "accept_incoming"
            MessageVersionMergeDecision.KeepStoredBodyMarkNeedsFullHydration -> "keep_stored_body_mark_needs_full_hydration"
            MessageVersionMergeDecision.ReplaceDisplayedBodyWithPreviewAndHydrate -> "replace_displayed_body_with_preview_and_hydrate"
            is MessageVersionMergeDecision.MergeSameVersion -> "merge_same_version"
        }

    private fun ActionCardMergeOutcome.wireName(): String =
        when (this) {
            ActionCardMergeOutcome.NoCard -> "no_card"
            ActionCardMergeOutcome.KeepHeld -> "keep_held"
            ActionCardMergeOutcome.TakeIncoming -> "take_incoming"
            ActionCardMergeOutcome.TakeIncomingWithHeldOptionalKeys -> "take_incoming_with_held_optional_keys"
        }

    private fun completeness(raw: String?): MessageFactCompleteness =
        when (raw) {
            null, "canonical_full" -> MessageFactCompleteness.CanonicalFull
            "partial_realtime" -> MessageFactCompleteness.PartialRealtime
            "preview_stub" -> MessageFactCompleteness.PreviewStub
            else -> fail("unknown completeness $raw")
        }

    private fun JsonObject.present(key: String): JsonElement? = this[key]?.takeUnless { it is JsonNull }

    private fun JsonObject.str(key: String): String? = present(key)?.jsonPrimitive?.content

    private fun JsonObject.bool(key: String): Boolean? = present(key)?.jsonPrimitive?.boolean

    private fun JsonObject.int(key: String): Int? = present(key)?.jsonPrimitive?.int

    private fun JsonObject.long(key: String): Long? = present(key)?.jsonPrimitive?.long

    private fun JsonObject.obj(key: String): JsonObject? = present(key)?.jsonObject

    private companion object {
        val SnapshotKeys =
            setOf(
                "seq", "content", "bodyRevision", "cardRevision", "editedAt", "updatedAt", "deletedAt",
                "createdAt", "authorId", "threadId", "completeness", "truncated", "versionless", "isSaved",
                "isThreadFollowed", "hiddenForMe", "replyCount", "delegatedBy", "hasReactions",
                "hasAttachments", "hasResolvedQuotes", "hasExternalMentionSpans", "hasForwardBundle",
                "hasCommentRef", "hasTaskMetadata", "deletedBy", "systemSubtype", "actionCard",
                "externalMentionSpans", "attachmentCommentCounts",
            )
        val BooleanResultKeys =
            setOf(
                "hiddenForMe", "rejectedWholeCopy", "keptHeldBodyForOlderRevision",
                "rejectedByOlderCardRevision", "blockedActionCardRegression", "olderSameStateActionCard",
                "acceptIncomingAuthorPresentation", "preserveStoredActionCard", "preserveStoredReactions",
                "preserveStoredAttachments", "preserveStoredResolvedQuotes", "preserveStoredForwardBundle",
                "preserveStoredCommentRef",
            )
    }
}
