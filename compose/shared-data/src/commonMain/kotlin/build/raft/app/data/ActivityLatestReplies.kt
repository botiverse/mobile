package build.raft.app.data

import build.raft.app.model.ChannelId
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MemberKind
import build.raft.app.model.MessageId
import build.raft.app.model.MessageType
import build.raft.app.model.ServerId
import build.raft.app.model.ThreadUpdated
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideMode
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideRegistry
import kotlinx.serialization.Serializable

/**
 * The server reads the reply count up to this many replies (`LATEST_MESSAGE_REPLY_COUNT_CAP`,
 * botiverse/slock `#19378`); at or above it the client shows `"999+"`.
 */
const val ACTIVITY_REPLY_LINE_COUNT_CAP: Int = 1000

/** Maximum distinct recent replier faces shown on the Activity reply line (newest first). */
const val ACTIVITY_REPLY_LINE_REPLIERS_SHOWN: Int = 3

/**
 * How a channel or DM row shows the replies under its latest message (`#wg-mobile-sync:#561`,
 * `#proj-workspace:#528`, botiverse/slock `#19414` `ActivityReplyLayout`):
 * - [Line]: 1-line summary with replier faces, count, and latest reply (`activity_reply_line_v0` ON,
 *   `activity_reply_tiers_v0` OFF).
 * - [Tiers]: 2-tier indented tree under line 2 (`activity_reply_line_v0` ON AND
 *   `activity_reply_tiers_v0` ON).
 * - `null`: legacy 2-line row (`activity_reply_line_v0` OFF; `activity_reply_tiers_v0` changes nothing).
 */
enum class ActivityReplyLayout(val wireValue: String) {
    Line("line"),
    Tiers("tiers"),
}

/** Pure combination of `activity_reply_line_v0` and `activity_reply_tiers_v0` (web `activityReplyLayoutOf`). */
fun activityReplyLayoutOf(lineOn: Boolean, tiersOn: Boolean): ActivityReplyLayout? =
    if (lineOn) {
        if (tiersOn) ActivityReplyLayout.Tiers else ActivityReplyLayout.Line
    } else {
        null
    }

/**
 * Read-only evaluation of [ACTIVITY_REPLY_LINE_FEATURE_FLAG_KEY] for [serverId] combining the
 * server flag in [serverFeatureFlags] with any entitled process-local override in [registry].
 * Safe to call from stores and Compose composition (never writes registry state).
 */
fun resolveEffectiveActivityReplyLineFlag(
    serverFeatureFlags: SharedServerFeatureFlags?,
    registry: DiagnosticFeatureFlagOverrideRegistry,
    serverId: String?,
): Boolean {
    val normalizedServerId = serverId?.trim().orEmpty()
    val serverEffective =
        normalizedServerId.isNotEmpty() &&
            serverFeatureFlags?.isActivityReplyLineEnabled(ServerId(normalizedServerId)) == true
    val snapshot = registry.snapshot(ACTIVITY_REPLY_LINE_FEATURE_FLAG_KEY)
    if (!snapshot.entitled) return serverEffective
    return when (snapshot.mode) {
        DiagnosticFeatureFlagOverrideMode.ForceOn -> true
        DiagnosticFeatureFlagOverrideMode.ForceOff -> false
        DiagnosticFeatureFlagOverrideMode.Server -> serverEffective
    }
}

/**
 * Read-only evaluation of [ACTIVITY_REPLY_TIERS_FEATURE_FLAG_KEY] for [serverId] combining the
 * server flag in [serverFeatureFlags] with any entitled process-local override in [registry].
 * Safe to call from stores and Compose composition (never writes registry state).
 */
fun resolveEffectiveActivityReplyTiersFlag(
    serverFeatureFlags: SharedServerFeatureFlags?,
    registry: DiagnosticFeatureFlagOverrideRegistry,
    serverId: String?,
): Boolean {
    val normalizedServerId = serverId?.trim().orEmpty()
    val serverEffective =
        normalizedServerId.isNotEmpty() &&
            serverFeatureFlags?.isActivityReplyTiersEnabled(ServerId(normalizedServerId)) == true
    val snapshot = registry.snapshot(ACTIVITY_REPLY_TIERS_FEATURE_FLAG_KEY)
    if (!snapshot.entitled) return serverEffective
    return when (snapshot.mode) {
        DiagnosticFeatureFlagOverrideMode.ForceOn -> true
        DiagnosticFeatureFlagOverrideMode.ForceOff -> false
        DiagnosticFeatureFlagOverrideMode.Server -> serverEffective
    }
}

/**
 * Read-only evaluation of the effective [ActivityReplyLayout] for [serverId] combining
 * [resolveEffectiveActivityReplyLineFlag] and [resolveEffectiveActivityReplyTiersFlag].
 */
fun resolveEffectiveActivityReplyLayout(
    serverFeatureFlags: SharedServerFeatureFlags?,
    registry: DiagnosticFeatureFlagOverrideRegistry,
    serverId: String?,
): ActivityReplyLayout? =
    activityReplyLayoutOf(
        lineOn = resolveEffectiveActivityReplyLineFlag(serverFeatureFlags, registry, serverId),
        tiersOn = resolveEffectiveActivityReplyTiersFlag(serverFeatureFlags, registry, serverId),
    )

/**
 * Sender types accepted by the Activity reply line (`botiverse/slock`
 * `packages/server/src/services/inboxLatestMessageReplies.ts` `LatestMessageReplierRef["type"]`).
 */
@Serializable
enum class LatestMessageReplierType(val wireValue: String) {
    User("user"),
    Agent("agent"),
    ExternalProjection("external_projection");

    fun toMemberKind(): MemberKind =
        when (this) {
            User, ExternalProjection -> MemberKind.Human
            Agent -> MemberKind.Agent
        }

    companion object {
        fun fromWireOrNull(raw: String?): LatestMessageReplierType? {
            val normalized = raw?.trim()?.lowercase() ?: return null
            return entries.firstOrNull { it.wireValue == normalized }
        }
    }
}

/** One recent replier shown on the Activity reply line (up to 3, newest first). */
@Serializable
data class LatestMessageReplierRef(
    val id: String,
    val type: LatestMessageReplierType,
)

/** Latest reply metadata carried inside [LatestMessageReplies]. */
@Serializable
data class LatestMessageReplySummary(
    val messageId: MessageId,
    val senderType: LatestMessageReplierType,
    val senderId: String,
    val senderName: String? = null,
    /** Projected preview text as line 2 receives it; empty when [retracted] or attachment-only. */
    val preview: String,
    val bodyRevision: String? = null,
    val createdAt: String,
    /** RFC 077: retracted by its owner; UI renders the retracted line instead of [preview]. */
    val retracted: Boolean = false,
)

/**
 * The reply immediately before [LatestMessageReplies.latest], with its own unread flag
 * (`#wg-mobile-sync:#561`, botiverse/slock `#19414` `LatestMessageReplies["previous"]`).
 */
@Serializable
data class LatestMessagePreviousReply(
    val reply: LatestMessageReplySummary,
    /** True when this reply is someone else's and newer than the viewer's channel & thread reads. */
    val unread: Boolean,
)

/**
 * Replies under a channel or DM Activity row's latest message (`#wg-mobile-sync:#556`,
 * `#wg-mobile-sync:#561`, `#proj-workspace:#525`, `#proj-workspace:#528`, botiverse/slock
 * `#19378`/`#19414` `LatestMessageReplies`).
 * Shown only while [parentMessageId] still equals the row's `lastMessageId`.
 */
@Serializable
data class LatestMessageReplies(
    val parentMessageId: MessageId,
    /** Thread storage channel id (a joint channel names its server's local projection). */
    val threadChannelId: ChannelId? = null,
    /** Timeline count (people-visible replies), read up to [ACTIVITY_REPLY_LINE_COUNT_CAP]. */
    val count: Int,
    /** Up to [ACTIVITY_REPLY_LINE_REPLIERS_SHOWN] distinct senders of the newest replies, newest first. */
    val repliers: List<LatestMessageReplierRef>,
    val latest: LatestMessageReplySummary,
    /** True when the latest reply is someone else's and newer than the viewer's channel & thread reads. */
    val unread: Boolean,
    /** Optional reply before [latest] with its own unread flag (present when tiers flag is on server-side or populated live). */
    val previous: LatestMessagePreviousReply? = null,
)

/**
 * Session-local live reply-line state owned by [SharedActivityStore] (matching web
 * `packages/web/src/store/activityLatestReplies.ts`): kept beside rows keyed by `parentMessageId`
 * so a stale served row without `latestMessageReplies` never drops a live reply, and cleared on
 * server switch or sign-out.
 */
data class ActivityLatestRepliesState(
    val liveByParentMessageId: Map<MessageId, LatestMessageReplies> = emptyMap(),
    val seenAtEpochMillisByParentMessageId: Map<MessageId, Long> = emptyMap(),
    val hiddenForMeMessageIds: Set<MessageId> = emptySet(),
) {
    /** Marks the replies under [parentMessageId] seen up to [latestCreatedAt] (server timestamp). */
    fun markSeen(parentMessageId: MessageId, latestCreatedAt: String): ActivityLatestRepliesState {
        val at = parseRaftTimestampEpochMillisOrNull(latestCreatedAt) ?: return this
        val previous = seenAtEpochMillisByParentMessageId[parentMessageId]
        if (previous != null && previous >= at) return this
        return copy(seenAtEpochMillisByParentMessageId = seenAtEpochMillisByParentMessageId + (parentMessageId to at))
    }

    /** Opening a channel/DM row settles its currently shown replies for this session. */
    fun markSeenForRow(row: InboxItem): ActivityLatestRepliesState {
        if (!row.isChannelOrDmActivityRow()) return this
        val parentId = row.lastMessageId ?: return this
        val replies = shownLatestReplies(row, liveByParentMessageId[parentId]) ?: return this
        return markSeen(parentId, replies.latest.createdAt)
    }

    /** Reading a channel or a thread channel settles any matching channel/DM row's shown replies. */
    fun markSeenForChannel(items: List<InboxItem>, channelId: ChannelId): ActivityLatestRepliesState {
        var next = this
        for (item in items) {
            if (!item.isChannelOrDmActivityRow()) continue
            val parentId = item.lastMessageId ?: continue
            val replies = shownLatestReplies(item, next.liveByParentMessageId[parentId]) ?: continue
            if (item.channelId == channelId || replies.threadChannelId == channelId) {
                next = next.markSeen(parentId, replies.latest.createdAt)
            }
        }
        return next
    }

    /** Applies a live `thread:updated` frame to the channel/DM row whose `lastMessageId` matches. */
    fun applyThreadUpdated(
        items: List<InboxItem>,
        event: ThreadUpdated,
        unread: Boolean,
    ): ActivityLatestRepliesState {
        val row =
            items.firstOrNull { item ->
                item.isChannelOrDmActivityRow() && item.lastMessageId == event.parentMessageId
            } ?: return this
        val current = shownLatestReplies(row, liveByParentMessageId[event.parentMessageId])
        val next = repliesAfterThreadUpdated(current, event, unread) ?: return this
        return copy(liveByParentMessageId = liveByParentMessageId + (event.parentMessageId to next))
    }

    /** Retracting a shown latest or previous reply drops its words without waiting for a re-read (RFC 077). */
    fun applyMessageRetracted(items: List<InboxItem>, messageId: MessageId): ActivityLatestRepliesState {
        for (item in items) {
            if (!item.isChannelOrDmActivityRow()) continue
            val parentId = item.lastMessageId ?: continue
            val replies = shownLatestReplies(item, liveByParentMessageId[parentId]) ?: continue
            if (replies.latest.messageId == messageId && !replies.latest.retracted) {
                val updated = replies.copy(latest = replies.latest.copy(retracted = true, preview = ""))
                return copy(liveByParentMessageId = liveByParentMessageId + (parentId to updated))
            }
            val previous = replies.previous
            if (previous != null && previous.reply.messageId == messageId && !previous.reply.retracted) {
                val updated = replies.copy(previous = previous.copy(reply = previous.reply.copy(retracted = true, preview = "")))
                return copy(liveByParentMessageId = liveByParentMessageId + (parentId to updated))
            }
        }
        return this
    }

    /** Tracks a reply message deleted-for-me so its preview and sender hide immediately. */
    fun applyMessageHiddenForMe(messageId: MessageId): ActivityLatestRepliesState {
        if (messageId in hiddenForMeMessageIds) return this
        return copy(hiddenForMeMessageIds = hiddenForMeMessageIds + messageId)
    }
}

private fun InboxItem.isChannelOrDmActivityRow(): Boolean =
    kind == InboxItemKind.Channel || kind == InboxItemKind.DirectMessage

private fun newerLatestReplies(
    served: LatestMessageReplies,
    live: LatestMessageReplies,
): LatestMessageReplies {
    val servedAt = parseRaftTimestampEpochMillisOrNull(served.latest.createdAt)
    val liveAt = parseRaftTimestampEpochMillisOrNull(live.latest.createdAt)
    if (servedAt != null && liveAt != null && servedAt != liveAt) {
        return if (servedAt > liveAt) served else live
    }
    val mergedPrevious =
        when {
            served.previous != null ->
                if (
                    live.previous?.reply?.messageId == served.previous.reply.messageId &&
                        live.previous.reply.retracted &&
                        !served.previous.reply.retracted
                ) {
                    served.previous.copy(reply = live.previous.reply)
                } else {
                    served.previous
                }
            else -> live.previous
        }
    return served.copy(
        count = maxOf(served.count, live.count),
        latest = if (live.latest.retracted && !served.latest.retracted) live.latest else served.latest,
        previous = mergedPrevious,
    )
}

/**
 * The replies a channel or DM row shows: the newer of the served field and the session's live copy,
 * only while `parentMessageId` matches the row's current `lastMessageId`.
 */
fun shownLatestReplies(
    row: InboxItem,
    live: LatestMessageReplies?,
): LatestMessageReplies? {
    if (!row.isChannelOrDmActivityRow()) return null
    val lastId = row.lastMessageId ?: return null
    val served = row.latestMessageReplies?.takeIf { it.parentMessageId == lastId }
    val kept = live?.takeIf { it.parentMessageId == lastId }
    return when {
        served != null && kept != null -> newerLatestReplies(served, kept)
        else -> served ?: kept
    }
}

/** One reply's bold/unread state (latest or previous tier): true when unread and newer than [seenAtEpochMillis]. */
fun replyUnread(
    unread: Boolean,
    createdAt: String,
    seenAtEpochMillis: Long?,
): Boolean {
    if (!unread) return false
    if (seenAtEpochMillis == null) return true
    val replyAt = parseRaftTimestampEpochMillisOrNull(createdAt) ?: return true
    return replyAt > seenAtEpochMillis
}

/** Bold/unread state: true when replies are unread and newer than the session's seen watermark. */
fun latestRepliesUnread(
    replies: LatestMessageReplies,
    seenAtEpochMillis: Long?,
): Boolean = replyUnread(replies.unread, replies.latest.createdAt, seenAtEpochMillis)

/**
 * Pure transition for a `thread:updated` frame (matching web `repliesAfterFrame` in
 * `packages/web/src/store/activityLatestReplies.ts`):
 * - System / unnamed replies only advance [LatestMessageReplies.count] on an already-shown line.
 * - Replies older than the currently shown reply are ignored.
 * - Retractions and count updates on the same latest reply message update in place.
 * - Newer named replies prepend their sender to [LatestMessageReplies.repliers] (deduped, max 3).
 */
fun repliesAfterThreadUpdated(
    current: LatestMessageReplies?,
    event: ThreadUpdated,
    unread: Boolean,
): LatestMessageReplies? {
    val reply = event.latestReply
    val senderId = reply?.senderId?.trim().orEmpty()
    val senderType = reply?.let { LatestMessageReplierType.fromWireOrNull(it.senderType) }
    val named =
        reply != null &&
            event.latestReplyMessageType != MessageType.System &&
            senderId.isNotEmpty() &&
            senderId != "system" &&
            senderType != null
    if (!named) {
        if (current == null || event.replyCount == current.count) return null
        return current.copy(count = event.replyCount)
    }
    val replyMessageId = MessageId(reply.messageId)
    val retracted = event.latestReplyRetracted
    if (current?.latest?.messageId == replyMessageId) {
        if (current.latest.retracted == retracted && current.count == event.replyCount) return null
        return current.copy(
            count = event.replyCount,
            latest = current.latest.copy(
                retracted = retracted,
                preview = if (retracted) "" else current.latest.preview,
            ),
        )
    }
    // A frame for the reply before the latest (e.g. retracted) updates it in place and leaves latest alone.
    val currentPrevious = current?.previous
    if (currentPrevious != null && currentPrevious.reply.messageId == replyMessageId) {
        if (currentPrevious.reply.retracted == retracted && current.count == event.replyCount) return null
        return current.copy(
            count = event.replyCount,
            previous = currentPrevious.copy(
                reply = currentPrevious.reply.copy(
                    retracted = retracted,
                    preview = if (retracted) "" else currentPrevious.reply.preview,
                ),
            ),
        )
    }
    val createdAt =
        reply.createdAt.trim().takeIf { it.isNotEmpty() }
            ?: event.lastReplyAt?.trim()?.takeIf { it.isNotEmpty() }
            ?: return null
    if (current != null) {
        val incomingMs = parseRaftTimestampEpochMillisOrNull(createdAt)
        val currentMs = parseRaftTimestampEpochMillisOrNull(current.latest.createdAt)
        if (incomingMs != null && currentMs != null && incomingMs < currentMs) return null
    }
    val repliers =
        buildList(ACTIVITY_REPLY_LINE_REPLIERS_SHOWN) {
            add(LatestMessageReplierRef(id = senderId, type = senderType))
            current?.repliers.orEmpty().forEach { existing ->
                if (size < ACTIVITY_REPLY_LINE_REPLIERS_SHOWN && (existing.id != senderId || existing.type != senderType)) {
                    add(existing)
                }
            }
        }
    val senderName =
        reply.senderDisplayName?.trim()?.takeIf { it.isNotEmpty() }
            ?: reply.senderName.trim().takeIf { it.isNotEmpty() }
    return LatestMessageReplies(
        parentMessageId = event.parentMessageId,
        threadChannelId = current?.threadChannelId ?: event.threadChannelId,
        count = maxOf(event.replyCount, 1),
        repliers = repliers,
        latest = LatestMessageReplySummary(
            messageId = replyMessageId,
            senderType = senderType,
            senderId = senderId,
            senderName = senderName,
            preview = if (retracted) "" else reply.content,
            createdAt = createdAt,
            retracted = retracted,
        ),
        unread = unread,
        previous = current?.let { LatestMessagePreviousReply(reply = it.latest, unread = it.unread) },
    )
}
