package build.raft.app.network.sync

import build.raft.app.toRaftAvatarLabel
import build.raft.app.thread.withoutRetractedContent
import build.raft.app.thread.RaftThreadAttachmentItem
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.RaftThreadReactionItem
import build.raft.app.MemberKindWireContract
import build.raft.app.thread.ThreadMessageDeliverySent
import build.raft.app.data.DelegatedReceiptRetractablePendingKey
import build.raft.app.data.MessageUiSnapshotOmittedKey
import build.raft.app.data.WireActionCardMetadata
import build.raft.app.data.WireActionCardMetadataSerializer
import build.raft.app.data.WireExternalAuthor
import build.raft.app.data.externalSenderIdOrSyntheticKey
import build.raft.app.model.providerLabel
import build.raft.app.data.toExternalMessageAuthor
import build.raft.app.data.WireForwardedBundleAttachment
import build.raft.app.data.WireForwardedBundleAuthor
import build.raft.app.data.WireForwardedBundleItem
import build.raft.app.data.WireForwardedBundleTarget
import build.raft.app.data.delegatedReceiptNeedsRetractableRecompute
import build.raft.app.data.isMessageUiWithOmittedSnapshot
import build.raft.app.data.toForwardMessageBundle
import build.raft.app.data.toMessageItemMetadata
import build.raft.app.data.toStickerRefOrNull
import build.raft.app.memberKindWireValue
import build.raft.app.model.MemberKind
import build.raft.app.model.MessageMention
import build.raft.app.model.MessageType
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import build.raft.app.strictMemberKindOrNull
import build.raft.app.strictMessageTypeOrNull
import build.raft.app.strictProjectionDiagnosticsLogger
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** Reads stored opaque v7 actionMetadata the same way the REST wire decoders read it. */
private val canonicalV2ActionMetadataJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
}

/**
 * Lossy thread-screen projection of one durable V2 message fact (the "last known" offline frame).
 *
 * Mirrors the REST `WireMessage` → [RaftThreadMessageItem] mapping for the fields the shared V2
 * fact carries, and is deliberately narrower where the fact is narrower by design:
 * - reactions are emoji + count only; the reactor roster (and therefore `selected`) is a
 *   receiver-private read cache that arrives with the next network refresh, never from this frame;
 * - task projection, thread follow/unread state, comment refs and attachment comment counts are
 *   viewer-scoped and absent from the fact, so they stay at their "not loaded" defaults;
 * - sender/message kinds are parsed strictly (same contract as the wire parsers): an unknown kind
 *   drops the message with a diagnostic rather than rendering a guessed author;
 * - a Slack-bridge (`external_projection`) sender is kept, as in the wire parsers. The fact has no
 *   `externalAuthor`, so the row shows the stored sender name until the network refresh brings the
 *   provider and avatar.
 */
internal fun CanonicalMessageEnvelopeV2.toThreadMessageItem(
    currentUserId: String?,
    diagnostics: (String) -> Unit = strictProjectionDiagnosticsLogger,
): RaftThreadMessageItem? {
    val resolvedMessageType =
        fact.messageType.strictMessageTypeOrNull("canonical_v2_message_type", diagnostics) ?: return null
    val senderKind =
        fact.senderType.strictMemberKindOrNull(
            source = "canonical_v2_message_sender",
            diagnostics = diagnostics,
            contract = MemberKindWireContract.MessageSender,
        ) ?: return null
    // The V2 fact carries no externalAuthor by design: build the same fallback author the wire
    // parsers use from the stored sender name (no "missing" diagnostic, the absence is expected).
    val externalAuthor =
        if (senderKind == MemberKind.External) {
            WireExternalAuthor().toExternalMessageAuthor(fact.senderName)
        } else {
            null
        }
    val authorKind = if (resolvedMessageType == MessageType.System) MemberKind.System else senderKind
    val resolvedName = externalAuthor?.displayName ?: fact.senderName.takeIf { it.isNotBlank() } ?: "Unknown"
    val rawActionMetadata = fact.actionMetadata
    val wireAction = rawActionMetadata?.toProjectedWireActionCardMetadata()
    val projectedMetadata = projectCanonicalActionMetadataV7(rawActionMetadata, wireAction)
    return RaftThreadMessageItem(
        id = fact.id,
        authorId =
            if (externalAuthor != null) {
                externalSenderIdOrSyntheticKey(fact.senderId, externalAuthor, fact.id)
            } else {
                fact.senderId.ifBlank { "unknown" }
            },
        authorName = resolvedName,
        authorDescription =
            if (externalAuthor != null) {
                externalAuthor.providerLabel()
            } else {
                fact.senderDescription?.takeIf { it.isNotBlank() }
            },
        authorKind = authorKind.memberKindWireValue(),
        isOwn = currentUserId != null && fact.senderId == currentUserId,
        avatarLabel = resolvedName.toRaftAvatarLabel(),
        avatarWireValue = null,
        externalAuthor = externalAuthor,
        senderMembershipStatus = fact.senderMembershipStatus?.takeIf { it.isNotBlank() },
        timestampLabel = fact.createdAt,
        createdAtEpochMillis = parseRaftTimestampEpochMillisOrNull(fact.createdAt),
        seq = fact.seq,
        messageType = resolvedMessageType.name,
        systemEventType = null,
        metadata = projectedMetadata,
        body = fact.content,
        randomId = fact.randomId?.takeIf { it.isNotBlank() },
        threadChannelId = childReplyScope?.scopeId?.takeIf { it.isNotBlank() },
        replyCount = fact.replyCount.coerceAtLeast(0),
        reactions = fact.reactions.mapNotNull { it.toReactionItem() },
        attachments = fact.attachments.mapIndexed { index, attachment -> attachment.toAttachmentItem(index) },
        commentRef = null,
        forwardBundle = wireAction.toForwardMessageBundle(),
        mentions = fact.mentions.mapNotNull { mention ->
            val type = mention.type.trim()
            val id = mention.id.trim()
            if (type.isEmpty() || id.isEmpty()) null else MessageMention(type = type, id = id, name = mention.name)
        },
        deliveryState = ThreadMessageDeliverySent,
        // RFC 077: a frame stored as retracted restores flagged, without what its owner took back.
        deletedAt = fact.deletedAt,
        editedAt = fact.editedAt,
        bodyRevision = fact.bodyRevision?.toLongOrNull(),
        systemSubtype = fact.systemSubtype,
    ).withoutRetractedContent()
}

/** Count-only reaction chip. The roster is not part of the shared fact; `selected` is unknown here. */
private fun ReactionFact.toReactionItem(): RaftThreadReactionItem? {
    val validEmoji = emoji.takeIf { it.isNotBlank() } ?: return null
    if (count <= 0) return null
    return RaftThreadReactionItem(emoji = validEmoji, count = count, selected = false)
}

private fun CanonicalAttachmentV2.toAttachmentItem(index: Int): RaftThreadAttachmentItem =
    RaftThreadAttachmentItem(
        id = id,
        name = filename.ifBlank { "Attachment ${index + 1}" },
        mimeType = mimeType,
        sizeBytes = sizeBytes,
        sizeLabel = "",
        thumbnailUrl = thumbnailUrl,
        // Viewer-scoped comment count is explicitly excluded from the shared fact.
        commentCount = 0,
        width = width,
        height = height,
        hasThumbnail = hasThumbnail,
        presentation = presentation,
        sticker = sticker?.toStickerRefOrNull(),
        videoEncoding = videoEncoding,
    )

/**
 * `ThreadActionCard` metadata keys for `question:ask` that [CanonicalActionCardActionV2] does not
 * persist or project at all (`questions`, `pages`, `addressee`, `expiresInMinutes`). Only a merge
 * whose incoming side is proven to come from [CanonicalMessageEnvelopeV2.toThreadMessageItem] for
 * the same card identity and matching `confirmationVersion` (including both `null` for
 * un-reconfirmed served cards, slock #18809) may fill these from the held screen item
 * (Hands 4c92a239); full wire paths (REST / realtime WS) project every present field and never
 * backfill omitted keys.
 */
internal val CANONICAL_V2_UNPROJECTED_QUESTION_CARD_METADATA_KEYS: Set<String> =
    setOf(
        "actionCard.questions",
        "actionCard.questionHasPages",
        "actionCard.questionAsksAnyone",
        "actionCard.questionAddresseeUserId",
        "actionCard.questionAddresseeHandle",
        "actionCard.questionExpiresInMinutes",
    )

/**
 * Projects opaque schema-v7 `fact.actionMetadata` (`#raft-architecture:#79`) via the same lenient
 * per-kind wire projection as REST/WS ([WireActionCardMetadata.toMessageItemMetadata]). Unknown or
 * unparseable kinds return an empty map so the row renders `fact.content` as an ordinary message.
 *
 * Adds in-memory-only markers when durable v7 storage intentionally omitted:
 * - `message-ui.snapshot` (>64 KiB cap): [MessageUiSnapshotOmittedKey] tells the UI to fetch on display.
 * - `delegated-receipt.retractable` (viewer-scoped): [DelegatedReceiptRetractablePendingKey] tells
 *   the UI to refresh viewer-scoped `retractable` online while staying safely non-retractable offline.
 */
@OptIn(build.raft.app.RaftCoreInternalApi::class)
private fun projectCanonicalActionMetadataV7(
    raw: JsonObject?,
    wireAction: WireActionCardMetadata?,
): Map<String, String> {
    if (raw == null || wireAction == null) return emptyMap()
    val base = wireAction.toMessageItemMetadata()
    if (base.isEmpty()) return emptyMap()
    val needsMessageUiFetch = isMessageUiWithOmittedSnapshot(raw)
    val needsReceiptRetractable = delegatedReceiptNeedsRetractableRecompute(raw)
    if (!needsMessageUiFetch && !needsReceiptRetractable) return base
    return buildMap(base.size + 1) {
        putAll(base)
        if (needsMessageUiFetch) put(MessageUiSnapshotOmittedKey, "true")
        if (needsReceiptRetractable) put(DelegatedReceiptRetractablePendingKey, "true")
    }
}

/**
 * Parses opaque schema-v7 [JsonObject] into [WireActionCardMetadata] at render/projection time:
 * - `forwarded-bundle` stored in R27 canonical shape (`items`) is expanded to `WireForwardedBundleItem`
 *   using only public navigation pointers (`publicSource*`), preserving R27 provenance isolation.
 * - All other kinds decode leniently through [WireActionCardMetadataSerializer]; malformed or
 *   unknown kinds yield `null` or empty metadata and fall back to `fact.content`.
 */
@OptIn(build.raft.app.RaftCoreInternalApi::class)
private fun JsonObject.toProjectedWireActionCardMetadata(): WireActionCardMetadata? {
    val kind = canonicalActionMetadataKindOrNull() ?: return null
    if (kind == "forwarded-bundle" && "items" in this && "forwardedItems" !in this) {
        val canonicalBundle =
            runCatching {
                canonicalV2ActionMetadataJson.decodeFromJsonElement(
                    CanonicalActionMetadataV2.serializer(),
                    this,
                ) as? CanonicalActionMetadataV2.ForwardedBundle
            }.getOrNull() ?: return null
        return canonicalBundle.toWireForwardedBundleMetadata()
    }
    return runCatching {
        canonicalV2ActionMetadataJson.decodeFromJsonElement(WireActionCardMetadataSerializer, this)
    }.getOrNull()
}

private fun CanonicalActionMetadataV2.ForwardedBundle.toWireForwardedBundleMetadata(): WireActionCardMetadata =
    WireActionCardMetadata(
        kind = "forwarded-bundle",
        version = version,
        forwardedItems = items.map { item ->
            val isPublicThread = item.target?.type == "thread" && item.publicSourceChannelId != null
            val hasPublicNav = item.publicSourceChannelId != null && item.publicSourceMessageId != null
            WireForwardedBundleItem(
                index = item.index,
                sourceMessageSeq = item.sourceMessageSeq,
                sourceIsThreadParent = item.sourceIsThreadParent,
                sourceTargetId = if (!isPublicThread) item.publicSourceChannelId else null,
                sourceThreadId = if (isPublicThread) item.publicSourceChannelId else null,
                parentChannelId = if (isPublicThread) item.publicSourceChannelId else null,
                sourceTaskTitle = item.publicSourceTaskTitle,
                sourceMessageId = item.publicSourceMessageId,
                sourceAuthorSnapshot = item.author?.let {
                    WireForwardedBundleAuthor(
                        type = it.type,
                        id = it.id,
                        name = it.name,
                        uniqueName = it.uniqueName,
                    )
                },
                sourceCreatedAt = item.createdAt,
                sourceTargetSnapshot = item.target?.let {
                    WireForwardedBundleTarget(type = it.type, label = it.label, labelVisibility = it.labelVisibility)
                },
                contentSnapshot = item.content,
                attachmentSnapshots = item.attachments.map {
                    WireForwardedBundleAttachment(
                        id = it.id,
                        filename = it.filename,
                        mimeType = it.mimeType,
                        width = it.width,
                        height = it.height,
                    )
                },
                attachmentPolicy = item.attachmentPolicy,
                provenanceState = if (hasPublicNav) "available" else null,
            )
        },
    )
