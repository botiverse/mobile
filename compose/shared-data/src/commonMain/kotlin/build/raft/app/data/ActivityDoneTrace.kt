package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.InboxItemKind
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Mobile parity with `botiverse/slock` `packages/web/src/utils/activityDoneTrace.ts` (#16943,
 * #17177, `#proj-o11y:#53`): traces what happens to an Activity conversation row after the person
 * marks it Done, using identical event names and attributes so web and mobile can be queried
 * together under `otel.logs` (differentiated by `clientPlatform`).
 *
 * Closed sets, booleans and numbers only; no ids, names or seqs.
 */
@RaftCoreInternalApi const val ActivityItemReappearedTraceName = "slock.activity.item_reappeared"
@RaftCoreInternalApi const val ActivityDoneCommittedTraceName = "slock.activity.done_committed"
@RaftCoreInternalApi const val ActivityDoneReappearMaxCommitted = 200

@RaftCoreInternalApi enum class ActivityReappearCause(val wireValue: String) {
    CalloffFrontierMoved("calloff_frontier_moved"),
    CalloffNewerActivity("calloff_newer_activity"),
    SuppressionMarkerNewer("suppression_marker_newer"),
    MarkerNull("marker_null"),
    DoneFailed("done_failed"),
    Undo("undo"),
    AfterCommitNewMessage("after_commit_new_message"),
    AfterCommitOtherDevice("after_commit_other_device"),
    AfterCommitSyncReread("after_commit_sync_reread"),
    Unknown("unknown"),
}

@RaftCoreInternalApi enum class ActivityDoneRowChange {
    ListRead,
    UserAction,
    Other,
}

@RaftCoreInternalApi fun ActivityUnreadFlipSource.toDoneRowChange(): ActivityDoneRowChange =
    when (this) {
        ActivityUnreadFlipSource.BackgroundReread,
        ActivityUnreadFlipSource.ListRefresh -> ActivityDoneRowChange.ListRead
        ActivityUnreadFlipSource.UserAction -> ActivityDoneRowChange.UserAction
        else -> ActivityDoneRowChange.Other
    }

@RaftCoreInternalApi enum class ActivityDoneCommitTrigger(val wireValue: String) {
    ToastClosed("toast_closed"),
    NextRow("next_row"),
    PageHidden("page_hidden"),
    NoToast("no_toast"),
    SystemLine("system_line"),
    FrontierCatchUp("frontier_catch_up"),
}

@RaftCoreInternalApi enum class ActivitySeqChange(val wireValue: String) {
    Latest("latest"),
    Frontier("frontier"),
    Both("both"),
    None("none"),
}

@RaftCoreInternalApi enum class ActivityDoneTraceRowKind(val wireValue: String) {
    Channel("channel"),
    Dm("dm"),
    Thread("thread"),
}

@RaftCoreInternalApi enum class ActivityDoneHoldKind(val wireValue: String) {
    Marker("marker"),
    Frontier("frontier"),
}

@RaftCoreInternalApi fun InboxItem.activityDoneTraceRowKind(): ActivityDoneTraceRowKind? =
    when (kind) {
        InboxItemKind.Channel -> ActivityDoneTraceRowKind.Channel
        InboxItemKind.DirectMessage -> ActivityDoneTraceRowKind.Dm
        InboxItemKind.Thread -> ActivityDoneTraceRowKind.Thread
        InboxItemKind.MentionAction,
        InboxItemKind.Object,
        InboxItemKind.System -> null
    }

@RaftCoreInternalApi sealed interface ActivityDoneTraceEvent {
    val traceName: String
    fun toTraceAttrs(): JsonObject

    @RaftCoreInternalApi data class ItemReappeared(
        val cause: ActivityReappearCause,
        val rowKind: ActivityDoneTraceRowKind,
        val wasUnreadAtClick: Boolean,
        val msSinceClick: Long,
        val seqChanged: ActivitySeqChange,
        /** `after_commit_*` / `unknown` only; absent on other causes (`slock #17518`). */
        val held: Boolean? = null,
        /** With `held = true` only: which hold (`slock #17912`). */
        val hold: ActivityDoneHoldKind? = null,
    ) : ActivityDoneTraceEvent {
        override val traceName: String = ActivityItemReappearedTraceName

        override fun toTraceAttrs(): JsonObject =
            buildJsonObject {
                put("cause", cause.wireValue)
                put("row_kind", rowKind.wireValue)
                put("was_unread_at_click", wasUnreadAtClick)
                put("ms_since_click", msSinceClick.coerceAtLeast(0L))
                put("seq_changed", seqChanged.wireValue)
                if (held != null) put("held", held)
                if (hold != null) put("hold", hold.wireValue)
            }
    }

    @RaftCoreInternalApi data class DoneCommitted(
        val trigger: ActivityDoneCommitTrigger,
        val rowKind: ActivityDoneTraceRowKind,
        val wasUnreadAtClick: Boolean,
        val waitMs: Long,
        val frontierCaughtUp: Boolean,
    ) : ActivityDoneTraceEvent {
        override val traceName: String = ActivityDoneCommittedTraceName

        override fun toTraceAttrs(): JsonObject =
            buildJsonObject {
                put("trigger", trigger.wireValue)
                put("row_kind", rowKind.wireValue)
                put("was_unread_at_click", wasUnreadAtClick)
                put("wait_ms", waitMs.coerceAtLeast(0L))
                put("frontier_caught_up", frontierCaughtUp)
            }
    }
}

/**
 * Remembers conversation rows whose Done write succeeded — either with an armed marker hold
 * (`held = true, hold = marker`), a no-marker exact-frontier hold (`held = true, hold = frontier`),
 * or without any hold (`held = false`) — and reports once per Done if the row enters the Activity
 * list again (mirroring `botiverse/slock` `#17177` / `#17518` / `#17912`
 * `packages/web/src/store/inboxDoneRows.ts`).
 */
@RaftCoreInternalApi class ActivityDoneReappearTrace(
    private val nowMillis: () -> Long,
    private val maxCommitted: Int = ActivityDoneReappearMaxCommitted,
) {
    private data class UnheldDone(
        val latestActivitySeq: String?,
        val rowKind: ActivityDoneTraceRowKind,
        val wasUnreadAtClick: Boolean,
        val clickedAtMillis: Long,
    )

    private data class CommittedDone(
        val latestActivitySeq: String?,
        val doneFrontierSeq: String?,
        val rowKind: ActivityDoneTraceRowKind,
        val wasUnreadAtClick: Boolean,
        val clickedAtMillis: Long,
        val hold: ActivityDoneHoldKind?,
        var otherDeviceCleared: Boolean = false,
    )

    private val lock = SynchronizedObject()
    private val unheld = LinkedHashMap<String, UnheldDone>()
    private val committed = LinkedHashMap<String, CommittedDone>()

    fun noteUnheld(key: String, item: InboxItem, meta: ActivityLocalDoneMeta) {
        if (item.activityDoneTraceRowKind() == null) return
        synchronized(lock) {
            unheld.remove(key)
            unheld[key] =
                UnheldDone(
                    latestActivitySeq = item.latestActivitySeq?.takeIf(::isCanonicalActivitySeq),
                    rowKind = meta.rowKind,
                    wasUnreadAtClick = meta.wasUnreadAtClick,
                    clickedAtMillis = meta.clickedAtMillis,
                )
            while (unheld.size > maxCommitted) {
                val oldestKey = unheld.keys.firstOrNull() ?: break
                unheld.remove(oldestKey)
            }
        }
    }

    fun forgetUnheld(key: String) {
        synchronized(lock) {
            unheld.remove(key)
        }
    }

    fun forgetCommitted(key: String) {
        synchronized(lock) {
            committed.remove(key)
        }
    }

    fun noteCommitted(key: String, item: InboxItem, meta: ActivityLocalDoneMeta) {
        if (item.activityDoneTraceRowKind() == null) return
        synchronized(lock) {
            unheld.remove(key)
            committed.remove(key)
            committed[key] =
                CommittedDone(
                    latestActivitySeq = item.latestActivitySeq?.takeIf(::isCanonicalActivitySeq),
                    doneFrontierSeq = item.doneFrontierSeq?.takeIf { it.isNotBlank() },
                    rowKind = meta.rowKind,
                    wasUnreadAtClick = meta.wasUnreadAtClick,
                    clickedAtMillis = meta.clickedAtMillis,
                    hold = ActivityDoneHoldKind.Marker,
                    otherDeviceCleared = false,
                )
            while (committed.size > maxCommitted) {
                val oldestKey = committed.keys.firstOrNull() ?: break
                committed.remove(oldestKey)
            }
        }
    }

    fun commitUnheld(key: String, item: InboxItem, frontierHeld: Boolean = false) {
        if (item.activityDoneTraceRowKind() == null) return
        synchronized(lock) {
            val pending = unheld.remove(key) ?: return
            committed.remove(key)
            committed[key] =
                CommittedDone(
                    latestActivitySeq = pending.latestActivitySeq,
                    doneFrontierSeq = item.doneFrontierSeq?.takeIf { it.isNotBlank() },
                    rowKind = pending.rowKind,
                    wasUnreadAtClick = pending.wasUnreadAtClick,
                    clickedAtMillis = pending.clickedAtMillis,
                    hold = if (frontierHeld) ActivityDoneHoldKind.Frontier else null,
                    otherDeviceCleared = false,
                )
            while (committed.size > maxCommitted) {
                val oldestKey = committed.keys.firstOrNull() ?: break
                committed.remove(oldestKey)
            }
        }
    }

    fun forget(key: String) {
        synchronized(lock) {
            unheld.remove(key)
            committed.remove(key)
        }
    }

    fun noteDoneEventElsewhere(keys: Set<String>, done: Boolean) {
        if (keys.isEmpty()) return
        synchronized(lock) {
            if (committed.isEmpty()) return
            for (key in keys) {
                committed[key]?.otherDeviceCleared = !done
            }
        }
    }

    fun reset() {
        synchronized(lock) {
            unheld.clear()
            committed.clear()
        }
    }

    fun detectReappeared(
        previous: List<InboxItem>,
        next: List<InboxItem>,
        change: ActivityDoneRowChange,
    ): List<ActivityDoneTraceEvent.ItemReappeared> {
        if (previous === next || next.isEmpty()) return emptyList()
        val now = nowMillis()
        return synchronized(lock) {
            if (committed.isEmpty()) return@synchronized emptyList()
            var beforeKeys: Set<String>? = null
            val events = mutableListOf<ActivityDoneTraceEvent.ItemReappeared>()
            for (row in next) {
                if (row.activityDoneTraceRowKind() == null) continue
                val done = committed[row.key] ?: continue
                val existingKeys =
                    beforeKeys ?: previous.mapTo(HashSet(previous.size)) { it.key }.also { beforeKeys = it }
                if (row.key in existingKeys) continue
                committed.remove(row.key)
                if (change == ActivityDoneRowChange.UserAction) continue
                val latestMoved = compareActivitySeq(row.latestActivitySeq, done.latestActivitySeq) > 0
                val rowFrontier = row.doneFrontierSeq?.takeIf { it.isNotBlank() }
                val frontierMoved = rowFrontier != done.doneFrontierSeq
                val cause =
                    when {
                        latestMoved -> ActivityReappearCause.AfterCommitNewMessage
                        done.otherDeviceCleared -> ActivityReappearCause.AfterCommitOtherDevice
                        change == ActivityDoneRowChange.ListRead -> ActivityReappearCause.AfterCommitSyncReread
                        else -> ActivityReappearCause.Unknown
                    }
                val seqChanged =
                    when {
                        latestMoved && frontierMoved -> ActivitySeqChange.Both
                        latestMoved -> ActivitySeqChange.Latest
                        frontierMoved -> ActivitySeqChange.Frontier
                        else -> ActivitySeqChange.None
                    }
                events +=
                    ActivityDoneTraceEvent.ItemReappeared(
                        cause = cause,
                        rowKind = done.rowKind,
                        wasUnreadAtClick = done.wasUnreadAtClick,
                        msSinceClick = (now - done.clickedAtMillis).coerceAtLeast(0L),
                        seqChanged = seqChanged,
                        held = done.hold != null,
                        hold = done.hold,
                    )
            }
            events
        }
    }

    fun observeTransition(
        previous: SharedActivityState,
        next: SharedActivityState,
        source: ActivityUnreadFlipSource,
        sink: (serverId: String, event: ActivityDoneTraceEvent) -> Unit,
    ) {
        try {
            if (previous.ownerServerId != next.ownerServerId || previous.ownerUserId != next.ownerUserId) {
                reset()
                return
            }
            if (previous.selectedFilter != next.selectedFilter) return
            val nextSnapshot = next.snapshot ?: return
            val previousItems = previous.snapshot?.items.orEmpty()
            if (previous.snapshot != null && previousItems === nextSnapshot.items) return
            val serverId = next.ownerServerId?.trim()?.takeIf { it.isNotBlank() } ?: return
            val events = detectReappeared(previousItems, nextSnapshot.items, source.toDoneRowChange())
            for (event in events) {
                sink(serverId, event)
            }
        } catch (_: Throwable) {
            // Read-only telemetry never mutates store state or throws.
        }
    }
}
