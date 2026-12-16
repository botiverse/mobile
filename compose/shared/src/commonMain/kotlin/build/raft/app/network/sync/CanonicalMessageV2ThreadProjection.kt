package build.raft.app.network.sync

import build.raft.app.toRaftAvatarLabel
import build.raft.app.thread.withoutRetractedContent
import build.raft.app.thread.RaftThreadAttachmentItem
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.RaftThreadReactionItem
import build.raft.app.MemberKindWireContract
import build.raft.app.thread.ThreadMessageDeliverySent
import build.raft.app.data.WireActionCardMetadata
import build.raft.app.data.WireExternalAuthor
import build.raft.app.data.externalSenderIdOrSyntheticKey
import build.raft.app.model.providerLabel
import build.raft.app.data.toExternalMessageAuthor
import build.raft.app.data.WireActionCardPresentation
import build.raft.app.data.WireActionCardResult
import build.raft.app.data.WireForwardedBundleAttachment
import build.raft.app.data.WireForwardedBundleAuthor
import build.raft.app.data.WireForwardedBundleItem
import build.raft.app.data.WireForwardedBundleTarget
import build.raft.app.data.toForwardMessageBundle
import build.raft.app.data.toMessageMetadata
import build.raft.app.data.toThreadActionCard
import build.raft.app.memberKindWireValue
import build.raft.app.model.MemberKind
import build.raft.app.model.MessageMention
import build.raft.app.model.MessageType
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import build.raft.app.strictMemberKindOrNull
import build.raft.app.strictMessageTypeOrNull
import build.raft.app.strictProjectionDiagnosticsLogger
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
private val canonicalV2ThreadProjectionJson = Json {
    encodeDefaults = true
    explicitNulls = false
}

/** Reads the stored presentation object the way the REST card decode reads it. */
private val canonicalV2PresentationJson = Json {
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
    val wireAction = fact.actionMetadata?.toWireActionCardMetadata()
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
        metadata = wireAction.toThreadActionCard()?.toMessageMetadata().orEmpty(),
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
 * Re-shapes the typed V2 action family into the wire metadata the existing card/bundle
 * projections consume, so V2 reads render exactly like a REST-decoded card. Field names of
 * [CanonicalActionCardActionV2] are the wire action's own names (the normalizer decodes the
 * producer object into it directly), so encoding it back yields the same object.
 */
private fun CanonicalActionMetadataV2.toWireActionCardMetadata(): WireActionCardMetadata =
    when (this) {
        is CanonicalActionMetadataV2.ActionCard -> WireActionCardMetadata(
            kind = "action-card",
            version = version,
            sourceServerId = sourceServerId,
            targetServerName = targetServerName,
            confirmationVersion = confirmationVersion,
            action = canonicalV2ThreadProjectionJson
                .encodeToJsonElement(CanonicalActionCardActionV2.serializer(), action)
                .jsonObject,
            state = state,
            executedAt = executedAt,
            executedByUserName = executedByUserName,
            // S0.3: the App tells the sender of a done feedback card by it ("View in Settings").
            executedByUserId = executedByUserId,
            result = result?.let {
                WireActionCardResult(
                    kind = it.kind,
                    id = it.id,
                    name = it.name,
                    channelId = it.channelId,
                    channelName = it.channelName,
                    clientId = it.clientId,
                    clientKey = it.clientKey,
                    clientName = it.clientName,
                    ownerAgentId = it.ownerAgentId,
                    ownerAgentName = it.ownerAgentName,
                    agentId = it.agentId,
                    mcpServerId = it.mcpServerId,
                    targetMachineId = it.targetMachineId,
                    addedHumanIds = it.addedHumanIds,
                    addedAgentIds = it.addedAgentIds,
                    ticketId = it.ticketId,
                    source = it.source,
                    addresses = it.addresses,
                    setupUrl = it.setupUrl,
                    batchId = it.batchId,
                    state = it.state,
                    outcome = it.outcome,
                )
            },
            presentation = presentation?.let {
                runCatching {
                    canonicalV2PresentationJson.decodeFromJsonElement(WireActionCardPresentation.serializer(), it)
                }.getOrNull()
            },
            expiresAt = expiresAt,
            requesterUserId = requesterUserId,
            requesterAgentId = requesterAgentId,
            answererCanClose = answererCanClose?.let { kotlinx.serialization.json.JsonPrimitive(it) },
            closedAt = closedAt,
            closedBy = closedBy,
            handledBy = handledBy,
            seatOutcome = seatOutcome,
        )
        is CanonicalActionMetadataV2.ForwardedBundle -> WireActionCardMetadata(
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
    }
