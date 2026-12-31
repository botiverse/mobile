package build.raft.app.network.sync

import build.raft.app.RaftCoreInternalApi
import build.raft.app.canonical.message.CanonicalAttachmentWire
import build.raft.app.canonical.message.CanonicalCommentHostSourceWire
import build.raft.app.canonical.message.CanonicalCommentRefWire
import build.raft.app.canonical.message.CanonicalConversationContextWire
import build.raft.app.canonical.message.CanonicalExternalAuthorWire
import build.raft.app.canonical.message.CanonicalMentionWire
import build.raft.app.canonical.message.CanonicalMessageRow
import build.raft.app.canonical.message.CanonicalReactionWire
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * Versioned codec for the T-wrapper canonical fact BLOB (`messageEntity.canonicalFactJson`, form A).
 *
 * This is the restore/continuation SOLE source of truth. It is a DEDICATED versioned envelope
 * ([CanonicalMessagePersistedV1]) — NOT a bare serialization of the fold domain [CanonicalMessageRow]
 * (which carries a raw JsonElement). Decoupling means the stored shape only changes with
 * an explicit envelope edit. Drift is caught NOT by the compiler — a new default-valued canonical field
 * compiles fine and would silently drop (named-arg mapping is not exhaustive) — but by the GATE TRIANGLE:
 * G6 pins fold-row == manifest, the (甲) gate ([CanonicalFactEnvelopeManifestGateTest]) pins
 * envelope == manifest, so transitively fold-row == envelope. The golden-bytes pin catches write drift and
 * the `version` field guards read-old.
 *
 * The codec stores RESOLVED post-state only, never presence (§5.3): presence (absent) is consumed in the
 * fold, so a resolved row has only nullable null/value + list empty/non-empty. `explicitNulls = true`
 * keeps a resolved null as `null` and an empty aggregate as `[]` — the KMP `explicitNulls = false` /
 * non-null-default trap that flattens null→[] is exactly what byte-faithful round-trip forbids.
 *
 * V1 = SHADOW-ONLY, NOT sole-apply-eligible (RFC 043 V1→V2 roadmap). V1 is wire-faithful lossless — it is
 * the shadow-period parity/restore source, and the (甲) manifest closure pins it. But a wire-faithful
 * envelope carries the raw producer DTO's known scale debt: an OptionalAggregate like `reactions` embeds the
 * FULL reactor roster ([CanonicalReactionV1.reactorIds]/`reactorNames`), so a 5000-reactor × 30-emoji
 * message rewrites thousands of ids on every reaction change. That debt does NOT convert to the sole-apply
 * canonical shape. V2 normalizes it out (roster leaves the node fact → paged read port + viewer overlay;
 * `commentRef`/replies fold into the same typed discussion graph) via a `version` bump + fresh reload.
 */

private const val CANONICAL_FACT_VERSION_V1 = 1

/** The byte-stable codec Json. Do NOT change without re-pinning the golden fixture. */
@RaftCoreInternalApi
val canonicalFactCodecJson: Json = Json {
    explicitNulls = true // resolved null must serialize as null (not be dropped) — three-state byte-faithful
    encodeDefaults = true // emit every field incl. version + empty lists — byte-stable for the golden pin
    prettyPrint = false
}

@Serializable
data class CanonicalMessagePersistedV1(
    val version: Int = CANONICAL_FACT_VERSION_V1,
    // -- CanonicalRequired --
    val id: String,
    val channelId: String,
    val seq: Long,
    val senderType: String,
    val senderId: String,
    val content: String,
    val messageType: String,
    val createdAt: String,
    val randomId: String? = null,
    val threadId: String? = null,
    // -- OptionalAggregate (resolved values only) --
    val senderName: String,
    val senderDescription: String? = null,
    val senderMembershipStatus: String? = null,
    val mentions: List<CanonicalMentionV1> = emptyList(),
    val attachments: List<CanonicalAttachmentV1> = emptyList(),
    val reactions: List<CanonicalReactionV1> = emptyList(),
    val commentRef: CanonicalCommentRefV1? = null,
    val actionMetadata: JsonElement? = null,
    val conversationContext: CanonicalConversationContextV1? = null,
    // RFC 077 retraction (manifest v7). Omitted when null so every pre-v7 BLOB (and its golden pin)
    // stays byte-identical; a stored BLOB without the key decodes as not retracted.
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val deletedAt: String? = null,
    // Manifest v5+ externalAuthor. Omitted when null (every non-external sender) so pre-existing BLOBs and
    // their golden pins stay byte-identical; a stored BLOB without the key decodes as no external author.
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val externalAuthor: CanonicalExternalAuthorV1? = null,
    // System-message subtype (`worker.ended`, etc.). Omitted when null so pre-existing BLOBs stay byte-identical.
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val systemSubtype: String? = null,
    // Authoritative body mutation metadata; omitted when null so pre-existing BLOBs stay byte-identical.
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val bodyRevision: String? = null,
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val editedAt: String? = null,
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val updatedAt: String? = null,
)

@Serializable
data class CanonicalMentionV1(val id: String, val name: String, val type: String)

@Serializable
data class CanonicalAttachmentV1(
    val id: String,
    val filename: String,
    val mimeType: String,
    val sizeBytes: Long,
    val width: Int? = null,
    val height: Int? = null,
    val thumbnailUrl: String? = null,
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val hasThumbnail: Boolean? = null,
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val videoEncoding: String? = null,
)

@Serializable
data class CanonicalReactionV1(
    val emoji: String,
    val count: Int,
    val reactorIds: List<String> = emptyList(),
    val reactorNames: List<String> = emptyList(),
)

@Serializable
data class CanonicalCommentHostSourceV1(
    val type: String,
    val routeKind: String,
    val channelId: String,
    val parentMessageId: String? = null,
    val threadChannelId: String? = null,
    val rootThreadChannelId: String? = null,
)

@Serializable
data class CanonicalCommentRefV1(
    val attachmentId: String,
    val filename: String,
    val hostMessageId: String? = null,
    val hostSource: CanonicalCommentHostSourceV1? = null,
    val anchorLabel: String? = null,
    val anchorQuote: String? = null,
)

@Serializable
data class CanonicalConversationContextV1(
    val channelType: String,
    val parentChannelId: String? = null,
    val parentChannelType: String? = null,
    val parentMessageId: String? = null,
    // Task v2 (#raft-architecture:#79). Omitted when null so every non-task BLOB (and its golden pin)
    // stays byte-identical; a stored BLOB without the key decodes as null.
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val taskId: String? = null,
    // slock#19646: the server of a private channel's or DM's reply. Omitted when null, as taskId.
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val serverId: String? = null,
)

@Serializable
data class CanonicalExternalAuthorV1(
    val actorKind: String,
    val actorProjectionRevision: Long,
    val appRegistrationId: String,
    val avatarDigest: String? = null,
    val avatarUrl: String? = null,
    val displayName: String,
    val externalActorId: String,
    val externalConversationId: String,
    val externalMessageId: String,
    val installId: String,
    val projectionId: String,
    val provider: String,
    val workspaceId: String,
    val workspaceName: String? = null,
)

// ── domain <-> envelope (total field mapping; completeness is enforced by the gate triangle G6 + (甲),
//    NOT the compiler — a new default-valued field would compile and silently drop) ──

fun CanonicalMessageRow.toPersistedV1(): CanonicalMessagePersistedV1 = CanonicalMessagePersistedV1(
    id = id,
    channelId = channelId,
    seq = seq,
    senderType = senderType,
    senderId = senderId,
    content = content,
    messageType = messageType,
    createdAt = createdAt,
    randomId = randomId,
    threadId = threadId,
    senderName = senderName,
    senderDescription = senderDescription,
    senderMembershipStatus = senderMembershipStatus,
    mentions = mentions.map { CanonicalMentionV1(it.id, it.name, it.type) },
    attachments = attachments.map {
        CanonicalAttachmentV1(it.id, it.filename, it.mimeType, it.sizeBytes, it.width, it.height, it.thumbnailUrl, it.hasThumbnail, it.videoEncoding)
    },
    reactions = reactions.map { CanonicalReactionV1(it.emoji, it.count, it.reactorIds, it.reactorNames) },
    commentRef = commentRef?.let { ref ->
        CanonicalCommentRefV1(
            attachmentId = ref.attachmentId,
            filename = ref.filename,
            hostMessageId = ref.hostMessageId,
            hostSource = ref.hostSource?.let {
                CanonicalCommentHostSourceV1(it.type, it.routeKind, it.channelId, it.parentMessageId, it.threadChannelId, it.rootThreadChannelId)
            },
            anchorLabel = ref.anchorLabel,
            anchorQuote = ref.anchorQuote,
        )
    },
    actionMetadata = actionMetadata,
    conversationContext = conversationContext?.let {
        CanonicalConversationContextV1(it.channelType, it.parentChannelId, it.parentChannelType, it.parentMessageId, it.taskId, it.serverId)
    },
    deletedAt = deletedAt,
    systemSubtype = systemSubtype,
    bodyRevision = bodyRevision,
    editedAt = editedAt,
    updatedAt = updatedAt,
    externalAuthor = externalAuthor?.let {
        CanonicalExternalAuthorV1(
            actorKind = it.actorKind,
            actorProjectionRevision = it.actorProjectionRevision,
            appRegistrationId = it.appRegistrationId,
            avatarDigest = it.avatarDigest,
            avatarUrl = it.avatarUrl,
            displayName = it.displayName,
            externalActorId = it.externalActorId,
            externalConversationId = it.externalConversationId,
            externalMessageId = it.externalMessageId,
            installId = it.installId,
            projectionId = it.projectionId,
            provider = it.provider,
            workspaceId = it.workspaceId,
            workspaceName = it.workspaceName,
        )
    },
)

fun CanonicalMessagePersistedV1.toCanonicalRow(): CanonicalMessageRow = CanonicalMessageRow(
    id = id,
    channelId = channelId,
    seq = seq,
    senderType = senderType,
    senderId = senderId,
    content = content,
    messageType = messageType,
    createdAt = createdAt,
    randomId = randomId,
    threadId = threadId,
    senderName = senderName,
    senderDescription = senderDescription,
    senderMembershipStatus = senderMembershipStatus,
    mentions = mentions.map { CanonicalMentionWire(it.id, it.name, it.type) },
    attachments = attachments.map {
        CanonicalAttachmentWire(it.id, it.filename, it.mimeType, it.sizeBytes, it.width, it.height, it.thumbnailUrl, it.hasThumbnail, it.videoEncoding)
    },
    reactions = reactions.map { CanonicalReactionWire(it.emoji, it.count, it.reactorIds, it.reactorNames) },
    commentRef = commentRef?.let { ref ->
        CanonicalCommentRefWire(
            attachmentId = ref.attachmentId,
            filename = ref.filename,
            hostMessageId = ref.hostMessageId,
            hostSource = ref.hostSource?.let {
                CanonicalCommentHostSourceWire(it.type, it.routeKind, it.channelId, it.parentMessageId, it.threadChannelId, it.rootThreadChannelId)
            },
            anchorLabel = ref.anchorLabel,
            anchorQuote = ref.anchorQuote,
        )
    },
    actionMetadata = actionMetadata,
    conversationContext = conversationContext?.let {
        CanonicalConversationContextWire(it.channelType, it.parentChannelId, it.parentChannelType, it.parentMessageId, it.taskId, it.serverId)
    },
    deletedAt = deletedAt,
    systemSubtype = systemSubtype,
    bodyRevision = bodyRevision,
    editedAt = editedAt,
    updatedAt = updatedAt,
    externalAuthor = externalAuthor?.let {
        CanonicalExternalAuthorWire(
            actorKind = it.actorKind,
            actorProjectionRevision = it.actorProjectionRevision,
            appRegistrationId = it.appRegistrationId,
            avatarDigest = it.avatarDigest,
            avatarUrl = it.avatarUrl,
            displayName = it.displayName,
            externalActorId = it.externalActorId,
            externalConversationId = it.externalConversationId,
            externalMessageId = it.externalMessageId,
            installId = it.installId,
            projectionId = it.projectionId,
            provider = it.provider,
            workspaceId = it.workspaceId,
            workspaceName = it.workspaceName,
        )
    },
)

/** Encode the resolved canonical fact to its stored BLOB string. Byte-stable (golden-pinned). */
fun encodeCanonicalFact(row: CanonicalMessageRow): String =
    canonicalFactCodecJson.encodeToString(row.toPersistedV1())

private val RETIRED_V1_ATTACHMENT_STICKER_KEYS = setOf("presentation", "sticker")

private fun stripRetiredV1AttachmentStickerKeys(text: String): String {
    if ("\"presentation\"" !in text && "\"sticker\"" !in text) return text
    val root = canonicalFactCodecJson.parseToJsonElement(text) as? JsonObject ?: return text
    val attachments = root["attachments"] as? JsonArray ?: return text
    val hasLegacyStickerKey = attachments.any { element ->
        val obj = element as? JsonObject ?: return@any false
        RETIRED_V1_ATTACHMENT_STICKER_KEYS.any { it in obj }
    }
    if (!hasLegacyStickerKey) return text
    val strippedAttachments = JsonArray(
        attachments.map { element ->
            val obj = element as? JsonObject ?: return@map element
            if (RETIRED_V1_ATTACHMENT_STICKER_KEYS.none { it in obj }) {
                obj
            } else {
                JsonObject(obj.filterKeys { it !in RETIRED_V1_ATTACHMENT_STICKER_KEYS })
            }
        }
    )
    return JsonObject(
        buildMap(root.size) {
            for ((k, v) in root) {
                put(k, if (k == "attachments") strippedAttachments else v)
            }
        }
    ).toString()
}

/**
 * Decode a stored BLOB back to the canonical row. FAIL-CLOSED: a malformed/unknown-version payload returns
 * null (the restore path treats that as a per-row fail-closed input to the poison gate, never a silent
 * drop). Restore reads ONLY this payload — never the projected columns (projection-tamper immune).
 *
 * Narrowly strips retired attachment `presentation` / `sticker` keys (`slock#20364`, `#triage:#1038`)
 * from persisted V1 rows before strict decode so upgraded clients do not fail-closed on legacy caches.
 */
fun decodeCanonicalFact(text: String): CanonicalMessageRow? =
    try {
        val payload = stripRetiredV1AttachmentStickerKeys(text)
        val envelope = canonicalFactCodecJson.decodeFromString<CanonicalMessagePersistedV1>(payload)
        if (envelope.version != CANONICAL_FACT_VERSION_V1) null else envelope.toCanonicalRow()
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
