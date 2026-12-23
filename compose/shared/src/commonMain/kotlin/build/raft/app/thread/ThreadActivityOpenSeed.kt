package build.raft.app.thread

import build.raft.app.RaftTaskConversationChannelKind
import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.ThreadRouteIdentity
import build.raft.app.data.InboxItem
import build.raft.app.model.InboxItemKind
import build.raft.app.data.SharedActivityState
import build.raft.app.messages
import build.raft.app.model.MemberKind
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import build.raft.app.network.sync.ReplyPreview
import build.raft.app.resolve
import build.raft.app.resolveThreadRouteIdentity
import build.raft.app.thread.resolveThreadRouteIdentity
import build.raft.app.toRaftAvatarLabel

/**
 * What the Activity list already knows, read by the thread page when it opens (artin 10-23: "Activity
 * has the data, the page I tap into shows none of it").
 *
 * This is a candidate snapshot, not a route payload: the route still carries only identity and intent
 * (AGENTS.md, Route / PageData MVI Contract Rule). The thread store looks the conversation up here by
 * its own route identity, keeps only rows of the same owner (server + signed-in user) and the same
 * message stream, and shows those messages until the canonical load replaces them.
 */
internal data class ThreadActivityOpenSeedSource(
    val ownerServerId: String?,
    val ownerUserId: String?,
    val items: List<InboxItem>,
    /** Activity's own sender names by member id (what its rows show), humans and agents alike. */
    val senderNames: Map<String, String> = emptyMap(),
)

internal fun SharedActivityState.toThreadActivityOpenSeedSource(): ThreadActivityOpenSeedSource =
    ThreadActivityOpenSeedSource(
        ownerServerId = ownerServerId ?: snapshot?.server?.id?.value,
        ownerUserId = ownerUserId,
        items = (listOfNotNull(snapshot) + filterSnapshots.values).flatMap { it.items },
        senderNames = senderProfiles.mapValues { (_, profile) -> profile.displayName },
    )

/**
 * The messages Activity holds for exactly the conversation [routeIdentity] names, oldest first, or
 * empty. Every row kind is covered: a channel, DM (people or agents) or mention row gives its latest
 * message; a thread row gives its latest replies window and its latest reply. Rows of another server or
 * user, another stream, or a route that has no resolved stream yet give nothing.
 */
internal fun threadActivityOpenSeedMessages(
    source: ThreadActivityOpenSeedSource,
    routeIdentity: ThreadRouteIdentity,
    serverId: String,
    principalId: String,
    memberNames: Map<String, String> = emptyMap(),
): List<RaftThreadMessageItem> {
    if (serverId.isBlank() || source.ownerServerId != serverId) return emptyList()
    if (source.ownerUserId != null && source.ownerUserId != principalId) return emptyList()
    val stream = routeIdentity.timelineChannelId ?: return emptyList()
    if (!routeIdentity.canRenderTimelineCandidates) return emptyList()
    val byId = LinkedHashMap<String, RaftThreadMessageItem>()
    val names = ActivitySeedNames(memberNames = memberNames, activityNames = source.senderNames)
    source.items
        .filter { item -> item.activitySeedStreamId(routeIdentity) == stream }
        .forEach { item ->
            item.activitySeedMessages(principalId, names).forEach { message ->
                val existing = byId[message.id]
                byId[message.id] = if (existing == null) message else activitySeedPreferred(existing, message)
            }
        }
    return byId.values.toList().sortedByThreadTimeline()
}

/**
 * Two seeded copies of the same message: a full body always wins over a cut preview (a cut copy never
 * beats a whole one, whichever carries the server seq); between copies equally cut or whole, a reply
 * window entry with the server seq wins over a row-derived copy. The winner keeps the other's seq when
 * it has none, so the timeline still orders it by the server.
 */
internal fun activitySeedPreferred(
    existing: RaftThreadMessageItem,
    candidate: RaftThreadMessageItem,
): RaftThreadMessageItem {
    val (winner, loser) =
        when {
            existing.activityPreviewTruncated != candidate.activityPreviewTruncated ->
                if (existing.activityPreviewTruncated) candidate to existing else existing to candidate
            existing.seq == null && candidate.seq != null -> candidate to existing
            else -> existing to candidate
        }
    return if (winner.seq == null && loser.seq != null) winner.copy(seq = loser.seq) else winner
}

/**
 * artin 10-26 / dm:@artin:#181: a seed message from Activity (cut preview or short stand-in lacking
 * structured `actionMetadata`/card fields) takes the full canonical copy of the same message when
 * this device already holds one. [localMessages] are the open path's other candidate frames (the
 * superseded memory copy, the durable last-known frame, a superseded canonical fetch), each already
 * matched to the route identity and owner; only a message with the same id is taken, and never
 * another cut stand-in.
 */
internal fun List<RaftThreadMessageItem>.withLocalFullMessages(
    localMessages: Collection<RaftThreadMessageItem>,
): List<RaftThreadMessageItem> {
    if (none { it.isActivityPreviewStandIn() } || localMessages.isEmpty()) return this
    val fullById =
        localMessages
            .filter { local ->
                !local.hasActivityCutBody() &&
                    (local.body.isNotBlank() || local.metadata.isNotEmpty() || local.forwardBundle != null || local.attachments.isNotEmpty())
            }
            .associateBy { it.id }
    return map { seed ->
        if (!seed.isActivityPreviewStandIn()) {
            seed
        } else {
            val local = fullById[seed.id]
            when {
                local == null -> seed
                !local.activityPreviewSeed -> local
                seed.hasActivityCutBody() -> local
                else -> seed
            }
        }
    }
}

/**
 * artin 11-12 / dm:@artin:#181: an Activity seed message (cut preview, or a short preview stand-in
 * that may be an action/message card's plain-text fallback) takes its canonical copy from a server
 * response even when that response is superseded and refetched because freshness moved during open.
 * Only Activity stand-ins are upgraded with the same message id from the same stream; nothing else
 * on the frame changes, and the refetched result still replaces the whole timeline.
 */
internal fun RaftThreadScreenPayload.withActivitySeedBodiesFrom(
    superseded: RaftThreadScreenPayload,
): RaftThreadScreenPayload {
    if (messages.none { it.isActivityPreviewStandIn() }) return this
    val stream = resolveThreadRouteIdentity().timelineChannelId ?: return this
    if (superseded.resolveThreadRouteIdentity().timelineChannelId != stream) return this
    val filled = messages.withLocalFullMessages(superseded.messages)
    return if (filled == messages) this else copy(messages = filled)
}

/** The server's preview ellipsis (`truncatePreview`, `historyLimitedPreview`). */
internal const val ActivityPreviewEllipsis = "…"

/** `inboxPolicyModel.truncatePreview(…, 140)`: the first 140 UTF-16 units, then "…". */
internal const val ActivityPreviewMaxLength = 140

/**
 * Whether an Activity row's preview is the server's cut of a longer message. The inbox row carries no
 * "truncated" field, so this reads the cut the server makes on every row (slock packages/server
 * `inboxPolicyModel.truncatePreview`): exactly 140 UTF-16 units plus "…" (both sides count UTF-16
 * units). The server's other cut, the 40-character glimpse of a message behind a plan's history
 * window (`historyPreview.historyLimitedPreview`), is not flagged: neither the row nor the inbox page
 * says a row is behind the window, and a real 40-character message ending in "…" (the client's own
 * realtime preview keeps the full body) must not get a loading indicator.
 */
internal fun activitySeedPreviewIsTruncated(preview: String): Boolean =
    preview.endsWith(ActivityPreviewEllipsis) &&
        preview.length == ActivityPreviewMaxLength + ActivityPreviewEllipsis.length

/**
 * Whether a thread summary reply preview is the server's cut of a longer reply. The app asks for cut
 * previews (`threadPreviewChars`, [build.raft.app.data.ThreadPreviewCharsQueryValue]); the server then marks each cut one
 * `truncated: true` and leaves whole ones unflagged (botiverse/slock #14921). Without the request a
 * preview is the reply's full content, so only the explicit flag counts: a whole reply that happens to
 * end in "…" is never mistaken for a cut.
 */
internal fun activitySeedReplyPreviewIsTruncated(truncated: Boolean?): Boolean = truncated == true

/**
 * Whether this message's body is only an Activity preview cut, loading or failed to load: the card
 * shows it as Markdown made safe to cut ([activityCutPreviewMarkdown]), with links and mentions that open
 * nothing, and offers no action that would copy, quote, translate or reuse the cut text as the message.
 */
internal fun RaftThreadMessageItem.hasActivityCutBody(): Boolean =
    activityPreviewTruncated || activityPreviewLoadFailed

/** Whether this item is an Activity preview stand-in that should be replaced as soon as a canonical copy is known. */
internal fun RaftThreadMessageItem.isActivityPreviewStandIn(): Boolean =
    activityPreviewSeed || hasActivityCutBody()

/**
 * Whether any message on this payload still holds a cut Activity preview that failed to hydrate
 * ([RaftThreadMessageItem.activityPreviewLoadFailed]).
 */
internal fun RaftThreadScreenPayload.hasFailedActivityPreview(): Boolean =
    messages.any { it.activityPreviewLoadFailed } || originMessage?.activityPreviewLoadFailed == true

/**
 * Whether any message on this payload holds a cut Activity preview currently waiting for its full
 * canonical body ([RaftThreadMessageItem.activityPreviewTruncated]).
 */
internal fun RaftThreadScreenPayload.hasTruncatedActivityPreview(): Boolean =
    messages.any { it.activityPreviewTruncated } || originMessage?.activityPreviewTruncated == true

/**
 * A cut seed message whose full copy did not arrive (the main load failed, or the page is offline):
 * no loading indicator that would spin forever; the card says the full message couldn't load instead,
 * and the cut text still offers nothing the message would.
 */
internal fun RaftThreadMessageItem.withActivityPreviewSettled(): RaftThreadMessageItem =
    if (activityPreviewTruncated) copy(activityPreviewTruncated = false, activityPreviewLoadFailed = true) else this

internal fun RaftThreadScreenPayload.withActivityPreviewsSettled(): RaftThreadScreenPayload {
    val nextOrigin = originMessage?.withActivityPreviewSettled()
    val hasTruncatedInMessages = messages.any { it.activityPreviewTruncated }
    if (!hasTruncatedInMessages && nextOrigin === originMessage) {
        return this
    }
    return copy(
        messages = if (hasTruncatedInMessages) messages.map { it.withActivityPreviewSettled() } else messages,
        originMessage = nextOrigin,
    )
}

/**
 * Re-arms failed cut Activity previews back into the loading state while a retry or foreground
 * reload fetches the canonical full body, still keeping [hasActivityCutBody] true until replaced.
 */
internal fun RaftThreadMessageItem.withActivityPreviewRetrying(): RaftThreadMessageItem =
    if (activityPreviewLoadFailed) copy(activityPreviewTruncated = true, activityPreviewLoadFailed = false) else this

internal fun RaftThreadScreenPayload.withActivityPreviewsRetrying(): RaftThreadScreenPayload {
    val nextOrigin = originMessage?.withActivityPreviewRetrying()
    val hasFailedInMessages = messages.any { it.activityPreviewLoadFailed }
    if (!hasFailedInMessages && nextOrigin === originMessage) {
        return this
    }
    return copy(
        messages = if (hasFailedInMessages) messages.map { it.withActivityPreviewRetrying() } else messages,
        originMessage = nextOrigin,
    )
}

/**
 * Adds the Activity messages to a first-frame candidate that is not canonical yet: nothing (the
 * loading frame), the durable last-known frame, or an older memory copy. The seed only fills what the
 * candidate lacks: a message already on the frame is kept as it is, and a seed message is added only
 * when it is newer than everything the frame holds. Paging stays closed on the seeded part
 * ([RaftThreadScreenPayload.durableLastKnown] marks it a stand-in), and the canonical load replaces the
 * whole timeline, so a seed message never doubles a canonical one.
 */
internal fun RaftThreadScreenPayload.withActivityOpenSeed(
    seed: List<RaftThreadMessageItem>,
): RaftThreadScreenPayload {
    if (seed.isEmpty()) return this
    val standInEmpty = messages.isEmpty() && (status == "loading" || status == "empty")
    if (standInEmpty) {
        return copy(
            status = "content",
            messages = seed,
            durableLastKnown = true,
            durableStandInSource = ThreadDurableStandInSource.ActivitySeedOnly,
            durableReachedOldest = false,
            canLoadMoreBefore = false,
            canLoadMoreAfter = false,
            olderMessagesStatus = "idle",
            newerMessagesStatus = "idle",
            errorCode = null,
        )
    }
    val seedById = seed.associateBy { it.id }
    var enrichedExisting = false
    val enrichedMessages =
        messages.map { existing ->
            val candidate = seedById[existing.id]
            if (candidate == null || !existing.activityPreviewSeed) {
                existing
            } else {
                val resolvedName =
                    existing.authorName.takeIf { it.isNotBlank() }
                        ?: candidate.authorName.takeIf { it.isNotBlank() }
                        ?: existing.authorName
                val resolvedHandle =
                    existing.authorHandle.takeIf { it.isNotBlank() }
                        ?: candidate.authorHandle.takeIf { it.isNotBlank() }
                        ?: resolvedName
                val resolvedAvatar =
                    existing.avatarWireValue?.takeIf { it.isNotBlank() }
                        ?: candidate.avatarWireValue?.takeIf { it.isNotBlank() }
                val resolvedKind =
                    if (existing.authorName.isBlank() && candidate.authorKind.isNotBlank()) {
                        candidate.authorKind
                    } else {
                        existing.authorKind
                    }
                val resolvedSeq = existing.seq ?: candidate.seq
                if (
                    resolvedName == existing.authorName &&
                    resolvedHandle == existing.authorHandle &&
                    resolvedAvatar == existing.avatarWireValue &&
                    resolvedKind == existing.authorKind &&
                    resolvedSeq == existing.seq
                ) {
                    existing
                } else {
                    enrichedExisting = true
                    existing.copy(
                        authorName = resolvedName,
                        authorHandle = resolvedHandle,
                        authorKind = resolvedKind,
                        avatarLabel = resolvedName.toRaftAvatarLabel(),
                        avatarWireValue = resolvedAvatar,
                        seq = resolvedSeq,
                    )
                }
            }
        }
    val knownIds = enrichedMessages.mapTo(mutableSetOf()) { it.id }
    val newestSeq = enrichedMessages.mapNotNull { it.seq }.maxOrNull()
    val newestCreatedAt = enrichedMessages.mapNotNull { it.createdAtEpochMillis }.maxOrNull()
    val newer =
        seed.filter { message ->
            message.id !in knownIds &&
                when {
                    message.seq != null && newestSeq != null -> message.seq > newestSeq
                    message.createdAtEpochMillis != null && newestCreatedAt != null ->
                        message.createdAtEpochMillis > newestCreatedAt
                    else -> false
                }
        }
    if (newer.isEmpty()) {
        return if (enrichedExisting) copy(messages = enrichedMessages.sortedByThreadTimeline()) else this
    }
    return copy(
        messages = (enrichedMessages + newer).sortedByThreadTimeline(),
        durableLastKnown = true,
        durableTailGapKnown = true,
        durableStandInSource =
            if (durableLastKnown && durableStandInSource == ThreadDurableStandInSource.ActivitySeedOnly) {
                ThreadDurableStandInSource.ActivitySeedOnly
            } else {
                ThreadDurableStandInSource.DurableWithAppendedSeed
            },
        canLoadMoreAfter = false,
    )
}

/**
 * The formatted task conversation header title (`#channel:#7 title`, or task title) that Activity
 * already holds for a task conversation route, or null when nothing matches or the owner changed.
 * Prevents task conversations opened from Activity from flashing generic "Channel" ("频道") while
 * `GET /api/tasks/channel/:parentChannelId` is still in flight (Hands 60eace4a).
 */
internal fun threadActivityOpenSeedTaskTitle(
    source: ThreadActivityOpenSeedSource,
    routeIdentity: ThreadRouteIdentity,
    serverId: String,
    principalId: String,
): String? {
    if (routeIdentity.channelKind != RaftTaskConversationChannelKind) return null
    if (serverId.isBlank() || source.ownerServerId != serverId) return null
    if (source.ownerUserId != null && source.ownerUserId != principalId) return null
    val stream = routeIdentity.timelineChannelId ?: return null
    return source.items
        .asSequence()
        .filter { item ->
            item.taskConversation != null &&
                item.activitySeedStreamId(routeIdentity) == stream
        }
        .mapNotNull { item ->
            val raw =
                item.parentMessagePreview?.trim()?.takeIf { it.isNotBlank() }
                    ?: item.taskConversation?.taskTitle?.trim()?.takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
            val safe =
                threadHeaderSafeTitleOrNull(raw, setOf(stream))
                    ?.takeUnless { it.isGenericThreadHeaderFallbackLabel() }
                    ?: return@mapNotNull null
            if (raw.startsWith("#")) raw else safe
        }
        .firstOrNull()
}

/**
 * Pre-read unread count and `firstUnreadMessageId` that Activity already holds in memory for
 * [routeIdentity] before `MarkVisibleRead` clears the conversation.
 */
internal fun threadActivityOpenSeedPreReadUnread(
    source: ThreadActivityOpenSeedSource,
    routeIdentity: ThreadRouteIdentity,
    serverId: String,
    principalId: String,
): ThreadPreReadUnreadSeed? {
    if (serverId.isBlank() || source.ownerServerId != serverId) return null
    if (source.ownerUserId != null && source.ownerUserId != principalId) return null
    val stream = routeIdentity.timelineChannelId ?: return null
    val item =
        source.items.firstOrNull { candidate ->
            candidate.kind != InboxItemKind.MentionAction &&
                candidate.activitySeedStreamId(routeIdentity) == stream &&
                candidate.unreadCount > 0
        } ?: return null
    return ThreadPreReadUnreadSeed(
        unreadCount = item.unreadCount.coerceAtLeast(0),
        firstUnreadMessageId = item.firstUnreadMessageId?.value?.trim()?.takeIf { it.isNotEmpty() },
    )
}

private fun InboxItem.activitySeedStreamId(routeIdentity: ThreadRouteIdentity): String? =
    when (kind) {
        InboxItemKind.Thread ->
            threadChannelId?.value?.takeIf {
                routeIdentity.surfaceKind == RaftThreadSurfaceKind.ReplyThread ||
                    (taskConversation != null && routeIdentity.channelKind == RaftTaskConversationChannelKind)
            }
        InboxItemKind.Channel,
        InboxItemKind.DirectMessage,
        InboxItemKind.MentionAction -> channelId.value
        InboxItemKind.System, InboxItemKind.Object -> null
    }?.takeIf { it.isNotBlank() }

private fun InboxItem.activitySeedMessages(
    principalId: String,
    names: ActivitySeedNames,
): List<RaftThreadMessageItem> =
    when (kind) {
        InboxItemKind.Thread ->
            latestReplies.mapNotNull { reply ->
                reply.toActivitySeedMessage(principalId, names)?.withActivityRetraction(this)
            } +
                listOfNotNull(
                    activitySeedMessage(
                        id = latestActivityMessageId?.value,
                        body = latestActivityPreview,
                        createdAt = latestActivityAt,
                        senderId = latestActivitySenderId,
                        senderName = latestActivitySenderName,
                        senderKind = latestActivitySenderKind,
                        senderAvatar = latestActivitySenderAvatarWireValue,
                        principalId = principalId,
                        names = names,
                    )
                )
        InboxItemKind.Channel,
        InboxItemKind.DirectMessage,
        InboxItemKind.MentionAction ->
            listOfNotNull(
                activitySeedMessage(
                    id = lastMessageId?.value,
                    body = lastMessagePreview,
                    createdAt = lastMessageAt,
                    senderId = lastMessageSenderId,
                    senderName = lastMessageSenderName,
                    senderKind = lastMessageSenderKind,
                    senderAvatar = lastMessageSenderAvatarWireValue,
                    principalId = principalId,
                    names = names,
                )
            )
        InboxItemKind.System, InboxItemKind.Object -> emptyList()
    }

private fun InboxItem.activitySeedMessage(
    id: String?,
    body: String?,
    createdAt: String?,
    senderId: String?,
    senderName: String?,
    senderKind: MemberKind?,
    senderAvatar: String?,
    principalId: String,
    names: ActivitySeedNames,
): RaftThreadMessageItem? {
    val messageId = id?.takeIf { it.isNotBlank() } ?: return null
    val preview = body?.takeIf { it.isNotBlank() } ?: return null
    // artin 10-26: a cut preview keeps its "…" (it says the text is cut) and gets a loading indicator
    // below it until the full message arrives.
    val truncated = activitySeedPreviewIsTruncated(preview)
    val at = createdAt?.takeIf { it.isNotBlank() } ?: return null
    val external = senderKind == MemberKind.External
    // Leave blank external senderId empty (matching ThreadUnifiedLocalReadPath) so canonical merge
    // does not see a mismatched synthetic authorId and discard canonical author/avatar metadata.
    val author =
        senderId?.trim()?.takeIf { it.isNotEmpty() }
            ?: if (external) "" else return null
    // Web `isSystemSender`: a membership note is stored as sender type `user` with sender id `system`,
    // so the sender kind alone does not tell (task #80, "@Jasper joined this channel." as a chat row).
    val system = senderKind == MemberKind.System || author == ActivitySeedSystemSenderId
    val name =
        when {
            system -> ActivitySeedSystemAuthorName
            external -> activitySeedExternalAuthorName(author, listOf(senderName))
            else -> names.resolve(author, senderName)
        }
    return RaftThreadMessageItem(
        id = messageId,
        authorId = author,
        authorName = name,
        authorHandle = name,
        authorKind = if (system) "system" else senderKind.activitySeedAuthorKind(),
        isOwn = !system && !external && author == principalId,
        avatarLabel = name.toRaftAvatarLabel(),
        avatarWireValue = senderAvatar?.takeIf { it.isNotBlank() && !system },
        delegatedBy = latestDelegatedBy.takeIf { messageId == (latestActivityMessageId ?: lastMessageId)?.value },
        timestampLabel = at,
        createdAtEpochMillis = parseRaftTimestampEpochMillisOrNull(at),
        messageType = if (system) "System" else "Chat",
        body = preview,
        activityPreviewTruncated = truncated,
        activityPreviewSeed = true,
    ).withActivityRetraction(this)
}

/**
 * RFC 077 PR 2b: a seeded copy of the row's latest message is retracted when the row says so
 * (wire `latestRetracted`; it names the thread row's `latestActivityMessageId`, else
 * `lastMessageId`). The row carries only the flag, so the item gets [RetractedAtUnknown].
 */
private fun RaftThreadMessageItem.withActivityRetraction(row: InboxItem): RaftThreadMessageItem {
    val latestId = if (row.kind == InboxItemKind.Thread) row.latestActivityMessageId else row.lastMessageId
    return if (row.latestRetracted && id == latestId?.value) {
        copy(deletedAt = RetractedAtUnknown, activityPreviewTruncated = false)
    } else {
        this
    }
}

private fun ReplyPreview.toActivitySeedMessage(
    principalId: String,
    names: ActivitySeedNames,
): RaftThreadMessageItem? {
    if (messageId.isBlank() || content.isBlank()) return null
    val kind =
        when (senderType.trim().lowercase()) {
            "user", "human" -> "human"
            "agent" -> "agent"
            "system" -> "system"
            "external", "external_projection", "third_party_app" -> "external"
            else -> return null
        }.let { projected -> if (senderId.trim() == ActivitySeedSystemSenderId) "system" else projected }
    val authorId = senderId.trim()
    val name =
        when (kind) {
            "system" -> ActivitySeedSystemAuthorName
            "external" -> activitySeedExternalAuthorName(authorId, listOf(senderDisplayName, senderName))
            else -> names.resolve(authorId, senderDisplayName, senderName)
        }
    return RaftThreadMessageItem(
        id = messageId,
        authorId = authorId,
        authorName = name,
        authorHandle = if (kind == "external") senderName.ifBlank { name } else senderName,
        authorKind = kind,
        isOwn = kind != "system" && kind != "external" && authorId.isNotEmpty() && authorId == principalId,
        avatarLabel = name.toRaftAvatarLabel(),
        avatarWireValue = senderAvatarUrl?.takeIf { it.isNotBlank() && kind != "system" },
        timestampLabel = createdAt,
        createdAtEpochMillis = parseRaftTimestampEpochMillisOrNull(createdAt),
        seq = seq,
        messageType = if (kind == "system") "System" else "Chat",
        body = content,
        // Asked for (`threadPreviewChars`), the server cuts `latestReplies[].preview` and flags it
        // `truncated`; a cut reply loads its full text like a cut row preview does.
        activityPreviewTruncated = activitySeedReplyPreviewIsTruncated(truncated),
        activityPreviewSeed = true,
    )
}

private fun MemberKind?.activitySeedAuthorKind(): String =
    when (this) {
        MemberKind.Agent -> "agent"
        MemberKind.System -> "system"
        MemberKind.External -> "external"
        else -> "human"
    }

/** The sender id the server stores on membership and other system notes (web `isSystemSender`). */
internal const val ActivitySeedSystemSenderId = "system"

/** A seeded system note's author: the system row shows no author, but the data stays a name, not an id. */
internal const val ActivitySeedSystemAuthorName = "System"

/**
 * Names a seeded row may show for its sender (task #80: a human sender showed as a raw id until the
 * load finished). Most specific first: the server member directory, then the names the Activity rows
 * themselves show, then whatever the row carried. A raw id is never a name; with nothing known the
 * name stays blank and the row shows its neutral "Unknown" until the canonical load names it.
 */
internal class ActivitySeedNames(
    private val memberNames: Map<String, String> = emptyMap(),
    private val activityNames: Map<String, String> = emptyMap(),
) {
    fun resolve(senderId: String, vararg carried: String?): String =
        activitySeedAuthorName(senderId, memberNames, activityNames, carried.toList())
}

/** See [ActivitySeedNames]; pure so the precedence is unit-tested. */
internal fun activitySeedAuthorName(
    senderId: String,
    memberNames: Map<String, String>,
    activityNames: Map<String, String>,
    carried: List<String?>,
): String {
    val id = senderId.trim()
    val directoryNames =
        if (id.isNotEmpty()) sequenceOf(memberNames[id], activityNames[id]) else emptySequence()
    return (directoryNames + carried.asSequence())
        .mapNotNull { candidate -> candidate?.trim()?.takeIf { it.isNotBlank() && (id.isEmpty() || it != id) } }
        .firstOrNull()
        .orEmpty()
}

private fun activitySeedExternalAuthorName(
    senderId: String,
    carried: List<String?>,
): String {
    val id = senderId.trim()
    return carried
        .asSequence()
        .mapNotNull { candidate -> candidate?.trim()?.takeIf { it.isNotBlank() && (id.isEmpty() || it != id) } }
        .firstOrNull()
        .orEmpty()
}

/**
 * Hands 7e198cab: the route opens at a message ([RaftThreadScreenPayload.focusedMessageId]: an Activity
 * row, a notification, a link) and this frame does not hold it, neither in its timeline nor as its origin
 * or parent row. Such a frame is not shown as the conversation; the open waits at the anchor instead.
 */
internal fun RaftThreadScreenPayload.lacksFocusedAnchor(): Boolean {
    val anchor = focusedMessageId?.takeIf { it.isNotBlank() } ?: return false
    if (anchor.isLocalPendingSendMessageId()) return false
    return messages.none { it.id == anchor } && originMessage?.id != anchor && parentMessageId != anchor
}
