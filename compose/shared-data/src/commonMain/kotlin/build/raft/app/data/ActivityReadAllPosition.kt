package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.InboxItemKind
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/**
 * Shared client-server contract for "Mark all as read" visibility across lagging Activity read
 * models (`botiverse/slock` `packages/shared/src/readAllPosition.ts`, `#triage:#1019`, `#triage:#1055`).
 *
 * 1. `POST /channels/inbox/read-all` (200) or `GET /read-mutations/frontier?mutationId=...` (once a
 *    202 press reaches `applied` / `retired_no_effect`) returns an opaque [RaftReadAllPositionHeader]
 *    token when the server's `read_all_position_v0` flag is enabled.
 * 2. The client echoes that token in [RaftReadAllPositionHeader] on every `GET /channels/inbox`
 *    request (all filters, scopes, pages, `ids=` re-reads, and `limit=1` badge summary reads) for
 *    that `(accountId, serverId)` for up to [ReadAllTokenSendMillis] (10 minutes), replacing it on
 *    any newer press.
 * 3. The response header [RaftReadAllIncludedHeader] answers:
 *    - `included`: rows and totals include the press; adopt as served.
 *    - `pending`: the read model does not include the press yet; keep held totals (even past 90 s,
 *      bounded by the 10-minute token TTL), apply per-row `readAllCovered` marks on conversation rows
 *      (object rows & counts are read from primary and always taken as served), and keep re-reading
 *      until `included` (3 immediate re-reads, then 5 s / 10 s / 20 s / 30 s repeating, continuing
 *      even if a read fails).
 *    - `unknown` (or absent header, e.g. flag off / rollback / older server): fall back to the
 *      time-limited 90 s hold.
 */
@RaftCoreInternalApi const val RaftReadAllPositionHeader = "X-Raft-Read-All-Position"
@RaftCoreInternalApi const val RaftReadAllIncludedHeader = "X-Raft-Read-All-Included"

/** Hard client-side token lifetime (10 minutes; matches web `READ_ALL_TOKEN_SEND_MS`). */
@RaftCoreInternalApi const val ReadAllTokenSendMillis = 10 * 60_000L

/** Immediate background re-reads while `pending` before backing off (matches web `READ_ALL_REREADS`). */
@RaftCoreInternalApi const val ReadAllPendingImmediateRereads = 3

/** Backoff delays (ms) while the server answers `pending`; the last entry repeats (web `PENDING_REREAD_MS`). */
@RaftCoreInternalApi val ReadAllPendingRereadDelaysMillis: LongArray = longArrayOf(5_000L, 10_000L, 20_000L, 30_000L)

enum class ReadAllIncludedAnswer(val wireValue: String) {
    Included("included"),
    Pending("pending"),
    Unknown("unknown"),
}

@RaftCoreInternalApi fun parseReadAllIncludedHeader(raw: String?): ReadAllIncludedAnswer? {
    val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return when (trimmed) {
        ReadAllIncludedAnswer.Included.wireValue -> ReadAllIncludedAnswer.Included
        ReadAllIncludedAnswer.Pending.wireValue -> ReadAllIncludedAnswer.Pending
        ReadAllIncludedAnswer.Unknown.wireValue -> ReadAllIncludedAnswer.Unknown
        else -> ReadAllIncludedAnswer.Unknown
    }
}

@RaftCoreInternalApi fun HomeNetworkResponse.raftReadAllPosition(): String? =
    responseHeaders.entries
        .firstOrNull { (name, _) -> name.equals(RaftReadAllPositionHeader, ignoreCase = true) }
        ?.value
        ?.firstOrNull()
        ?.trim()
        ?.takeIf { it.isNotEmpty() }

@RaftCoreInternalApi fun HomeNetworkResponse.raftReadAllIncluded(): ReadAllIncludedAnswer? =
    parseReadAllIncludedHeader(
        responseHeaders.entries
            .firstOrNull { (name, _) -> name.equals(RaftReadAllIncludedHeader, ignoreCase = true) }
            ?.value
            ?.firstOrNull()
    )

data class ReadAllPositionEntry(
    val position: String,
    val expiresAtMillis: Long,
    val generation: Long,
)

/**
 * Process-scoped per-`(accountId, serverId)` registry of the latest server-issued
 * `X-Raft-Read-All-Position` token (`#triage:#1019`, `#triage:#1055`). Survives server switches
 * and screen lifecycles, and is shared by both Activity list reads (`SharedActivityStore`) and
 * `limit=1` badge summary reads (`ProcessActivityUnreadStore`).
 */
class ActivityReadAllPositionRegistry(
    private val nowMillis: () -> Long = activityMonotonicClock(),
    private val tokenTtlMillis: Long = ReadAllTokenSendMillis,
) {
    private data class Key(val accountId: String, val serverId: String)

    private val lock = SynchronizedObject()
    private val entries = HashMap<Key, ReadAllPositionEntry>()
    private var nextGeneration = 0L

    fun record(accountId: String?, serverId: String?, position: String?): ReadAllPositionEntry? {
        val key = keyOf(accountId, serverId) ?: return null
        val cleanPosition = position?.trim()?.takeIf { it.isNotEmpty() }
        return synchronized(lock) {
            if (cleanPosition == null) {
                entries.remove(key)
                null
            } else {
                val entry =
                    ReadAllPositionEntry(
                        position = cleanPosition,
                        expiresAtMillis = nowMillis() + tokenTtlMillis.coerceAtLeast(1L),
                        generation = ++nextGeneration,
                    )
                entries[key] = entry
                entry
            }
        }
    }

    fun current(accountId: String?, serverId: String?): ReadAllPositionEntry? {
        val key = keyOf(accountId, serverId) ?: return null
        return synchronized(lock) {
            val entry = entries[key] ?: return@synchronized null
            if (nowMillis() >= entry.expiresAtMillis) {
                entries.remove(key)
                null
            } else {
                entry
            }
        }
    }

    fun currentToken(accountId: String?, serverId: String?): String? = current(accountId, serverId)?.position

    fun clear(accountId: String?, serverId: String?) {
        val key = keyOf(accountId, serverId) ?: return
        synchronized(lock) {
            entries.remove(key)
        }
    }

    fun clearAll() {
        synchronized(lock) {
            entries.clear()
        }
    }

    private fun keyOf(accountId: String?, serverId: String?): Key? {
        val cleanAccount = accountId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val cleanServer = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return Key(cleanAccount, cleanServer)
    }
}

val ProcessActivityReadAllPositionRegistry = ActivityReadAllPositionRegistry()

/**
 * Applies the transient server `readAllCovered` mark from a `pending` Activity list answer:
 * - Object rows never carry `readAllCovered` and pass through unchanged.
 * - A conversation row with `readAllCovered == true` is marked read (zero unread/mention, cleared
 *   `markedUnread` and unread anchors) with the transient mark stripped.
 * - Any other row keeps its served unread state with the transient mark stripped.
 */
@RaftCoreInternalApi fun InboxItem.applyReadAllCoveredMark(): InboxItem {
    if (kind == InboxItemKind.Object) return if (readAllCovered != null) copy(readAllCovered = null) else this
    return when (readAllCovered) {
        true ->
            copy(
                unreadCount = 0,
                hasMention = false,
                firstUnreadMessageId = null,
                firstMentionMessageId = null,
                markedUnread = false,
                readAllCovered = null,
            )
        false -> copy(readAllCovered = null)
        null -> this
    }
}

@RaftCoreInternalApi fun nextReadAllPendingRereadDelayMillis(attemptIndex: Int): Long {
    val safeIndex = attemptIndex.coerceAtLeast(0).coerceAtMost(ReadAllPendingRereadDelaysMillis.lastIndex)
    return ReadAllPendingRereadDelaysMillis[safeIndex]
}
