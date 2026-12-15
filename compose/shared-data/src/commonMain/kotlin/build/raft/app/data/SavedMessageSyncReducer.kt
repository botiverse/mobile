package build.raft.app.data

import kotlin.time.Instant

/*
 * Cross-platform client state reducer for `saved_message` in `GET /api/sync/changes`
 * (`#raft-architecture:#84`), mirroring `botiverse/slock` `packages/shared/src/savedMessageSync.ts`
 * at [SAVED_MESSAGE_SYNC_SLOCK_SHA]. Pure: no IO, no clock. Both Web/Desktop and Mobile replay
 * `savedMessageSync.vectors.json` against this contract.
 */

/** The `botiverse/slock` commit this reducer ports (`#19179`). */
const val SAVED_MESSAGE_SYNC_SLOCK_SHA: String = "766c735f3cacfa99f9def16d21cef2f193dcce8b"

data class SavedMessageSyncState(
    /** Relation rows keyed by `messageId`. */
    val entries: Map<String, RaftSyncSavedMessageRow> = emptyMap(),
    /** True before the first snapshot or after a `reset` / `savedReset` until a snapshot is applied. */
    val needsSnapshot: Boolean = true,
)

enum class SavedMessageSyncPullAction(val wireName: String) {
    None("none"),
    Resnapshot("resnapshot"),
}

data class SavedMessageSyncPullInput(
    /** Shared stream reset (non-null means full resnapshot required; changes are empty). */
    val reset: RaftSyncReset? = null,
    /** Saved-scoped reset (`access_lost`): changes still apply, then retake Saved snapshot. */
    val savedReset: RaftSyncSavedReset? = null,
    /** Ordered `saved_message` changes from the pull response. */
    val changes: List<RaftSyncSavedMessageChange> = emptyList(),
)

data class SavedMessageSyncPullResult(
    val state: SavedMessageSyncState,
    val action: SavedMessageSyncPullAction,
)

fun createSavedMessageSyncState(
    initialEntries: List<RaftSyncSavedMessageRow> = emptyList(),
    needsSnapshot: Boolean = initialEntries.isEmpty(),
): SavedMessageSyncState {
    val entries = LinkedHashMap<String, RaftSyncSavedMessageRow>(initialEntries.size)
    for (row in initialEntries) {
        entries[row.messageId] = row
    }
    return SavedMessageSyncState(entries = entries, needsSnapshot = needsSnapshot)
}

/** Canonical Saved list comparator: `savedAt` DESC, `messageId` DESC (matches SQL `savedService.listSaved`). */
fun compareSavedMessageRows(a: RaftSyncSavedMessageRow, b: RaftSyncSavedMessageRow): Int {
    val aMs = runCatching { Instant.parse(a.savedAt).toEpochMilliseconds() }.getOrNull()
    val bMs = runCatching { Instant.parse(b.savedAt).toEpochMilliseconds() }.getOrNull()
    if (aMs != null && bMs != null && aMs != bMs) {
        return bMs.compareTo(aMs)
    }
    if (a.savedAt != b.savedAt) {
        return if (a.savedAt < b.savedAt) 1 else -1
    }
    if (a.messageId == b.messageId) return 0
    return if (a.messageId < b.messageId) 1 else -1
}

/** Return the held saved relation rows in canonical display order (`savedAt DESC, messageId DESC`). */
fun orderedSavedMessageRows(state: SavedMessageSyncState): List<RaftSyncSavedMessageRow> =
    state.entries.values.sortedWith(::compareSavedMessageRows)

/** Replace local saved relations with a complete snapshot from `GET /api/channels/saved`. */
fun applySavedMessageSnapshot(
    @Suppress("UNUSED_PARAMETER") state: SavedMessageSyncState,
    rows: List<RaftSyncSavedMessageRow>,
): SavedMessageSyncState {
    val entries = LinkedHashMap<String, RaftSyncSavedMessageRow>(rows.size)
    for (row in rows) {
        entries[row.messageId] = row
    }
    return SavedMessageSyncState(entries = entries, needsSnapshot = false)
}

/** Apply one `GET /api/sync/changes?capabilities=saved_message` answer to local saved state. */
fun applySavedMessageSyncPull(
    state: SavedMessageSyncState,
    pull: SavedMessageSyncPullInput,
): SavedMessageSyncPullResult {
    if (pull.reset != null) {
        return SavedMessageSyncPullResult(
            state = SavedMessageSyncState(entries = state.entries, needsSnapshot = true),
            action = SavedMessageSyncPullAction.Resnapshot,
        )
    }
    val next = LinkedHashMap<String, RaftSyncSavedMessageRow>(state.entries)
    for (change in pull.changes) {
        when (change) {
            is RaftSyncChange.SavedMessageUpsert -> next[change.row.messageId] = change.row
            is RaftSyncChange.SavedMessageDelete -> next.remove(change.id)
        }
    }
    val needsSnapshot = state.needsSnapshot || pull.savedReset != null
    return SavedMessageSyncPullResult(
        state = SavedMessageSyncState(entries = next, needsSnapshot = needsSnapshot),
        action = if (pull.savedReset != null) SavedMessageSyncPullAction.Resnapshot else SavedMessageSyncPullAction.None,
    )
}

/**
 * Select the next batch of saved `messageId`s missing from the local message cache,
 * in canonical saved order, capped at [limit] (clamped to `0..SAVED_MESSAGE_IDS_MAX`),
 * for `GET /api/channels/saved?ids=...`.
 */
fun missingSavedHydrationIds(
    state: SavedMessageSyncState,
    cachedMessageIds: Set<String>,
    limit: Int = SAVED_MESSAGE_IDS_MAX,
): List<String> {
    val cap = limit.coerceIn(0, SAVED_MESSAGE_IDS_MAX)
    if (cap == 0) return emptyList()
    val missing = ArrayList<String>(cap)
    for (row in orderedSavedMessageRows(state)) {
        if (row.messageId in cachedMessageIds) continue
        missing += row.messageId
        if (missing.size >= cap) break
    }
    return missing
}

/**
 * Reconcile a `GET /api/channels/saved?ids=...` hydration response with local saved state:
 * any id that was explicitly requested ([requestedIds]) and not returned ([returnedIds]) —
 * for example, a saved message that aged out of the plan's history window without a change_log
 * row — is removed as a delete. Entries not in [requestedIds] are left untouched.
 */
fun applySavedHydrationResult(
    state: SavedMessageSyncState,
    requestedIds: List<String>,
    returnedIds: Set<String>,
): SavedMessageSyncState {
    if (requestedIds.isEmpty()) return state
    var changed = false
    val next = LinkedHashMap<String, RaftSyncSavedMessageRow>(state.entries)
    for (id in requestedIds) {
        if (id !in returnedIds && id in next) {
            next.remove(id)
            changed = true
        }
    }
    return if (changed) state.copy(entries = next) else state
}
