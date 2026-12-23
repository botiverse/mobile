package build.raft.app.home

import build.raft.app.RaftTaskConversationChannelKind
import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.data.ActivityReplyThreadPrewarmKey
import build.raft.app.data.ActivityReplyThreadPrewarmMarker
import build.raft.app.data.InboxItem
import build.raft.app.data.isTaskConversation
import build.raft.app.model.InboxItemKind
import build.raft.app.resolveInboxAnchorMessageId

/**
 * #proj-mobile:#743: at most this many rows of the viewport are warmed (the topmost ones), so a tall
 * window does not queue a page of requests. The store loads two of them at a time.
 */
internal const val ActivityVisiblePrewarmCap = 12

/** The first [cap] visible rows (in display order) as prewarm markers. */
internal fun activityVisiblePrewarmMarkers(
    visibleItems: List<InboxItem>,
    serverId: String,
    cap: Int = ActivityVisiblePrewarmCap,
): List<ActivityReplyThreadPrewarmMarker> =
    visibleItems
        .asSequence()
        .mapNotNull { item -> item.toActivityPrewarmMarker(serverId) }
        .distinctBy { marker -> marker.key }
        .take(cap.coerceAtLeast(0))
        .toList()

/** What an open of this row loads first, read or unread; null for a row that opens no conversation. */
internal fun InboxItem.toActivityPrewarmMarker(serverId: String): ActivityReplyThreadPrewarmMarker? =
    toReplyThreadPrewarmMarker(serverId) ?: toConversationPrewarmMarker(serverId)

/**
 * artin #111: a channel / DM / task conversation row's prewarm marker: the conversation's own channel id
 * and the exact message the row opens at ([resolveInboxAnchorMessageId]), so the warmed `messages/context`
 * is the request the open itself would make. Reply threads and other kinds are not warmed here.
 */
internal fun InboxItem.toConversationPrewarmMarker(serverId: String): ActivityReplyThreadPrewarmMarker? {
    val surfaceKind =
        when {
            isTaskConversation -> RaftTaskConversationChannelKind
            kind == InboxItemKind.Channel -> RaftThreadSurfaceKind.Channel
            kind == InboxItemKind.DirectMessage -> RaftThreadSurfaceKind.DirectMessage
            else -> return null
        }
    val conversationId = if (isTaskConversation) threadChannelId?.value else channelId.value
    val normalizedServerId = serverId.trim().takeIf { it.isNotBlank() } ?: return null
    val normalizedChannelId = conversationId?.trim()?.takeIf { it.isNotBlank() } ?: return null
    val anchor = resolveInboxAnchorMessageId()?.value?.trim()?.takeIf { it.isNotBlank() } ?: return null
    return ActivityReplyThreadPrewarmMarker(
        key =
            ActivityReplyThreadPrewarmKey(
                serverId = normalizedServerId,
                parentChannelId = "",
                parentMessageId = "",
                threadChannelId = normalizedChannelId,
                conversationSurfaceKind = surfaceKind,
                anchorMessageId = anchor,
            )
    )
}

internal fun InboxItem.toReplyThreadPrewarmMarker(serverId: String): ActivityReplyThreadPrewarmMarker? {
    if (kind != InboxItemKind.Thread || isTaskConversation) return null
    val normalizedServerId = serverId.trim().takeIf { it.isNotBlank() } ?: return null
    val normalizedParentChannelId = parentChannelId?.value?.trim()?.takeIf { it.isNotBlank() } ?: return null
    val normalizedParentMessageId = parentMessageId?.value?.trim()?.takeIf { it.isNotBlank() } ?: return null
    val normalizedThreadChannelId = threadChannelId?.value?.trim()?.takeIf { it.isNotBlank() } ?: return null
    if (normalizedThreadChannelId == normalizedParentChannelId) return null
    return ActivityReplyThreadPrewarmMarker(
        key =
            ActivityReplyThreadPrewarmKey(
                serverId = normalizedServerId,
                parentChannelId = normalizedParentChannelId,
                parentMessageId = normalizedParentMessageId,
                threadChannelId = normalizedThreadChannelId
            )
    )
}
