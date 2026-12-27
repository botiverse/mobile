package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.Message
import build.raft.app.model.MessageId
import build.raft.app.model.MessageType
import build.raft.app.model.ServerId
import build.raft.app.model.ThreadId
import build.raft.app.model.ThreadUpdated
import build.raft.app.network.sync.ReplyPreview
import kotlin.random.Random
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/*
 * #wg-mobile-sync:#533 (Web parity with botiverse/slock #19098, #19099, #19108:
 * `packages/web/src/store/followedNotListed.ts` & `rememberedFollowedThreads.ts`):
 *
 * 1. `RememberedFollowedThreads`: remembers threads seen on the unread-only followed-thread list
 *    during this server session (`threadChannelId <-> parentMessageId`, bounded LRU 4,000), skipping
 *    unconfirmed/stale seeds. When a followed thread is marked read and drops off the unread-only
 *    list, remembering it here lets the next reply reload the followed list directly in one 1.5s
 *    window without asking `/channels/:id/threads`, until a local unfollow, a served
 *    `followed: false`, or a thread `notification_prefs:updated` / `NotificationLevelChanged`
 *    invalidates it.
 *
 * 2. `FollowedNotListedCoordinator`: gates followed-thread list reloads when a `thread:updated`
 *    reply lands in a thread not currently listed in the unread-only followed list:
 *    - `NotUnread` (own reply, open thread, already read, non-counting): no read, while still
 *      updating local follow knowledge via `noteReplyFollows` (own reply in a plain thread follows
 *      the viewer; mention/system reply invalidates stale `followed: false`).
 *    - `NotFollowed` (known not followed and no cause that could auto-follow, or ruled out by an
 *      earlier `followed: false` answer / local unfollow): no read.
 *    - `Reload` (known followed, mention, system line, joint parent, missing reply, or no parent
 *      channel id): coalesced list reload via `reloadRequest()`.
 *    - `Ask` (follow unknown / parent unknown / parent authored / 1:1 DM with parent channel id):
 *      batched, jittered (1.5-4s) `GET /channels/:id/threads?parentMessageIds=` read carrying
 *      `X-Raft-Fetch-Reason: realtime_fallback`, `X-Raft-Fetch-Trigger: followed_not_listed_ask`,
 *      `X-Raft-Fetch-Coalesced: <N>`, bounded to concurrency 2, chunks of 500 IDs, and falling back
 *      to a single `reloadRequestNow()` when a window spans > 5 channels or a summary confirms
 *      followed / omits `followed` / fails — never stacking another 1.5s wait.
 *    - `followedWhenQueued` race guard (`slock#19099`): snapshots follow state + per-parent epoch
 *      at queue time so a late `followed: false` answer never overwrites a newer follow or prefs
 *      change that landed while the read was queued or in flight.
 */

/** Max entries retained in [RememberedFollowedThreads] per server session (web `LISTED_FOLLOWED_CAP`). */
@RaftCoreInternalApi const val FOLLOWED_THREAD_REMEMBERED_CAP: Int = 4_000

/** Minimum jittered batching delay before issuing `followed_not_listed_ask` summary reads (ms). */
@RaftCoreInternalApi const val FOLLOWED_SUMMARY_ASK_DELAY_MIN_MS: Long = 1_500L

/** Exclusive upper bound of the jittered batching delay (ms; web `FOLLOWED_SUMMARY_ASK_DELAY_MAX_MS`). */
@RaftCoreInternalApi const val FOLLOWED_SUMMARY_ASK_DELAY_MAX_MS: Long = 4_000L

/** Max concurrent per-channel summary reads in flight (web `FOLLOWED_SUMMARY_ASK_CONCURRENCY`). */
@RaftCoreInternalApi const val FOLLOWED_SUMMARY_ASK_CONCURRENCY: Int = 2

/** More parent channels than this in one batch window falls back to one immediate list reload. */
@RaftCoreInternalApi const val FOLLOWED_SUMMARY_ASK_CHANNELS_MAX: Int = 5

/**
 * Max parentMessageIds per `GET /channels/:id/threads` request. The route takes 500, but the ids travel
 * in the address and production answers 414 above about 8 KB: 200 ids pass, 210 do not (2026-12-24).
 */
@RaftCoreInternalApi const val CHANNEL_THREADS_PARENT_IDS_PER_REQUEST: Int = 150

@RaftCoreInternalApi const val FOLLOWED_SUMMARY_ASK_IDS_MAX: Int = CHANNEL_THREADS_PARENT_IDS_PER_REQUEST

/** Max `threadChannelId`s retained in `answeredNotFollowed` (web `ANSWERED_CAP`). */
@RaftCoreInternalApi const val FOLLOWED_ANSWERED_NOT_FOLLOWED_CAP: Int = 2_000

private const val FOLLOWED_SERVED_STATE_CAP: Int = 4_000

private val PlainFollowedParentChannelTypes: Set<String> = setOf("channel", "private", "dm")

private val AskableCauses: Set<ActivityUnfollowedListingCause> =
    setOf(
        ActivityUnfollowedListingCause.FollowUnknown,
        ActivityUnfollowedListingCause.ParentUnknown,
        ActivityUnfollowedListingCause.Authored,
        ActivityUnfollowedListingCause.DmParticipant,
    )

private val RuledOutByAnswerCauses: Set<ActivityUnfollowedListingCause> =
    setOf(
        ActivityUnfollowedListingCause.ParentUnknown,
        ActivityUnfollowedListingCause.Authored,
        ActivityUnfollowedListingCause.DmParticipant,
    )

/** Outcome of deciding how to handle a reply into a thread absent from the unread-only followed list. */
@RaftCoreInternalApi enum class FollowedMissDecision(val wireValue: String) {
    NotUnread("not_unread"),
    NotFollowed("not_followed"),
    Reload("reload"),
    Ask("ask"),
}

/** Facts of a `thread:updated` reply into a thread not currently listed in the unread-only followed list. */
@RaftCoreInternalApi data class FollowedThreadMiss(
    val parentMessageId: String,
    val threadChannelId: String,
    val parentChannelId: String?,
    val parentChannelType: String?,
    val replyChannelType: String?,
    val latestReply: Message?,
    val isUnreadForViewer: Boolean,
)

/**
 * Per-server session memory of followed threads seen on non-stale unread-only lists (`slock#19108`
 * `rememberedFollowedThreads.ts`). Supports both channel-only entries (`HomeSnapshot.followedThreadUnread`)
 * and bidirectional `threadChannelId <-> parentMessageId` entries (`ThreadSummary` / `InboxItem`).
 */
@RaftCoreInternalApi class RememberedFollowedThreads(
    private val cap: Int = FOLLOWED_THREAD_REMEMBERED_CAP,
) {
    private val lock = SynchronizedObject()
    private val rememberedChannels = linkedSetOf<String>()
    private val channelToParent = linkedMapOf<String, String>()
    private val parentToChannel = linkedMapOf<String, String>()

    fun remember(threadChannelId: String, parentMessageId: String? = null) {
        val cleanThread = threadChannelId.trim().takeIf(String::isNotEmpty) ?: return
        val cleanParent = parentMessageId?.trim()?.takeIf(String::isNotEmpty)
        synchronized(lock) {
            if (cleanParent != null) {
                val oldThread = parentToChannel[cleanParent]
                if (oldThread != null && oldThread != cleanThread) {
                    channelToParent.remove(oldThread)
                    rememberedChannels.remove(oldThread)
                }
                val oldParent = channelToParent[cleanThread]
                if (oldParent != null && oldParent != cleanParent) {
                    parentToChannel.remove(oldParent)
                }
                channelToParent.remove(cleanThread)
                parentToChannel.remove(cleanParent)
                channelToParent[cleanThread] = cleanParent
                parentToChannel[cleanParent] = cleanThread
            }
            rememberedChannels.remove(cleanThread)
            rememberedChannels.add(cleanThread)
            evictToCapLocked()
        }
    }

    fun forget(threadChannelId: String? = null, parentMessageId: String? = null) {
        val cleanThread = threadChannelId?.trim()?.takeIf(String::isNotEmpty)
        val cleanParent = parentMessageId?.trim()?.takeIf(String::isNotEmpty)
        synchronized(lock) {
            if (cleanThread == null && cleanParent == null) {
                rememberedChannels.clear()
                channelToParent.clear()
                parentToChannel.clear()
                return
            }
            if (cleanThread != null) {
                rememberedChannels.remove(cleanThread)
                val mappedParent = channelToParent.remove(cleanThread)
                if (mappedParent != null && parentToChannel[mappedParent] == cleanThread) {
                    parentToChannel.remove(mappedParent)
                }
            }
            if (cleanParent != null) {
                val mappedThread = parentToChannel.remove(cleanParent)
                if (mappedThread != null) {
                    rememberedChannels.remove(mappedThread)
                    if (channelToParent[mappedThread] == cleanParent) {
                        channelToParent.remove(mappedThread)
                    }
                }
            }
        }
    }

    fun parentMessageIdOf(threadChannelId: String): String? {
        val cleanThread = threadChannelId.trim().takeIf(String::isNotEmpty) ?: return null
        return synchronized(lock) { channelToParent[cleanThread] }
    }

    fun isRemembered(parentMessageId: String? = null, threadChannelId: String? = null): Boolean {
        val cleanParent = parentMessageId?.trim()?.takeIf(String::isNotEmpty)
        val cleanThread = threadChannelId?.trim()?.takeIf(String::isNotEmpty)
        if (cleanParent == null && cleanThread == null) return false
        return synchronized(lock) {
            (cleanThread != null && cleanThread in rememberedChannels) ||
                (cleanParent != null && cleanParent in parentToChannel)
        }
    }

    /**
     * Records non-stale followed threads from `channels/unread?summary=1` (`slock#19108`: skips
     * unconfirmed/stale seeds and any locally unfollowed threads).
     */
    fun syncFromFollowedUnread(
        followedThreadUnread: Map<String, HomeFollowedThreadUnread>,
        unconfirmedOrStale: Boolean,
        locallyUnfollowedThreadIds: Set<String> = emptySet(),
    ) {
        if (unconfirmedOrStale || followedThreadUnread.isEmpty()) return
        synchronized(lock) {
            for (threadId in followedThreadUnread.keys) {
                val cleanThread = threadId.trim()
                if (cleanThread.isEmpty() || cleanThread in locallyUnfollowedThreadIds) continue
                rememberedChannels.remove(cleanThread)
                rememberedChannels.add(cleanThread)
            }
            evictToCapLocked()
        }
    }

    private fun evictToCapLocked() {
        val limit = cap.coerceAtLeast(1)
        while (rememberedChannels.size > limit) {
            val evictThread = rememberedChannels.first()
            rememberedChannels.remove(evictThread)
            val evictParent = channelToParent.remove(evictThread)
            if (evictParent != null && parentToChannel[evictParent] == evictThread) {
                parentToChannel.remove(evictParent)
            }
        }
    }
}

/**
 * Default jittered batching delay `[1500, 4000)` ms (web `askDelayMs`).
 */
@RaftCoreInternalApi fun defaultFollowedSummaryAskDelayMillis(): Long =
    Random.nextLong(FOLLOWED_SUMMARY_ASK_DELAY_MIN_MS, FOLLOWED_SUMMARY_ASK_DELAY_MAX_MS)

/**
 * Coordinates reload gating, batched summary asks, `followedWhenQueued` race protection, and
 * session-remembered follows for replies into unlisted threads (`slock#19098/#19099/#19108`).
 *
 * Instance-owned (no top-level mutable state) and synchronized for multi-platform safety.
 */
@RaftCoreInternalApi class FollowedNotListedCoordinator(
    private val scope: CoroutineScope,
    private val isVisible: () -> Boolean = { true },
    private val currentServerId: () -> String?,
    private val summaryFetcher: (
        suspend (serverId: ServerId, parentChannelId: ChannelId, parentMessageIds: List<MessageId>) -> Map<String, Boolean?>?
    )? = null,
    private val reloadRequest: () -> Unit,
    private val reloadRequestNow: () -> Unit = reloadRequest,
    private val nextAskDelayMillis: () -> Long = ::defaultFollowedSummaryAskDelayMillis,
    private val diagnosticsLogger: (String) -> Unit = {},
    private val scopeProvider: () -> CoroutineScope = { scope },
) {
    private data class SummaryRead(
        val channelId: String,
        val threads: Map<String, String>,
        val reloadOnce: () -> Unit,
    )

    private data class QueuedFollowSnapshot(
        val servedFollowed: Boolean?,
        val localOverride: Boolean?,
        val parentEpoch: Long,
        val threadEpoch: Long,
        val globalEpoch: Long,
    )

    private data class PendingUnfollowRollback(
        val wasRemembered: Boolean,
        val rememberedParentId: String?,
        val previousServedFollowed: Boolean?,
        val previousServedThreadFollowed: Boolean?,
        val previousThreadOverride: Boolean?,
        val previousParentOverride: Boolean?,
    )

    private val lock = SynchronizedObject()
    private val remembered = RememberedFollowedThreads()
    private val localFollowOverridesByThread = linkedMapOf<String, Boolean>()
    private val localFollowOverridesByParent = linkedMapOf<String, Boolean>()
    private val pendingUnfollowRollbacks = mutableMapOf<String, PendingUnfollowRollback>()
    private val servedFollowedByParent = linkedMapOf<String, Boolean>()
    private val servedFollowedByThread = linkedMapOf<String, Boolean>()
    private val stateParentByThread = linkedMapOf<String, String>()
    private val parentByThreadChannel = linkedMapOf<String, String>()
    private val answeredNotFollowed = linkedSetOf<String>()
    private val followEpochByParent = linkedMapOf<String, Long>()
    private val threadEpochByThreadChannel = linkedMapOf<String, Long>()
    private var nextFollowEpoch: Long = 1L
    private var globalFollowEpoch: Long = 0L

    private fun Job?.isLive(): Boolean = this != null && !isCompleted && !isCancelled

    private var pending = linkedMapOf<String, LinkedHashMap<String, String>>()
    private val asking = mutableSetOf<String>()
    private val followedWhenQueued = mutableMapOf<String, QueuedFollowSnapshot>()
    private val queue = ArrayDeque<SummaryRead>()
    private var running: Int = 0
    private var batchJob: Job? = null
    private val inFlightJobs = mutableSetOf<Job>()
    private var generation: Long = 0L

    /** Resolves locally known follow state with web `knownThreadFollow` precedence. */
    fun knownThreadFollow(
        parentMessageId: String,
        threadChannelId: String,
        currentlyListed: Boolean,
        externalFollowed: Boolean? = null,
    ): ActivityKnownThreadFollow =
        synchronized(lock) {
            knownThreadFollowLocked(
                parentMessageId = parentMessageId,
                threadChannelId = threadChannelId,
                currentlyListed = currentlyListed,
                externalFollowed = externalFollowed,
            )
        }

    /** Pure decision matching web `followedMissDecision`. */
    fun decide(
        miss: FollowedThreadMiss,
        viewerId: String?,
        currentlyListed: Boolean,
        parentMessage: ActivityKnownParentMessage?,
        externalFollowed: Boolean? = null,
    ): FollowedMissDecision =
        synchronized(lock) {
            decideLocked(
                miss = miss,
                viewerId = viewerId,
                currentlyListed = currentlyListed,
                parentMessage = parentMessage,
                externalFollowed = externalFollowed,
            )
        }

    /**
     * Handles one `thread:updated` reply into a thread absent from the unread-only followed list:
     * decides the action, runs `noteReplyFollows` (even when `NotUnread`), and schedules either a
     * coalesced list reload or a batched summary ask.
     */
    fun onUnlistedThreadReply(
        miss: FollowedThreadMiss,
        viewerId: String?,
        currentlyListed: Boolean,
        parentMessage: ActivityKnownParentMessage?,
        externalFollowed: Boolean? = null,
    ): FollowedMissDecision {
        val visibleNow = isVisible()
        var shouldReload = false
        var batchToStart: Job? = null
        val decision =
            synchronized(lock) {
                val cleanThread = miss.threadChannelId.trim()
                val cleanParent = miss.parentMessageId.trim()
                if (cleanThread.isNotEmpty() && cleanParent.isNotEmpty()) {
                    putBounded(parentByThreadChannel, cleanThread, cleanParent, FOLLOWED_SERVED_STATE_CAP)
                }
                val chosen =
                    decideLocked(
                        miss = miss,
                        viewerId = viewerId,
                        currentlyListed = currentlyListed,
                        parentMessage = parentMessage,
                        externalFollowed = externalFollowed,
                    )
                noteReplyFollowsLocked(miss, viewerId)
                when (chosen) {
                    FollowedMissDecision.Reload -> shouldReload = true
                    FollowedMissDecision.Ask -> {
                        val parentChannelId = miss.parentChannelId?.trim()?.takeIf(String::isNotEmpty)
                        if (
                            parentChannelId == null ||
                            !visibleNow ||
                            summaryFetcher == null ||
                            cleanParent.isEmpty() ||
                            cleanThread.isEmpty()
                        ) {
                            shouldReload = true
                        } else {
                            batchToStart = enqueueSummaryAskLocked(parentChannelId, cleanParent, cleanThread)
                        }
                    }
                    FollowedMissDecision.NotUnread,
                    FollowedMissDecision.NotFollowed -> Unit
                }
                chosen
            }
        batchToStart?.start()
        if (shouldReload) reloadRequest()
        return decision
    }

    /**
     * Updates cached follow state from a `thread:updated` reply without triggering any network read
     * (used while Home is hidden so own replies, mentions, and system lines never leave stale
     * `followed: false` answers behind).
     */
    fun noteReplyFollows(miss: FollowedThreadMiss, viewerId: String?) {
        synchronized(lock) {
            noteReplyFollowsLocked(miss, viewerId)
        }
    }

    /** Records non-stale followed threads loaded from Home's unread summary. */
    fun noteFollowedUnreadLoaded(
        followedThreadUnread: Map<String, HomeFollowedThreadUnread>,
        stale: Boolean,
        locallyUnfollowedThreadIds: Set<String> = emptySet(),
    ) {
        if (stale || followedThreadUnread.isEmpty()) return
        synchronized(lock) {
            val unfollowed =
                buildSet {
                    addAll(locallyUnfollowedThreadIds)
                    localFollowOverridesByThread.forEach { (threadId, followed) ->
                        if (!followed) add(threadId)
                    }
                }
            for (rawThreadId in followedThreadUnread.keys) {
                val cleanThread = rawThreadId.trim()
                if (cleanThread.isEmpty() || cleanThread in unfollowed) continue
                val mappedParent = resolveParentLocked(cleanThread)
                if (mappedParent != null && localFollowOverridesByParent[mappedParent] == false) continue
                answeredNotFollowed.remove(cleanThread)
                putBounded(servedFollowedByThread, cleanThread, true, FOLLOWED_SERVED_STATE_CAP)
                bumpThreadEpochLocked(cleanThread)
                if (mappedParent != null) {
                    recordServedFollowedLocked(mappedParent, cleanThread, true)
                    bumpParentEpochLocked(mappedParent)
                }
                remembered.remember(cleanThread, mappedParent)
            }
        }
    }

    /** Records an authoritative served `followed` value from a thread summary response. */
    fun noteServedSummary(
        parentMessageId: String,
        threadChannelId: String,
        followed: Boolean,
    ) {
        val cleanParent = parentMessageId.trim().takeIf(String::isNotEmpty) ?: return
        val cleanThread = threadChannelId.trim().takeIf(String::isNotEmpty) ?: return
        synchronized(lock) {
            recordServedFollowedLocked(cleanParent, cleanThread, followed)
            bumpParentEpochLocked(cleanParent)
            bumpThreadEpochLocked(cleanThread)
            if (followed) {
                answeredNotFollowed.remove(cleanThread)
                remembered.remember(cleanThread, cleanParent)
            } else {
                remembered.forget(cleanThread, cleanParent)
            }
        }
    }

    /** Records a local explicit follow (e.g. `NoteLoungeThreadFollowed`), clearing any stale unfollow override. */
    fun noteLocalThreadFollow(
        threadChannelId: String,
        parentMessageId: String? = null,
    ) {
        val cleanThread = threadChannelId.trim().takeIf(String::isNotEmpty) ?: return
        synchronized(lock) {
            val resolvedParent = resolveParentLocked(cleanThread, parentMessageId)
            answeredNotFollowed.remove(cleanThread)
            pendingUnfollowRollbacks.remove(cleanThread)
            putBounded(localFollowOverridesByThread, cleanThread, true, FOLLOWED_SERVED_STATE_CAP)
            putBounded(servedFollowedByThread, cleanThread, true, FOLLOWED_SERVED_STATE_CAP)
            remembered.remember(cleanThread, resolvedParent)
            bumpThreadEpochLocked(cleanThread)
            if (resolvedParent != null) {
                putBounded(localFollowOverridesByParent, resolvedParent, true, FOLLOWED_SERVED_STATE_CAP)
                recordServedFollowedLocked(resolvedParent, cleanThread, true)
                bumpParentEpochLocked(resolvedParent)
            }
        }
    }

    /** Records local optimistic unfollow / confirm / rollback (`HomeThreadUnfollowPhase`). */
    fun noteLocalThreadUnfollow(
        threadChannelId: String,
        phase: HomeThreadUnfollowPhase,
        parentMessageId: String? = null,
    ) {
        val cleanThread = threadChannelId.trim().takeIf(String::isNotEmpty) ?: return
        synchronized(lock) {
            val resolvedParent = resolveParentLocked(cleanThread, parentMessageId)
            if (resolvedParent != null) {
                putBounded(parentByThreadChannel, cleanThread, resolvedParent, FOLLOWED_SERVED_STATE_CAP)
            }
            when (phase) {
                HomeThreadUnfollowPhase.Unfollowed -> {
                    if (cleanThread !in pendingUnfollowRollbacks) {
                        pendingUnfollowRollbacks[cleanThread] =
                            PendingUnfollowRollback(
                                wasRemembered = remembered.isRemembered(resolvedParent, cleanThread),
                                rememberedParentId = resolvedParent,
                                previousServedFollowed = resolvedParent?.let(servedFollowedByParent::get),
                                previousServedThreadFollowed = servedFollowedByThread[cleanThread],
                                previousThreadOverride = localFollowOverridesByThread[cleanThread],
                                previousParentOverride = resolvedParent?.let(localFollowOverridesByParent::get),
                            )
                    }
                    remembered.forget(cleanThread, resolvedParent)
                    putBounded(localFollowOverridesByThread, cleanThread, false, FOLLOWED_SERVED_STATE_CAP)
                    bumpThreadEpochLocked(cleanThread)
                    if (resolvedParent != null) {
                        putBounded(stateParentByThread, cleanThread, resolvedParent, FOLLOWED_SERVED_STATE_CAP)
                        putBounded(localFollowOverridesByParent, resolvedParent, false, FOLLOWED_SERVED_STATE_CAP)
                        bumpParentEpochLocked(resolvedParent)
                    }
                }
                HomeThreadUnfollowPhase.Confirmed -> {
                    pendingUnfollowRollbacks.remove(cleanThread)
                    remembered.forget(cleanThread, resolvedParent)
                    putBounded(localFollowOverridesByThread, cleanThread, false, FOLLOWED_SERVED_STATE_CAP)
                    bumpThreadEpochLocked(cleanThread)
                    if (resolvedParent != null) {
                        putBounded(stateParentByThread, cleanThread, resolvedParent, FOLLOWED_SERVED_STATE_CAP)
                        putBounded(localFollowOverridesByParent, resolvedParent, false, FOLLOWED_SERVED_STATE_CAP)
                        bumpParentEpochLocked(resolvedParent)
                    }
                }
                HomeThreadUnfollowPhase.Restored -> {
                    val rollback = pendingUnfollowRollbacks.remove(cleanThread)
                    val targetParent = rollback?.rememberedParentId ?: resolvedParent
                    bumpThreadEpochLocked(cleanThread)
                    if (rollback != null) {
                        if (rollback.previousThreadOverride == null) {
                            localFollowOverridesByThread.remove(cleanThread)
                        } else {
                            putBounded(localFollowOverridesByThread, cleanThread, rollback.previousThreadOverride, FOLLOWED_SERVED_STATE_CAP)
                        }
                        if (rollback.previousServedThreadFollowed == null) {
                            servedFollowedByThread.remove(cleanThread)
                        } else {
                            putBounded(servedFollowedByThread, cleanThread, rollback.previousServedThreadFollowed, FOLLOWED_SERVED_STATE_CAP)
                        }
                        if (targetParent != null) {
                            if (rollback.previousParentOverride == null) {
                                localFollowOverridesByParent.remove(targetParent)
                            } else {
                                putBounded(localFollowOverridesByParent, targetParent, rollback.previousParentOverride, FOLLOWED_SERVED_STATE_CAP)
                                putBounded(stateParentByThread, cleanThread, targetParent, FOLLOWED_SERVED_STATE_CAP)
                            }
                            if (rollback.previousServedFollowed != null) {
                                recordServedFollowedLocked(targetParent, cleanThread, rollback.previousServedFollowed)
                            }
                            bumpParentEpochLocked(targetParent)
                        }
                        if (rollback.wasRemembered) {
                            remembered.remember(cleanThread, targetParent)
                        }
                    } else {
                        localFollowOverridesByThread.remove(cleanThread)
                        if (targetParent != null) {
                            localFollowOverridesByParent.remove(targetParent)
                            bumpParentEpochLocked(targetParent)
                        }
                    }
                }
            }
        }
    }

    /**
     * Thread follow changed on any device (`NotificationLevelChanged` scope `"thread"`):
     * forgets cached answers, remembered follow, local override, and served `followed` for that
     * thread (or all threads when [threadChannelId] is null).
     */
    fun noteThreadFollowChanged(
        serverId: String?,
        threadChannelId: String?,
    ) {
        val cleanThread = threadChannelId?.trim()?.takeIf(String::isNotEmpty)
        val cleanServer = serverId?.trim()?.takeIf(String::isNotEmpty)
        synchronized(lock) {
            val activeServer = currentServerId()?.trim()?.takeIf(String::isNotEmpty)
            if (cleanServer != null && activeServer != null && cleanServer != activeServer) return
            if (cleanThread == null) {
                answeredNotFollowed.clear()
                remembered.forget()
                localFollowOverridesByThread.clear()
                localFollowOverridesByParent.clear()
                pendingUnfollowRollbacks.clear()
                servedFollowedByParent.clear()
                servedFollowedByThread.clear()
                stateParentByThread.clear()
                parentByThreadChannel.clear()
                globalFollowEpoch += 1L
                return
            }
            answeredNotFollowed.remove(cleanThread)
            val mappedParent = resolveParentLocked(cleanThread)
            remembered.forget(cleanThread, mappedParent)
            localFollowOverridesByThread.remove(cleanThread)
            servedFollowedByThread.remove(cleanThread)
            stateParentByThread.remove(cleanThread)
            pendingUnfollowRollbacks.remove(cleanThread)
            bumpThreadEpochLocked(cleanThread)
            if (mappedParent != null) {
                localFollowOverridesByParent.remove(mappedParent)
                servedFollowedByParent.remove(mappedParent)
                bumpParentEpochLocked(mappedParent)
            }
        }
    }

    /** Test seam & server switch / logout reset: drops pending reads, in-flight answers, and cached state. */
    fun reset() {
        val jobsToCancel = mutableListOf<Job>()
        synchronized(lock) {
            batchJob?.let { jobsToCancel += it }
            batchJob = null
            jobsToCancel += inFlightJobs
            inFlightJobs.clear()
            pending = linkedMapOf()
            asking.clear()
            followedWhenQueued.clear()
            queue.clear()
            running = 0
            generation += 1L
            globalFollowEpoch += 1L
            answeredNotFollowed.clear()
            remembered.forget()
            localFollowOverridesByThread.clear()
            localFollowOverridesByParent.clear()
            pendingUnfollowRollbacks.clear()
            servedFollowedByParent.clear()
            servedFollowedByThread.clear()
            stateParentByThread.clear()
            parentByThreadChannel.clear()
            followEpochByParent.clear()
            threadEpochByThreadChannel.clear()
        }
        jobsToCancel.forEach { it.cancel() }
    }

    @RaftCoreInternalApi fun servedFollowedForTest(parentMessageId: String): Boolean? =
        synchronized(lock) { servedFollowedByParent[parentMessageId] }

    @RaftCoreInternalApi fun isRememberedForTest(parentMessageId: String? = null, threadChannelId: String? = null): Boolean =
        remembered.isRemembered(parentMessageId, threadChannelId)

    private fun knownThreadFollowLocked(
        parentMessageId: String,
        threadChannelId: String,
        currentlyListed: Boolean,
        externalFollowed: Boolean?,
    ): ActivityKnownThreadFollow {
        val override = resolveLocalOverrideLocked(parentMessageId, threadChannelId)
        if (override != null) {
            return if (override) ActivityKnownThreadFollow.Followed else ActivityKnownThreadFollow.UnfollowedHere
        }
        if (currentlyListed) return ActivityKnownThreadFollow.Followed
        val served =
            servedFollowedByThread[threadChannelId]
                ?: servedFollowedByParent[parentMessageId]
                ?: externalFollowed
        if (served != null) {
            return if (served) ActivityKnownThreadFollow.Followed else ActivityKnownThreadFollow.NotFollowed
        }
        if (remembered.isRemembered(parentMessageId, threadChannelId)) {
            return ActivityKnownThreadFollow.Followed
        }
        return ActivityKnownThreadFollow.Unknown
    }

    private fun decideLocked(
        miss: FollowedThreadMiss,
        viewerId: String?,
        currentlyListed: Boolean,
        parentMessage: ActivityKnownParentMessage?,
        externalFollowed: Boolean?,
    ): FollowedMissDecision {
        if (!miss.isUnreadForViewer) return FollowedMissDecision.NotUnread
        val reply = miss.latestReply ?: return FollowedMissDecision.Reload
        val follow =
            knownThreadFollowLocked(
                parentMessageId = miss.parentMessageId,
                threadChannelId = miss.threadChannelId,
                currentlyListed = currentlyListed,
                externalFollowed = externalFollowed,
            )
        if (follow == ActivityKnownThreadFollow.Followed) return FollowedMissDecision.Reload
        // Web `followedNotListed.ts`: a mention, a system line, or a joint/non-plain parent
        // always reloads the followed list directly (never waits on a summary ask that could drop
        // a concurrent mention while an earlier ask is in flight).
        val cleanViewerId = viewerId?.trim()?.takeIf(String::isNotEmpty)
        val normalizedReplyType = miss.replyChannelType?.trim()?.lowercase()
        val normalizedParentType = miss.parentChannelType?.trim()?.lowercase()
        if (
            normalizedReplyType != "thread" ||
            normalizedParentType == null ||
            normalizedParentType !in PlainFollowedParentChannelTypes
        ) {
            return FollowedMissDecision.Reload
        }
        if (
            reply.messageType == MessageType.System ||
            reply.author.kind == MemberKind.System ||
            reply.author.id.value == "system"
        ) {
            return FollowedMissDecision.Reload
        }
        if (cleanViewerId != null && reply.mentions.any { mention -> mention.type == "user" && mention.id == cleanViewerId }) {
            return FollowedMissDecision.Reload
        }
        // Filter Unread: Activity All overlay has no say over the unread-only followed list.
        val cause =
            threadReplyMayListUnfollowed(
                viewerId = viewerId,
                reply = reply,
                follow = follow,
                parentChannelType = miss.parentChannelType,
                replyChannelType = miss.replyChannelType,
                parentMessage = parentMessage,
                filter = InboxFilter.Unread,
                listComplete = true,
            ) ?: return FollowedMissDecision.NotFollowed
        if (
            cause in RuledOutByAnswerCauses &&
            (follow == ActivityKnownThreadFollow.UnfollowedHere ||
                (follow != ActivityKnownThreadFollow.Unknown && miss.threadChannelId in answeredNotFollowed))
        ) {
            return FollowedMissDecision.NotFollowed
        }
        if (cause in AskableCauses && !miss.parentChannelId.isNullOrBlank()) {
            return FollowedMissDecision.Ask
        }
        return FollowedMissDecision.Reload
    }

    private fun noteReplyFollowsLocked(miss: FollowedThreadMiss, viewerId: String?) {
        val reply = miss.latestReply ?: return
        val cleanViewerId = viewerId?.trim()?.takeIf(String::isNotEmpty) ?: return
        val own = reply.author.kind == MemberKind.Human && reply.author.id.value == cleanViewerId
        val mentioned = reply.mentions.any { mention -> mention.type == "user" && mention.id == cleanViewerId }
        val system =
            reply.messageType == MessageType.System ||
                reply.author.kind == MemberKind.System ||
                reply.author.id.value == "system"
        if (!own && !mentioned && !system) return
        answeredNotFollowed.remove(miss.threadChannelId)
        val normalizedReplyType = miss.replyChannelType?.trim()?.lowercase()
        val normalizedParentType = miss.parentChannelType?.trim()?.lowercase()
        val ownPlainReply =
            own &&
                normalizedReplyType == "thread" &&
                normalizedParentType != null &&
                normalizedParentType in PlainFollowedParentChannelTypes
        if (ownPlainReply) {
            // Own reply into a plain thread follows the viewer (reactivating an unfollow).
            if (localFollowOverridesByThread[miss.threadChannelId] == false) {
                localFollowOverridesByThread.remove(miss.threadChannelId)
            }
            if (localFollowOverridesByParent[miss.parentMessageId] == false) {
                localFollowOverridesByParent.remove(miss.parentMessageId)
            }
            pendingUnfollowRollbacks.remove(miss.threadChannelId)
            recordServedFollowedLocked(miss.parentMessageId, miss.threadChannelId, true)
            remembered.remember(miss.threadChannelId, miss.parentMessageId)
            bumpParentEpochLocked(miss.parentMessageId)
            bumpThreadEpochLocked(miss.threadChannelId)
            return
        }
        // A served `true` stays: a mention or a system line unfollows no one.
        if (servedFollowedByThread[miss.threadChannelId] == true || servedFollowedByParent[miss.parentMessageId] == true) return
        val removedParent = servedFollowedByParent.remove(miss.parentMessageId) != null
        val removedThread = servedFollowedByThread.remove(miss.threadChannelId) != null
        if (removedParent || removedThread || miss.parentMessageId in asking) {
            bumpParentEpochLocked(miss.parentMessageId)
            bumpThreadEpochLocked(miss.threadChannelId)
        }
    }

    private fun enqueueSummaryAskLocked(
        parentChannelId: String,
        cleanParentId: String,
        cleanThreadId: String,
    ): Job? {
        if (cleanParentId in asking) return null
        asking += cleanParentId
        followedWhenQueued[cleanParentId] =
            QueuedFollowSnapshot(
                servedFollowed = servedFollowedByThread[cleanThreadId] ?: servedFollowedByParent[cleanParentId],
                localOverride = resolveLocalOverrideLocked(cleanParentId, cleanThreadId),
                parentEpoch = followEpochByParent[cleanParentId] ?: 0L,
                threadEpoch = threadEpochByThreadChannel[cleanThreadId] ?: 0L,
                globalEpoch = globalFollowEpoch,
            )
        val parents = pending.getOrPut(parentChannelId) { linkedMapOf() }
        parents[cleanParentId] = cleanThreadId
        if (batchJob.isLive()) return null
        val expectedGen = generation
        val delayMs = nextAskDelayMillis().coerceAtLeast(0L)
        return scopeProvider().launch(start = CoroutineStart.LAZY) {
            if (delayMs > 0L) delay(delayMs)
            flushPending(expectedGen)
        }.also { batchJob = it }
    }

    private fun flushPending(expectedGeneration: Long) {
        var overflowReload = false
        val jobsToStart = mutableListOf<Job>()
        synchronized(lock) {
            if (expectedGeneration != generation) return
            batchJob = null
            val batch = pending
            pending = linkedMapOf()
            if (batch.isEmpty()) return
            if (batch.size > FOLLOWED_SUMMARY_ASK_CHANNELS_MAX) {
                for (threads in batch.values) {
                    for (parentMessageId in threads.keys) {
                        asking.remove(parentMessageId)
                        followedWhenQueued.remove(parentMessageId)
                    }
                }
                overflowReload = true
            } else {
                val reloadGuard = SynchronizedObject()
                var reloaded = false
                val reloadOnce: () -> Unit = {
                    val shouldRun =
                        synchronized(reloadGuard) {
                            if (reloaded) false else {
                                reloaded = true
                                true
                            }
                        }
                    if (shouldRun) reloadRequestNow()
                }
                for ((channelId, threads) in batch) {
                    val entries = threads.entries.toList()
                    var start = 0
                    while (start < entries.size) {
                        val end = minOf(start + FOLLOWED_SUMMARY_ASK_IDS_MAX, entries.size)
                        val chunk = linkedMapOf<String, String>()
                        for (i in start until end) {
                            chunk[entries[i].key] = entries[i].value
                        }
                        queue.addLast(SummaryRead(channelId = channelId, threads = chunk, reloadOnce = reloadOnce))
                        start = end
                    }
                }
                jobsToStart += drainPumpQueueLocked()
            }
        }
        jobsToStart.forEach { it.start() }
        if (overflowReload) {
            diagnosticsLogger("home_followed_not_listed_burst_reload")
            reloadRequestNow()
        }
    }

    private fun drainPumpQueueLocked(): List<Job> {
        val launched = mutableListOf<Job>()
        while (running < FOLLOWED_SUMMARY_ASK_CONCURRENCY && queue.isNotEmpty()) {
            val read = queue.removeFirst()
            val at = generation
            running += 1
            val job =
                scopeProvider().launch(start = CoroutineStart.LAZY) {
                    val selfJob = currentCoroutineContext()[Job]
                    try {
                        readSummaries(read, at)
                    } finally {
                        val nextToStart =
                            synchronized(lock) {
                                if (selfJob != null) inFlightJobs.remove(selfJob)
                                if (at == generation) {
                                    running = (running - 1).coerceAtLeast(0)
                                    read.threads.keys.forEach { parentId ->
                                        asking.remove(parentId)
                                        followedWhenQueued.remove(parentId)
                                    }
                                    drainPumpQueueLocked()
                                } else {
                                    emptyList()
                                }
                            }
                        nextToStart.forEach { it.start() }
                    }
                }
            inFlightJobs += job
            launched += job
        }
        return launched
    }

    private suspend fun readSummaries(read: SummaryRead, at: Long) {
        val fetcher = summaryFetcher ?: run {
            if (synchronized(lock) { at == generation }) read.reloadOnce()
            return
        }
        val queuedSnapshots = linkedMapOf<String, QueuedFollowSnapshot?>()
        val serverId =
            synchronized(lock) {
                if (at != generation) return@synchronized null
                val activeServerId = currentServerId()?.trim()?.takeIf(String::isNotEmpty) ?: return@synchronized null
                for (parentMessageId in read.threads.keys) {
                    queuedSnapshots[parentMessageId] = followedWhenQueued.remove(parentMessageId)
                }
                activeServerId
            } ?: return
        val answer =
            try {
                withInboxFetchReason(
                    reason = InboxFetchReason.RealtimeFallback,
                    trigger =
                        InboxRefreshTriggerCount(
                            trigger = InboxRefreshTrigger.FollowedNotListedAsk,
                            coalesced = read.threads.size,
                        ),
                ) {
                    fetcher(
                        ServerId(serverId),
                        ChannelId(read.channelId),
                        read.threads.keys.map(::MessageId),
                    )
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                null
            }
        if (answer == null) {
            if (synchronized(lock) { at == generation }) read.reloadOnce()
            return
        }
        val shouldReload =
            synchronized(lock) {
                if (at != generation || currentServerId()?.trim() != serverId) return@synchronized false
                var reloadList = false
                for ((parentMessageId, threadChannelId) in read.threads) {
                    val queued = queuedSnapshots[parentMessageId]
                    val currentServed = servedFollowedByThread[threadChannelId] ?: servedFollowedByParent[parentMessageId]
                    val currentOverride = resolveLocalOverrideLocked(parentMessageId, threadChannelId)
                    val currentParentEpoch = followEpochByParent[parentMessageId] ?: 0L
                    val currentThreadEpoch = threadEpochByThreadChannel[threadChannelId] ?: 0L
                    // Changed since queued (own reply followed, local unfollow, prefs frame cleared it, or authoritative reload): drop late answer.
                    if (
                        queued == null ||
                        currentServed != queued.servedFollowed ||
                        currentOverride != queued.localOverride ||
                        currentParentEpoch != queued.parentEpoch ||
                        currentThreadEpoch != queued.threadEpoch ||
                        globalFollowEpoch != queued.globalEpoch
                    ) {
                        continue
                    }
                    val served = answer[parentMessageId]
                    if (served == false) {
                        recordServedFollowedLocked(parentMessageId, threadChannelId, false)
                        rememberAnsweredNotFollowedLocked(threadChannelId)
                        remembered.forget(threadChannelId, parentMessageId)
                    } else {
                        if (served == true) {
                            recordServedFollowedLocked(parentMessageId, threadChannelId, true)
                            remembered.remember(threadChannelId, parentMessageId)
                        }
                        reloadList = true
                    }
                }
                reloadList
            }
        if (shouldReload) read.reloadOnce()
    }

    private fun resolveParentLocked(cleanThread: String, explicitParentMessageId: String? = null): String? =
        explicitParentMessageId?.trim()?.takeIf(String::isNotEmpty)
            ?: remembered.parentMessageIdOf(cleanThread)
            ?: stateParentByThread[cleanThread]
            ?: parentByThreadChannel[cleanThread]

    private fun resolveLocalOverrideLocked(parentMessageId: String, threadChannelId: String): Boolean? =
        localFollowOverridesByThread[threadChannelId] ?: localFollowOverridesByParent[parentMessageId]

    private fun recordServedFollowedLocked(parentMessageId: String, threadChannelId: String, followed: Boolean) {
        putBounded(servedFollowedByParent, parentMessageId, followed, FOLLOWED_SERVED_STATE_CAP)
        putBounded(servedFollowedByThread, threadChannelId, followed, FOLLOWED_SERVED_STATE_CAP)
        putBounded(stateParentByThread, threadChannelId, parentMessageId, FOLLOWED_SERVED_STATE_CAP)
        putBounded(parentByThreadChannel, threadChannelId, parentMessageId, FOLLOWED_SERVED_STATE_CAP)
    }

    private fun bumpParentEpochLocked(parentMessageId: String) {
        val next = nextFollowEpoch++
        putBounded(followEpochByParent, parentMessageId, next, FOLLOWED_SERVED_STATE_CAP)
    }

    private fun bumpThreadEpochLocked(threadChannelId: String) {
        val next = nextFollowEpoch++
        putBounded(threadEpochByThreadChannel, threadChannelId, next, FOLLOWED_SERVED_STATE_CAP)
    }

    private fun rememberAnsweredNotFollowedLocked(threadChannelId: String) {
        answeredNotFollowed.remove(threadChannelId)
        answeredNotFollowed.add(threadChannelId)
        while (answeredNotFollowed.size > FOLLOWED_ANSWERED_NOT_FOLLOWED_CAP) {
            answeredNotFollowed.remove(answeredNotFollowed.first())
        }
    }

    private fun <K, V> putBounded(map: LinkedHashMap<K, V>, key: K, value: V, cap: Int) {
        map.remove(key)
        map[key] = value
        while (map.size > cap) {
            map.remove(map.keys.first())
        }
    }
}

/**
 * Fetches `GET /api/channels/:id/threads?parentMessageIds=...` carrying any active
 * [InboxFetchReasonContext] headers (`X-Raft-Fetch-Reason`, `X-Raft-Fetch-Trigger`,
 * `X-Raft-Fetch-Coalesced`) and returns `parentMessageId -> servedFollowed` (`Boolean?`), or `null`
 * on HTTP / parse failure so callers can fail open to a coalesced list reload.
 */
@RaftCoreInternalApi suspend fun fetchChannelThreadFollowedStates(
    networkClient: RaftNetworkClient,
    serverId: ServerId,
    parentChannelId: ChannelId,
    parentMessageIds: List<MessageId>,
): Map<String, Boolean?>? {
    val cleanIds =
        parentMessageIds
            .asSequence()
            .map { it.value.trim() }
            .filter(String::isNotEmpty)
            .distinct()
            .toList()
    if (cleanIds.isEmpty()) return emptyMap()
    val response =
        networkClient.requestWithHeaders(
            priority = DataRequestPriority.Background,
            path = "channels/${parentChannelId.value}/threads",
            headers = currentInboxFetchReasonHeaders(),
            query = listOf("parentMessageIds" to cleanIds.joinToString(",")),
            serverIdOverride = serverId,
        )
    if (response.code !in 200..299) return null
    val bodyText = response.bodyText ?: return null
    val parsed = parseChannelThreadSummaryRecord(bodyText) ?: return null
    val byParent = linkedMapOf<String, Boolean?>()
    for (item in parsed.items) {
        val parentId = item.parentMessageId?.value?.trim()?.takeIf(String::isNotEmpty) ?: continue
        byParent[parentId] = item.isFollowing
    }
    return byParent
}

/** Converts a `thread:updated` frame's [ReplyPreview] into the [Message] evaluated by [threadReplyMayListUnfollowed]. */
@RaftCoreInternalApi fun ReplyPreview.toFollowedThreadReplyMessage(event: ThreadUpdated): Message {
    val kind =
        when (senderType.trim().lowercase()) {
            "agent" -> MemberKind.Agent
            "system" -> MemberKind.System
            "external", "external_projection" -> MemberKind.External
            else -> MemberKind.Human
        }
    return Message(
        id = MessageId(messageId),
        threadId = ThreadId(event.threadChannelId.value),
        channelId = event.threadChannelId,
        seq = seq,
        author =
            MemberProfile(
                id = MemberId(senderId),
                displayName = senderDisplayName?.takeIf { it.isNotBlank() } ?: senderName,
                handle = senderName,
                kind = kind,
            ),
        timestampLabel = createdAt,
        body = content,
        messageType =
            if (kind == MemberKind.System || event.latestReplyMessageType == MessageType.System) {
                MessageType.System
            } else {
                MessageType.Chat
            },
        mentions = event.latestReplyMentions,
        delegatedBy = event.latestReplyDelegatedBy,
        deletedAt = if (event.latestReplyRetracted) event.lastReplyAt ?: createdAt else null,
        countsUnread = event.latestReplyCountsUnread,
        quietForPeople = event.latestReplyQuietForPeople,
    )
}
