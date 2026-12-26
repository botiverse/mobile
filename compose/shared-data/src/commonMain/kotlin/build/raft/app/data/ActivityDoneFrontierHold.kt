package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.isJointActivityRow
import build.raft.app.model.InboxItemKind
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/**
 * Cap for a no-marker Done's exact-frontier hold (`botiverse/slock` #17912 / #18637 / #18641,
 * `#triage:#694` / `#triage:#767`, `INBOX_DONE_FRONTIER_HOLD_MS = 90_000`), matching
 * [ActivityLocalMutationHoldMillis] both while the write is in flight and after the write succeeds.
 */
@RaftCoreInternalApi const val ActivityDoneFrontierHoldMillis: Long = ActivityLocalMutationHoldMillis

/**
 * The row's latest message id for frontier-hold equality (`botiverse/slock` #17912
 * `inboxDoneFrontierHold.ts` `latestMessageId`): a thread with no replies shows its parent
 * message; channel/DM rows show their last message.
 */
@RaftCoreInternalApi fun InboxItem.activityDoneFrontierLatestMessageId(): String? =
    if (kind == InboxItemKind.Thread) {
        (latestActivityMessageId ?: parentMessageId)?.value
    } else {
        (lastMessageId ?: latestActivityMessageId)?.value
    }

/**
 * Per-owner, per-row exact-frontier hold for Activity Done on rows with no read-state marker
 * (`readStateLatestActivitySeq == null`), in practice threads with no replies or never-read
 * conversations (`botiverse/slock` #17912, `#triage:#694`, `packages/web/src/store/inboxDoneFrontierHold.ts`).
 *
 * A served row stays hidden ONLY while BOTH its `doneFrontierSeq` and latest message id are
 * EXACTLY equal to what Done covered, and within [holdMillis] (restarted when the write succeeds).
 * Equality only, never order: a thread's first reply has a seq in the thread's own domain, which
 * can be lower than (or by chance equal to) the parent's seq; its message id still differs.
 * Any mismatch, any non-quiet live message on the conversation, or the cap releases the hold
 * immediately.
 *
 * Kept apart from `doneOverlay` (`hasLocalRowHoldLocked`, live thread inserts, row-reread inserts,
 * frontier catch-up) so new activity always wins.
 */
@RaftCoreInternalApi class ActivityDoneFrontierHold(
    private val nowMillis: () -> Long,
    private val holdMillis: Long = ActivityDoneFrontierHoldMillis,
) {
    private data class Entry(
        val frontier: String,
        val messageId: String?,
        val generation: Long,
        val untilMillis: Long,
        val joint: Boolean = false,
    )

    private val lock = SynchronizedObject()
    private var nextGeneration = 0L
    private val entries = mutableMapOf<ActivityOverlayOwner, MutableMap<String, Entry>>()

    /**
     * Holds [item] on its exact `doneFrontierSeq` and latest message id.
     * Returns the generation a later [restart]/[forget] must match, or null when the row carries
     * no usable `doneFrontierSeq` (e.g. an older server).
     */
    fun hold(
        owner: ActivityOverlayOwner,
        item: InboxItem,
        /**
         * The write waits in its server's Done queue (`#triage:#823`, slock #18914
         * `holdInboxDoneFrontier`): no deadline until [restart] runs as the write is sent.
         */
        awaitingSend: Boolean = false,
    ): Long? =
        synchronized(lock) {
            removeLocked(owner, item.key)
            val frontier =
                item.doneFrontierSeq?.takeIf { item.doneFrontierSeqPresent && it.isNotBlank() }
                    ?: return@synchronized null
            val generation = ++nextGeneration
            val untilMillis = if (awaitingSend) Long.MAX_VALUE else nowMillis() + holdMillis
            entries.getOrPut(owner) { mutableMapOf() }[item.key] =
                Entry(
                    frontier = frontier,
                    messageId = item.activityDoneFrontierLatestMessageId(),
                    generation = generation,
                    untilMillis = untilMillis,
                    joint = item.isJointActivityRow(),
                )
            generation
        }

    /**
     * The write for [key] succeeded: if its hold is still armed for [generation], run its cap from
     * now and return true; otherwise return false. Does not sweep before checking: a write slower
     * than the cap with no intervening list answer still gets its post-write window.
     */
    fun restart(owner: ActivityOverlayOwner, key: String, generation: Long): Boolean =
        synchronized(lock) {
            val scoped = entries[owner] ?: return@synchronized false
            val entry = scoped[key] ?: return@synchronized false
            if (entry.generation != generation) return@synchronized false
            scoped[key] = entry.copy(untilMillis = nowMillis() + holdMillis)
            true
        }

    /** A non-quiet live message on [channelId] ends any frontier hold for that conversation. */
    fun releaseForChannel(owner: ActivityOverlayOwner, channelId: String) {
        synchronized(lock) {
            val scoped = entries[owner] ?: return
            scoped.remove("thread:$channelId")
            scoped.remove("channel:$channelId")
            scoped.remove("dm:$channelId")
            if (scoped.isEmpty()) entries.remove(owner)
        }
    }

    /** Drops [key] (if [generation] is non-null, only when it matches). Returns true if an entry was removed. */
    fun forget(owner: ActivityOverlayOwner, key: String, generation: Long? = null): Boolean =
        synchronized(lock) {
            val scoped = entries[owner] ?: return@synchronized false
            val entry = scoped[key] ?: return@synchronized false
            if (generation != null && entry.generation != generation) return@synchronized false
            removeLocked(owner, key)
            true
        }

    fun contains(owner: ActivityOverlayOwner, key: String): Boolean =
        synchronized(lock) { entries[owner]?.containsKey(key) == true }

    /**
     * #wg-mobile-sync:#619 (slock #20069): if an armed frontier hold for [key] is strictly behind
     * [position], drop it and return true so the caller can replace it with a confirmed marker hold
     * at [position].
     */
    fun releaseIfBehind(owner: ActivityOverlayOwner, key: String, position: String): Boolean =
        synchronized(lock) {
            val canonical = position.takeIf(::isCanonicalActivitySeq) ?: return@synchronized false
            val scoped = entries[owner] ?: return@synchronized false
            val entry = scoped[key] ?: return@synchronized false
            if (nowMillis() > entry.untilMillis) {
                removeLocked(owner, key)
                return@synchronized false
            }
            if (entry.joint) return@synchronized false
            val held = entry.frontier.takeIf(::isCanonicalActivitySeq) ?: return@synchronized false
            if (compareActivitySeq(canonical, held) <= 0) return@synchronized false
            removeLocked(owner, key)
            true
        }

    /** Sweeps expired entries and returns whether [owner] currently has any active frontier hold. */
    fun hasEntries(owner: ActivityOverlayOwner): Boolean =
        synchronized(lock) {
            sweepExpiredLocked(nowMillis())
            entries[owner]?.isNotEmpty() == true
        }

    /**
     * Evaluates a served [item] against its frontier hold:
     * - `true`: keep it out (same exact `doneFrontierSeq` and latest message id, inside the cap).
     * - `false`: show it and drop the hold immediately.
     * - `null`: no frontier hold for this row.
     */
    fun keepsOut(owner: ActivityOverlayOwner, item: InboxItem): Boolean? =
        synchronized(lock) {
            val scoped = entries[owner] ?: return@synchronized null
            val entry = scoped[item.key] ?: return@synchronized null
            val matches =
                nowMillis() <= entry.untilMillis &&
                    item.doneFrontierSeqPresent &&
                    item.doneFrontierSeq == entry.frontier &&
                    item.activityDoneFrontierLatestMessageId() == entry.messageId
            if (matches) {
                true
            } else {
                removeLocked(owner, item.key)
                false
            }
        }

    fun clear() {
        synchronized(lock) { entries.clear() }
    }

    private fun removeLocked(owner: ActivityOverlayOwner, key: String) {
        val scoped = entries[owner] ?: return
        scoped.remove(key)
        if (scoped.isEmpty()) entries.remove(owner)
    }

    private fun sweepExpiredLocked(now: Long) {
        val owners = entries.entries.iterator()
        while (owners.hasNext()) {
            val scoped = owners.next().value
            scoped.values.removeAll { entry -> now > entry.untilMillis }
            if (scoped.isEmpty()) owners.remove()
        }
    }
}
