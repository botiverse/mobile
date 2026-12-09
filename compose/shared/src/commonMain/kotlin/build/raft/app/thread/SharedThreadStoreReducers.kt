package build.raft.app.thread

import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.ThreadRouteIdentity
import build.raft.app.data.RaftAgentLounge
import build.raft.app.data.RaftAgentLounges
import build.raft.app.data.SharedHomeContentState
import build.raft.app.data.SharedHomeState
import build.raft.app.messages
import build.raft.app.model.ConversationKind
import build.raft.app.model.ConversationPermissions
import build.raft.app.model.MessageId
import build.raft.app.model.ThreadUpdated
import build.raft.app.present
import build.raft.app.resolveThreadRouteIdentity
import build.raft.app.thread.resolveThreadRouteIdentity

// Pure payload/value transforms used by [SharedThreadStore]: no store state, no logging, no effects.

internal fun RaftThreadScreenPayload.realtimeGapRouteIdentity(): ThreadRouteIdentity =
    resolveThreadRouteIdentity()

/**
 * Classifies the reply-thread parent write authority after an access
 * resolution pass. Non-reply surfaces never carry parent authority.
 */
internal fun resolveReplyParentAuthorityStatus(
    accessResolution: ThreadAccessResolution,
    payload: RaftThreadScreenPayload,
    candidate: ConversationAccessCandidate?,
): ReplyParentAuthorityStatus {
    if (payload.surfaceKind != RaftThreadSurfaceKind.ReplyThread) {
        return ReplyParentAuthorityStatus.Writable
    }
    return when {
        accessResolution == ThreadAccessResolution.NoPermission ||
            accessResolution == ThreadAccessResolution.Error ->
            ReplyParentAuthorityStatus.Denied
        candidate != null && payload.acceptsInitialConversationAccessCandidate(candidate) ->
            if (payload.joined && payload.canSend) {
                ReplyParentAuthorityStatus.Writable
            } else {
                ReplyParentAuthorityStatus.Denied
            }
        else ->
            // This classification only runs from the apply pass, which by
            // definition completes the initial home access lookup.
            if (payload.hasReadableCanonicalReplyContent()) {
                ReplyParentAuthorityStatus.Unknown
            } else {
                ReplyParentAuthorityStatus.Resolving
            }
    }
}

internal fun RaftThreadScreenPayload.loadedReplyTimelineCount(): Int =
    if (surfaceKind == RaftThreadSurfaceKind.ReplyThread) {
        val parentId = originParentMessageId?.takeIf { it.isNotBlank() }
        messages.count { message -> message.id != parentId }
    } else {
        messages.size
    }

internal fun RaftThreadScreenPayload.knownReplyCountFor(
    event: ThreadUpdated,
    activeReplyParentMessageId: MessageId?
): Int? {
    val parentIds =
        listOfNotNull(
            originParentMessageId?.takeIf { it.isNotBlank() },
            parentMessageId?.takeIf { it.isNotBlank() },
            activeReplyParentMessageId?.value,
            event.parentMessageId.value
        ).toSet()
    return (listOfNotNull(originMessage) + messages)
        .filter { message -> message.id in parentIds }
        .map { message -> message.replyCount }
        .maxOrNull()
}

/**
 * The conversation [event]'s parent message lives in: the one its reply-window envelope names
 * (server `parentMsgForThread.channelId`), else this page's parent conversation when the page is
 * that parent's reply thread. Null when neither says.
 */
internal fun RaftThreadScreenPayload.threadUpdatedParentChannelId(event: ThreadUpdated): String? {
    event.syncCoreReplyWindow?.parentScopeId?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
    if (surfaceKind != RaftThreadSurfaceKind.ReplyThread) return null
    val pageParentMessageId =
        parentMessageId?.takeIf { it.isNotBlank() } ?: originParentMessageId?.takeIf { it.isNotBlank() }
    return parentChannelId?.takeIf { it.isNotBlank() && pageParentMessageId == event.parentMessageId.value }
}

/** The thread parents loaded in [payload] when it is a channel's timeline, else none. */
internal fun loadedChannelThreadParents(payload: RaftThreadScreenPayload): Map<String, ThreadUnreadThreadParent> {
    val routeIdentity = payload.resolveThreadRouteIdentity()
    val channelId =
        routeIdentity.timelineChannelId?.takeIf { routeIdentity.surfaceKind == RaftThreadSurfaceKind.Channel }
            ?: return emptyMap()
    return payload.messages.toLoadedThreadParents(channelId)
}

internal fun ThreadAccessResolution.refusesReferenceTarget(): Boolean =
    this == ThreadAccessResolution.NoPermission || this == ThreadAccessResolution.Error

/**
 * Projects a reply thread's parent directory row from [homeState] into an
 * [SharedThreadIntent.ApplyParentDirectoryHint]. Only a Home snapshot belonging to
 * [expectedServerId] (when known) may attest parent membership or absence, preventing a
 * cross-server or pre-refresh snapshot from downgrading a writable reply thread or marking
 * its parent deleted.
 */
internal fun resolveReplyParentDirectoryHint(
    payload: RaftThreadScreenPayload,
    homeState: SharedHomeState,
    expectedServerId: String?,
    loungeLookup: (serverId: String?, parentChannelId: String) -> RaftAgentLounge? = { serverId, parentId ->
        serverId?.let { RaftAgentLounges.lounge(it, parentId) } ?: RaftAgentLounges.loungeAnyServer(parentId)
    },
): SharedThreadIntent.ApplyParentDirectoryHint? {
    if (payload.surfaceKind != RaftThreadSurfaceKind.ReplyThread) return null
    val parentChannelId = payload.parentChannelId?.takeIf { it.isNotBlank() } ?: return null
    val parentMessageId =
        payload.parentMessageId?.takeIf { it.isNotBlank() }
            ?: payload.originParentMessageId?.takeIf { it.isNotBlank() }
            ?: return null
    val normalizedServerId = expectedServerId?.trim()?.takeIf { it.isNotEmpty() }
    val homeContent =
        if (normalizedServerId != null) {
            (homeState.content as? SharedHomeContentState.Content)?.takeIf { content ->
                content.baseSnapshot.server.id.value == normalizedServerId
            }
        } else {
            null
        }
    val snapshot = homeContent?.baseSnapshot
    val parentRow =
        snapshot?.channels?.firstOrNull { it.channelId?.value == parentChannelId }
            ?: snapshot?.directMessages?.firstOrNull { it.channelId?.value == parentChannelId }
    val parentLounge = if (parentRow == null) loungeLookup(normalizedServerId, parentChannelId) else null
    if (parentLounge != null) {
        return SharedThreadIntent.ApplyParentDirectoryHint(
            parentChannelId = parentChannelId,
            parentMessageId = parentMessageId,
            present = true,
            joined = parentLounge.postable,
            canSend = parentLounge.postable,
            authoritative = true,
        )
    }
    return SharedThreadIntent.ApplyParentDirectoryHint(
        parentChannelId = parentChannelId,
        parentMessageId = parentMessageId,
        present = parentRow != null,
        joined = parentRow?.joined == true,
        canSend = parentRow?.permissions?.canSend == true && parentRow.archived == false,
        // Only a live network snapshot for this server (not the durable identity cache,
        // and not one still awaiting refresh) may attest that a missing or unjoined parent row
        // is authoritative.
        authoritative =
            homeContent != null &&
                !homeContent.isDurableIdentityCache &&
                !homeContent.needsNetworkRefresh,
    )
}

internal data class InitialReplyParentAccessSeed(
    val payload: RaftThreadScreenPayload,
    val candidate: ConversationAccessCandidate,
    val writeActionsEnabled: Boolean,
)

/**
 * Synchronously seeds optimistic writable access on Frame 1 (or the first durable commit) for a
 * reply thread when the caller already holds a positive parent-directory hint for the verified
 * active server. Eliminates the Frame-1 `Loading` -> Frame-2 `Resolved` composer mount and
 * full-thread recomposition cascade while keeping `canonicalAccessResolved = false` so the
 * canonical refresh still enforces `NoPermission` / membership downgrades.
 */
internal fun resolveInitialReplyParentAccessSeed(
    visiblePayload: RaftThreadScreenPayload,
    routeIdentity: ThreadRouteIdentity,
    hint: SharedThreadIntent.ApplyParentDirectoryHint?,
    hintServerId: String?,
    sessionServerId: String?,
): InitialReplyParentAccessSeed? {
    if (routeIdentity.surfaceKind != RaftThreadSurfaceKind.ReplyThread) return null
    if (visiblePayload.surfaceKind != RaftThreadSurfaceKind.ReplyThread) return null
    if (visiblePayload.channelArchived) return null
    if (visiblePayload.status !in ThreadResolvedContentStatuses) return null
    if (hint == null || !hint.present || !hint.joined || !hint.canSend) return null
    val normalizedSessionServerId = sessionServerId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val normalizedHintServerId = hintServerId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (normalizedSessionServerId != normalizedHintServerId) return null
    val parentChannelId = visiblePayload.parentChannelId?.takeIf { it.isNotBlank() } ?: return null
    if (parentChannelId != hint.parentChannelId) return null
    val parentMessageId =
        visiblePayload.parentMessageId?.takeIf { it.isNotBlank() }
            ?: visiblePayload.originParentMessageId?.takeIf { it.isNotBlank() }
            ?: return null
    if (parentMessageId != hint.parentMessageId) return null
    if (routeIdentity.parentKey != "$parentChannelId:$parentMessageId") return null
    val conversationKind = routeIdentity.parentConversationKind ?: ConversationKind.Channel
    val candidate =
        ConversationAccessCandidate(
            ids = setOf(parentChannelId),
            conversationKind = conversationKind,
            surfaceKind = "channel",
            joined = hint.joined,
            archived = false,
            permissions =
                ConversationPermissions(
                    canRead = true,
                    canSend = hint.canSend,
                    canAttach = hint.canSend,
                    canCreateTask = hint.canSend,
                ),
        )
    if (!visiblePayload.acceptsInitialConversationAccessCandidate(candidate)) return null
    val projected =
        visiblePayload
            .withInitialHomeConversationAccessFallbackUnlessCanonical(
                canonicalAccessResolved = false,
                candidate = candidate,
            )
            .withTerminalAccessWriteAuthorityClosed(ThreadAccessResolution.Resolved)
    val writeActions =
        projected.hasWriteAuthorityForAccess(
            accessResolution = ThreadAccessResolution.Resolved,
            homeLookupComplete = true,
            homeAccessCandidate = candidate,
        )
    if (!writeActions) return null
    return InitialReplyParentAccessSeed(
        payload = projected,
        candidate = candidate,
        writeActionsEnabled = true,
    )
}

/**
 * A Channel / DM's own Home row, read from the live Home of [serverId] as its page is created: the
 * write authority its first frame is seeded with ([resolveInitialConversationAccessSeed]).
 */
internal data class InitialConversationAccessHint(
    val candidate: ConversationAccessCandidate,
    val serverId: String,
)

/**
 * The positive own-row hint a Channel / DM page starts with, from [homeState] only when it is the
 * live, network-backed Home of [expectedServerId] (never the durable identity cache restored before
 * the first Home request, never another server's Home), and only when that row is joined, can send
 * and is not archived. Reply threads ([resolveReplyParentDirectoryHint]) and task conversations
 * (their authority is the parent's row) have their own paths; null for them.
 */
internal fun resolveInitialConversationAccessHint(
    payload: RaftThreadScreenPayload,
    homeState: SharedHomeState,
    expectedServerId: String?,
): InitialConversationAccessHint? {
    if (!payload.isOwnRowAccessSurface()) return null
    val serverId = expectedServerId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val home =
        (homeState.content as? SharedHomeContentState.Content)
            ?.takeIf { content ->
                content.baseSnapshot.server.id.value == serverId &&
                    !content.isDurableIdentityCache &&
                    !content.needsNetworkRefresh
            }
            ?: return null
    val candidate = homeConversationAccessCandidate(payload, home.baseSnapshot) ?: return null
    if (!candidate.joined || !candidate.permissions.canSend || candidate.archived) return null
    return InitialConversationAccessHint(candidate = candidate, serverId = serverId)
}

/**
 * [resolveInitialReplyParentAccessSeed] for a Channel / DM opened with a positive own-row [hint]
 * (#proj-mobile:#603): its first content frame (memory or durable) commits with the write authority
 * the initial Home lookup would grant a moment later, so the composer and the route's write actions
 * mount with that frame instead of in a second commit while the page slides in. Same guards as the
 * reply seed: the verified active server, renderable content, `canonicalAccessResolved = false`
 * (the canonical refresh still applies NoPermission and membership changes).
 */
internal fun resolveInitialConversationAccessSeed(
    visiblePayload: RaftThreadScreenPayload,
    routeIdentity: ThreadRouteIdentity,
    hint: InitialConversationAccessHint?,
    sessionServerId: String?,
): InitialReplyParentAccessSeed? {
    if (hint == null) return null
    if (routeIdentity.surfaceKind != visiblePayload.surfaceKind) return null
    if (!visiblePayload.isOwnRowAccessSurface()) return null
    if (visiblePayload.channelArchived) return null
    if (visiblePayload.status !in ThreadResolvedContentStatuses) return null
    val candidate = hint.candidate
    if (!candidate.joined || !candidate.permissions.canSend || candidate.archived) return null
    val normalizedSessionServerId = sessionServerId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (normalizedSessionServerId != hint.serverId.trim()) return null
    if (!visiblePayload.acceptsInitialConversationAccessCandidate(candidate)) return null
    val projected =
        visiblePayload
            .withInitialHomeConversationAccessFallbackUnlessCanonical(
                canonicalAccessResolved = false,
                candidate = candidate,
            )
            .withTerminalAccessWriteAuthorityClosed(ThreadAccessResolution.Resolved)
    val writeActions =
        projected.hasWriteAuthorityForAccess(
            accessResolution = ThreadAccessResolution.Resolved,
            homeLookupComplete = true,
            homeAccessCandidate = candidate,
        )
    if (!writeActions) return null
    return InitialReplyParentAccessSeed(
        payload = projected,
        candidate = candidate,
        writeActionsEnabled = true,
    )
}

/** A Channel or DM page: its write authority is its own Home row (not a parent's). */
private fun RaftThreadScreenPayload.isOwnRowAccessSurface(): Boolean =
    (surfaceKind == RaftThreadSurfaceKind.Channel || surfaceKind == RaftThreadSurfaceKind.DirectMessage) &&
        !isTaskConversationSurface()

/**
 * Keeps [existingCandidate] synchronized when the user explicitly joins or leaves [channelId]
 * from this page so a subsequent [SharedThreadIntent.Refresh] cannot re-apply a stale pre-join
 * `joined = false` candidate onto a reply thread or task conversation.
 */
internal fun updatedMembershipAccessCandidate(
    payload: RaftThreadScreenPayload,
    existingCandidate: ConversationAccessCandidate?,
    channelId: String,
    joined: Boolean,
): ConversationAccessCandidate? {
    if (existingCandidate != null && channelId in existingCandidate.ids) {
        val writable = joined && !existingCandidate.archived
        return existingCandidate.copy(
            joined = joined,
            permissions =
                existingCandidate.permissions.copy(
                    canSend = writable,
                    canAttach = writable,
                    canCreateTask = writable && !payload.isTaskConversationSurface(),
                ),
        )
    }
    if (payload.surfaceKind == RaftThreadSurfaceKind.ReplyThread && payload.parentChannelId == channelId) {
        val conversationKind = payload.resolveThreadRouteIdentity().parentConversationKind ?: ConversationKind.Channel
        val archived = payload.channelArchived
        val writable = joined && !archived
        val synthesized =
            ConversationAccessCandidate(
                ids = setOf(channelId),
                conversationKind = conversationKind,
                surfaceKind = "channel",
                joined = joined,
                archived = archived,
                permissions =
                    ConversationPermissions(
                        canRead = true,
                        canSend = writable,
                        canAttach = writable,
                        canCreateTask = writable,
                    ),
            )
        if (payload.acceptsInitialConversationAccessCandidate(synthesized)) {
            return synthesized
        }
    }
    return existingCandidate
}
