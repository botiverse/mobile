package build.raft.app.thread

import build.raft.app.RaftSearchHitMark

import androidx.compose.runtime.Immutable
import build.raft.app.RaftTaskConversationChannelKind
import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.get
import build.raft.app.markdown.ThreadMarkdownTag
import build.raft.app.messages
import build.raft.app.model.AvatarReference
import build.raft.app.model.ForwardMessageAttachment
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.TaskSummary
import build.raft.app.network.sync.ThreadRepliesReadModel
import build.raft.app.network.sync.ThreadReplyProjectionAuthority
import build.raft.app.network.sync.ThreadReplyScopeProjection
import build.raft.app.normalizedThreadChannelKind
import build.raft.app.origin
import build.raft.app.projectedMemberKindOrNull
import build.raft.app.toRaftAvatarLabel

@Immutable
internal data class ThreadReplyMetadata(
    val parentMessageId: String,
    val threadChannelId: String?,
    val replyCount: Int,
    val unreadReplyCount: Int,
    val firstUnreadReplyMessageId: String?,
    val isThreadFollowed: Boolean,
    val inlineReplies: ThreadRepliesReadModel? = null,
)

internal data class ThreadTimelineSlice(
    val status: String,
    val originStatus: String,
    val messages: List<RaftThreadMessageItem>,
    val originMessage: RaftThreadMessageItem?,
    val focusedMessageId: String?,
    val focusedMessageRequestNonce: Int,
    val searchHitMark: RaftSearchHitMark? = null,
    val canLoadMoreBefore: Boolean,
    val canLoadMoreAfter: Boolean,
    val olderMessagesStatus: String,
    val newerMessagesStatus: String,
    val emptyTitle: String,
    val emptyDetail: String?,
    val sourceThreadId: String?,
    val alignOwnMessagesRight: Boolean,
    val compactConsecutiveMessages: Boolean,
    val surfaceKind: String,
    val showMessageSaveAction: Boolean,
    val showReactionActions: Boolean,
    val showTaskOpenActions: Boolean,
    val showTaskStatusActions: Boolean,
    val canConvertMessagesToTasks: Boolean,
    val beginningReplyCountLabel: String?,
    /** The count behind [beginningReplyCountLabel], so the UI can render it from string resources. */
    val beginningReplyCount: Int? = null,
    /** Task #1125: the frame is the offline durable stand-in (see [RaftThreadScreenPayload.durableLastKnown]). */
    val durableLastKnown: Boolean = false,
    /** #proj-mobile:#601: the durable stand-in's tail is known not to be the latest ([RaftThreadScreenPayload.durableTailGapKnown]). */
    val durableTailGapKnown: Boolean = false,
    /** #proj-mobile:#687: provenance of a durable stand-in ([RaftThreadScreenPayload.durableStandInSource]). */
    val durableStandInSource: ThreadDurableStandInSource = ThreadDurableStandInSource.Durable,
    /** The main load failed (see [RaftThreadScreenPayload.mainLoadFailed]); gates the offline tip. */
    val mainLoadFailed: Boolean = false,
    /** Task #168: the stand-in reaches the conversation's start (see [RaftThreadScreenPayload.durableReachedOldest]). */
    val durableReachedOldest: Boolean = false,
    /**
     * Web `showForwardAction` (ChatPanel / ThreadPanel): the viewer is not a guest and the
     * conversation resolves to a forward source channel. Set by the route from the session.
     */
    val showForwardAction: Boolean = false,
    /** The viewer's role on this conversation's server is `guest` (web `currentUserServerRole`). */
    val viewerIsGuest: Boolean = false,
    /** The conversation's channel kind (`task` for a task v2 conversation); see [showReplyActions]. */
    val channelKind: String? = null,
    /**
     * The channel or thread id the message pages are read from: where the Free plan's history
     * window is recorded ([build.raft.app.data.RaftHiddenHistoryStore]) for the history paywall.
     */
    val historyChannelId: String? = null,
    /**
     * A reply thread's parent message (the route's identity), known before [originMessage] loads:
     * the thread timeline's first item (ThreadOutline.kt).
     */
    val parentMessageId: String? = null,
    /**
     * The person is a member of the conversation (false: a channel previewed without joining). Web
     * offers no "Mark channel as unread" there: the sidebar doesn't list it, so it has no unread.
     */
    val joined: Boolean = true,
    /**
     * A reply thread's parent behind the plan's history window, as the server shows it (sender and
     * first words), known only while [originStatus] is "error" for that parent: the head's title names
     * it (ThreadHeaderOriginalTitle.kt). Never a row of the list.
     */
    val originHiddenTarget: build.raft.app.data.MessageContextHiddenTarget? = null,
    /** [RaftThreadScreenPayload.historyStartFocusRequest]: a new value scrolls the list to its history start. */
    val historyStartFocusRequest: Int = 0,
    /**
     * #proj-mobile:#265: whether an initial loading state has passed [ThreadInitialLoadingRevealDelayMs]
     * and should render [ThreadLoadingState]. Stays false while brief local-cache reads are in flight
     * so cached opens do not flash a spinner; defaults to true so standalone previews/tests without a
     * store keep rendering loading states immediately.
     */
    val loadingIndicatorRevealed: Boolean = true,
    /**
     * Web MessageItem `isDmSurface`: true for a DM conversation and for a reply thread whose parent
     * is a DM, so untitled pinned-content notices say "this DM" instead of "the channel".
     */
    val directMessageSurface: Boolean = false,
    /**
     * Web MessageItem `dmMainTimelineLab && isAgentDmSurface` (botiverse/slock #16664,
     * `dm_main_timeline_lab_v0`): when true, every entry that starts a new thread reply is hidden
     * or disabled (hover toolbar, classic/context/More menu, row tap, and the Compact menu's Reply
     * tool), while existing threads still open from their replies badge and inline replies.
     */
    val hideThreadReplyStart: Boolean = false,
    /** Unified Message Sync Engine Phase 1b: UI-only silent first-frame calibration flag (0 loaders). */
    val silentFirstFrameCalibration: Boolean = false,
    /** Unified Message Sync Engine Phase 1b: gates unified single-loader arbitration (`<= 1` loader). */
    val unifiedMessageStoreEnabled: Boolean = false,
) {
    /** Derived from [surfaceKind] and [channelKind]; gates thread replies badges, inline replies, and follow. */
    val showReplyActions: Boolean get() = RaftThreadSurfaceKind.allowsReplyInThread(surfaceKind, channelKind)

    /**
     * Whether a message row may start a new thread reply (hover toolbar button, message menu item,
     * compact menu tool, single-tap on row). False inside a reply thread or task conversation, and
     * in an agent DM when `dm_main_timeline_lab_v0` is enabled.
     */
    val allowStartThreadReply: Boolean get() = showReplyActions && !hideThreadReplyStart

    /** The page is a reply thread (its rows other than the origin are thread replies). */
    val replyThreadSurface: Boolean get() = surfaceKind == RaftThreadSurfaceKind.ReplyThread

    /** The page is a task's own conversation (`channels.type = 'task'`). */
    val taskConversationSurface: Boolean get() = channelKind.normalizedThreadChannelKind() == RaftTaskConversationChannelKind
}

internal data class ThreadInlineSearchMatch(
    val messageId: String,
    val listItemIndex: Int
)

internal fun RaftThreadScreenPayload.toThreadTimelineSlice(
    stripInlineReplies: Boolean = false,
): ThreadTimelineSlice =
    ThreadTimelineSlice(
        status = status,
        originStatus = originStatus,
        messages = messages.map { message -> message.withoutThreadReplyMetadata(stripInlineReplies = stripInlineReplies) },
        originMessage = originMessage?.withoutThreadReplyMetadata(stripInlineReplies = stripInlineReplies),
        focusedMessageId = focusedMessageId,
        focusedMessageRequestNonce = focusedMessageRequestNonce,
        searchHitMark = searchHitMark,
        canLoadMoreBefore = canLoadMoreBefore,
        canLoadMoreAfter = canLoadMoreAfter,
        olderMessagesStatus = olderMessagesStatus,
        newerMessagesStatus = newerMessagesStatus,
        emptyTitle =
            if (surfaceKind == RaftThreadSurfaceKind.ReplyThread && status == "empty") {
                ThreadReplyEmptyTitle
            } else {
                emptyTitle
            },
        emptyDetail =
            if (surfaceKind == RaftThreadSurfaceKind.ReplyThread && status == "empty") {
                ThreadReplyEmptyDetail
            } else {
                emptyDetail
            },
        sourceThreadId = sourceThreadId,
        parentMessageId =
            (parentMessageId?.takeIf { it.isNotBlank() } ?: originParentMessageId?.takeIf { it.isNotBlank() })
                ?.takeIf { surfaceKind == RaftThreadSurfaceKind.ReplyThread },
        durableLastKnown = durableLastKnown,
        durableTailGapKnown = durableLastKnown && durableTailGapKnown,
        durableStandInSource = if (durableLastKnown) durableStandInSource else ThreadDurableStandInSource.Durable,
        mainLoadFailed = mainLoadFailed,
        durableReachedOldest = durableReachedOldest,
        alignOwnMessagesRight = alignOwnMessagesRight,
        compactConsecutiveMessages = compactConsecutiveMessages,
        surfaceKind = surfaceKind,
        channelKind = channelKind,
        showMessageSaveAction = showMessageSaveAction,
        showReactionActions = showReactionActions,
        showTaskOpenActions = showTaskOpenActions,
        showTaskStatusActions = channelTaskWritesShown(),
        canConvertMessagesToTasks = canConvertMessagesToTasks(),
        beginningReplyCountLabel = threadBeginningReplyCountLabel(),
        beginningReplyCount = threadBeginningReplyCount(),
        historyChannelId = (streamChannelId ?: sourceThreadId)?.trim()?.takeIf { it.isNotEmpty() },
        joined = joined,
        originHiddenTarget = threadOriginHiddenTargetOrNull(),
        historyStartFocusRequest = historyStartFocusRequest,
        silentFirstFrameCalibration = silentFirstFrameCalibration,
        unifiedMessageStoreEnabled = unifiedMessageStoreEnabled,
        directMessageSurface =
            surfaceKind == RaftThreadSurfaceKind.DirectMessage ||
                channelKind.equals("dm", ignoreCase = true) ||
                parentSurfaceKind == RaftThreadSurfaceKind.DirectMessage ||
                parentChannelKind.equals("dm", ignoreCase = true),
    )

internal fun RaftThreadMessageItem.toThreadReplyMetadata(): ThreadReplyMetadata =
    ThreadReplyMetadata(
        parentMessageId = id,
        threadChannelId = threadChannelId?.takeIf { it.isNotBlank() },
        replyCount = replyCount,
        unreadReplyCount = unreadReplyCount,
        firstUnreadReplyMessageId = firstUnreadReplyMessageId?.takeIf { it.isNotBlank() },
        isThreadFollowed = isThreadFollowed,
        inlineReplies = null,
    )

internal fun RaftThreadMessageItem.toThreadReplyMetadata(
    syncCoreProjection: ThreadReplyScopeProjection?,
    useSyncCoreReplies: Boolean,
    durableLastKnown: Boolean = false,
    syncCorePageResolved: Boolean = true,
): ThreadReplyMetadata {
    if (!useSyncCoreReplies || hasLocalSendState()) {
        return toThreadReplyMetadata()
    }
    val projection =
        syncCoreProjection?.takeIf { candidate ->
            // Non-authoritative local caches/syntheses must never resurrect replies on a parent
            // whose canonical timeline row reports 0 replies.
            candidate.authority == ThreadReplyProjectionAuthority.Authoritative || replyCount > 0
        }
            ?: return ThreadReplyMetadata(
                parentMessageId = id,
                threadChannelId = threadChannelId?.takeIf { it.isNotBlank() },
                replyCount = replyCount,
                unreadReplyCount = unreadReplyCount,
                firstUnreadReplyMessageId = firstUnreadReplyMessageId?.takeIf { it.isNotBlank() },
                isThreadFollowed = isThreadFollowed,
                // Once SyncCore owns a resolved page, never resurrect cleared/dropped previews from
                // legacy denormalized message.inlineReplies. Only keep the legacy fallback while a
                // route's SyncCore page identity has not resolved yet (e.g. peer-opened DM).
                inlineReplies = if (!syncCorePageResolved && replyCount > 0) inlineReplies else null,
            )
    val resolvedThreadChannelId =
        if (projection.authority == ThreadReplyProjectionAuthority.Authoritative) {
            projection.identity.threadChannelId.takeIf { it.isNotBlank() }
                ?: threadChannelId?.takeIf { it.isNotBlank() }
        } else {
            threadChannelId?.takeIf { it.isNotBlank() }
                ?: projection.identity.threadChannelId.takeIf { it.isNotBlank() }
        }
    val authoritativeZeroConfirmed =
        projection.authority == ThreadReplyProjectionAuthority.Authoritative &&
            projection.authoritativeConfirmedReplyCount == 0 &&
            projection.model.replyCount == 0
    val resolvedReplyCount =
        when {
            authoritativeZeroConfirmed && (replyCount <= 0 || durableLastKnown) -> 0
            else -> maxOf(replyCount, projection.model.replyCount)
        }
    return ThreadReplyMetadata(
        parentMessageId = id,
        threadChannelId = resolvedThreadChannelId,
        replyCount = resolvedReplyCount,
        unreadReplyCount = unreadReplyCount,
        firstUnreadReplyMessageId = firstUnreadReplyMessageId?.takeIf { it.isNotBlank() },
        isThreadFollowed = isThreadFollowed,
        inlineReplies = projection.model,
    )
}

internal fun RaftThreadScreenPayload.toThreadReplyMetadataMap(): Map<String, ThreadReplyMetadata> =
    toThreadReplyMetadataMap(
        syncCoreProjections = emptyMap(),
        useSyncCoreReplies = false,
        previous = emptyMap(),
    )

internal fun RaftThreadScreenPayload.toThreadReplyMetadataMap(
    syncCoreProjections: Map<String, ThreadReplyScopeProjection>,
    useSyncCoreReplies: Boolean,
    previous: Map<String, ThreadReplyMetadata> = emptyMap(),
    syncCorePageResolved: Boolean = true,
): Map<String, ThreadReplyMetadata> {
    val effectiveSyncCoreReplies =
        useSyncCoreReplies &&
            RaftThreadSurfaceKind.allowsReplyInThread(surfaceKind, channelKind)
    val expectedSize = messages.size + if (originMessage != null) 1 else 0
    val result = LinkedHashMap<String, ThreadReplyMetadata>(expectedSize.coerceAtLeast(1))
    var allSameAsPrevious = true
    fun putMessage(message: RaftThreadMessageItem) {
        val candidate =
            message.toThreadReplyMetadata(
                syncCoreProjection = if (effectiveSyncCoreReplies) syncCoreProjections[message.id] else null,
                useSyncCoreReplies = effectiveSyncCoreReplies,
                durableLastKnown = durableLastKnown,
                syncCorePageResolved = syncCorePageResolved,
            )
        val prior = previous[message.id]
        val resolved =
            if (prior != null && prior == candidate && prior.inlineReplies === candidate.inlineReplies) {
                prior
            } else {
                allSameAsPrevious = false
                candidate
            }
        result[message.id] = resolved
    }
    originMessage?.let(::putMessage)
    messages.forEach(::putMessage)
    if (allSameAsPrevious && result.size == previous.size) {
        return previous
    }
    return result
}

internal fun Map<String, ThreadReplyMetadata>.threadReplyMetadataFor(
    message: RaftThreadMessageItem
): ThreadReplyMetadata =
    this[message.id] ?: message.toThreadReplyMetadata()

internal fun RaftThreadMessageItem.withoutThreadReplyMetadata(
    stripInlineReplies: Boolean = false,
): RaftThreadMessageItem =
    if (
        threadChannelId == null &&
        replyCount == 0 &&
        unreadReplyCount == 0 &&
        firstUnreadReplyMessageId == null &&
        !isThreadFollowed &&
        (!stripInlineReplies || inlineReplies == null)
    ) {
        this
    } else {
        copy(
            threadChannelId = null,
            replyCount = 0,
            unreadReplyCount = 0,
            firstUnreadReplyMessageId = null,
            isThreadFollowed = false,
            inlineReplies = if (stripInlineReplies) null else inlineReplies,
        )
    }

internal fun RaftThreadScreenPayload.withoutThreadTimelineContent(): RaftThreadScreenPayload =
    copy(
        messages = emptyList(),
        originMessage = null,
        focusedMessageId = null,
        originStatus = "none",
        originErrorCode = null,
        canLoadMoreBefore = false,
        canLoadMoreAfter = false,
        missedAfterSeq = null,
        olderMessagesStatus = "idle",
        newerMessagesStatus = "idle",
        emptyTitle = "",
        emptyDetail = ""
    )

internal fun ThreadTimelineSlice.hasThreadHistoryBoundaryItem(): Boolean =
    messages.isNotEmpty()

internal fun ThreadTimelineSlice.hasThreadOriginItem(): Boolean =
    originStatus != "none"

internal fun ThreadTimelineSlice.threadHistoryBoundaryListItemIndex(): Int =
    if (hasThreadOriginItem()) 1 else 0

internal fun ThreadTimelineSlice.firstMessageListItemIndex(): Int {
    var index = 0
    if (hasThreadOriginItem()) index += 1
    if (hasThreadHistoryBoundaryItem()) index += 1
    return index
}

internal fun ThreadTimelineSlice.threadMessageListItemIndex(messageId: String): Int {
    if (hasThreadOriginItem() && originMessage?.id == messageId) {
        return 0
    }
    val messageIndex = messages.indexOfFirst { it.id == messageId }
    if (messageIndex < 0) return -1
    return firstMessageListItemIndex() + messageIndex
}

internal fun ThreadTimelineSlice.latestMessageListItemIndex(): Int {
    if (messages.isEmpty()) return -1
    return firstMessageListItemIndex() + messages.lastIndex
}

internal fun ThreadTimelineSlice.bottomScrollPaddingListItemIndex(lazyItemCount: Int): Int =
    if (lazyItemCount > 0) lazyItemCount - 1 else latestMessageListItemIndex()

internal fun ThreadTimelineSlice.latestMessageLayoutKey(): String {
    val latest = messages.lastOrNull()
        ?: return "empty:$originStatus:$canLoadMoreBefore:$canLoadMoreAfter"
    return buildString {
        append(originStatus)
        append(':')
        append(hasThreadHistoryBoundaryItem())
        append(':')
        append(canLoadMoreAfter)
        append(':')
        append(messages.size)
        append(':')
        append(latest.id)
        append(':')
        append(latest.body.length)
        append(':')
        append(latest.attachments.size)
        append(':')
        append(latest.taskId.orEmpty())
        append(':')
        append(latest.threadReactionLayoutSignature())
    }
}

internal fun ThreadTimelineSlice.latestLocalSendBottomAnchorKey(): String? {
    val latest = messages.lastOrNull() ?: return null
    if (!latest.deliveryState.equals(ThreadMessageDeliverySending, ignoreCase = true) ||
        latest.pendingSendContext == null
    ) {
        return null
    }
    return buildString {
        append(latest.id)
        append(':')
        append(latest.body.length)
        append(':')
        append(latest.attachments.size)
        append(':')
        append(latest.pendingSendContext.attachmentIds.size)
    }
}

internal fun ThreadTimelineSlice.hasSendingLocalSendAnchor(anchorKey: String?): Boolean {
    val messageId = anchorKey?.substringBefore(':')?.takeIf { it.isNotBlank() } ?: return false
    return messages.any { message ->
        message.id == messageId &&
            message.deliveryState.equals(ThreadMessageDeliverySending, ignoreCase = true) &&
            message.pendingSendContext != null
    }
}

// task #232: viewport-aware variant. When the rendered visible tail is known,
// the read marker must not advance past what the user actually sees; otherwise
// live appends while off-bottom would zero the unread projection and the
// "↓ x new" pill could never appear.
internal fun ThreadTimelineSlice.visibleReadMarkerKey(
    sourceThreadId: String?,
    visibleTailIndex: Int?,
    /** [RaftThreadScreenPayload.missedAfterSeq]: the marker stays below what was missed, and moves once it is there. */
    missedAfterSeq: Long? = null,
): String? {
    val threadId = sourceThreadId?.takeIf { it.isNotBlank() } ?: return null
    if (status != "content") return null
    val latest = readMarkerMessage(visibleTailIndex, missedAfterSeq) ?: return null
    return buildString {
        append(threadId)
        append(':')
        append(latest.seq?.toString() ?: "no-seq")
        append(':')
        append(latest.id)
    }
}

internal fun ThreadTimelineSlice.visibleReadMarkerKey(sourceThreadId: String?): String? =
    visibleReadMarkerKey(sourceThreadId, visibleTailIndex = null)

/**
 * The message the read marker follows: the rendered tail, or the loaded tail when none is known.
 * A local-only send (sending / failed, task #78) is never a read frontier, so the marker steps back
 * to the newest server-backed message at or before it; otherwise a failed send at the tail would
 * freeze the marker key and the read state would never advance past the messages around it.
 */
private fun ThreadTimelineSlice.readMarkerMessage(visibleTailIndex: Int?, missedAfterSeq: Long?): RaftThreadMessageItem? {
    val tailIndex = visibleTailIndex?.takeIf { it in messages.indices } ?: messages.lastIndex
    if (tailIndex < 0) return null
    if (missedAfterSeq != null) {
        return (tailIndex downTo 0)
            .map { index -> messages[index] }
            .firstOrNull { message -> message.seq != null && message.seq <= missedAfterSeq }
    }
    return (tailIndex downTo 0)
        .map { index -> messages[index] }
        .firstOrNull { message -> !message.hasLocalSendState() }
        ?: messages[tailIndex]
}

internal fun ThreadTimelineSlice.threadMessageById(messageId: String): RaftThreadMessageItem? =
    messages.firstOrNull { it.id == messageId }
        ?: originMessage?.takeIf { originStatus != "none" && it.id == messageId }

internal fun ThreadTimelineSlice.threadActionMessage(
    messageId: String,
    linkedTasksByMessageLookup: Map<String, TaskSummary> = emptyMap()
): RaftThreadMessageItem? =
    threadMessageById(messageId)
        ?.let { message ->
            message.withLinkedTask(linkedTasksByMessageLookup.threadLinkedTaskForMessage(message))
        }

internal fun ThreadTimelineSlice.threadActionMessage(
    messageId: String,
    linkedTasksProjection: ThreadLinkedTasksProjection
): RaftThreadMessageItem? =
    threadMessageById(messageId)
        ?.withLinkedTaskProjection(linkedTasksProjection)

internal fun ThreadTimelineSlice.findTaskParentMessage(
    taskId: String,
    linkedTasksProjection: ThreadLinkedTasksProjection = emptyThreadLinkedTasksProjection()
): RaftThreadMessageItem? {
    val taskKey = taskId.trim().takeIf { it.isNotBlank() } ?: return null
    return messages.firstOrNull { message ->
        message.id == taskKey ||
            message.taskId == taskKey ||
            linkedTasksProjection.lookup.threadLinkedTaskForMessage(message)?.id?.value == taskKey
    } ?: originMessage?.takeIf { message ->
        message.id == taskKey ||
            message.taskId == taskKey ||
            linkedTasksProjection.lookup.threadLinkedTaskForMessage(message)?.id?.value == taskKey
    }
}

internal fun ThreadTimelineSlice.findMarkdownTaskId(
    tag: ThreadMarkdownTag,
    linkedTasksProjection: ThreadLinkedTasksProjection = emptyThreadLinkedTasksProjection()
): String? {
    val key = tag.label.removePrefix("#").trim()
    val taskNumber = key.toIntOrNull()
    fun RaftThreadMessageItem.markdownTaskMatch(): String? {
        val linkedTask = linkedTasksProjection.lookup.threadLinkedTaskForMessage(this)
        return when {
            linkedTask?.id?.value?.equals(key, ignoreCase = true) == true -> linkedTask.id.value
            taskNumber != null && linkedTask?.taskNumber == taskNumber -> linkedTask.id.value
            taskId?.equals(key, ignoreCase = true) == true -> taskId
            taskNumber != null && this.taskNumber == taskNumber -> taskId
            else -> null
        }
    }
    return messages.firstNotNullOfOrNull { message -> message.markdownTaskMatch() }
        ?: originMessage?.markdownTaskMatch()
}

internal fun ThreadTimelineSlice.findThreadAuthorProfile(memberId: String): MemberProfile? =
    (listOfNotNull(originMessage) + messages)
        .firstOrNull { it.authorId == memberId }
        ?.toThreadAuthorProfile()

private fun RaftThreadMessageItem.toThreadAuthorProfile(): MemberProfile? {
    val kind = authorKind.projectedMemberKindOrNull() ?: return null
    return MemberProfile(
        id = MemberId(authorId),
        displayName = authorName.ifBlank { authorId },
        handle = authorHandle.ifBlank { authorName.ifBlank { authorId } },
        kind = kind,
        avatar = avatarWireValue?.takeIf { it.isNotBlank() }?.let(AvatarReference::fromWireValue),
        avatarLabel = avatarLabel.ifBlank { authorName.toRaftAvatarLabel() }
    )
}

internal fun ThreadTimelineSlice.findThreadImageAttachmentGroup(attachmentId: String): ThreadImageAttachmentGroup? {
    val messageCandidates = (listOfNotNull(originMessage) + messages).distinctBy { it.id }
    messageCandidates.forEach { message ->
        val images = message.attachments.filter { it.isImageAttachment() }
        val currentIndex = images.indexOfFirst { it.id == attachmentId }
        if (currentIndex >= 0) {
            return ThreadImageAttachmentGroup(images = images, currentIndex = currentIndex)
        }
    }
    // web handleOpenForwardedAttachment: a forwarded image opens on its own in the viewer.
    messageCandidates.firstNotNullOfOrNull { it.forwardedAttachment(attachmentId) }
        ?.takeIf { (_, snapshot) -> snapshot.isForwardImagePreview() }
        ?.let { (attachment, _) -> return ThreadImageAttachmentGroup(images = listOf(attachment), currentIndex = 0) }
    return null
}

internal fun ThreadTimelineSlice.findThreadAttachment(attachmentId: String): RaftThreadAttachmentItem? =
    (listOfNotNull(originMessage) + messages)
        .asSequence()
        .flatMap { it.attachments.asSequence() }
        .firstOrNull { it.id == attachmentId }
        ?: (listOfNotNull(originMessage) + messages).firstNotNullOfOrNull { it.forwardedAttachment(attachmentId)?.first }

/**
 * A file a forwarded bundle carries and may open (web: `attachmentPolicy === "projected"` with a
 * snapshot id), as the thread opens attachments, with its snapshot.
 */
private fun RaftThreadMessageItem.forwardedAttachment(
    attachmentId: String
): Pair<RaftThreadAttachmentItem, ForwardMessageAttachment>? {
    val snapshot =
        forwardBundle?.messages.orEmpty()
            .asSequence()
            .filter { it.attachmentsProjected }
            .flatMap { it.attachments.asSequence() }
            .firstOrNull { it.id == attachmentId }
            ?: return null
    return snapshot.toThreadAttachmentItem(attachmentId) to snapshot
}

internal fun ForwardMessageAttachment.toThreadAttachmentItem(attachmentId: String = id.orEmpty()): RaftThreadAttachmentItem =
    RaftThreadAttachmentItem(
        id = attachmentId,
        name = filename,
        mimeType = mimeType.orEmpty(),
        width = width,
        height = height
    )

internal fun ThreadTimelineSlice.findAttachmentCommentTarget(attachmentId: String): ThreadAttachmentCommentTarget? {
    val cleanAttachmentId = attachmentId.trim()
    if (cleanAttachmentId.isBlank()) return null
    val allMessages = listOfNotNull(originMessage) + messages
    allMessages.forEach { message ->
        val attachment = message.attachments.firstOrNull { it.id == cleanAttachmentId }
        if (attachment != null) {
            return ThreadAttachmentCommentTarget(attachment = attachment, parentMessage = message)
        }
    }
    return null
}

/**
 * Where a comment's images upload for [attachmentId] on this screen: the conversation the file's
 * message is in. The server refuses a comment draft whose image was uploaded anywhere else
 * (slock#19609 `assertOwnImagesOfConversation`: the attachment's `messages.channelId`), and the web
 * uploads to `parentMessage.channelId` (AttachmentCommentsPanel). A reply thread's parent message
 * ([originMessage]) is in the thread's parent channel ([parentChannelId]), not the thread; every
 * other message here is in the conversation the screen shows ([timelineChannelId]). Null when the
 * file isn't on screen or that channel isn't known: the box then offers no images.
 */
internal fun attachmentCommentImageChannelId(
    attachmentId: String,
    originMessage: RaftThreadMessageItem?,
    messages: List<RaftThreadMessageItem>,
    parentChannelId: String?,
    timelineChannelId: String?,
): String? {
    val cleanAttachmentId = attachmentId.trim().takeIf { it.isNotBlank() } ?: return null
    val onOrigin = originMessage?.attachments?.any { it.id == cleanAttachmentId } == true
    val channelId =
        when {
            onOrigin -> parentChannelId
            messages.any { message -> message.attachments.any { it.id == cleanAttachmentId } } -> timelineChannelId
            else -> null
        }
    return channelId?.trim()?.takeIf { it.isNotBlank() }
}

internal fun ThreadTimelineSlice.threadReactionToggleTarget(
    messageId: String,
    emoji: String
): ThreadReactionToggleTarget? {
    val cleanMessageId = messageId.trim()
    val cleanEmoji = emoji.trim()
    if (cleanMessageId.isBlank() || cleanEmoji.isBlank()) return null
    val candidates =
        (messages + listOfNotNull(originMessage))
            .filter { message -> message.id == cleanMessageId && !message.isSystemMessage() }
    if (candidates.isEmpty()) return null
    val selectedCandidate =
        candidates.firstOrNull { message ->
            message.reactions.any { reaction -> reaction.emoji == cleanEmoji && reaction.selected }
        }
    val message = selectedCandidate ?: candidates.first()
    return ThreadReactionToggleTarget(
        message = message,
        nextSelected = selectedCandidate == null
    )
}

internal fun ThreadTimelineSlice.messageIndexSignature(): String =
    messages.joinToString(separator = "|") { message -> message.id }

internal fun ThreadTimelineSlice.focusedMessageListItemIndex(): Int =
    focusedMessageId
        ?.takeIf { it.isNotBlank() }
        ?.takeUnless(::isFocusedOriginMessage)
        ?.let(::threadMessageListItemIndex)
        ?: -1

internal fun ThreadTimelineSlice.isFocusedOriginMessage(messageId: String): Boolean =
    hasThreadOriginItem() && originMessage?.id == messageId

/**
 * True when an explicit jump/focus request ([focusedMessageRequestNonce] > 0, e.g. tapping a quote
 * chip for the reply thread's root message) targets the thread's origin/parent message rather than
 * a reply in [messages]. Initial thread opens carry `nonce == 0` and must stay bottom-anchored.
 */
internal fun ThreadTimelineSlice.isExplicitOriginFocusTarget(messageId: String): Boolean {
    if (focusedMessageRequestNonce <= 0) return false
    return isFocusedOriginMessage(messageId) && messages.none { it.id == messageId }
}

internal fun ThreadTimelineSlice.focusedMessageTargetSignature(): String =
    buildString {
        append(focusedMessageId.orEmpty())
        append(':')
        val focusedTargetIsOrigin =
            !focusedMessageId.isNullOrBlank() &&
                (originMessage?.id == focusedMessageId || messages.none { message -> message.id == focusedMessageId })
        if (focusedTargetIsOrigin) {
            append(originStatus)
            append(':')
            append(originMessage?.id.orEmpty())
            append(':')
        }
        append(messageIndexSignature())
    }

internal fun ThreadTimelineSlice.initialMarkdownPreparseCandidateSignature(contentExtrasVisible: Boolean): String {
    if (!contentExtrasVisible || (messages.isEmpty() && originMessage == null)) return ""
    return buildList {
        messages.asReversed().forEach { message ->
            add("${message.threadMessageRenderIdentity()}:${message.body.length}:${message.body.hashCode()}")
        }
        originMessage?.let { origin ->
            add("origin:${origin.threadMessageRenderIdentity()}:${origin.body.length}:${origin.body.hashCode()}")
        }
    }.joinToString(separator = "|")
}

internal fun ThreadTimelineSlice.threadLinkedTaskReferences(): ThreadLinkedTaskReferences {
    val timelineMessages = buildList {
        originMessage?.let(::add)
        addAll(messages)
    }
    return ThreadLinkedTaskReferences(
        messageIds = timelineMessages.mapTo(mutableSetOf()) { it.id },
        taskIds =
            timelineMessages.mapNotNullTo(mutableSetOf()) { message ->
                message.taskId?.trim()?.takeIf { it.isNotBlank() }
            },
        taskNumbers = timelineMessages.mapNotNullTo(mutableSetOf()) { it.taskNumber }
    )
}

internal fun ThreadTimelineSlice.withThreadLinkedTasksProjection(
    projection: ThreadLinkedTasksProjection
): ThreadTimelineSlice {
    if (projection.lookup.isEmpty() && !projection.authoritative) return this
    val projectedMessages =
        messages.map { message ->
            val linkedTask = projection.lookup.threadLinkedTaskForMessage(message)
            when {
                linkedTask != null -> message.withLinkedTask(linkedTask)
                projection.authoritative -> message.withoutLinkedTask()
                else -> message
            }
        }
    val projectedOriginMessage =
        originMessage?.let { message ->
            val linkedTask = projection.lookup.threadLinkedTaskForMessage(message)
            when {
                linkedTask != null -> message.withLinkedTask(linkedTask)
                projection.authoritative -> message.withoutLinkedTask()
                else -> message
            }
        }
    return copy(messages = projectedMessages, originMessage = projectedOriginMessage)
}

internal fun List<RaftThreadMessageItem>.localSendIds(): Set<String> =
    filter { message -> message.hasLocalSendState() }.mapTo(mutableSetOf()) { message -> message.id }

/**
 * How the list's message ids changed. Local-only sends (sending / failed, [localSendIds]) sit where
 * they were sent ([sortedByThreadTimeline]); a server message that lands above one (a send that
 * just started at the tail) is still an append, not an unrelated height change (task #78): the
 * comparison ignores local rows whenever the literal one is not a prefix / suffix match.
 */
internal fun classifyThreadViewportMutation(
    previousIds: List<String>,
    nextIds: List<String>,
    localSendIds: Set<String> = emptySet(),
): LazyViewportMutation {
    fun literal(previous: List<String>, next: List<String>): LazyViewportMutation? =
        when {
            previous.isEmpty() || next.take(previous.size) == previous -> LazyViewportMutation.Append
            next.takeLast(previous.size) == previous -> LazyViewportMutation.Prepend
            else -> null
        }
    literal(previousIds, nextIds)?.let { return it }
    if (localSendIds.isNotEmpty()) {
        val previousServer = previousIds.filterNot { it in localSendIds }
        val nextServer = nextIds.filterNot { it in localSendIds }
        if (previousServer != previousIds || nextServer != nextIds) {
            literal(previousServer, nextServer)?.let { return it }
        }
    }
    return LazyViewportMutation.HeightChange
}
