package build.raft.app.thread

import build.raft.app.data.HomeFollowedThreadUnread
import build.raft.app.data.InboxItem
import build.raft.app.messages
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull

/*
 * The conversation's jump pills, as on the web (botiverse/slock packages/web/src/components/
 * message/ChatPanel.tsx `bottomButton`, ThreadUnreadJumpPill.tsx, hooks/useMessagePlacement.ts,
 * utils/threadUnreadByParent.ts) drawn with raft-ui's MessageList jump controls
 * (RaftMessageListJumpPill / Group / Dismiss):
 *
 *  - bottom: "Back to Bottom" while the end of the conversation is out of view; "N New Messages"
 *    once messages arrived below since the reader left it (or, with newer messages not loaded,
 *    the conversation's unread count);
 *  - beside it: "Next Unread Thread (N)" when a followed thread with unread replies has its parent
 *    message below the view; else, alone at the top, "Earliest Unread Thread (N)" when one is
 *    above. N counts every unread followed thread of the channel. A parent that is not loaded is
 *    resolved from the followed-threads list and placed above (older) or below (newer) the loaded
 *    messages. A tap focuses (scrolls to and highlights) that parent, loading the messages around
 *    it first when it is not loaded; ✕ hides the pill until N changes. A parent in view gets no
 *    pill: its inline replies show the thread's new replies, counted from the same followed-thread
 *    unread as N ([withHomeFollowedThreadUnread]).
 *
 * The decisions are pure functions here; ThreadPage only feeds them and draws the result.
 */

/** Where a message row is relative to what the list shows (web `MessagePlacement`). */
internal enum class ThreadJumpPlacement { Above, Visible, Below }

/** Web `placeByIndex`: a message placed by its index against the indexes of the rows in view. */
internal fun threadJumpPlacement(messageIndex: Int, visibleMessageIndexes: IntRange): ThreadJumpPlacement =
    when {
        messageIndex < visibleMessageIndexes.first -> ThreadJumpPlacement.Above
        messageIndex > visibleMessageIndexes.last -> ThreadJumpPlacement.Below
        else -> ThreadJumpPlacement.Visible
    }

/** One laid-out list row: its forward list index and its extent along the list. */
internal data class ThreadJumpVisibleRow(val listIndex: Int, val offset: Int, val size: Int)

/**
 * The message indexes (into the payload's messages) of the rows that intersect the viewport
 * [viewportStart]..[viewportEnd], or null when no message row is in view. Rows laid out
 * beyond the viewport (Compose's beyond-bounds items) and non-message rows are ignored.
 */
internal fun threadVisibleMessageIndexRange(
    rows: List<ThreadJumpVisibleRow>,
    viewportStart: Int,
    viewportEnd: Int,
    firstMessageListItemIndex: Int,
    messageCount: Int,
): IntRange? {
    if (messageCount <= 0) return null
    val lastMessageListItemIndex = firstMessageListItemIndex + messageCount - 1
    var first = Int.MAX_VALUE
    var last = Int.MIN_VALUE
    for (row in rows) {
        if (row.listIndex !in firstMessageListItemIndex..lastMessageListItemIndex) continue
        if (row.offset + row.size <= viewportStart || row.offset >= viewportEnd) continue
        val messageIndex = row.listIndex - firstMessageListItemIndex
        if (messageIndex < first) first = messageIndex
        if (messageIndex > last) last = messageIndex
    }
    return if (first == Int.MAX_VALUE) null else first..last
}

/** A loaded message that may be the parent of a thread. */
internal data class ThreadJumpParentCandidate(
    val messageId: String,
    val threadChannelId: String?,
    val threadFollowed: Boolean,
    val unreadReplyCount: Int,
)

internal fun RaftThreadMessageItem.toThreadJumpParentCandidate(): ThreadJumpParentCandidate =
    ThreadJumpParentCandidate(
        messageId = id,
        threadChannelId = threadChannelId,
        threadFollowed = isThreadFollowed,
        unreadReplyCount = unreadReplyCount,
    )

/**
 * The thread channel ids of the channel's followed threads with unread replies.
 *
 * The source is Home's followed-thread unread ([homeFollowedThreadUnread], the same list the
 * channel row's thread mark is folded from, so the row and the pill never disagree, as the web
 * derives both from its followed-thread list). Until Home has loaded ([homeFollowedThreadUnread]
 * null) the loaded parents' own reply state stands in: followed, with unread replies.
 */
internal fun threadConversationUnreadThreadIds(
    channelId: String,
    homeFollowedThreadUnread: Map<String, HomeFollowedThreadUnread>?,
    loadedMessages: List<ThreadJumpParentCandidate>,
): Set<String> {
    if (homeFollowedThreadUnread != null) {
        return homeFollowedThreadUnread
            .filter { (_, thread) -> thread.parentChannelId.value == channelId && thread.unreadCount > 0 }
            .keys
    }
    return loadedMessages
        .filter { it.threadFollowed && it.unreadReplyCount > 0 }
        .mapNotNull { it.threadChannelId?.takeIf(String::isNotBlank) }
        .toSet()
}

/**
 * The page's reply metadata as the parents' inline replies show it: a thread Home counts as unread
 * ([followedThreadUnread], the list the channel row's thread mark is folded from) shows at least
 * that many new replies under its parent.
 *
 * The web keeps the two together: someone else's reply in a followed thread that is not open is
 * one more unread on the parent's summary and on the followed-thread list at once (botiverse/slock
 * `store/socketBridge.ts` `threadUpdated`, `store/visibleConversations.ts` `liveReplyUnread`), and
 * the unread-thread pill leaves a parent on screen to its inline replies
 * (`ThreadUnreadJumpPill.tsx`, [projectThreadUnreadThreadJump]). The server's `thread:updated`
 * carries no unread count (`services/messageService.ts` `emitPlainThreadUpdated`), so the page alone
 * kept a reply that arrived while the channel was open at the count it had loaded: the row said a
 * thread was unread and nothing on screen said which one (#wg-mobile-sync:#256). Home counts the
 * reply (one more for a thread it lists, a summary reload for one it does not) and drops the thread
 * once it is read, so the inline count follows the row mark both ways.
 *
 * Only raises: a higher count the page knows stays, and a thread Home does not list (read, not
 * followed, a task conversation) keeps the page's own count. Nothing raised returns this map.
 */
internal fun Map<String, ThreadReplyMetadata>.withHomeFollowedThreadUnread(
    followedThreadUnread: Map<String, HomeFollowedThreadUnread>?,
): Map<String, ThreadReplyMetadata> {
    if (followedThreadUnread.isNullOrEmpty()) return this
    var raised: MutableMap<String, ThreadReplyMetadata>? = null
    for ((parentMessageId, metadata) in this) {
        val threadChannelId = metadata.threadChannelId ?: continue
        val counted = followedThreadUnread[threadChannelId]?.unreadCount ?: continue
        if (counted <= metadata.unreadReplyCount) continue
        val next = raised ?: toMutableMap().also { raised = it }
        next[parentMessageId] = metadata.copy(unreadReplyCount = counted)
    }
    return raised ?: this
}

internal enum class ThreadUnreadThreadJumpDirection {
    /** At the bottom, beside Back to Bottom: "Next Unread Thread (N)", the nearest one below. */
    Next,

    /** Alone at the top: "Earliest Unread Thread (N)", the topmost one above. */
    Earliest,
}

internal data class ThreadUnreadThreadJump(
    val direction: ThreadUnreadThreadJumpDirection,
    /** Every unread followed thread of the channel (threads, not replies). */
    val count: Int,
    /** The parent message to focus. */
    val targetMessageId: String,
    /**
     * The unread thread under [targetMessageId]: the jump prewarms its replies in the background
     * (artin: opening the thread right after the jump renders at once).
     */
    val targetThreadChannelId: String,
    /** What a tap does with a parent past the plan's history window ([threadUnreadJumpHistoryAction]). */
    val historyAction: ThreadUnreadJumpHistoryAction = ThreadUnreadJumpHistoryAction.FocusParent,
)

/**
 * Web ThreadUnreadJumpPill with the followed thread's `parentInHistory` / `repliesInHistory`
 * (server #11517, web #11494 / #11549): a parent behind the plan's history window is only the
 * history paywall in the channel, where the thread can't be opened to read it.
 */
internal enum class ThreadUnreadJumpHistoryAction {
    /** The ordinary jump: focus the parent (an older server, or a parent inside the window). */
    FocusParent,

    /** The parent is past the window but replies are inside it: open the thread (which reads it). */
    OpenThread,

    /** The parent and its replies are past the window: land on the paywall and read the thread, so the next tap moves on. */
    FocusParentAndRead,
}

/** Either field absent (older server) keeps the ordinary jump; the app compares no times or plans. */
internal fun threadUnreadJumpHistoryAction(parent: ThreadUnreadThreadParent?): ThreadUnreadJumpHistoryAction =
    when {
        parent?.parentInHistory != false -> ThreadUnreadJumpHistoryAction.FocusParent
        parent.repliesInHistory == true -> ThreadUnreadJumpHistoryAction.OpenThread
        parent.repliesInHistory == false -> ThreadUnreadJumpHistoryAction.FocusParentAndRead
        else -> ThreadUnreadJumpHistoryAction.FocusParent
    }

/**
 * An unread followed thread's parent message as the followed-threads list names it (web
 * `FollowedThread.parentMessageId` / `parentMessageCreatedAt`): how the pill reaches a parent the
 * page has not loaded. Home's unread summary carries no parent message, so the page resolves these
 * through its store (`SharedThreadIntent.ResolveUnreadThreadParents`).
 */
internal data class ThreadUnreadThreadParent(
    val threadChannelId: String,
    val parentChannelId: String,
    val parentMessageId: String,
    /** When the parent was posted; null from an older server. */
    val parentCreatedAtEpochMillis: Long? = null,
    /** Followed thread `parentInHistory` / `repliesInHistory` (server #11517); null from an older server. */
    val parentInHistory: Boolean? = null,
    val repliesInHistory: Boolean? = null,
)

/**
 * The followed-threads rows of [parentChannelId] with unread replies, as pill parents by thread id
 * (web `orderParentUnreadThreadsForJump`'s filter). Rows without a parent message are skipped.
 */
internal fun List<InboxItem>.toThreadUnreadThreadParents(parentChannelId: String): Map<String, ThreadUnreadThreadParent> {
    val parents = LinkedHashMap<String, ThreadUnreadThreadParent>()
    for (item in this) {
        if (item.unreadCount <= 0 || item.parentChannelId?.value != parentChannelId) continue
        val threadId = (item.threadChannelId ?: item.channelId).value.takeIf { it.isNotBlank() } ?: continue
        val parentMessageId = item.parentMessageId?.value?.takeIf { it.isNotBlank() } ?: continue
        parents[threadId] =
            ThreadUnreadThreadParent(
                threadChannelId = threadId,
                parentChannelId = parentChannelId,
                parentMessageId = parentMessageId,
                parentCreatedAtEpochMillis = item.parentMessageCreatedAt?.let(::parseRaftTimestampEpochMillisOrNull),
                parentInHistory = item.parentInHistory,
                repliesInHistory = item.repliesInHistory,
            )
    }
    return parents
}

/**
 * The thread parents among the loaded messages of [parentChannelId], by thread id, as pill parents.
 *
 * Kept before a jump replaces the loaded window (artin: the pill worked once on the phone). A thread
 * whose parent was loaded was never looked up ([threadUnreadThreadIdsNeedingParents] skips loaded
 * ones), so once the jump loaded only the messages around another parent it still counted in N but
 * had no target, and the pill disappeared. Remembered here, it is placed like any resolved parent.
 */
internal fun List<RaftThreadMessageItem>.toLoadedThreadParents(parentChannelId: String): Map<String, ThreadUnreadThreadParent> {
    val parents = LinkedHashMap<String, ThreadUnreadThreadParent>()
    for (message in this) {
        val threadId = message.threadChannelId?.takeIf { it.isNotBlank() } ?: continue
        if (message.id.isBlank()) continue
        parents.getOrPut(threadId) {
            ThreadUnreadThreadParent(
                threadChannelId = threadId,
                parentChannelId = parentChannelId,
                parentMessageId = message.id,
                parentCreatedAtEpochMillis = message.createdAtEpochMillis,
            )
        }
    }
    return parents
}

/** Web `LoadedMessageRange`: where the loaded messages end, to place a parent that is not loaded. */
internal data class ThreadJumpLoadedRange(
    /** createdAt of the newest loaded message, if known. */
    val newestCreatedAtEpochMillis: Long?,
    /** Newer messages exist past the loaded ones (reading history). */
    val hasNewer: Boolean,
)

/**
 * Web `placeUnrendered`: a parent that is not loaded is below only while newer messages are not
 * loaded and it is newer than the newest loaded one; otherwise it is in the older history above.
 */
internal fun threadUnloadedParentPlacement(
    parentCreatedAtEpochMillis: Long?,
    range: ThreadJumpLoadedRange,
): ThreadJumpPlacement {
    val newest = range.newestCreatedAtEpochMillis
    return if (range.hasNewer && parentCreatedAtEpochMillis != null && newest != null && parentCreatedAtEpochMillis > newest) {
        ThreadJumpPlacement.Below
    } else {
        ThreadJumpPlacement.Above
    }
}

/**
 * The unread threads whose parent is neither loaded (no loaded message carries the thread) nor
 * already resolved in [resolvedParents]: the ones the page must look up for the pill to reach them.
 */
internal fun threadUnreadThreadIdsNeedingParents(
    unreadThreadIds: Set<String>,
    messages: List<ThreadJumpParentCandidate>,
    resolvedParents: Map<String, ThreadUnreadThreadParent>,
): Set<String> {
    if (unreadThreadIds.isEmpty()) return emptySet()
    val loadedThreadIds = messages.mapNotNullTo(HashSet()) { it.threadChannelId }
    return unreadThreadIds.filterTo(LinkedHashSet()) { it !in loadedThreadIds && it !in resolvedParents }
}

/**
 * Web `ThreadUnreadJumpPill`: which unread-thread pill shows, if any.
 *
 * [messages] are the loaded messages top to bottom; [visibleMessageIndexes] the indexes of the
 * rows in view. A parent in view already shows its unread replies, so it is neither above nor
 * below. A parent that is not loaded is reached through [unloadedParents] (the followed-threads
 * list) and placed by [loadedRange] ([threadUnloadedParentPlacement]): one older than the loaded
 * messages is above all of them, one newer is below all of them. The nearest parent below wins
 * ("Next"); only when none is below does the topmost one above show ("Earliest"), so repeated taps
 * walk the channel top to bottom. A thread whose parent is neither loaded nor resolved still counts
 * in N but is no target until it resolves. [dismissedAtCount] hides the pill while N stays the
 * count it was dismissed at.
 */
internal fun projectThreadUnreadThreadJump(
    unreadThreadIds: Set<String>,
    messages: List<ThreadJumpParentCandidate>,
    visibleMessageIndexes: IntRange?,
    dismissedAtCount: Int?,
    unloadedParents: Map<String, ThreadUnreadThreadParent> = emptyMap(),
    loadedRange: ThreadJumpLoadedRange = ThreadJumpLoadedRange(newestCreatedAtEpochMillis = null, hasNewer = false),
): ThreadUnreadThreadJump? {
    val count = unreadThreadIds.size
    if (count == 0 || dismissedAtCount == count || visibleMessageIndexes == null) return null
    val messageIndexById = HashMap<String, Int>(messages.size)
    messages.forEachIndexed { index, message -> messageIndexById.getOrPut(message.messageId) { index } }
    // Each unread thread's loaded parent index: by the thread the row carries, else by the
    // resolved parent id (a row whose thread metadata has not arrived yet).
    val loadedIndexByThread = HashMap<String, Int>()
    for ((index, message) in messages.withIndex()) {
        val threadId = message.threadChannelId?.takeIf { it in unreadThreadIds } ?: continue
        loadedIndexByThread.getOrPut(threadId) { index }
    }
    var nearestBelowIndex: Int? = null
    var earliestAboveIndex: Int? = null
    // The unread thread each loaded candidate index stands for (the pill prewarms its replies).
    val threadByIndex = HashMap<Int, String>()
    // Unloaded parents, ordered by parent time (unknown last), as web orders the followed list.
    var unloadedBelow: ThreadUnreadThreadParent? = null
    var unloadedAbove: ThreadUnreadThreadParent? = null
    fun ThreadUnreadThreadParent.isEarlierThan(other: ThreadUnreadThreadParent?): Boolean =
        other == null ||
            (parentCreatedAtEpochMillis ?: Long.MAX_VALUE) < (other.parentCreatedAtEpochMillis ?: Long.MAX_VALUE)
    for (threadId in unreadThreadIds) {
        val parent = unloadedParents[threadId]
        val index = loadedIndexByThread[threadId] ?: parent?.let { messageIndexById[it.parentMessageId] }
        if (index != null) {
            threadByIndex.getOrPut(index) { threadId }
            when (threadJumpPlacement(index, visibleMessageIndexes)) {
                ThreadJumpPlacement.Above ->
                    if (earliestAboveIndex == null || index < earliestAboveIndex) earliestAboveIndex = index
                ThreadJumpPlacement.Below ->
                    if (nearestBelowIndex == null || index < nearestBelowIndex) nearestBelowIndex = index
                ThreadJumpPlacement.Visible -> Unit
            }
            continue
        }
        if (parent == null) continue
        when (threadUnloadedParentPlacement(parent.parentCreatedAtEpochMillis, loadedRange)) {
            ThreadJumpPlacement.Below -> if (parent.isEarlierThan(unloadedBelow)) unloadedBelow = parent
            else -> if (parent.isEarlierThan(unloadedAbove)) unloadedAbove = parent
        }
    }
    // A loaded parent below is nearer than any newer unloaded one; an unloaded parent above is
    // older (higher) than every loaded one.
    fun loadedTarget(index: Int) = messages[index].messageId to threadByIndex.getValue(index)
    fun unloadedTarget(parent: ThreadUnreadThreadParent) = parent.parentMessageId to parent.threadChannelId
    val nextTarget = nearestBelowIndex?.let(::loadedTarget) ?: unloadedBelow?.let(::unloadedTarget)
    val earliestTarget = unloadedAbove?.let(::unloadedTarget) ?: earliestAboveIndex?.let(::loadedTarget)
    fun jump(direction: ThreadUnreadThreadJumpDirection, target: Pair<String, String>) =
        ThreadUnreadThreadJump(
            direction = direction,
            count = count,
            targetMessageId = target.first,
            targetThreadChannelId = target.second,
            historyAction = threadUnreadJumpHistoryAction(unloadedParents[target.second]),
        )
    return when {
        nextTarget != null -> jump(ThreadUnreadThreadJumpDirection.Next, nextTarget)
        earliestTarget != null -> jump(ThreadUnreadThreadJumpDirection.Earliest, earliestTarget)
        else -> null
    }
}

/** A loaded message, for counting the ones that arrive below the reader. */
internal data class ThreadJumpArrival(
    val messageId: String,
    /** False for the reader's own local send (it takes them to the bottom anyway). */
    val countable: Boolean,
)

/**
 * Web ChatPanel `newMessageCount`: messages appended below while the reader is away from the
 * bottom. [lastMessageId] is the newest loaded message when this was last reduced.
 */
internal data class ThreadNewMessagesBelow(
    val count: Int = 0,
    val lastMessageId: String? = null,
)

/** Web: an append of more than this many rows at once is a page load, not new messages. */
internal const val ThreadNewMessagesBelowMaxBatch = 5

/**
 * Reduces [state] for the current [messages] (top to bottom).
 *
 *  - [awayFromBottom] false (the Back to Bottom pill is hidden: the reader follows the latest
 *    messages) clears the count;
 *  - rows appended after the previous newest message, at most [ThreadNewMessagesBelowMaxBatch]
 *    at once, add to it while the reader is away;
 *  - with newer messages not loaded ([canLoadMoreAfter]) appends are newer pages, not arrivals;
 *  - a list whose previous newest message is gone (replaced, reloaded) rebases without counting;
 *  - while the list's layout has not yet measured [messages] ([viewportMeasured] false) nothing
 *    changes: [awayFromBottom] is read from that stale layout. In the composition where a message
 *    arrives, the newest row is not laid out yet, so the pill reads hidden for that one frame;
 *    reducing then cleared the count and moved the frontier past the arrival, and the pill came
 *    back saying "Back to Bottom" with no count. The next reduction, once the layout has caught
 *    up, counts the arrival against the unchanged frontier.
 */
internal fun reduceThreadNewMessagesBelow(
    state: ThreadNewMessagesBelow,
    messages: List<ThreadJumpArrival>,
    awayFromBottom: Boolean,
    canLoadMoreAfter: Boolean,
    viewportMeasured: Boolean = true,
): ThreadNewMessagesBelow {
    if (!viewportMeasured) return state
    // Task #78: the reader's own local sends (sending / failed) are not arrivals and must not hide
    // the server messages that land around them, so the frontier is the newest countable message
    // (the loaded tail only when every row is local).
    val newest = (messages.lastOrNull { it.countable } ?: messages.lastOrNull())?.messageId
    if (!awayFromBottom) return ThreadNewMessagesBelow(count = 0, lastMessageId = newest)
    val previous = state.lastMessageId
    if (canLoadMoreAfter || previous == null || previous == newest) return state.copy(lastMessageId = newest)
    val previousIndex = messages.indexOfLast { it.messageId == previous }
    if (previousIndex < 0) return state.copy(lastMessageId = newest)
    val arrived = messages.subList(previousIndex + 1, messages.size).count { it.countable }
    return ThreadNewMessagesBelow(
        count = if (arrived <= ThreadNewMessagesBelowMaxBatch) state.count + arrived else state.count,
        lastMessageId = newest,
    )
}

/**
 * Web `bottomButtonCount = hasNewer ? currentUnreadCount : newMessageCount`: with newer messages
 * not loaded, the conversation's unread count; otherwise the arrivals since leaving the bottom.
 * 0 reads "Back to Bottom".
 */
internal fun threadBottomJumpCount(
    canLoadMoreAfter: Boolean,
    conversationUnreadCount: Int,
    newMessagesBelow: Int,
): Int = (if (canLoadMoreAfter) conversationUnreadCount else newMessagesBelow).coerceAtLeast(0)

/**
 * What the conversation page hands its message list for the jump pills. [unreadThreadPillEnabled]
 * is a channel (the web shows the unread-thread pill in channels only, not DMs or threads);
 * [homeFollowedThreadUnread] is Home's followed-thread
 * unread of this channel only (null until Home has this server loaded); [conversationUnreadCount]
 * is Home's unread count of this conversation.
 */
internal data class ThreadJumpInputs(
    val channelId: String? = null,
    val unreadThreadPillEnabled: Boolean = false,
    val homeFollowedThreadUnread: Map<String, HomeFollowedThreadUnread>? = null,
    val conversationUnreadCount: Int = 0,
    /** Parents of this channel's unread threads resolved from the followed-threads list, by thread id. */
    val unreadThreadParents: Map<String, ThreadUnreadThreadParent> = emptyMap(),
    /** The focus request nonce of the last pill jump ([SharedThreadState.unreadThreadJumpFocusNonce]). */
    val jumpFocusNonce: Int = 0,
    /** A pill jump is loading its parent ([SharedThreadState.unreadThreadJumpLoading]): the pill is busy. */
    val jumpLoading: Boolean = false,
    /** Pre-read unread latch for the floating `"↑ N unread"` jump pill on latest-open visits. */
    val entryUnreadLatch: ThreadEntryUnreadLatch? = null,
)

/** The loaded messages as thread-parent candidates, with the list's live reply state where it has one. */
internal fun threadJumpParentCandidates(
    messages: List<RaftThreadMessageItem>,
    replyMetadataByParentId: Map<String, ThreadReplyMetadata>,
): List<ThreadJumpParentCandidate> =
    messages.map { message ->
        val metadata = replyMetadataByParentId[message.id]
        if (metadata == null) {
            message.toThreadJumpParentCandidate()
        } else {
            ThreadJumpParentCandidate(
                messageId = message.id,
                threadChannelId = metadata.threadChannelId ?: message.threadChannelId,
                threadFollowed = metadata.isThreadFollowed,
                unreadReplyCount = metadata.unreadReplyCount,
            )
        }
    }
