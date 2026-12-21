@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package build.raft.app.network.sync

import build.raft.app.RaftCoreInternalApi

import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import build.raft.app.canonical.message.CanonicalAttachmentStickerWire
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonClassDiscriminator
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** Full normalized-message V2 discriminator. Schema v7 stores `actionMetadata` as opaque JSON. */
const val CANONICAL_MESSAGE_FULL_V2_SCHEMA_VERSION: Int = 7
const val CANONICAL_MESSAGE_FULL_V2_ENVELOPE_KIND: String = "normalized-message-v2"
const val CANONICAL_MESSAGE_FULL_V2_MANIFEST_RESOURCE: String = "sync/canonicalMessageAppManifest.v7.json"
const val CANONICAL_MESSAGE_V2_UNSUPPORTED_ACTION_METADATA_KIND: String = "unsupported_action_metadata_kind"
const val CANONICAL_MESSAGE_V2_CONTEXT_MEMBERSHIP_MISMATCH: String = "context_reply_membership_mismatch"
const val CANONICAL_MESSAGE_V2_BASELINE_REQUIRED: String = "v2_baseline_required"

/**
 * Schema v7 (#raft-architecture:#79): maximum serialized UTF-8 byte size for `message-ui.snapshot`
 * stored in durable `canonicalFactJson` (64 KiB). Larger snapshots are omitted on write and fetched
 * on display.
 */
@RaftCoreInternalApi const val CANONICAL_V7_MESSAGE_UI_MAX_SNAPSHOT_BYTES: Int = 64 * 1024

/** Returns the non-blank trimmed string `kind` of a stored `actionMetadata` JSON object, or null. */
@RaftCoreInternalApi fun JsonObject.canonicalActionMetadataKindOrNull(): String? =
    (this["kind"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() && it == it.trim() }

/**
 * Web `normalizeLegacyRetraction` (slock `canonicalMessageV2.ts`): the producer row's `deletedAt`
 * (ISO string; `null` = live; absent on the task-status projector) as the canonical retraction
 * value — a non-empty, trimmed, parseable timestamp — else null (the V2 fact omits the key).
 */
fun normalizeCanonicalRetraction(deletedAt: String?): String? =
    deletedAt?.takeIf {
        it.isNotEmpty() && it == it.trim() && parseRaftTimestampEpochMillisOrNull(it) != null
    }

/**
 * Canonical `systemSubtype` (`worker.ended`, etc.): an additive OPTIONAL key — a non-blank,
 * trimmed subtype token, else null (the V2 fact omits the key).
 */
fun normalizeCanonicalSystemSubtype(systemSubtype: String?): String? =
    systemSubtype?.takeIf { it.isNotBlank() && it == it.trim() }

private val CANONICAL_BODY_REVISION_REGEX = Regex("^[1-9][0-9]*$")

/**
 * Canonical `bodyRevision`: an additive OPTIONAL key carrying the server's positive decimal bigint
 * mutation revision (`"1"`, `"2"`, ..., arbitrarily wide). Strictly canonical digits with no leading
 * zeros, sign, or whitespace; null otherwise (the V2 fact omits the key).
 */
fun normalizeCanonicalBodyRevision(bodyRevision: String?): String? =
    bodyRevision?.takeIf { it.isNotEmpty() && it == it.trim() && CANONICAL_BODY_REVISION_REGEX.matches(it) }

/**
 * Lenient wire parser for `bodyRevision` (accepts a JSON decimal string or positive integer JSON
 * number, matching `botiverse/slock#18192` and `MessageMutationApi.parseMessageBodyRevision`, while
 * preserving full bigint precision as a canonical decimal string). Returns null on zero, negative,
 * non-integer, blank, boolean, null, or container values.
 */
fun parseCanonicalBodyRevisionString(element: JsonElement?): String? {
    val primitive = element as? JsonPrimitive ?: return null
    val raw = primitive.content.trim()
    if (raw.isEmpty()) return null
    // Reject booleans and JSON null even if encoded as unquoted primitives.
    if (!primitive.isString && (raw == "null" || raw == "true" || raw == "false")) return null
    return normalizeCanonicalBodyRevision(raw)
}

/**
 * Canonical ISO timestamp (`editedAt`, `updatedAt`): an additive OPTIONAL key — non-empty, trimmed,
 * parseable timestamp, else null (the V2 fact omits the key).
 */
fun normalizeCanonicalTimestamp(timestamp: String?): String? =
    timestamp?.takeIf {
        it.isNotEmpty() && it == it.trim() && parseRaftTimestampEpochMillisOrNull(it) != null
    }

/** Durable generation identity. V2 never seeds from or writes the V1 consumer partition. */
const val SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID: String = "sync-core.messages.v2"

/** A server-qualified message identity used by typed discussion relations. */
@Serializable
data class MessageRefV2(
    val serverId: String,
    val messageId: String,
)

/** A server-qualified reply/thread scope identity. */
@Serializable
data class ReplyScopeRefV2(
    val serverId: String,
    val scopeId: String,
)

/** Durable Message x Replies membership carried by each reply child. */
@Serializable
data class ReplyMembershipV2(
    val root: MessageRefV2,
    val parentScope: ReplyScopeRefV2,
)

/** Lossless typed replacement for the producer's top-level channel/private/dm/joint (+ task v2 `task`) union. */
@Serializable
@JsonClassDiscriminator("kind")
sealed interface TopLevelScopeRefV2 {
    val serverId: String
    val scopeId: String

    @Serializable
    @SerialName("channel")
    data class Channel(
        override val serverId: String,
        override val scopeId: String,
    ) : TopLevelScopeRefV2

    @Serializable
    @SerialName("private")
    data class Private(
        override val serverId: String,
        override val scopeId: String,
    ) : TopLevelScopeRefV2

    @Serializable
    @SerialName("dm")
    data class DirectMessage(
        override val serverId: String,
        override val scopeId: String,
    ) : TopLevelScopeRefV2

    @Serializable
    @SerialName("joint")
    data class Joint(
        override val serverId: String,
        override val scopeId: String,
    ) : TopLevelScopeRefV2

    /**
     * Task v2: a task's own conversation (slock `channels.type = 'task'`). A flat stream like a
     * top-level channel (no root message, never a reply-thread parent) keyed by the conversation
     * channel id; [parentScopeId] is the channel holding the task (producer
     * `conversationContext.parentChannelId`).
     */
    @Serializable
    @SerialName("task")
    data class Task(
        override val serverId: String,
        override val scopeId: String,
        val parentScopeId: String,
    ) : TopLevelScopeRefV2
}

/**
 * Conversation ownership is separate from the message fact. A top-level message may independently carry
 * [CanonicalMessageEnvelopeV2.childReplyScope]; a reply carries both [Thread] context and exact-equal
 * [ReplyMembershipV2] relation facts.
 */
@Serializable
@JsonClassDiscriminator("kind")
sealed interface CanonicalConversationContextV2 {
    @Serializable
    @SerialName("top-level")
    data class TopLevel(
        val scope: TopLevelScopeRefV2,
    ) : CanonicalConversationContextV2

    @Serializable
    @SerialName("thread")
    data class Thread(
        val replyScope: ReplyScopeRefV2,
        val parentTopLevelScope: TopLevelScopeRefV2,
        val rootMessageRef: MessageRefV2,
    ) : CanonicalConversationContextV2
}

@Serializable
data class CanonicalMentionV2(
    val id: String,
    val name: String,
    val type: String,
)

/** Shared attachment fact. Viewer-filtered comment count/ref is deliberately absent. */
@Serializable
data class CanonicalAttachmentV2(
    val id: String,
    val filename: String,
    val mimeType: String,
    val sizeBytes: Long,
    val width: Int? = null,
    val height: Int? = null,
    val thumbnailUrl: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val hasThumbnail: Boolean? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val presentation: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val sticker: CanonicalAttachmentStickerWire? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val videoEncoding: String? = null,
)

/** Exact typed action-card action shared by the authoritative V2 node. */
@Serializable
data class CanonicalActionCardActionV2(
    val type: String,
    val name: String? = null,
    val description: String? = null,
    val visibility: String? = null,
    val channel: String? = null,
    val suggestedComputer: String? = null,
    val requiredComputer: String? = null,
    val humans: List<String> = emptyList(),
    val agents: List<String> = emptyList(),
    val initialHumans: List<String> = emptyList(),
    val initialAgents: List<String> = emptyList(),
    val draftHint: String? = null,
    val requestId: String? = null,
    val agentId: String? = null,
    val agentName: String? = null,
    val clientId: String? = null,
    val clientKey: String? = null,
    val clientName: String? = null,
    val scopes: List<String> = emptyList(),
)

/**
 * A done card's `metadata.result` (slock `ActionCardResult`, a union keyed by `kind`).
 *
 * The first seven keys are the schema 6 shape and are always in the bytes. The rest are additive OPTIONAL
 * keys (App manifest v9), each present only with a value and never `null`, so a result without them keeps
 * its earlier bytes. Which keys a result may carry depends on its kind:
 * [CANONICAL_ACTION_CARD_RESULT_KEYS_BY_KIND]. The producer drops any other key, never the card.
 */
@Serializable
data class CanonicalActionCardResultV2(
    val kind: String,
    val id: String? = null,
    val name: String? = null,
    val channelId: String? = null,
    val channelName: String? = null,
    val addedHumanIds: List<String> = emptyList(),
    val addedAgentIds: List<String> = emptyList(),
    @EncodeDefault(EncodeDefault.Mode.NEVER) val mode: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val requestId: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val grantId: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val mcpServerId: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val serverId: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val agentId: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val agentName: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val clientId: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val clientKey: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val clientName: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val ownerAgentId: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val ownerAgentName: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val returnUrl: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val homepageUrl: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val agentManifestUrl: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val setupUrl: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val setupDescription: String? = null,
    /** Producer order (the scopes as granted), not sorted. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val scopes: List<String>? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val unsafeDemoUrlOverride: Boolean? = null,
    /** `product-feedback`: the Hands ticket; absent when Hands named none (wire `null`). */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val ticketId: String? = null,
    /** `product-feedback`: Hands' human-readable reference. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val reference: String? = null,
    /** `product-feedback`: the Hands app (`web`, `ios`, `android`, `ohos`) the ticket was filed into. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val source: String? = null,
    /** Manifest v10: `agent-migration` target computer id. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val targetMachineId: String? = null,
    /** Manifest v10: `external-invites` recorded address count. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val addresses: Int? = null,
    /** Manifest v10: `agent-migration-batch` batch id and state (`running`, `completed`, `stopped_on_failure`, `cancelled`). */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val batchId: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val state: String? = null,
    /** Manifest v10: `prepared-request` outcome (`approved` / `declined`). */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val outcome: String? = null,
)

/** The schema 6 result keys: always in the bytes (`null` / `[]` when the kind does not use them). */
@RaftCoreInternalApi val CANONICAL_ACTION_CARD_RESULT_BASE_KEYS: List<String> = listOf(
    "kind", "id", "name", "channelId", "channelName", "addedHumanIds", "addedAgentIds",
)

/** Manifest v10: the optional result keys, present only with a value (never `null`). */
@RaftCoreInternalApi val CANONICAL_ACTION_CARD_RESULT_OPTIONAL_KEYS: List<String> = listOf(
    "mode", "requestId", "grantId", "mcpServerId", "serverId", "agentId", "agentName", "clientId", "clientKey",
    "clientName", "ownerAgentId", "ownerAgentName", "returnUrl", "homepageUrl", "agentManifestUrl", "setupUrl",
    "setupDescription", "scopes", "unsafeDemoUrlOverride", "ticketId", "reference", "source",
    "targetMachineId", "addresses", "batchId", "state", "outcome",
)

/**
 * Manifest v10: the keys each result kind may carry, from slock `packages/shared/src/actionCards.ts`
 * `ActionCardResult` and the `actionCardsService` builders. A result of a kind not listed here keeps
 * only its `kind`.
 */
@RaftCoreInternalApi val CANONICAL_ACTION_CARD_RESULT_KEYS_BY_KIND: Map<String, Set<String>> = mapOf(
    "channel" to setOf("kind", "id", "name"),
    "agent" to setOf("kind", "id", "name"),
    "channel-members" to setOf("kind", "channelId", "channelName", "addedHumanIds", "addedAgentIds"),
    "mcp-connection" to setOf("kind", "mcpServerId", "agentId"),
    "agent-integration-login" to setOf(
        "kind", "requestId", "agentId", "agentName", "clientId", "clientKey", "clientName", "scopes", "grantId",
    ),
    "marketplace-app-installation" to setOf(
        "kind", "clientId", "clientKey", "clientName", "serverId", "agentId", "agentName", "scopes", "setupUrl",
    ),
    "integration-app-registration" to setOf(
        "kind", "mode", "clientId", "clientKey", "clientName", "returnUrl", "homepageUrl", "agentManifestUrl",
        "setupUrl", "setupDescription", "scopes", "unsafeDemoUrlOverride",
    ),
    "integration-app-owner-recovery" to setOf(
        "kind", "clientId", "clientKey", "clientName", "ownerAgentId", "ownerAgentName",
    ),
    "product-feedback" to setOf("kind", "ticketId", "reference", "source"),
    "agent-migration" to setOf("kind", "targetMachineId"),
    "external-invites" to setOf("kind", "addresses"),
    "agent-migration-batch" to setOf("kind", "batchId", "state"),
    "prepared-request" to setOf("kind", "outcome"),
)

/** Forwarded author snapshot (`id` is additive Manifest v10 for unified member-directory avatar projection). */
@Serializable
data class CanonicalForwardedAuthorSnapshotV2(
    val type: String? = null,
    val name: String? = null,
    val uniqueName: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val id: String? = null,
)

/** Privacy-safe forwarded target snapshot. Source target pointer ids are intentionally absent. */
@Serializable
data class CanonicalForwardedTargetSnapshotV2(
    val type: String? = null,
    val label: String,
    val labelVisibility: String? = null,
)

@Serializable
data class CanonicalForwardedAttachmentSnapshotV2(
    val filename: String,
    val mimeType: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val id: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val width: Int? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val height: Int? = null,
)

/**
 * Shared forwarded content snapshot. Receiver-private `sourceMessageId`/`provenanceState` never enter
 * authoritative bytes (R27); public non-DM navigation pointers (`publicSource*`) are only recorded when
 * the server served `provenanceState == "available"` with `labelVisibility == "public"` and non-DM target.
 */
@Serializable
data class CanonicalForwardedBundleItemV2(
    val index: Int,
    val author: CanonicalForwardedAuthorSnapshotV2? = null,
    val createdAt: String? = null,
    val target: CanonicalForwardedTargetSnapshotV2? = null,
    val content: String,
    val attachments: List<CanonicalForwardedAttachmentSnapshotV2> = emptyList(),
    @EncodeDefault(EncodeDefault.Mode.NEVER) val sourceMessageSeq: Long? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val sourceIsThreadParent: Boolean? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val attachmentPolicy: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val publicSourceChannelId: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val publicSourceMessageId: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val publicSourceTaskTitle: String? = null,
)

/** Typed helper projections for `action-card` and R27-sanitized `forwarded-bundle` metadata (stored as opaque JSON in schema v7). */
@Serializable
@JsonClassDiscriminator("kind")
sealed interface CanonicalActionMetadataV2 {
    @Serializable
    @SerialName("action-card")
    data class ActionCard(
        val version: Int? = null,
        val action: CanonicalActionCardActionV2,
        val state: String = "prepared",
        val executedAt: String? = null,
        val executedByUserName: String? = null,
        val result: CanonicalActionCardResultV2? = null,
        /**
         * Additive OPTIONAL keys (App manifest v8), each present only when the producer card has a value and
         * never `null`, so a card without them keeps its earlier bytes. The store treats them one-way: a
         * frame whose card lacks one keeps the stored value, and [confirmationVersion] never goes down.
         *
         * The card's own server (wire `sourceServerId`, fixed at prepare time). In a joint channel it can
         * differ from the partition server, so it is a display/routing value, not an embedded ref.
         */
        @EncodeDefault(EncodeDefault.Mode.NEVER)
        val sourceServerId: String? = null,
        /** Display name of [sourceServerId] at prepare time (wire `targetServerName`). */
        @EncodeDefault(EncodeDefault.Mode.NEVER)
        val targetServerName: String? = null,
        /** The card's optimistic credential (wire `confirmationVersion`), sent back when it is run. */
        @EncodeDefault(EncodeDefault.Mode.NEVER)
        val confirmationVersion: Int? = null,
        /**
         * The server-built presentation object (wire `presentation`: title, confirmLabel, warning,
         * genericApprovalAllowed, displayItems, `card` (action-card.v1), ...), kept as the producer's JSON
         * object. It is server copy for human clients; readers parse it exactly like a REST card.
         */
        @EncodeDefault(EncodeDefault.Mode.NEVER)
        val presentation: JsonObject? = null,
        /**
         * Who ran the card (wire `executedByUserId`), App manifest v9; same presence rule as above but
         * parent-replace like [executedByUserName]. Room-common: every viewer of the channel gets the same
         * value and the card already names the person; the App reads it only to tell whether the viewer is
         * the one who ran it (a done feedback card's "View in Settings", S0.3).
         */
        @EncodeDefault(EncodeDefault.Mode.NEVER)
        val executedByUserId: String? = null,
        /** Manifest v10: optional card deadline (RFC 3339 UTC). */
        @EncodeDefault(EncodeDefault.Mode.NEVER)
        val expiresAt: String? = null,
        /** Manifest v10: requester user id (human-prepared request). */
        @EncodeDefault(EncodeDefault.Mode.NEVER)
        val requesterUserId: String? = null,
        /** Manifest v10: requester agent id (agent-prepared card). */
        @EncodeDefault(EncodeDefault.Mode.NEVER)
        val requesterAgentId: String? = null,
        /** Manifest v10: whether answerer close is offered on a `question:ask` card. */
        @EncodeDefault(EncodeDefault.Mode.NEVER)
        val answererCanClose: Boolean? = null,
        /** Manifest v10: when a `question:ask` card was closed without answering. */
        @EncodeDefault(EncodeDefault.Mode.NEVER)
        val closedAt: String? = null,
        /** Manifest v10: who closed a `question:ask` card without answering (`{ userId, handle }`). */
        @EncodeDefault(EncodeDefault.Mode.NEVER)
        val closedBy: JsonObject? = null,
        /** Manifest v10: message that handled/withdrew a `question:ask` card (`{ messageId, userId, handle, inCardThread }`). */
        @EncodeDefault(EncodeDefault.Mode.NEVER)
        val handledBy: JsonObject? = null,
        /** Manifest v10: completed `seats:add` outcome (`SeatRequestOutcome`). */
        @EncodeDefault(EncodeDefault.Mode.NEVER)
        val seatOutcome: JsonObject? = null,
    ) : CanonicalActionMetadataV2

    @Serializable
    @SerialName("forwarded-bundle")
    data class ForwardedBundle(
        val version: Int? = null,
        val items: List<CanonicalForwardedBundleItemV2>,
    ) : CanonicalActionMetadataV2
}

private val canonicalActionMetadataHelperJson = Json {
    explicitNulls = true
    encodeDefaults = true
}

private val canonicalActionCardHelperJson = Json {
    explicitNulls = false
    encodeDefaults = false
}

/** Encodes a typed helper [CanonicalActionMetadataV2] into the opaque v7 [JsonObject] wire shape. */
@RaftCoreInternalApi fun CanonicalActionMetadataV2.toJsonObject(): JsonObject =
    when (this) {
        is CanonicalActionMetadataV2.ActionCard -> {
            val encoded =
                canonicalActionCardHelperJson
                    .encodeToJsonElement(CanonicalActionMetadataV2.serializer(), this)
                    .jsonObject
            if ("state" in encoded) {
                encoded
            } else {
                JsonObject(encoded + ("state" to JsonPrimitive(state)))
            }
        }
        is CanonicalActionMetadataV2.ForwardedBundle ->
            canonicalActionMetadataHelperJson
                .encodeToJsonElement(CanonicalActionMetadataV2.serializer(), this)
                .jsonObject
    }

/**
 * Complete shared V2 node (schema v7). Container/thread identity and receiver-private fields live in
 * their separate typed owners; raw threadId/commentRef/conversationContext and full reaction rosters
 * cannot be expressed.
 *
 * `actionMetadata` is stored as an opaque JSON object with a non-blank string `kind` (no closed kind
 * allowlist in the storage layer, #raft-architecture:#79). Each kind is parsed on render, and an
 * unknown or unparseable kind falls back to `content`.
 */
@Serializable
data class CanonicalMessageNodeV2(
    val id: String,
    val seq: Long,
    val senderType: String,
    val senderId: String,
    val content: String,
    val messageType: String,
    val createdAt: String,
    val randomId: String? = null,
    val senderName: String,
    val senderDescription: String? = null,
    val senderMembershipStatus: String? = null,
    val mentions: List<CanonicalMentionV2> = emptyList(),
    val attachments: List<CanonicalAttachmentV2> = emptyList(),
    val reactions: List<ReactionFact> = emptyList(),
    val actionMetadata: JsonObject? = null,
    val replyCount: Int = 0,
    /**
     * RFC 077 retraction (slock 704d69f4, web `CanonicalRetractionFact`): an additive OPTIONAL key —
     * present only for a retracted message (a canonical ISO timestamp), omitted otherwise, never
     * `null`. Retraction is one-way: the store keeps a stored value when a later frame omits it.
     */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val deletedAt: String? = null,
    /**
     * System-message subtype (`worker.ended`, etc.): an additive OPTIONAL key — present only for
     * system rows that carry a non-blank trimmed subtype, omitted otherwise, never `null`.
     */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val systemSubtype: String? = null,
    /**
     * Authoritative server body mutation revision (canonical positive decimal bigint string, e.g. `"2"`):
     * additive OPTIONAL key — present only when known, omitted otherwise, never `null`.
     */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val bodyRevision: String? = null,
    /**
     * Canonical ISO timestamp when the message body was last edited (non-body updates do not set it):
     * additive OPTIONAL key — present only when edited, omitted otherwise, never `null`.
     */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val editedAt: String? = null,
    /**
     * Canonical ISO timestamp of the latest server row update (includes non-body updates such as action cards):
     * additive OPTIONAL key — present only when known, omitted otherwise, never `null`.
     */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val updatedAt: String? = null,
)

/** Full schema-v7 authoritative message envelope. */
@Serializable
data class CanonicalMessageEnvelopeV2(
    val schemaVersion: Int = CANONICAL_MESSAGE_FULL_V2_SCHEMA_VERSION,
    val kind: String = CANONICAL_MESSAGE_FULL_V2_ENVELOPE_KIND,
    val fact: CanonicalMessageNodeV2,
    val context: CanonicalConversationContextV2,
    val childReplyScope: ReplyScopeRefV2? = null,
    val replyMembership: ReplyMembershipV2? = null,
)

/** Typed receiver-private read-cache identity for Message x ReactionActors(emoji). */
data class ReactionActorsReadKeyV2(
    val partition: DurablePartitionKey,
    val parentScopeKind: String,
    val parentScopeId: String,
    val messageId: String,
    val emoji: String,
)

/** Typed receiver-private read-cache identity for Attachment x AttachmentComments. */
data class AttachmentCommentsReadKeyV2(
    val partition: DurablePartitionKey,
    val parentScopeKind: String,
    val parentScopeId: String,
    val messageId: String,
    val attachmentId: String,
)
