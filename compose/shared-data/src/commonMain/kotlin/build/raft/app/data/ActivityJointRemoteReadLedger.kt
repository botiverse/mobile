package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.isJointActivityRow

/**
 * How many times a Joint row is read again for one read-state version while its answers are behind it: web
 * `rereadJointBehindLedger` (`inboxLedgerAdjudication.ts`), the length of `INBOX_CATCH_UP_RETRY_DELAYS_MS`.
 */
@RaftCoreInternalApi const val ActivityJointBehindRereadsMax: Int = 2

/**
 * #proj-mobile:#740: the reads made elsewhere this client knows of, for Joint Activity rows. Such a read never clears
 * a Joint row by seq (shared contract `joint_row_read_elsewhere_by_seq_rereads`): the row is re-read and the answer
 * decides. The read model can be behind the read, so an answer is placed against it by read-state **version**, never
 * by seq:
 * - [askAgain]: an answer behind the read that leaves the row unread did not decide anything; the row is read again,
 *   up to [ActivityJointBehindRereadsMax] times per version (web `rereadJointBehindLedger`);
 * - [olderThanSettled]: once an answer that has the read showed the row read, an answer older than it, at the same
 *   message or an earlier one, does not bring the unread back.
 * Used under the store's realtime lock.
 */
@RaftCoreInternalApi class ActivityJointRemoteReadLedger(
    private val nowMillis: () -> Long,
    private val holdMillis: Long = ActivityLocalMutationHoldMillis,
    private val cap: Int = ActivityRowPositionStateCap,
) {
    private class Known(
        val readSeq: Long,
        val source: ActivityJointRemoteReadSource,
        /** The newest read-state version known: the read's, or a later one an answer carried. */
        var version: Long,
        var asks: Int = 0,
        /** The message the row showed when an answer at [version] or later showed it read, and when. */
        var settled: ActivityOverlayMarker? = null,
        var settledAtMillis: Long = 0L,
    )

    private val known = LinkedHashMap<String, Known>()

    /** A read made elsewhere, accepted at [version]. A version already known changes nothing. */
    fun note(scopeId: String, readSeq: Long, version: Long, source: ActivityJointRemoteReadSource) {
        if (version <= (known[scopeId]?.version ?: 0L)) return
        known.remove(scopeId)
        known[scopeId] = Known(readSeq, source, version)
        while (known.size > cap) known.remove(known.keys.first())
    }

    fun versionOf(scopeId: String): Long? = known[scopeId]?.version

    /** A Joint row as an answer served it, before any local hold: what it says of the read. */
    fun noteServed(item: InboxItem) {
        if (!item.isJointActivityRow()) return
        val scopeId = item.activityRowScopeId() ?: return
        val entry = known[scopeId] ?: return
        if (item.readStateAbsent) {
            // The server's read state is gone; its versions begin again.
            known.remove(scopeId)
            return
        }
        val version = item.readStateVersion ?: return
        if (version < entry.version) return
        if (version > entry.version) {
            entry.version = version
            entry.asks = 0
        }
        val marker = item.activityOverlayMarker()
        if (!item.showsUnread()) {
            entry.settled = marker.takeIf { it.anchor != null }
            entry.settledAtMillis = nowMillis()
        } else if (marker.anchor == entry.settled?.anchor) {
            // Unread again at the same message (Mark as Unread elsewhere): the server's word.
            entry.settled = null
        }
    }

    /** Whether [item]'s unread is from before an answer that showed the row read, at that message or an earlier one. */
    fun olderThanSettled(item: InboxItem): Boolean {
        if (!item.isJointActivityRow() || !item.showsUnread()) return false
        val entry = known[item.activityRowScopeId() ?: return false] ?: return false
        val settled = entry.settled ?: return false
        if (nowMillis() - entry.settledAtMillis > holdMillis) return false
        val version = item.readStateVersion ?: return false
        if (version >= entry.version) return false
        val marker = item.activityOverlayMarker()
        if (marker.anchor == settled.anchor) return true
        val servedAt = marker.at ?: return false
        val settledAt = settled.at ?: return false
        return servedAt < settledAt
    }

    /** Whether [item]'s answer is behind the read (an answer with no version cannot tell: not behind). */
    fun isBehind(item: InboxItem): Boolean {
        val entry = known[item.activityRowScopeId() ?: return false] ?: return false
        val version = item.readStateVersion ?: return false
        return item.isJointActivityRow() && version < entry.version
    }

    /** The next read of the row when its answer [item], as the row takes it, is behind the read and still unread; null: none. */
    fun askAgain(item: InboxItem): ActivityJointRemoteReadAsk? {
        val entry = known[item.activityRowScopeId() ?: return null] ?: return null
        if (!item.showsUnread() || !isBehind(item)) return null
        if (entry.asks >= ActivityJointBehindRereadsMax) return null
        entry.asks += 1
        return ActivityJointRemoteReadAsk(entry.readSeq, entry.source)
    }

    fun forget(scopeId: String) {
        known.remove(scopeId)
    }

    fun clear() = known.clear()

    private fun InboxItem.showsUnread(): Boolean = unreadCount > 0 || hasMention
}
