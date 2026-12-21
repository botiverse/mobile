package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import build.raft.app.reportProjectionRowDropped
import build.raft.app.model.AvatarReference
import build.raft.app.model.MessageMention

import build.raft.app.MemberKindWireContract
import build.raft.app.strictMemberKindOrNull
import build.raft.app.strictMessageTypeOrNull
import build.raft.app.strictProjectionDiagnosticsLogger
import build.raft.app.strictTaskStatusOrNull
import build.raft.app.commentHostTypeOrNull
import build.raft.app.commentHostRouteKindOrNull
import build.raft.app.model.Attachment
import build.raft.app.model.AttachmentId
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.Message
import build.raft.app.model.MessageCommentHostSource
import build.raft.app.model.MessageCommentRef
import build.raft.app.model.MessageDeliveryState
import build.raft.app.model.MessageId
import build.raft.app.model.MessageReaction
import build.raft.app.model.providerLabel
import build.raft.app.model.MessageType
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import build.raft.app.model.Presence
import build.raft.app.model.ServerId
import build.raft.app.model.TaskId
import build.raft.app.model.TaskSummary
import build.raft.app.model.ThreadId
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement

/**
 * Strict parser for the `/api/messages` endpoints.
 *
 * Canonical wire contracts (see `packages/server/src/routes/messages.ts` and
 * `services/messageService.ts`):
 *
 * - `GET /api/messages/channel/:channelId`
 *     → `{ messages: WireMessage[], historyLimited: boolean,
 *          threadSummariesByParentMessageId: Record<messageId, ThreadSummary>,
 *          messageWindow: ChannelMessageWindow }`
 *
 * - `GET /api/messages/context/:messageId`
 *     → `{ channelId, targetMessageId, hasOlder, hasNewer,
 *          messages: WireMessage[], historyLimited, channelArchived }`
 *
 * - `GET /api/messages/sync` → `WireMessage[]` (bare array)
 *
 * - `POST /api/v2/messages` → `{ message: WireMessage, pendingMentionActions?, unresolvedMentionHandles?, deliveryWarnings? }`
 *   (a bare `WireMessage`, the v1 `POST /api/messages` answer, is still read)
 *
 * Every field name matches the upstream TypeScript source verbatim — no
 * snake_case, no nested envelopes, no field aliases. Drift fails fast at
 * decode time.
 */

private val messagesJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
}

@Serializable
private data class MessagesWireAttachment(
    val id: String,
    val filename: String = "",
    val mimeType: String = "",
    val sizeBytes: Long = 0,
    val width: Int? = null,
    val height: Int? = null,
    val thumbnailUrl: String? = null,
    val commentCount: Int = 0,
    val rasterPreviewUrl: String? = null,
    val hasThumbnail: Boolean? = null,
    val presentation: String? = null,
    val sticker: StickerRef? = null,
    val videoEncoding: String? = null,
)

@Serializable
private data class MessagesWireCommentHostSource(
    val type: String = "",
    val routeKind: String = "",
    val channelId: String = "",
    val parentMessageId: String? = null,
    val threadChannelId: String? = null,
    val rootThreadChannelId: String? = null,
)

@Serializable
private data class MessagesWireCommentRef(
    val attachmentId: String = "",
    val filename: String = "",
    val hostMessageId: String? = null,
    val hostSource: MessagesWireCommentHostSource? = null,
    val anchorLabel: String? = null,
)

@Serializable
private data class MessagesWireMessage(
    val id: String,
    val seq: Long? = null,
    val channelId: String,
    /** Required on ordinary rows; omitted on `hiddenForMe: true` thread-root placeholders (slock #18123). */
    val senderType: String? = null,
    val senderId: String? = null,
    val senderName: String = "",
    val senderDescription: String? = null,
    val senderMembershipStatus: String? = null,
    val messageType: String? = null,
    val content: String = "",
    val randomId: String? = null,
    /** Anchor marker on a thread PARENT message — points to the thread channel
     *  where replies live. `null` on ordinary messages and on thread replies. */
    val threadId: String? = null,
    val taskStatus: String? = null,
    val taskNumber: Int? = null,
    val taskAssigneeType: String? = null,
    val taskAssigneeId: String? = null,
    val taskClaimedAt: String? = null,
    val taskCompletedAt: String? = null,
    val createdAt: String = "",
    val updatedAt: String = "",
    val attachments: List<MessagesWireAttachment> = emptyList(),
    val reactions: List<MessagesWireReaction> = emptyList(),
    val threadSummary: MessagesWireThreadSummary? = null,
    val replyCount: Int? = null,
    val unreadReplyCount: Int? = null,
    val threadUnreadCount: Int? = null,
    val firstUnreadReplyMessageId: String? = null,
    val actionMetadata: WireActionCardMetadata? = null,
    val commentRef: MessagesWireCommentRef? = null,
    val forwardBundle: WireForwardMessageBundle? = null,
    /** Slack-bridge external sender attribution (present iff senderType=external_projection). */
    @Serializable(with = LenientWireExternalAuthorSerializer::class)
    val externalAuthor: WireExternalAuthor? = null,
    /** RFC 077 `DelegatedByLabel | null`: the assistant that sent it for the sender. */
    val delegatedBy: WireDelegatedBy? = null,
    /** RFC 077 PR 2b: set when the owner retracted the message; `content` is then the placeholder. */
    val deletedAt: String? = null,
    /** Message edit & delete (slock #17863): `author` / `owner`; see [build.raft.app.model.Message.deletedBy]. */
    val deletedBy: String? = null,
    val editedAt: String? = null,
    /** Bigint text or a number; read by [parseMessageBodyRevision]. */
    val bodyRevision: JsonElement? = null,
    val mutableUntil: String? = null,
    /** Delete for me (slock #18123): placeholder for a hidden thread root that keeps its replies. */
    val hiddenForMe: Boolean = false,
    /** Server-authored Codex Realtime voice call UUID (`messages.voice_call_id`, `#wg-live:#80`). */
    val voiceCallId: String? = null,
    /** System-message subtype (`worker.ended`, etc.); null for chat or untyped system notices. */
    val systemSubtype: String? = null,
    /** Resolved mention facts (`ResolvedMentionFact[]`). */
    val mentions: List<WireMessageMention> = emptyList(),
    /** Slack-bridge external mention spans (`ExternalMentionSpan[]`, slock #17299), read leniently. */
    val externalMentionSpans: JsonElement? = null,
    /**
     * Quote replies verified for this viewer (`ResolvedInlineQuotesMap`, [decodeResolvedInlineQuotes]),
     * read leniently so a drifted entry never drops the row.
     */
    val resolvedQuotes: JsonElement? = null,
    /**
     * Per-viewer quote block statuses (`InlineQuoteStatuses`, [decodeQuoteStatuses], slock #18101),
     * read leniently so a drifted entry never drops the row.
     */
    val quoteStatuses: JsonElement? = null,
)

/**
 * One `mentions[]` entry of a REST message row: botiverse/slock `services/messageService.ts`
 * `ResolvedMentionFact { type: "user" | "agent" | "external"; id; name }`, set on every
 * `listMessages` row (`enrichWithSenderNames`) and on the send response
 * (`buildPersistedMessageFrontendPayload`); asserted in `routes/messages.api.test.ts`.
 */
@Serializable
@RaftCoreInternalApi data class WireMessageMention(
    val type: String = "",
    val id: String = "",
    val name: String = "",
)

/** Drops entries without a type or id, as the realtime mapper does. */
@RaftCoreInternalApi fun List<WireMessageMention>.toMessageMentions(): List<MessageMention> =
    mapNotNull { mention ->
        val type = mention.type.trim()
        val id = mention.id.trim()
        if (type.isEmpty() || id.isEmpty()) null else MessageMention(type = type, id = id, name = mention.name)
    }

@Serializable
private data class MessagesWireReaction(
    val emoji: String,
    val count: Int = 0,
    val reactorIds: List<String> = emptyList(),
    val reactorNames: List<String> = emptyList(),
)

@Serializable
private data class MessagesWireThreadSummary(
    val threadChannelId: String? = null,
    val replyCount: Int? = null,
    val unreadCount: Int? = null,
    val firstUnreadMessageId: String? = null,
)

@Serializable
private data class MessagesWireChannelResponse(
    val messages: List<MessagesWireMessage> = emptyList(),
    val historyLimited: Boolean = false,
    // Free plan: what the 30-day window hides, on a page that reached its start ([parseHiddenHistory]).
    val hiddenHistory: JsonElement? = null,
    val threadSummariesByParentMessageId: JsonElement? = null,
    // Message storage Phase 1: decoded leniently ([decodeChannelMessageWindow]) so a drifted window never
    // fails the page.
    val messageWindow: JsonElement? = null,
)

@Serializable
private data class MessagesWireContextResponse(
    val serverId: String? = null,
    val channelId: String? = null,
    val targetMessageId: String? = null,
    val canonicalTarget: MessagesWireCanonicalTarget? = null,
    val hasOlder: Boolean = false,
    val hasNewer: Boolean = false,
    val messages: List<MessagesWireMessage> = emptyList(),
    val historyLimited: Boolean = false,
    val channelArchived: Boolean = false,
    // Task #1142: the server embeds the same parent-message keyed summary record on the
    // context endpoint as on the page endpoint; the client used to drop it here.
    val threadSummariesByParentMessageId: JsonElement? = null,
)

@Serializable
private data class MessagesWireCanonicalTarget(
    val kind: String? = null,
    val channelId: String? = null,
    val messageId: String? = null,
    val threadParentMessageId: String? = null,
    val threadChannelId: String? = null,
)

@Serializable
private data class MessagesWireSendResponse(
    val message: MessagesWireMessage? = null,
    val pendingMentionActions: List<MessagesWirePendingMentionAction> = emptyList(),
    val unresolvedMentionHandles: kotlinx.serialization.json.JsonElement? = null,
    val deliveryWarnings: kotlinx.serialization.json.JsonElement? = null,
)

@Serializable
private data class MessagesWirePendingMentionAction(
    val resolutionId: String? = null,
    val id: String? = null,
    val messageId: String? = null,
    val channelId: String? = null,
    val channelName: String? = null,
    val targetType: String? = null,
    val targetHandle: String? = null,
    val targetAvatarUrl: String? = null,
    val reason: String? = null,
    val availableActions: List<String> = emptyList(),
    val expiresAt: String? = null
)

@Serializable
private data class MessagesWireMentionActionExecuteResponse(
    val results: List<MessagesWireMentionActionExecuteResult> = emptyList()
)

@Serializable
private data class MessagesWireMentionActionExecuteResult(
    val resolutionId: String,
    val status: String,
    val reason: String? = null
)

/**
 * Domain payload returned by the shared message parsers. The repository is
 * responsible for assembling the surrounding [build.raft.app.data.ThreadSnapshot]
 * (which needs a `ConversationSummary` not present on the wire).
 */
data class SharedMessagesPayload(
    val messages: List<Message>,
    val threadSummaries: ThreadReplySummariesSnapshot = ThreadReplySummariesSnapshot(emptyList()),
    val replySummariesAuthority: ThreadReplySummariesAuthority = ThreadReplySummariesAuthority.Unavailable,
    /** `messages/context` only (slock #17526): the server owning the returned channel/target ids; null on older servers. */
    val serverId: ServerId? = null,
    val channelId: ChannelId? = null,
    val targetMessageId: MessageId? = null,
    val canonicalTarget: SharedMessagesCanonicalTarget? = null,
    val hasOlder: Boolean = false,
    val hasNewer: Boolean = false,
    val historyLimited: Boolean = false,
    /** `messages/channel` only: what the Free plan's history window hides ([RaftHiddenHistoryStore]). */
    val hiddenHistory: HiddenHistory? = null,
    val channelArchived: Boolean = false,
    /** `messages/channel` only: the page's server coverage bounds ([ChannelMessageWindow]); no reader yet. */
    val messageWindow: ChannelMessageWindow? = null,
    /**
     * Rows the server sent on this page, before any row was skipped (unreadable or rejected).
     * Paging (`canLoadMore*`) must compare this, not [messages]`.size`, with the requested limit:
     * a skipped row must not end paging early.
     */
    val rawMessageCount: Int = messages.size,
    /**
     * The response itself could not be read (not the expected envelope). Callers must surface this
     * as a failure, never as "no messages" ([requireReadable]).
     */
    val decodeFailed: Boolean = false,
)

/** Thrown by repository mappers for a page whose envelope did not decode, so it becomes an error state. */
@RaftCoreInternalApi class MessagesPageDecodeException(source: String) : IllegalStateException("messages_page_decode_failed source=$source")

/**
 * This page, or a [MessagesPageDecodeException] when its envelope did not decode or when the server
 * sent rows and none of them decoded (`AGENTS.md`: error state, never "no messages").
 */
@RaftCoreInternalApi fun SharedMessagesPayload.requireReadable(source: String): SharedMessagesPayload =
    if (decodeFailed || (rawMessageCount > 0 && messages.isEmpty())) throw MessagesPageDecodeException(source) else this

private fun messagesPageDecodeFailed(
    source: String,
    reason: String,
    diagnostics: (String) -> Unit,
): SharedMessagesPayload {
    diagnostics("messages_page_decode_failed source=$source reason=$reason")
    return SharedMessagesPayload(emptyList(), decodeFailed = true)
}

/**
 * The page's `messages` array decoded row by row: a row that doesn't decode is skipped and logged
 * (`projection_value_rejected … field=row`) instead of failing the whole page. Null when the field
 * is present but not an array.
 */
private fun decodeMessageRows(
    rows: JsonElement?,
    source: String,
    diagnostics: (String) -> Unit,
): List<MessagesWireMessage>? {
    if (rows == null || rows is JsonNull) return emptyList()
    val array = rows as? JsonArray ?: return null
    return array.mapIndexedNotNull { index, row ->
        val decoded =
            (row as? JsonObject)?.let { rowObject ->
                runCatching { messagesJson.decodeFromJsonElement(MessagesWireMessage.serializer(), rowObject) }.getOrNull()
            }
        if (decoded == null) reportProjectionRowDropped(source, "decode_failed", index, diagnostics)
        decoded
    }
}

data class SharedMessagesCanonicalTarget(
    val kind: String,
    val channelId: ChannelId?,
    val messageId: MessageId?,
    val threadParentMessageId: MessageId?,
    val threadChannelId: ChannelId?,
)

data class SharedSentMessagePayload(
    val message: Message?,
    val pendingMentionActions: List<PendingMentionAction> = emptyList(),
    val unresolvedMentionHandles: List<String> = emptyList(),
    val deliveryWarnings: List<RaftMessageDeliveryWarning> = emptyList(),
    val projectionRejected: Boolean = false,
)

fun parseSharedChannelMessages(
    bodyText: String,
    fallbackThreadId: ThreadId,
    diagnostics: (String) -> Unit = strictProjectionDiagnosticsLogger,
): SharedMessagesPayload {
    if (bodyText.isBlank()) return SharedMessagesPayload(emptyList())
    val source = "rest_messages_channel"
    val responseRoot =
        runCatching { messagesJson.parseToJsonElement(bodyText) as? JsonObject }.getOrNull()
            ?: return messagesPageDecodeFailed(source, "not_object", diagnostics)
    val wireRows =
        decodeMessageRows(responseRoot["messages"], source, diagnostics)
            ?: return messagesPageDecodeFailed(source, "messages_not_array", diagnostics)
    val response = runCatching {
        messagesJson.decodeFromJsonElement(MessagesWireChannelResponse.serializer(), JsonObject(responseRoot - "messages"))
    }.getOrNull() ?: return messagesPageDecodeFailed(source, "envelope", diagnostics)
    val embeddedFieldPresent = "threadSummariesByParentMessageId" in responseRoot
    val embeddedElement =
        response.threadSummariesByParentMessageId
            ?: responseRoot["threadSummariesByParentMessageId"]
    val embeddedSummaries =
        when (embeddedElement) {
            is JsonObject -> parseChannelThreadSummaryRecordElement(embeddedElement, diagnostics)
            else -> null
        }
    val embeddedAuthority =
        when {
            !embeddedFieldPresent -> ThreadReplySummariesAuthority.Unavailable
            embeddedSummaries != null -> ThreadReplySummariesAuthority.Embedded
            else -> ThreadReplySummariesAuthority.EmbeddedInvalid
        }
    return SharedMessagesPayload(
        messages = wireRows.mapNotNull { it.toDomain(fallbackThreadId, diagnostics) },
        rawMessageCount = (responseRoot["messages"] as? JsonArray)?.size ?: 0,
        threadSummaries =
            ThreadReplySummariesSnapshot(
                threads = embeddedSummaries?.items.orEmpty(),
            ),
        replySummariesAuthority = embeddedAuthority,
        historyLimited = response.historyLimited,
        hiddenHistory = parseHiddenHistory(response.hiddenHistory),
        messageWindow = decodeChannelMessageWindow(response.messageWindow),
    )
}

fun parseSharedMessageContext(
    bodyText: String,
    fallbackThreadId: ThreadId,
    diagnostics: (String) -> Unit = strictProjectionDiagnosticsLogger,
): SharedMessagesPayload {
    if (bodyText.isBlank()) return SharedMessagesPayload(emptyList())
    val source = "rest_messages_context"
    val responseRoot =
        runCatching { messagesJson.parseToJsonElement(bodyText) as? JsonObject }.getOrNull()
            ?: return messagesPageDecodeFailed(source, "not_object", diagnostics)
    val wireRows =
        decodeMessageRows(responseRoot["messages"], source, diagnostics)
            ?: return messagesPageDecodeFailed(source, "messages_not_array", diagnostics)
    val response = runCatching {
        messagesJson.decodeFromJsonElement(MessagesWireContextResponse.serializer(), JsonObject(responseRoot - "messages"))
    }.getOrNull() ?: return messagesPageDecodeFailed(source, "envelope", diagnostics)
    val resolvedThreadId = response.channelId?.let(::ThreadId) ?: fallbackThreadId
    // Task #1142: an anchored open (Activity row, notification, search) lands on this page.
    // Read the embedded summaries exactly like the page parser so reply rows render on the
    // first frame instead of waiting for the targeted summary refetch.
    val embeddedFieldPresent = "threadSummariesByParentMessageId" in responseRoot
    val embeddedElement =
        response.threadSummariesByParentMessageId
            ?: responseRoot["threadSummariesByParentMessageId"]
    val embeddedSummaries =
        when (embeddedElement) {
            is JsonObject -> parseChannelThreadSummaryRecordElement(embeddedElement, diagnostics)
            else -> null
        }
    val embeddedAuthority =
        when {
            !embeddedFieldPresent -> ThreadReplySummariesAuthority.Unavailable
            embeddedSummaries != null -> ThreadReplySummariesAuthority.Embedded
            else -> ThreadReplySummariesAuthority.EmbeddedInvalid
        }
    return SharedMessagesPayload(
        messages = wireRows.mapNotNull { it.toDomain(resolvedThreadId, diagnostics) },
        rawMessageCount = (responseRoot["messages"] as? JsonArray)?.size ?: 0,
        serverId = response.serverId?.trim()?.takeIf { it.isNotEmpty() }?.let(::ServerId),
        channelId = response.channelId?.let(::ChannelId),
        targetMessageId = response.targetMessageId?.let(::MessageId),
        canonicalTarget = response.canonicalTarget?.toDomain(),
        hasOlder = response.hasOlder,
        hasNewer = response.hasNewer,
        threadSummaries =
            ThreadReplySummariesSnapshot(
                threads = embeddedSummaries?.items.orEmpty(),
            ),
        replySummariesAuthority = embeddedAuthority,
        historyLimited = response.historyLimited,
        channelArchived = response.channelArchived,
    )
}

private fun MessagesWireCanonicalTarget.toDomain(): SharedMessagesCanonicalTarget? {
    val resolvedKind = kind?.takeIf { it.isNotBlank() } ?: return null
    return SharedMessagesCanonicalTarget(
        kind = resolvedKind,
        channelId = channelId?.takeIf { it.isNotBlank() }?.let(::ChannelId),
        messageId = messageId?.takeIf { it.isNotBlank() }?.let(::MessageId),
        threadParentMessageId = threadParentMessageId?.takeIf { it.isNotBlank() }?.let(::MessageId),
        threadChannelId = threadChannelId?.takeIf { it.isNotBlank() }?.let(::ChannelId),
    )
}

fun parseSharedSyncMessages(
    bodyText: String,
    fallbackThreadId: ThreadId,
    diagnostics: (String) -> Unit = strictProjectionDiagnosticsLogger,
): SharedMessagesPayload {
    if (bodyText.isBlank()) return SharedMessagesPayload(emptyList())
    val source = "rest_messages_sync"
    val root =
        runCatching { messagesJson.parseToJsonElement(bodyText) }.getOrNull() as? JsonArray
            ?: return messagesPageDecodeFailed(source, "not_array", diagnostics)
    val wireMessages = decodeMessageRows(root, source, diagnostics).orEmpty()
    return SharedMessagesPayload(
        messages = wireMessages.mapNotNull { it.toDomain(fallbackThreadId, diagnostics) },
        rawMessageCount = root.size,
    )
}

/**
 * One message list row (a `GET /api/messages/channel/:channelId` item), as the sync log's
 * `message` entity carries it (RFC 082 §4.4); null when it doesn't read.
 */
@RaftCoreInternalApi fun parseSharedMessageRow(
    row: JsonObject,
    diagnostics: (String) -> Unit = strictProjectionDiagnosticsLogger,
): Message? {
    val wire = runCatching { messagesJson.decodeFromJsonElement(MessagesWireMessage.serializer(), row) }.getOrNull() ?: return null
    // The sync log's row (`readVisibleMessageRow`) never carries `resolvedQuotes`: unknown, not none.
    return wire.toDomain(ThreadId(wire.channelId), diagnostics, quotesAttached = false)
}

fun parseSharedSentMessage(
    bodyText: String,
    fallbackThreadId: ThreadId,
    diagnostics: (String) -> Unit = strictProjectionDiagnosticsLogger,
): Message? {
    if (bodyText.isBlank()) return null
    // A forward's answer (`POST /messages/forward`) attaches no `resolvedQuotes`.
    return runCatching {
        messagesJson.decodeFromString(MessagesWireMessage.serializer(), bodyText)
    }.getOrNull()?.toDomain(fallbackThreadId, diagnostics, quotesAttached = false)
}

fun parseSharedSentMessagePayload(
    bodyText: String,
    fallbackThreadId: ThreadId,
    diagnostics: (String) -> Unit = strictProjectionDiagnosticsLogger,
): SharedSentMessagePayload {
    if (bodyText.isBlank()) return SharedSentMessagePayload(message = null)
    val rawMessage = runCatching {
        messagesJson.decodeFromString(MessagesWireMessage.serializer(), bodyText)
    }.getOrNull()
    if (rawMessage != null) {
        val message = rawMessage.toDomain(fallbackThreadId, diagnostics)
        return SharedSentMessagePayload(
            message = message,
            projectionRejected = message == null,
        )
    }
    val wrapped = runCatching {
        messagesJson.decodeFromString(MessagesWireSendResponse.serializer(), bodyText)
    }.getOrNull()
    val wrappedMessage = wrapped?.message
    val message = wrappedMessage?.toDomain(fallbackThreadId, diagnostics)
    return SharedSentMessagePayload(
        message = message,
        pendingMentionActions = wrapped?.pendingMentionActions.orEmpty().mapNotNull { it.toDomain() },
        unresolvedMentionHandles = wrapped?.unresolvedMentionHandles.sendUnresolvedMentionHandles(),
        deliveryWarnings = wrapped?.deliveryWarnings.sendDeliveryWarnings(),
        projectionRejected = wrappedMessage != null && message == null,
    )
}

fun parsePendingMentionActionExecuteResults(bodyText: String): List<PendingMentionActionExecuteResult> {
    if (bodyText.isBlank()) return emptyList()
    return runCatching {
        messagesJson.decodeFromString(MessagesWireMentionActionExecuteResponse.serializer(), bodyText)
            .results
            .map {
                PendingMentionActionExecuteResult(
                    resolutionId = it.resolutionId,
                    status = it.status,
                    reason = it.reason
                )
            }
    }.getOrDefault(emptyList())
}

/**
 * [quotesAttached]: the row comes from a read that attaches `resolvedQuotes` when any resolved (a
 * page, the context, the sync page, the sender's own send), so a row without them resolved none.
 */
private fun MessagesWireMessage.toDomain(
    fallbackThreadId: ThreadId,
    diagnostics: (String) -> Unit,
    quotesAttached: Boolean = true,
): Message? {
    val summary = threadSummary
    val resolvedThreadChannelId =
        threadId
            ?: summary?.threadChannelId?.takeIf { it.isNotBlank() }
    val resolvedFirstUnreadReplyMessageId =
        firstUnreadReplyMessageId
            ?: summary?.firstUnreadMessageId?.takeIf { it.isNotBlank() }
    val resolvedThreadId = channelId.takeIf { it.isNotBlank() }?.let(::ThreadId) ?: fallbackThreadId
    if (hiddenForMe) {
        return Message(
            id = MessageId(id),
            threadId = resolvedThreadId,
            channelId = ChannelId(channelId),
            threadChannelId = resolvedThreadChannelId?.let(::ChannelId),
            seq = seq,
            author = MemberProfile(id = MemberId(""), displayName = "", handle = "", kind = MemberKind.Human, presence = Presence.Offline),
            timestampLabel = createdAt,
            createdAtEpochMillis = parseRaftTimestampEpochMillisOrNull(createdAt),
            body = "",
            messageType = MessageType.Chat,
            deliveryState = MessageDeliveryState.Sent,
            replyCount = replyCount ?: summary?.replyCount ?: 0,
            unreadReplyCount = unreadReplyCount ?: threadUnreadCount ?: summary?.unreadCount ?: 0,
            firstUnreadReplyMessageId = resolvedFirstUnreadReplyMessageId?.let(::MessageId),
            hiddenForMe = true,
            resolvedQuotes = if (quotesAttached) emptyMap() else null,
        )
    }
    val resolvedMessageType = messageType.strictMessageTypeOrNull("rest_message_type", diagnostics) ?: return null
    val senderKind =
        senderType.strictMemberKindOrNull(
            source = "rest_message_sender",
            diagnostics = diagnostics,
            contract = MemberKindWireContract.MessageSender,
        ) ?: return null
    val rawSenderId =
        senderId ?: run {
            diagnostics("projection_value_rejected source=rest_message_sender field=sender_id value=null")
            return null
        }
    val external = senderKind == MemberKind.External
    // A missing/partial externalAuthor renders with a fallback author, never drops the message.
    val resolvedExternalAuthor =
        if (external) {
            externalMessageAuthorOrFallback(externalAuthor, senderName.ifBlank { null }, "rest_message_sender", id, diagnostics)
        } else {
            null
        }
    val authorId =
        if (resolvedExternalAuthor != null) externalSenderIdOrSyntheticKey(rawSenderId, resolvedExternalAuthor, id) else rawSenderId
    val authorKind = if (resolvedMessageType == MessageType.System) MemberKind.System else senderKind
    val author = MemberProfile(
        id = MemberId(authorId),
        displayName = resolvedExternalAuthor?.displayName ?: senderName.ifBlank { rawSenderId },
        handle = resolvedExternalAuthor?.let { senderName.ifBlank { it.displayName } } ?: senderName.ifBlank { rawSenderId },
        kind = authorKind,
        // Web parity: the sender subtitle carries the provider label for external
        // senders; senderDescription is a member field and stays member-only.
        description = if (resolvedExternalAuthor != null) resolvedExternalAuthor.providerLabel() else senderDescription,
        avatar = resolvedExternalAuthor?.avatarUrl?.let(AvatarReference::fromWireValue),
        presence = Presence.Offline,
    )
    val hasTaskProjection = taskNumber != null || taskStatus != null
    val resolvedTaskStatus =
        if (hasTaskProjection) taskStatus.strictTaskStatusOrNull("rest_message_task", diagnostics) else null
    val task = if (hasTaskProjection && resolvedTaskStatus != null) {
        TaskSummary(
            id = TaskId(id),
            title = content,
            status = resolvedTaskStatus,
            taskNumber = taskNumber,
            messageId = MessageId(id),
            channelId = ChannelId(channelId),
            assignee = taskAssigneeId?.let { aid ->
                val kind =
                    taskAssigneeType.strictMemberKindOrNull(
                        source = "rest_message_task_assignee",
                        diagnostics = diagnostics,
                        contract = MemberKindWireContract.InternalActor,
                    )
                kind?.let {
                    MemberProfile(
                        id = MemberId(aid),
                        displayName = aid,
                        handle = aid,
                        kind = it,
                        presence = Presence.Offline,
                    )
                }
            },
            updatedAtLabel = updatedAt,
        )
    } else {
        null
    }
    return Message(
        id = MessageId(id),
        threadId = resolvedThreadId,
        channelId = ChannelId(channelId),
        threadChannelId = resolvedThreadChannelId?.let(::ChannelId),
        seq = seq,
        author = author,
        timestampLabel = createdAt,
        createdAtEpochMillis = parseRaftTimestampEpochMillisOrNull(createdAt),
        body = content,
        messageType = resolvedMessageType,
        metadata = actionMetadata.toMessageItemMetadata(),
        attachments = attachments.map { it.toDomain() },
        randomId = randomId?.takeIf { it.isNotBlank() },
        reactions = reactions.mapNotNull { it.toDomain() }.takeIf { it.isNotEmpty() },
        senderMembershipStatus = senderMembershipStatus,
        forwardBundle = forwardBundle.toForwardMessageBundle() ?: actionMetadata.toForwardMessageBundle(),
        deliveryState = MessageDeliveryState.Sent,
        task = task,
        replyCount = replyCount ?: summary?.replyCount ?: 0,
        unreadReplyCount = unreadReplyCount ?: threadUnreadCount ?: summary?.unreadCount ?: 0,
        firstUnreadReplyMessageId = resolvedFirstUnreadReplyMessageId?.let(::MessageId),
        updatedAtLabel = updatedAt.ifBlank { null },
        commentRef = commentRef?.toDomain(),
        externalAuthor = resolvedExternalAuthor,
        delegatedBy = delegatedBy.toMessageDelegatedBy(authorKind),
        deletedAt = deletedAt?.takeIf { it.isNotBlank() },
        deletedBy = deletedBy?.trim()?.takeIf { it.isNotEmpty() },
        editedAt = editedAt?.takeIf { it.isNotBlank() },
        bodyRevision = parseMessageBodyRevision(bodyRevision),
        mutableUntil = mutableUntil?.takeIf { it.isNotBlank() },
        voiceCallId = voiceCallId?.trim()?.takeIf { it.isNotEmpty() },
        systemSubtype = systemSubtype?.trim()?.takeIf { it.isNotEmpty() },
        mentions = mentions.toMessageMentions(),
        externalMentionSpans = decodeExternalMentionSpans(externalMentionSpans, authorKind),
        resolvedQuotes =
            decodeResolvedInlineQuotes(
                element = resolvedQuotes,
                absentMeansNone = quotesAttached,
                source = "rest_message_resolved_quotes",
                diagnostics = diagnostics,
            ),
        quoteStatuses =
            decodeQuoteStatuses(
                element = quoteStatuses,
                absentMeansNone = quotesAttached,
                source = "rest_message_quote_statuses",
                diagnostics = diagnostics,
            ),
    )
}

private fun MessagesWirePendingMentionAction.toDomain(): PendingMentionAction? {
    val resolvedId = resolutionId?.takeIf { it.isNotBlank() } ?: id?.takeIf { it.isNotBlank() } ?: return null
    return PendingMentionAction(
        resolutionId = resolvedId,
        messageId = messageId?.takeIf { it.isNotBlank() }?.let(::MessageId),
        channelId = channelId?.takeIf { it.isNotBlank() }?.let(::ChannelId),
        channelName = channelName?.takeIf { it.isNotBlank() },
        targetType = targetType?.takeIf { it.isNotBlank() } ?: "unknown",
        targetHandle = targetHandle.orEmpty(),
        targetAvatarUrl = targetAvatarUrl.normalizedPendingMentionAvatarUrl(),
        reason = reason.orEmpty(),
        availableActions = availableActions.map { it.trim() }.filter { it.isNotBlank() },
        expiresAt = expiresAt?.takeIf { it.isNotBlank() }
    )
}

private fun MessagesWireAttachment.toDomain(): Attachment = Attachment(
    id = AttachmentId(id),
    name = filename.ifBlank { "Attachment" },
    mimeType = mimeType.ifBlank { "application/octet-stream" },
    sizeBytes = sizeBytes,
    sizeLabel = "",
    width = width,
    height = height,
    thumbnailUrl = thumbnailUrl,
    commentCount = commentCount.coerceAtLeast(0),
    rasterPreviewUrl = rasterPreviewUrl,
    hasThumbnail = hasThumbnail,
    presentation = presentation,
    sticker = sticker?.validatedOrNull(),
    videoEncoding = videoEncoding,
)

private fun MessagesWireCommentRef.toDomain(): MessageCommentRef? {
    val cleanAttachmentId = attachmentId.takeIf { it.isNotBlank() } ?: return null
    val cleanFilename = filename.takeIf { it.isNotBlank() } ?: return null
    return MessageCommentRef(
        attachmentId = AttachmentId(cleanAttachmentId),
        filename = cleanFilename,
        hostMessageId = hostMessageId?.takeIf { it.isNotBlank() }?.let(::MessageId),
        hostSource = hostSource?.toDomain(),
        anchorLabel = anchorLabel?.takeIf { it.isNotBlank() }
    )
}

private fun MessagesWireCommentHostSource.toDomain(): MessageCommentHostSource? {
    val cleanType = type.commentHostTypeOrNull() ?: return null
    val cleanRouteKind = routeKind.commentHostRouteKindOrNull() ?: return null
    val cleanChannelId = channelId.takeIf { it.isNotBlank() } ?: return null
    return MessageCommentHostSource(
        type = cleanType,
        routeKind = cleanRouteKind,
        channelId = ChannelId(cleanChannelId),
        parentMessageId = parentMessageId?.takeIf { it.isNotBlank() }?.let(::MessageId),
        threadChannelId = threadChannelId?.takeIf { it.isNotBlank() }?.let(::ChannelId),
        rootThreadChannelId = rootThreadChannelId?.takeIf { it.isNotBlank() }?.let(::ChannelId)
    )
}

private fun MessagesWireReaction.toDomain(): MessageReaction? {
    val resolvedEmoji = emoji.takeIf { it.isNotBlank() } ?: return null
    return MessageReaction(
        emoji = resolvedEmoji,
        count = count,
        reactorIds = reactorIds,
        reactorNames = reactorNames,
    )
}
