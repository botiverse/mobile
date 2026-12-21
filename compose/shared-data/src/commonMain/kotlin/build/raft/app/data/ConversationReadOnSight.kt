package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/**
 * The conversations a page is reading on sight right now: shown, at its live tail, and sending
 * its visible reads ([build.raft.app.thread.SharedThreadStore]'s visible read). A live message there is
 * read on arrival (web `liveActivityUnread` `readOnArrival`); anywhere else it counts, as the
 * server counts it.
 *
 * The shell's selected conversation is not enough for that: it stays selected while its page is
 * covered by another page opened from it, scrolled up from the tail, held unread, or still
 * loading, and in all of those the page sends no read, so the server keeps counting what
 * Activity had shown as read (`activity:inplace_check` `unread=0/N`, trigger `thread_reply`).
 *
 * Keyed by the message stream channel (a reply thread's own channel, a channel's or DM's id) and
 * by the page that reads it, so one page leaving does not end another's read of the same channel.
 */
@RaftCoreInternalApi class ConversationReadOnSight {
    private val lock = SynchronizedObject()
    private val readingByOwner = mutableMapOf<Any, Reading>()
    private val leftListeners = mutableListOf<(String) -> Unit>()
    /** How far a channel could be read when its last page left ([readThrough]); no entry: no limit. */
    private val leftLimits = mutableMapOf<String, Long>()

    private class Reading(val channelId: String, val readThrough: () -> Long?)

    /**
     * [owner] reads [streamChannelId] on sight from now on (replacing what it read before). [readThrough]: the
     * seq its reads may not pass, asked at each use; null while the page misses nothing.
     */
    fun show(owner: Any, streamChannelId: String, readThrough: () -> Long? = { null }) {
        val channelId = streamChannelId.trim().takeIf { it.isNotEmpty() } ?: return hide(owner)
        replace(owner, Reading(channelId, readThrough))
    }

    /** [owner] no longer reads anything on sight. */
    fun hide(owner: Any) = replace(owner, null)

    private fun replace(owner: Any, next: Reading?) {
        // The page's own state answers: never asked under the lock.
        val limit = synchronized(lock) { readingByOwner[owner] }?.readThrough?.invoke()
        val (left, listeners) =
            synchronized(lock) {
                val before = if (next != null) readingByOwner.put(owner, next) else readingByOwner.remove(owner)
                if (next != null) leftLimits.remove(next.channelId)
                val left = before?.channelId?.takeIf { !isReadingLocked(it) }
                if (left != null) {
                    if (limit != null) leftLimits[left] = limit else leftLimits.remove(left)
                }
                left to leftListeners.toList()
            }
        if (left != null) listeners.forEach { it(left) }
    }

    /**
     * #wg-mobile-sync:#582: the seq a read of [streamChannelId] may not pass, because its page knows messages above
     * it are missing ([build.raft.app.RaftThreadScreenPayload.missedAfterSeq]); null: no limit. The page that can
     * read furthest decides; once none reads the channel, what the last one said as it left.
     */
    fun readThrough(streamChannelId: String): Long? {
        val (limits, leftLimit) =
            synchronized(lock) {
                readingByOwner.values.filter { it.channelId == streamChannelId }.map { it.readThrough } to
                    leftLimits[streamChannelId]
            }
        if (limits.isEmpty()) return leftLimit
        return limits.map { it() ?: return null }.max()
    }

    /**
     * #proj-mobile:#723: [listener] hears each stream channel no page reads on sight any more, on the
     * caller's thread, right after the change ([SharedActivityStore] sends the read it was holding for
     * that stream's arrivals). Returns the call that removes it.
     */
    fun addLeftListener(listener: (String) -> Unit): () -> Unit {
        synchronized(lock) { leftListeners += listener }
        return { synchronized(lock) { leftListeners.remove(listener) } }
    }

    private fun isReadingLocked(channelId: String): Boolean = readingByOwner.values.any { it.channelId == channelId }

    fun isReading(streamChannelId: String): Boolean =
        synchronized(lock) { isReadingLocked(streamChannelId) }

    /** The stream channels read on sight now. */
    fun readingChannels(): Set<String> = synchronized(lock) { readingByOwner.values.mapTo(mutableSetOf()) { it.channelId } }
}

/** The process' pages (every shell window): what [SharedActivityStore] asks in the app. */
@RaftCoreInternalApi val raftConversationReadOnSight: ConversationReadOnSight = ConversationReadOnSight()
