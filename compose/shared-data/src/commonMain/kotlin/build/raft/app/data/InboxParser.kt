package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import build.raft.app.reportUnknownTypeDropped
import build.raft.app.MemberKindWireContract
import build.raft.app.parseConversationKindOrNull
import build.raft.app.strictMemberKindOrNull
import build.raft.app.strictProjectionDiagnosticsLogger
import build.raft.app.strictTaskStatusOrNull
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MessageId
import build.raft.app.model.TaskId
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import build.raft.app.network.sync.ReplyPreview
import build.raft.app.network.sync.parseCanonicalBodyRevisionString
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement

/**
 * Strict parser for `GET /api/channels/inbox`.
 *
 * Wire contract is the discriminated union `InboxItem` defined in
 * `packages/server/src/services/channelService.ts` (see the `export type
 * InboxItem` block). Every field name here matches that contract exactly —
 * no snake_case aliases, no envelope sniffing, no `firstObject("metadata",
 * "meta", "payload")` style guessing. Wrong field names blow up at decode
 * time, which is the whole point.
 */
private val inboxJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
}

@Serializable
private data class WireInboxItem(
    // discriminator (optional on thread-list endpoints; defaulted by callers)
    val kind: String? = null,
    // channel | dm
    val channelId: String? = null,
    val channelName: String? = null,
    val channelType: String? = null,
    val lastMessageId: String? = null,
    val firstUnreadMessageId: String? = null,
    val firstMentionMessageId: String? = null,
    // Display content frontier and the storage-space Done frontier (decimal
    // strings, channelService.ts InboxItem). `doneFrontierSeq` presence is read
    // from the raw object: absent (older server) differs from present-null.
    val latestActivitySeq: String? = null,
    val doneFrontierSeq: String? = null,
    val lastMessageAt: String? = null,
    val lastMessagePreview: String? = null,
    // botiverse/slock #18192: authoritative body revision for lastMessageId (bigint string or number).
    val lastMessageBodyRevision: JsonElement? = null,
    val lastMessageSenderType: String? = null,
    val lastMessageSenderId: String? = null,
    val lastMessageSenderName: String? = null,
    // The avatar of the sender this row shows (channel/dm: the last message's sender; thread: the
    // latest replier), so a joint channel's sender from another server still has a face when this
    // server's member directory doesn't know them. Pending server PR (botiverse/slock, Activity row
    // `senderAvatarUrl`); absent from older servers.
    val senderAvatarUrl: String? = null,
    // thread
    val threadChannelId: String? = null,
    val parentMessageId: String? = null,
    val parentChannelId: String? = null,
    val parentChannelName: String? = null,
    val parentChannelType: String? = null,
    val parentMessagePreview: String? = null,
    // botiverse/slock #18192: authoritative body revision for parentMessageId ONLY (bigint string or number).
    val parentMessageBodyRevision: JsonElement? = null,
    val parentMessageSenderType: String? = null,
    val parentMessageSenderId: String? = null,
    // Followed-thread rows (channelService.ts FollowedThread): when the parent message was posted.
    val parentMessageCreatedAt: String? = null,
    // Followed-thread rows (botiverse/slock #11517, routes/channels.ts GET /threads/followed):
    // whether the parent message / a reply is inside the plan's history window, by the paywall's
    // own cutoff. Absent from older servers.
    val parentInHistory: Boolean? = null,
    val repliesInHistory: Boolean? = null,
    val latestActivityPreview: String? = null,
    // botiverse/slock #18192: authoritative body revision for latestActivityMessageId ONLY (bigint string or number).
    val latestActivityBodyRevision: JsonElement? = null,
    val latestActivitySenderType: String? = null,
    val latestActivitySenderId: String? = null,
    val latestActivitySenderName: String? = null,
    val latestActivityMessageId: String? = null,
    // RFC 077 (`withLatestDelegatedBy`, channels.ts GET /inbox): the assistant that sent the
    // row's latest message (thread: `latestActivityMessageId`, else `lastMessageId`).
    val latestDelegatedBy: WireDelegatedBy? = null,
    // RFC 077 PR 2b (messageService.ts `withLatestMessageFacts`): the row's latest message
    // (thread: `latestActivityMessageId`, else `lastMessageId`) / a thread's parent was retracted.
    val latestRetracted: Boolean = false,
    val parentRetracted: Boolean = false,
    // Delete for me (slock #18123): the viewer hid the latest message (with no eligible fallback)
    // or hid the thread's root message.
    val latestHiddenForMe: Boolean = false,
    val hiddenForMe: Boolean = false,
    val lastActivityAt: String? = null,
    val lastReplyAt: String? = null,
    val replyCount: Int = 0,
    val latestReplies: List<WireThreadReplyPreview> = emptyList(),
    val participantIds: List<String> = emptyList(),
    val taskNumber: Int? = null,
    val taskStatus: String? = null,
    val taskClaimedByName: String? = null,
    // task v2 conversation rows (kind "task", channelService.ts TaskConversationInboxItem)
    val taskId: String? = null,
    val taskTitle: String? = null,
    // `task_waiting_on_you_v0` (slock #16759): optional waiting metadata on `kind: "task"` rows.
    // Kept as raw JSON and validated per row so malformed fields fail closed without dropping the row.
    val waiting: JsonElement? = null,
    // thread follow state; only an explicit false means Unfollowed
    val isFollowing: Boolean? = null,
    // `GET /api/channels/:id/threads` returns `followed` (boolean) on each ThreadSummary (`slock#19098`).
    val followed: Boolean? = null,
    val unfollowedAt: String? = null,
    // common
    val unreadCount: Int = 0,
    val hasMention: Boolean = false,
    // SSOT per-scope read state (#632): InboxScopeReadFrontier in
    // packages/shared/src/inboxScopeReadFrontier.ts. Kept as raw JSON and read
    // per row so a malformed frontier only drops that row's marker, never the
    // whole response.
    val readState: JsonElement? = null,
    // Agent Lounge ownership (botiverse/slock#18501): channelId on channel rows (never DM rows),
    // parentChannelId on thread and task rows (never DM threads/tasks).
    val loungeAgent: ChannelLoungeAgent? = null,
    // Activity reply line (botiverse/slock#19378): optional replies summary under lastMessageId on
    // channel and DM rows. Kept as raw JSON and validated per row so malformed payloads fail closed.
    val latestMessageReplies: JsonElement? = null,
    // Activity Artifact tree (botiverse/slock#20319): canonical Artifact IDs linked by the row's latest message.
    val latestMessageArtifactIds: List<String>? = null,
    // `#triage:#1019` (`readAllPosition.ts`): present only on conversation rows in a `pending`
    // answer to a `GET /channels/inbox` carrying `X-Raft-Read-All-Position`.
    val readAllCovered: Boolean? = null,
)

/**
 * `InboxScopeReadFrontier` (`{kind:"absent"} | {kind:"corrupt"} |
 * {kind:"present", readStateVersion, maxReadSeq, latestActivity}`). Only the
 * present frontier's `latestActivity` pair is consumed: the same-source pair or
 * nothing. Fails closed to null on absent/corrupt/half pairs and on any
 * malformed shape (non-object, numeric seq, string latestActivity, ...).
 */
private fun JsonElement.latestActivitySeqOrNull(): String? {
    val frontier = this as? JsonObject ?: return null
    if (frontier.stringFieldOrNull("kind") != "present") return null
    val pair = frontier["latestActivity"] as? JsonObject ?: return null
    if (pair.stringFieldOrNull("messageId").isNullOrBlank()) return null
    return pair.stringFieldOrNull("seq")?.takeIf(::isCanonicalActivitySeq)
}

/** A present frontier's `readStateVersion` (a JSON number), else null. */
private fun JsonElement.presentReadStateVersionOrNull(): Long? {
    val frontier = this as? JsonObject ?: return null
    if (frontier.stringFieldOrNull("kind") != "present") return null
    val version = frontier["readStateVersion"] as? JsonPrimitive ?: return null
    return if (version.isString) null else version.content.toLongOrNull()
}

/** An `{kind: "absent"}` frontier: no read state for the conversation on the server. */
private fun JsonElement.isAbsentFrontier(): Boolean = (this as? JsonObject)?.stringFieldOrNull("kind") == "absent"

/** A present frontier's `maxReadSeq` (a decimal string), else null. */
private fun JsonElement.presentMaxReadSeqOrNull(): String? {
    val frontier = this as? JsonObject ?: return null
    if (frontier.stringFieldOrNull("kind") != "present") return null
    return frontier.stringFieldOrNull("maxReadSeq")
}

/**
 * The mark of an `InboxScopeReadFrontier` (botiverse/slock #11795,
 * `packages/shared/src/inboxScopeReadFrontier.ts`): `{kind: "present", ..., markedUnread?: true}`.
 * Read on its own so a malformed `latestActivity` never hides the mark, and a malformed mark never
 * drops the row.
 */
@Serializable
private data class WireInboxReadStateMark(
    val kind: String? = null,
    val markedUnread: Boolean? = null,
)

/** `readState.markedUnread`: only a present frontier that says `true` is marked. */
private fun JsonElement.isMarkedUnreadFrontier(): Boolean =
    runCatching { inboxJson.decodeFromJsonElement(WireInboxReadStateMark.serializer(), this) }
        .getOrNull()
        ?.let { it.kind == "present" && it.markedUnread == true } == true

/** A JSON string value only: numbers, booleans, null and containers yield null. */
private fun JsonObject.stringFieldOrNull(name: String): String? =
    (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content

/**
 * Strict fail-closed parser for `waiting` on `GET /channels/inbox` `kind: "task"` rows
 * (`task_waiting_on_you_v0`, botiverse/slock `packages/shared/src/taskWaitingOnYou.ts`).
 *
 * Rejects missing/unparseable `since` or unknown `via` (returns null without dropping the row).
 * Reads `assignedBy`, `reason`, and `reasonTruncated` only when `via == "assign"`.
 */
@RaftCoreInternalApi fun parseTaskWaiting(raw: JsonElement?): TaskWaitingOnYou? {
    val obj = raw as? JsonObject ?: return null
    val since = obj.stringFieldOrNull("since")?.trim()?.takeIf { it.isNotBlank() } ?: return null
    if (parseRaftTimestampEpochMillisOrNull(since, localOffsetMinutes = 0) == null) return null
    val via =
        when (obj.stringFieldOrNull("via")) {
            "claim" -> TaskWaitingVia.Claim
            "assign" -> TaskWaitingVia.Assign
            "system" -> TaskWaitingVia.System
            else -> return null
        }
    if (via != TaskWaitingVia.Assign) {
        return TaskWaitingOnYou(since = since, via = via)
    }
    val assignedBy =
        (obj["assignedBy"] as? JsonObject)?.let { assignedObj ->
            val kind =
                when (assignedObj.stringFieldOrNull("type")) {
                    "user" -> MemberKind.Human
                    "agent" -> MemberKind.Agent
                    else -> null
                }
            val id = assignedObj.stringFieldOrNull("id")?.trim()?.takeIf { it.isNotBlank() }
            if (kind != null && id != null) {
                TaskWaitingAssignedBy(
                    kind = kind,
                    id = id,
                    name = assignedObj.stringFieldOrNull("name")?.trim()?.takeIf { it.isNotBlank() },
                )
            } else {
                null
            }
        }
    val reason = obj.stringFieldOrNull("reason")?.trim()?.takeIf { it.isNotBlank() }
    val reasonTruncated =
        reason != null &&
            (obj["reasonTruncated"] as? JsonPrimitive)?.let { !it.isString && it.content == "true" } == true
    return TaskWaitingOnYou(
        since = since,
        via = via,
        assignedBy = assignedBy,
        reason = reason,
        reasonTruncated = reasonTruncated,
    )
}

private fun parseLatestMessageReplySummary(obj: JsonObject): LatestMessageReplySummary? {
    val messageId = obj.stringFieldOrNull("messageId")?.trim()?.takeIf { it.isNotEmpty() }?.let(::MessageId) ?: return null
    val senderType = LatestMessageReplierType.fromWireOrNull(obj.stringFieldOrNull("senderType")) ?: return null
    val senderId = obj.stringFieldOrNull("senderId")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val senderName = obj.stringFieldOrNull("senderName")?.trim()?.takeIf { it.isNotEmpty() }
    val retracted = (obj["retracted"] as? JsonPrimitive)?.let { !it.isString && it.content == "true" } == true
    val preview = if (retracted) "" else obj.stringFieldOrNull("preview").orEmpty()
    val bodyRevision = parseCanonicalBodyRevisionString(obj["bodyRevision"])
    val createdAt = obj.stringFieldOrNull("createdAt")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (parseRaftTimestampEpochMillisOrNull(createdAt, localOffsetMinutes = 0) == null) return null
    return LatestMessageReplySummary(
        messageId = messageId,
        senderType = senderType,
        senderId = senderId,
        senderName = senderName,
        preview = preview,
        bodyRevision = bodyRevision,
        createdAt = createdAt,
        retracted = retracted,
    )
}

/**
 * Strict per-row parser for `latestMessageReplies` on channel/DM Activity rows
 * (`botiverse/slock#19378`, `#19414` `LatestMessageReplies`). Fails closed to null on missing or
 * malformed required fields without dropping the enclosing row; optional `previous` fails closed
 * to null independently without dropping `latest`.
 */
@RaftCoreInternalApi fun parseLatestMessageReplies(raw: JsonElement?): LatestMessageReplies? {
    val obj = raw as? JsonObject ?: return null
    val parentMessageId = obj.stringFieldOrNull("parentMessageId")?.trim()?.takeIf { it.isNotEmpty() }?.let(::MessageId) ?: return null
    val threadChannelId = obj.stringFieldOrNull("threadChannelId")?.trim()?.takeIf { it.isNotEmpty() }?.let(::ChannelId)
    val count =
        (obj["count"] as? JsonPrimitive)
            ?.takeIf { !it.isString }
            ?.content
            ?.toIntOrNull()
            ?.takeIf { it > 0 }
            ?: return null
    val latestObj = obj["latest"] as? JsonObject ?: return null
    val latest = parseLatestMessageReplySummary(latestObj) ?: return null
    val repliers =
        (obj["repliers"] as? JsonArray)
            ?.mapNotNull { element ->
                val ref = element as? JsonObject ?: return@mapNotNull null
                val id = ref.stringFieldOrNull("id")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val type = LatestMessageReplierType.fromWireOrNull(ref.stringFieldOrNull("type")) ?: return@mapNotNull null
                LatestMessageReplierRef(id = id, type = type)
            }
            ?.take(ACTIVITY_REPLY_LINE_REPLIERS_SHOWN)
            .orEmpty()
    val unread = (obj["unread"] as? JsonPrimitive)?.let { !it.isString && it.content == "true" } == true
    val previous =
        (obj["previous"] as? JsonObject)?.let { previousObj ->
            parseLatestMessageReplySummary(previousObj)?.let { summary ->
                val previousUnread =
                    (previousObj["unread"] as? JsonPrimitive)?.let { !it.isString && it.content == "true" } == true
                LatestMessagePreviousReply(reply = summary, unread = previousUnread)
            }
        }
    return LatestMessageReplies(
        parentMessageId = parentMessageId,
        threadChannelId = threadChannelId,
        count = count,
        repliers = repliers,
        latest = latest,
        unread = unread,
        previous = previous,
    )
}

@Serializable
private data class WireThreadReplyPreview(
    val messageId: String = "",
    val seq: Long = 0L,
    val preview: String = "",
    val senderId: String = "",
    val senderType: String = "user",
    val senderName: String = "",
    val senderDisplayName: String? = null,
    val senderAvatarUrl: String? = null,
    val createdAt: String = "",
    val updatedAt: String? = null,
    /** botiverse/slock #14921: `true` only when the server cut [preview] (asked with `threadPreviewChars`). */
    val truncated: Boolean? = null,
    /** botiverse/slock #17700: the reply's visible attachments; absent when it has none. */
    val attachmentCount: Int? = null,
    /** botiverse/slock #18192: authoritative body mutation revision (decimal bigint string or number). */
    val bodyRevision: JsonElement? = null,
)

@Serializable
private data class WireInboxResponse(
    val items: List<WireInboxItem> = emptyList(),
    val hasMore: Boolean = false,
    val totalCount: Int? = null,
    val totalUnreadCount: Int? = null,
    val activeUnreadCount: Int? = null,
    // Workspace Artifacts (activityObjectsContract.ts ObjectInboxFields): absent with every object app off.
    val objectUnreadCount: Int? = null,
    val objectMentionUnreadCount: Int? = null,
    val objectCount: Int? = null,
)

@Serializable
private data class WireThreadListResponse(
    val threads: List<WireInboxItem> = emptyList(),
    val totalCount: Int? = null,
    val hasMore: Boolean = false,
    val nextOffset: Int? = null,
)

data class SharedThreadListItems(
    val items: List<InboxItem>,
    val totalCount: Int,
    val hasMore: Boolean,
    val nextOffset: Int?,
)

/**
 * Strict parser for `GET /api/channels/threads/followed`.
 *
 * The endpoint wraps followed thread rows under `threads`. Do not add channel
 * thread record/map fallback here; `GET /api/channels/:id/threads` has its own
 * endpoint parser below.
 */
fun parseFollowedThreadListResponse(
    bodyText: String,
    diagnostics: (String) -> Unit = strictProjectionDiagnosticsLogger,
): SharedThreadListItems? = runCatching {
    val root = inboxJson.parseToJsonElement(bodyText) as? JsonObject ?: return@runCatching null
    if ("threads" !in root) return@runCatching null
    val decoded = inboxJson.decodeFromJsonElement(WireThreadListResponse.serializer(), root)
    val items = decoded.threads
        .mapNotNull { wire ->
            // Task v2: a followed task conversation keeps its own arm (no parent message).
            if (wire.kind == "task") {
                wire.toTaskConversationDomain(diagnostics)
            } else {
                wire.copy(kind = "thread").toThreadDomain(diagnostics)
            }
        }
        .map { item -> item.withActivityFollowStateProjection() }
        .distinctBy { it.key }
    SharedThreadListItems(
        items = items,
        totalCount = decoded.totalCount ?: items.size,
        hasMore = decoded.hasMore,
        nextOffset = decoded.nextOffset,
    )
}.getOrNull()

/**
 * Strict parser for `GET /api/channels/:id/threads`.
 *
 * The endpoint returns a `parentMessageId -> summary` record. Do not add
 * followed-thread `{threads:[...]}` fallback here; that is a different route.
 */
fun parseChannelThreadSummaryRecord(
    bodyText: String,
    diagnostics: (String) -> Unit = strictProjectionDiagnosticsLogger,
): SharedThreadListItems? = runCatching {
    val root = inboxJson.parseToJsonElement(bodyText) as? JsonObject ?: return@runCatching null
    parseChannelThreadSummaryRecordElement(root, diagnostics)
}.getOrNull()

/**
 * Parses the same parent-message keyed summary record when it is embedded in another canonical
 * response, such as the additive summaries carried by a messages page. Keeping one decoder avoids
 * a second Mobile-only interpretation of the server's `/channels/:id/threads` contract.
 */
@RaftCoreInternalApi fun parseChannelThreadSummaryRecordElement(
    root: JsonObject,
    diagnostics: (String) -> Unit = strictProjectionDiagnosticsLogger,
): SharedThreadListItems? = runCatching {
    if ("threads" in root) return@runCatching null
    if (root.values.any { it !is JsonObject }) return@runCatching null
    val projected = mutableListOf<InboxItem>()
    for ((parentMessageId, value) in root) {
        val cleanParentMessageId = parentMessageId.trim().takeIf { it.isNotBlank() } ?: return@runCatching null
        val record = value as? JsonObject ?: return@runCatching null
        val decoded =
            inboxJson.decodeFromJsonElement(WireInboxItem.serializer(), record)
                .copy(kind = "thread", parentMessageId = cleanParentMessageId)
        // A summary response is one authority record. A malformed child cannot be silently
        // omitted and reinterpreted as an authoritative empty/partial snapshot.
        projected += decoded.toThreadDomain(diagnostics)?.withActivityFollowStateProjection()
            ?: return@runCatching null
    }
    val items = projected.distinctBy { it.key }
    SharedThreadListItems(
        items = items,
        totalCount = items.size,
        hasMore = false,
        nextOffset = null,
    )
}.getOrNull()

data class SharedInboxSnapshot(
    val items: List<InboxItem>,
    val hasMore: Boolean,
    val totalCount: Int,
    val totalUnreadCount: Int,
    /** Number of server rows consumed for this page before client projection. */
    val rawItemCount: Int = items.size,
    /** Wire `activeUnreadCount` (web rail dot); null on servers that omit it. */
    val activeUnreadCount: Int? = null,
    /** The object rows' counts (workspace Artifacts); null when the server sent none. */
    val objectCounts: ActivityObjectCounts? = null,
)

fun parseSharedInboxSnapshot(
    bodyText: String,
    diagnostics: (String) -> Unit = strictProjectionDiagnosticsLogger,
): SharedInboxSnapshot? = runCatching {
    val root = inboxJson.parseToJsonElement(bodyText) as? JsonObject ?: return@runCatching null
    val decoded = inboxJson.decodeFromJsonElement(WireInboxResponse.serializer(), root)
    val rawItemObjects = root["items"] as? JsonArray
    val rawItems =
        decoded.items
            .mapIndexedNotNull { index, wire ->
                val raw = rawItemObjects?.getOrNull(index) as? JsonObject
                // Workspace Artifacts: an object row is read by its own contract.
                if (wire.kind == "object") return@mapIndexedNotNull raw?.let(::parseActivityObjectInboxItem)
                val doneFrontierPresent = raw?.containsKey("doneFrontierSeq") == true
                wire.toDomain(diagnostics)?.copy(doneFrontierSeqPresent = doneFrontierPresent)
            }
            .distinctBy { it.key }
    val items = rawItems.map(InboxItem::withActivityFollowStateProjection)
    val conversationItems = items.filterNot { it.kind == InboxItemKind.Object }
    // The server's aggregates are authoritative (it already zeroes unfollowed
    // rows); derive them from the page only when an older server omits them.
    SharedInboxSnapshot(
        items = items,
        hasMore = decoded.hasMore,
        totalCount = decoded.totalCount ?: conversationItems.size,
        totalUnreadCount = decoded.totalUnreadCount ?: conversationItems.sumOf { it.unreadCount },
        rawItemCount = decoded.items.size,
        activeUnreadCount = decoded.activeUnreadCount,
        objectCounts =
            if (decoded.objectUnreadCount == null && decoded.objectCount == null && decoded.objectMentionUnreadCount == null) {
                null
            } else {
                ActivityObjectCounts(
                    objectUnreadCount = decoded.objectUnreadCount?.coerceAtLeast(0) ?: 0,
                    objectMentionUnreadCount = decoded.objectMentionUnreadCount?.coerceAtLeast(0) ?: 0,
                    objectCount = decoded.objectCount?.coerceAtLeast(0) ?: 0,
                )
            },
    )
}.getOrNull()

/**
 * One Activity row as a sync `inbox_row` upsert carries it (botiverse/slock #15312: the row exactly as
 * `GET /api/channels/inbox?ids=<id>` answers it), read by the same row parser as a list answer. Null
 * when it does not decode (or is a row kind this client does not show).
 */
fun parseSharedInboxRow(
    row: JsonObject,
    diagnostics: (String) -> Unit = strictProjectionDiagnosticsLogger,
): InboxItem? =
    parseSharedInboxSnapshot(
        JsonObject(mapOf("items" to JsonArray(listOf(row)), "hasMore" to JsonPrimitive(false))).toString(),
        diagnostics,
    )?.items?.singleOrNull()

private val InboxIgnoredWebLocalKinds = setOf("mention_action")

private fun WireInboxItem.toDomain(diagnostics: (String) -> Unit): InboxItem? = when (kind) {
    "channel", "dm" -> toChannelOrDmDomain(diagnostics)
    "thread" -> toThreadDomain(diagnostics)
    "task" -> toTaskConversationDomain(diagnostics)
    // Web-local rows (a pending mention action is the composer's, not an Activity conversation):
    // deliberately not shown, as on web.
    in InboxIgnoredWebLocalKinds -> null
    // An inbox kind a newer server added (the task-row incident's class): show it as a generic
    // channel row that opens its channel, rather than dropping it while the totals still count it.
    else ->
        if (channelId.isNullOrBlank()) {
            reportUnknownTypeDropped("inbox", "inbox_kind", kind, diagnostics = diagnostics)
            null
        } else {
            reportUnknownTypeDropped("inbox", "inbox_kind", kind, fallback = "channel_row", diagnostics = diagnostics)
            copy(kind = "channel").toChannelOrDmDomain(diagnostics)
        }
}

/**
 * Task v2 (slock `TaskConversationInboxItem`): the thread arm's fields with no parent message,
 * folded into a thread-shaped row like web `normalizeTaskConversationRow` so the thread-keyed
 * paths (key, follow, Done by `threadChannelId`) apply unchanged. The row title is the task
 * address `#channel:#7 title` (web `formatTaskConversationTitle`).
 */
private fun WireInboxItem.toTaskConversationDomain(diagnostics: (String) -> Unit): InboxItem? {
    val base = copy(kind = "thread", parentMessageId = null).toThreadDomain(diagnostics) ?: return null
    val title = taskTitle?.trim()?.takeIf { it.isNotBlank() } ?: parentMessagePreview?.trim()?.takeIf { it.isNotBlank() }
    val displayTitle =
        taskNumber?.let { number ->
            formatTaskConversationTitle(
                ref =
                    formatTaskConversationRef(
                        taskNumber = number,
                        channelName = parentChannelName,
                        parentKind = base.parentChannelKind,
                        loungeAgentName = base.loungeAgent?.takeIf { !it.id.isNullOrBlank() }?.let { it.name ?: it.preferredName },
                        isLounge = base.loungeAgent != null,
                    ),
                title = title,
            )
        } ?: title
    return base.copy(
        parentMessageId = null,
        parentMessagePreview = displayTitle,
        parentMessageBodyRevision = null,
        parentMessageSenderId = null,
        parentMessageSenderKind = null,
        taskConversation =
            InboxTaskConversation(
                taskId = taskId?.trim()?.takeIf { it.isNotBlank() }?.let(::TaskId),
                taskTitle = title,
            ),
        taskWaiting = parseTaskWaiting(waiting),
    )
}

/** The row's `senderAvatarUrl`, as ThreadPage takes a reply's `senderAvatarUrl`: trimmed, blank → none. */
private fun WireInboxItem.senderAvatarWireValueOrNull(): String? =
    senderAvatarUrl?.trim()?.takeIf { it.isNotBlank() }

private fun WireInboxItem.toChannelOrDmDomain(diagnostics: (String) -> Unit): InboxItem? {
    val id = channelId ?: return null
    val name = channelName ?: id
    val itemKind =
        when (parseConversationKindOrNull(kind)) {
            ConversationKind.DirectMessage -> InboxItemKind.DirectMessage
            ConversationKind.Channel -> InboxItemKind.Channel
            else -> return null
        }
    return InboxItem(
        key = if (itemKind == InboxItemKind.DirectMessage) "dm:$id" else "channel:$id",
        kind = itemKind,
        channelId = ChannelId(id),
        channelName = name,
        channelKind =
            if (itemKind == InboxItemKind.DirectMessage) {
                ConversationKind.DirectMessage
            } else {
                parseConversationKindOrNull(channelType)
            },
        channelType = channelType?.takeIf { it.isNotBlank() },
        unreadCount = unreadCount,
        hasMention = hasMention,
        firstUnreadMessageId = firstUnreadMessageId?.let(::MessageId),
        lastMessageId = lastMessageId?.let(::MessageId),
        lastMessagePreview = lastMessagePreview,
        lastMessageBodyRevision = parseCanonicalBodyRevisionString(lastMessageBodyRevision),
        lastMessageAt = lastMessageAt,
        lastMessageSenderName = lastMessageSenderName,
        lastMessageSenderId = lastMessageSenderId,
        lastMessageSenderAvatarWireValue = senderAvatarWireValueOrNull(),
        lastMessageSenderKind =
            lastMessageSenderType.toSenderKind(
                source = "inbox_last_message_sender",
                diagnostics = diagnostics,
                contract = MemberKindWireContract.InboxActor,
            ),
        readStateLatestActivitySeq = readState?.latestActivitySeqOrNull(),
        readStateVersion = readState?.presentReadStateVersionOrNull(),
        readStateMaxReadSeq = readState?.presentMaxReadSeqOrNull(),
        readStateAbsent = readState?.isAbsentFrontier() == true,
        markedUnread = readState?.isMarkedUnreadFrontier() == true,
        latestActivitySeq = latestActivitySeq?.takeIf(::isCanonicalActivitySeq),
        doneFrontierSeq = doneFrontierSeq,
        firstMentionMessageId = firstMentionMessageId?.takeIf { it.isNotBlank() }?.let(::MessageId),
        latestDelegatedBy = latestDelegatedBy.toMessageDelegatedBy(),
        latestRetracted = latestRetracted,
        latestHiddenForMe = latestHiddenForMe,
        loungeAgent = if (itemKind == InboxItemKind.DirectMessage) null else loungeAgent?.normalized(),
        latestMessageReplies = parseLatestMessageReplies(latestMessageReplies),
        latestMessageArtifactIds = parseWireLatestMessageArtifactIds(latestMessageArtifactIds),
        readAllCovered = readAllCovered,
    )
}

private fun WireInboxItem.toThreadDomain(diagnostics: (String) -> Unit): InboxItem? {
    val threadId = threadChannelId?.trim()?.takeIf { it.isNotBlank() } ?: return null
    return InboxItem(
        key = "thread:$threadId",
        kind = InboxItemKind.Thread,
        channelId = ChannelId(threadId),
        channelName = parentChannelName ?: threadId,
        unreadCount = unreadCount,
        hasMention = hasMention,
        firstUnreadMessageId = firstUnreadMessageId?.let(::MessageId),
        threadChannelId = ChannelId(threadId),
        parentChannelId = parentChannelId?.let(::ChannelId),
        parentChannelName = parentChannelName,
        parentChannelKind = parseConversationKindOrNull(parentChannelType),
        parentChannelType = parentChannelType?.takeIf { it.isNotBlank() },
        parentMessageId = parentMessageId?.let(::MessageId),
        parentMessagePreview = parentMessagePreview,
        parentMessageBodyRevision = parseCanonicalBodyRevisionString(parentMessageBodyRevision),
        parentMessageSenderId = parentMessageSenderId,
        parentMessageCreatedAt = parentMessageCreatedAt?.takeIf { it.isNotBlank() },
        parentInHistory = parentInHistory,
        repliesInHistory = repliesInHistory,
        parentMessageSenderKind =
            parentMessageSenderType.toSenderKind(
                source = "inbox_parent_message_sender",
                diagnostics = diagnostics,
                contract = MemberKindWireContract.InboxActor,
            ),
        latestActivityMessageId = latestActivityMessageId?.let(::MessageId),
        latestActivityPreview = latestActivityPreview,
        latestActivityBodyRevision = parseCanonicalBodyRevisionString(latestActivityBodyRevision),
        latestActivityAt = lastActivityAt ?: lastReplyAt,
        latestActivitySenderName = latestActivitySenderName,
        latestActivitySenderId = latestActivitySenderId,
        latestActivitySenderAvatarWireValue = senderAvatarWireValueOrNull(),
        latestDelegatedBy = latestDelegatedBy.toMessageDelegatedBy(),
        latestRetracted = latestRetracted,
        parentRetracted = parentRetracted,
        latestHiddenForMe = latestHiddenForMe,
        hiddenForMe = hiddenForMe,
        latestActivitySenderKind =
            latestActivitySenderType.toSenderKind(
                source = "inbox_latest_activity_sender",
                diagnostics = diagnostics,
                contract = MemberKindWireContract.InboxActor,
            ),
        replyCount = replyCount,
        latestReplies = latestReplies.mapNotNull(WireThreadReplyPreview::toDomain),
        participantIds = participantIds.mapNotNull { id -> id.takeIf { it.isNotBlank() }?.let(::MemberId) },
        taskNumber = taskNumber,
        taskStatus =
            taskStatus?.takeIf { it.isNotBlank() }
                ?.strictTaskStatusOrNull("inbox_task", diagnostics),
        taskClaimedByName = taskClaimedByName,
        isFollowing = isFollowing ?: followed,
        readStateLatestActivitySeq = readState?.latestActivitySeqOrNull(),
        readStateVersion = readState?.presentReadStateVersionOrNull(),
        readStateMaxReadSeq = readState?.presentMaxReadSeqOrNull(),
        readStateAbsent = readState?.isAbsentFrontier() == true,
        markedUnread = readState?.isMarkedUnreadFrontier() == true,
        latestActivitySeq = latestActivitySeq?.takeIf(::isCanonicalActivitySeq),
        doneFrontierSeq = doneFrontierSeq,
        firstMentionMessageId = firstMentionMessageId?.takeIf { it.isNotBlank() }?.let(::MessageId),
        unfollowedAt = unfollowedAt?.takeIf { it.isNotBlank() },
        loungeAgent =
            if (parseConversationKindOrNull(parentChannelType) == ConversationKind.DirectMessage) {
                null
            } else {
                loungeAgent?.normalized()
            },
        latestMessageArtifactIds = parseWireLatestMessageArtifactIds(latestMessageArtifactIds),
        readAllCovered = readAllCovered,
    )
}

/**
 * Sender types a thread reply preview carries on the wire: slock `ThreadSummaryLatestReply.senderType`
 * (channelService.ts) and the `thread:updated` `latestReply` message payload. `external_projection` is a
 * Slack-bridge reply; dropping it hid every Slack thread reply from the inline replies.
 */
@RaftCoreInternalApi val ReplyPreviewWireSenderTypes: Set<String> =
    setOf("user", "agent", "system", "external_projection", "third_party_app")

private fun WireThreadReplyPreview.toDomain(): ReplyPreview? {
    val cleanMessageId = messageId.trim().takeIf { it.isNotBlank() } ?: return null
    val cleanSenderType = senderType.trim().lowercase()
    if (cleanSenderType !in ReplyPreviewWireSenderTypes) return null
    return ReplyPreview(
        messageId = cleanMessageId,
        seq = seq,
        content = preview,
        senderId = senderId.trim(),
        senderType = cleanSenderType,
        senderName = senderName.trim(),
        senderAvatarUrl = senderAvatarUrl?.trim()?.takeIf { it.isNotBlank() },
        createdAt = createdAt.trim(),
        senderDisplayName = senderDisplayName?.trim()?.takeIf { it.isNotBlank() },
        updatedAt = updatedAt?.trim()?.takeIf { it.isNotBlank() },
        truncated = truncated,
        attachmentCount = attachmentCount?.takeIf { it > 0 },
        bodyRevision = parseCanonicalBodyRevisionString(bodyRevision),
    )
}

private fun String?.toSenderKind(
    source: String,
    diagnostics: (String) -> Unit,
    contract: MemberKindWireContract,
): MemberKind? =
    takeIf { !it.isNullOrBlank() }
        ?.strictMemberKindOrNull(
            source = source,
            diagnostics = diagnostics,
            contract = contract,
        )

// -----------------------------------------------------------------------------
// Saved messages — GET /api/saved
//
// Wire contract: `SavedEntry` in
// `packages/server/src/services/savedService.ts`. Response shape is
// `{ saved: SavedEntry[], hasMore: boolean }`.
// -----------------------------------------------------------------------------

@Serializable
private data class WireSavedEntry(
    val messageId: String,
    val channelId: String,
    val channelName: String,
    val channelType: String,
    val content: String,
    val senderType: String,
    val senderId: String,
    val senderName: String? = null,
    val createdAt: String,
    val savedAt: String,
    val parentChannelId: String? = null,
    val parentChannelName: String? = null,
    val parentChannelType: String? = null,
    val parentMessageId: String? = null,
    /** Task v2: set when the saved message is in a task conversation (`channelType: "task"`). */
    val taskId: String? = null,
    val taskNumber: Int? = null,
    val taskTitle: String? = null,
)

@Serializable
private data class WireSavedResponse(
    val saved: List<WireSavedEntry> = emptyList(),
    val hasMore: Boolean = false,
    // GET /channels/saved reports the true saved count as `total` (page-filtered)
    // and `globalTotal` (unfiltered); `totalCount` never existed on this route and
    // is kept only as a legacy fallback.
    val total: Int? = null,
    val globalTotal: Int? = null,
    val totalCount: Int? = null,
)

data class SharedSavedItems(
    val items: List<InboxItem>,
    val hasMore: Boolean,
    val totalCount: Int,
    /** Rows the server sent, before dropping unknown kinds or duplicates: what the next offset advances by. */
    val rawResultCount: Int = items.size,
)

data class SharedSavedByIdsResult(
    val items: List<InboxItem>,
    /**
     * True when an older server ignored `?ids=` and returned a normal paginated list payload
     * containing `hasMore`, `total`, `globalTotal`, or `totalCount`. Callers must treat this as an
     * older-server fallback rather than passing omitted IDs to [applySavedHydrationResult].
     */
    val isLegacyListFallback: Boolean,
)

fun parseSharedSavedItemsByIds(
    bodyText: String,
    diagnostics: (String) -> Unit = strictProjectionDiagnosticsLogger,
): SharedSavedByIdsResult? = runCatching {
    val root = inboxJson.parseToJsonElement(bodyText) as? JsonObject ?: return null
    val isLegacyListFallback =
        root.containsKey("hasMore") ||
            root.containsKey("total") ||
            root.containsKey("globalTotal") ||
            root.containsKey("totalCount")
    val decoded = inboxJson.decodeFromJsonElement(WireSavedResponse.serializer(), root)
    val items = decoded.saved.mapNotNull { it.toInboxItem(diagnostics) }.distinctBy { it.key }
    SharedSavedByIdsResult(items = items, isLegacyListFallback = isLegacyListFallback)
}.getOrNull()

fun parseSharedSavedItems(
    bodyText: String,
    diagnostics: (String) -> Unit = strictProjectionDiagnosticsLogger,
): SharedSavedItems? = runCatching {
    val decoded = inboxJson.decodeFromString(WireSavedResponse.serializer(), bodyText)
    val items = decoded.saved.mapNotNull { it.toInboxItem(diagnostics) }.distinctBy { it.key }
    SharedSavedItems(
        items = items,
        hasMore = decoded.hasMore,
        totalCount = decoded.globalTotal ?: decoded.total ?: decoded.totalCount ?: items.size,
        rawResultCount = decoded.saved.size,
    )
}.getOrNull()

@Serializable
private data class WireSavedCheckResponse(
    val savedIds: List<String> = emptyList()
)

fun parseSharedSavedMessageStatus(bodyText: String): SavedMessageStatusSnapshot? = runCatching {
    val decoded = inboxJson.decodeFromString(WireSavedCheckResponse.serializer(), bodyText)
    SavedMessageStatusSnapshot(
        savedIds =
            decoded.savedIds
                .filter { it.isNotBlank() }
                .map(::MessageId)
                .toSet()
    )
}.getOrNull()

private fun WireSavedEntry.toInboxItem(diagnostics: (String) -> Unit): InboxItem? {
    val conversationKind = parseConversationKindOrNull(channelType)
    val itemKind = conversationKind.toInboxItemKind(source = "saved", rawChannelType = channelType, diagnostics = diagnostics)
    val key = "saved:$messageId"
    val item = InboxItem(
        key = key,
        kind = itemKind,
        channelId = ChannelId(channelId),
        channelName = channelName,
        channelKind = conversationKind,
        channelType = channelType.takeIf { it.isNotBlank() },
        lastMessageId = MessageId(messageId),
        // The saved message itself is this row's open anchor (explicitFocusMessageId). Keep
        // latestActivityMessageId populated as well so thread preview retraction and legacy
        // saved-id helpers continue to see the saved reply id.
        latestActivityMessageId = MessageId(messageId),
        explicitFocusMessageId = MessageId(messageId),
        lastMessagePreview = content,
        lastMessageAt = createdAt,
        lastMessageSenderName = senderName,
        lastMessageSenderId = senderId,
        lastMessageSenderKind =
            senderType.toSenderKind(
                source = "saved_message_sender",
                diagnostics = diagnostics,
                contract = MemberKindWireContract.MessageSender,
            ),
        threadChannelId = if (itemKind == InboxItemKind.Thread) ChannelId(channelId) else null,
        parentChannelId = parentChannelId?.let(::ChannelId),
        parentChannelName = parentChannelName,
        parentChannelKind = parseConversationKindOrNull(parentChannelType),
        parentChannelType = parentChannelType?.takeIf { it.isNotBlank() },
        parentMessageId = parentMessageId?.let(::MessageId),
        savedAt = savedAt.takeIf { it.isNotBlank() },
    )
    return if (conversationKind == ConversationKind.Task) item.asTaskConversationHit(taskId, taskNumber, taskTitle) else item
}

// -----------------------------------------------------------------------------
// Message search — GET /api/messages/search
//
// Wire contract: `MessageSearchResult` in
// `packages/server/src/services/searchService.ts`. Response shape is
// `{ results: MessageSearchResult[], hasMore: boolean }`.
// -----------------------------------------------------------------------------

@Serializable
private data class WireSearchResult(
    val id: String,
    val seq: Long? = null,
    val channelId: String,
    val threadId: String? = null,
    val parentMessageId: String? = null,
    val parentMessageContent: String? = null,
    val parentChannelId: String,
    val parentChannelName: String,
    val parentChannelType: String,
    val parentChannelArchivedAt: String? = null,
    val senderId: String,
    val senderType: String,
    val senderName: String,
    val channelName: String,
    val channelType: String,
    val channelArchivedAt: String? = null,
    val content: String,
    val snippet: String,
    /** `GET /api/messages/search` optional `matched` terms (botiverse/slock#20169). */
    val matched: List<String> = emptyList(),
    val createdAt: String,
    /** RFC 077 `searchService.ts` `MessageSearchResult.delegatedBy`. */
    val delegatedBy: WireDelegatedBy? = null,
    /** RFC 077 `MessageSearchResult.retracted`: its owner retracted it (`content` is the placeholder). */
    val retracted: Boolean? = null,
    /** Task v2: set on a task-conversation hit (`channelType: "task"`). */
    val taskId: String? = null,
    val taskNumber: Int? = null,
    val taskTitle: String? = null,
)

/**
 * `GET /messages/search` page (botiverse/slock searchService.ts `MessageSearchPage` plus the
 * route's `historyLimited`). `nextCursor` and `incomplete` come only from the newest-first text
 * walk (recent sort, or relevance answered newest first with `relevanceFallback`): `nextCursor` is
 * set when `hasMore` or `incomplete`, and continues below this page.
 */
@Serializable
private data class WireSearchResponse(
    val results: List<WireSearchResult> = emptyList(),
    val hasMore: Boolean = false,
    val nextCursor: String? = null,
    val incomplete: Boolean = false,
    /** With `incomplete`: the oldest message time the walk read (ISO). */
    val searchedThrough: String? = null,
    /** `"too_broad"`: no message has every word and the any-word search was skipped (slock #14398). */
    val relaxedSkipped: String? = null,
    /** `"too_broad"`: too many matches to rank, so the page is sorted newest first (slock #14480). */
    val relevanceFallback: String? = null,
    /** Server's search index is catching up: more messages may match than the pages show (`slock#20250`/`#20255`). */
    val mayLackMessages: Boolean = false,
)

data class SharedSearchItems(
    val items: List<InboxItem>,
    /**
     * More results can be loaded: the server's `hasMore`, or a walk that stopped at its scan
     * budget (`incomplete`) with a cursor to continue from (web `hasMore || searchIncomplete`).
     */
    val hasMore: Boolean,
    /** Rows the server sent, before dropping unknown kinds or duplicates: what an offset advances by. */
    val rawResultCount: Int = items.size,
    /**
     * `relaxedSkipped: "too_broad"` (web `SearchContinuation.tooBroad`): an empty page here does not
     * mean nothing matches; the any-word search was skipped as too broad.
     */
    val tooBroad: Boolean = false,
    /** `relevanceFallback: "too_broad"`: a relevance search answered newest first (too many matches to rank). */
    val relevanceFallback: Boolean = false,
    val nextCursor: String? = null,
    /**
     * The walk stopped at its scan budget with a cursor to continue from (web `searchIncomplete`:
     * `incomplete && nextCursor !== null`): the page is not every match.
     */
    val incomplete: Boolean = false,
    /** With [incomplete]: the oldest message time the walk read (ISO; web `searchedThrough`). */
    val searchedThrough: String? = null,
    /** Server `mayLackMessages: true`: results are real, but the search index is catching up (`slock#20250`/`#20255`). */
    val mayLackMessages: Boolean = false,
)

fun parseSharedSearchItems(
    bodyText: String,
    diagnostics: (String) -> Unit = strictProjectionDiagnosticsLogger,
): SharedSearchItems? = runCatching {
    val decoded = inboxJson.decodeFromString(WireSearchResponse.serializer(), bodyText)
    val items = decoded.results.mapNotNull { it.toInboxItem(diagnostics) }.distinctBy { it.key }
    val nextCursor = decoded.nextCursor?.takeIf { it.isNotEmpty() }
    SharedSearchItems(
        items = items,
        hasMore = decoded.hasMore || (decoded.incomplete && nextCursor != null),
        rawResultCount = decoded.results.size,
        nextCursor = nextCursor,
        tooBroad = decoded.relaxedSkipped == SearchTooBroadWireValue,
        relevanceFallback = decoded.relevanceFallback == SearchTooBroadWireValue,
        incomplete = decoded.incomplete && nextCursor != null,
        searchedThrough = decoded.searchedThrough?.trim()?.takeIf { it.isNotEmpty() && decoded.incomplete },
        mayLackMessages = decoded.mayLackMessages,
    )
}.getOrNull()

/**
 * The server's text for a retracted message (RFC 077 `assistantSendAsOwnerService.ts`), for a server
 * that predates the `retracted` flag (web delegatedMessage.ts `SERVER_RETRACTED_CONTENT`).
 */
@RaftCoreInternalApi const val ServerRetractedMessageContent = "This message was retracted by its sender."

/** Web `isRetractedPreviewOf`: the server's flag when it sent one, else its placeholder text. */
@RaftCoreInternalApi fun isRetractedSearchHit(flag: Boolean?, content: String?): Boolean =
    flag ?: (content?.trim() == ServerRetractedMessageContent)

private const val SearchTooBroadWireValue = "too_broad"


private fun WireSearchResult.toInboxItem(diagnostics: (String) -> Unit): InboxItem? {
    val conversationKind = parseConversationKindOrNull(channelType)
    val itemKind = conversationKind.toInboxItemKind(source = "search", rawChannelType = channelType, diagnostics = diagnostics)
    val key = when (itemKind) {
        InboxItemKind.DirectMessage -> "dm:$channelId:$id"
        InboxItemKind.Thread -> "thread:$channelId:$id"
        else -> "channel:$channelId:$id"
    }
    val item = InboxItem(
        key = key,
        kind = itemKind,
        channelId = ChannelId(channelId),
        channelName = channelName,
        channelKind = conversationKind,
        channelType = channelType.takeIf { it.isNotBlank() },
        lastMessageId = MessageId(id),
        // The matched message is this row's open anchor (explicitFocusMessageId). Keep
        // latestActivityMessageId populated as well for thread preview retraction.
        latestActivityMessageId = MessageId(id),
        explicitFocusMessageId = MessageId(id),
        lastMessagePreview = snippet.ifBlank { content },
        searchMatchedTerms = matched.filter { it.isNotBlank() }.distinctBy { it.lowercase() },
        lastMessageAt = createdAt,
        lastMessageSenderName = senderName,
        lastMessageSenderId = senderId,
        lastMessageSenderKind =
            senderType.toSenderKind(
                source = "search_message_sender",
                diagnostics = diagnostics,
                contract = MemberKindWireContract.MessageSender,
            ),
        threadChannelId = if (itemKind == InboxItemKind.Thread) ChannelId(channelId) else null,
        parentChannelId = ChannelId(parentChannelId),
        parentChannelName = parentChannelName,
        parentChannelKind = parseConversationKindOrNull(parentChannelType),
        parentChannelType = parentChannelType.takeIf { it.isNotBlank() },
        parentMessageId = parentMessageId?.let(::MessageId),
        parentMessagePreview = parentMessageContent,
        latestDelegatedBy = delegatedBy.toMessageDelegatedBy(),
        // The hit is this row's latest message: a retracted one shows the muted retracted line.
        latestRetracted = isRetractedSearchHit(retracted, content),
    )
    return if (conversationKind == ConversationKind.Task) item.asTaskConversationHit(taskId, taskNumber, taskTitle) else item
}

/**
 * Task v2: a saved message or search hit in a task conversation (`channelType: "task"`). The
 * message lives in the task's own conversation — `channelId` — whose parent is the task, not a
 * message (`parentMessageId` is null; `parentChannel*` is the channel the task is in). It folds
 * into the same thread-shaped task row as Activity's [toTaskConversationDomain]: the conversation
 * is the stream (`threadChannelId`), the saved/matched message stays the anchor, and
 * [InboxItem.taskConversation] routes the open to the task conversation
 * (`toTaskConversationOpenRequestOrNull`) instead of a reply thread that has no parent message.
 */
private fun InboxItem.asTaskConversationHit(taskId: String?, taskNumber: Int?, taskTitle: String?): InboxItem {
    val title = taskTitle?.trim()?.takeIf { it.isNotBlank() }
    return copy(
        threadChannelId = channelId,
        parentMessageId = null,
        parentMessagePreview =
            taskNumber?.let { number ->
                formatTaskConversationTitle(formatTaskConversationRef(number, parentChannelName, parentChannelKind), title)
            } ?: title,
        taskNumber = taskNumber,
        taskConversation =
            InboxTaskConversation(
                taskId = taskId?.trim()?.takeIf { it.isNotBlank() }?.let(::TaskId),
                taskTitle = title,
            ),
    )
}

/**
 * Total on purpose: a saved message / search hit whose `channelType` the app does not know (a type
 * a newer server added, as `task` once was) renders as a generic channel row that opens its
 * `channelId` with the raw `channelType` kept, instead of vanishing. The fallback is logged.
 */
@RaftCoreInternalApi fun ConversationKind?.toInboxItemKind(
    source: String,
    rawChannelType: String?,
    diagnostics: (String) -> Unit,
): InboxItemKind =
    when (this) {
        ConversationKind.DirectMessage -> InboxItemKind.DirectMessage
        // Task v2: a task conversation is a sub-conversation like a thread (see asTaskConversationHit).
        ConversationKind.Thread,
        ConversationKind.Task -> InboxItemKind.Thread
        ConversationKind.Channel,
        ConversationKind.Joint -> InboxItemKind.Channel
        ConversationKind.System,
        ConversationKind.Inbox,
        null -> {
            reportUnknownTypeDropped(source, "channel_type", rawChannelType, fallback = "channel_row", diagnostics = diagnostics)
            InboxItemKind.Channel
        }
    }
