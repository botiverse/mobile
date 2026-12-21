package build.raft.app.shell

import build.raft.app.data.HomeChannelRow
import build.raft.app.data.HomeDirectMessageRow
import build.raft.app.data.HomeSnapshot
import build.raft.app.data.SharedHomeContentState
import build.raft.app.data.SharedHomeState
import build.raft.app.model.ConversationKind

// Wide-rail Chat attention unread rule (web `packages/web/src/utils/chatAttentionUnread.ts`,
// `packages/web/src/utils/channelUnreadIndicator.ts`, and `LeftRail.tsx` `hasChatUnread`,
// botiverse/slock @ d9045a0a8abc38662a198e265e663fa10eccb9a1):
// - Joined public channels, private channels, joint channels, and unmuted DMs with unread > 0 light Chat.
// - Unjoined public channels keep their gray row-level indicator and never light Chat.
// - Muted joined channels light Chat only when they also carry a mention of the viewer AND unread > 0.
// - Muted DMs stay quiet and never light Chat, even when mentioned.
// - Agent Lounges are kept apart from `channels` and `dmChannels` on web and do not light Chat here.

/**
 * Whether [this] channel row is a public channel (`type == "channel"` or omitted on older wire data,
 * and not private/joint). Only unjoined public channels are skipped by Chat attention.
 */
internal fun HomeChannelRow.isPublicChatAttentionChannel(): Boolean {
    if (kind == ConversationKind.Joint) return false
    val normalizedType = channelType?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
    return normalizedType == null || normalizedType == "channel"
}

/**
 * Whether [this] channel row lights the wide rail's Chat attention dot (web
 * `selectChatAttentionChannelIds` + `hasChatAttentionUnread`).
 */
internal fun HomeChannelRow.lightsChatAttentionUnread(): Boolean {
    if (archived) return false
    if (!loungeAgentId.isNullOrBlank()) return false
    if (isPublicChatAttentionChannel() && !joined) return false
    if (unreadCount <= 0) return false
    // Exact mirror of web `shouldShowActivityMutedIcon({ activityMuted, joined })`:
    // a muted joined channel's plain unread stays quiet and lights Chat only with `@you`.
    return if (activityMuted && joined) mentionCount > 0 else true
}

/**
 * Whether [this] DM row lights the wide rail's Chat attention dot: any non-archived, unmuted DM
 * with unread > 0. A muted DM never lights Chat, even if it mentions the viewer.
 */
internal fun HomeDirectMessageRow.lightsChatAttentionUnread(): Boolean =
    !archived && !activityMuted && unreadCount > 0

/**
 * Whether this server's Home snapshot has any eligible unread conversation for the wide rail's Chat
 * attention dot, using only the already-loaded Home list data (zero extra network requests).
 */
internal fun HomeSnapshot.hasChatAttentionUnread(): Boolean =
    channels.any { it.lightsChatAttentionUnread() } ||
        directMessages.any { it.lightsChatAttentionUnread() }

/**
 * Projects [SharedHomeState] to the boolean Chat attention state for [serverId]. Returns `false`
 * when [serverId] is missing, Home has no content snapshot, or the snapshot belongs to another
 * server during a server switch.
 */
internal fun SharedHomeState.hasChatAttentionUnreadFor(serverId: String?): Boolean {
    val expectedServerId = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    val current = content as? SharedHomeContentState.Content ?: return false
    if (current.snapshot.server.id.value != expectedServerId) return false
    return current.snapshot.hasChatAttentionUnread()
}
