@file:OptIn(ExperimentalSerializationApi::class)

package build.raft.app.contract

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonClassDiscriminator

/*
 * The `sync_inbox_pull` and `sync_inbox_stream_only` cases of the vendored Activity row contract cases: the
 * session model they are written in (`given.session`, the pull acts, `expect.session` / `checkpoints[].session`).
 * Field for field slock's `case.schema.json` (`$defs` pullRow, pullChange, inboxTotals, sessionState, given.session
 * and the pull acts of `step`) and its runner's `CaseStep` (`packages/shared/src/activityRowContractCaseRunner.ts`),
 * at the SOURCE_SHA next to the copy. Decoded strictly like the rest of [ActivityRowContractCase]: an unknown field
 * makes the case unreadable.
 *
 * A field the schema says is "absent: X" defaults to X here only where slock's runner and reducer treat absent and X
 * the same; `liveUnread.counts` keeps JSON null (cannot be judged) apart from absent (true).
 */

/** `excludedKind`: rows a v2 pull says nothing about (`inboxRows.excludes`), kept from list reads. */
@Serializable
internal enum class ActivityRowExcludedKind {
    @SerialName("joint") Joint,
    @SerialName("object") Object,
}

/** `pullRow`: a row as the client holds it or an answer serves it. Unread inputs absent: 0 / false. */
@Serializable
internal data class ActivityRowPullRow(
    val id: String,
    val kind: ActivityRowExcludedKind? = null,
    val activityAt: String,
    val group: String? = null,
    val position: String?,
    val unreadCount: Int = 0,
    val hasMention: Boolean = false,
    val mentionOnly: Boolean = false,
)

@Serializable
internal data class ActivityRowInboxTotalsGroup(val key: String, val count: Int, val unreadCount: Int)

/** `inboxTotals` (slock `SyncInboxTotals`). */
@Serializable
internal data class ActivityRowInboxTotals(
    val totalCount: Int,
    val totalUnreadCount: Int,
    val activeUnreadCount: Int,
    val groups: List<ActivityRowInboxTotalsGroup>,
    val objectCount: Int,
    val objectUnreadCount: Int,
)

/** `given.session`. */
@Serializable
internal data class ActivityRowSessionGiven(
    val cursor: String?,
    val rows: List<ActivityRowPullRow>,
    val totals: ActivityRowInboxTotals? = null,
    val streamOnly: Boolean? = null,
    val loadedThrough: String? = null,
    val logCursor: String? = null,
    val received: List<String>? = null,
)

/** `pullChange`: one `inbox_row` change of a pull answer; `op` is the discriminator. */
@Serializable
@JsonClassDiscriminator("op")
internal sealed interface ActivityRowPullChange {
    val id: String

    @Serializable
    @SerialName("upsert")
    data class Upsert(
        override val id: String,
        val kind: ActivityRowExcludedKind? = null,
        val activityAt: String,
        val group: String? = null,
        val position: String?,
        val unreadCount: Int = 0,
        val hasMention: Boolean = false,
        val mentionOnly: Boolean = false,
    ) : ActivityRowPullChange {
        fun asRow() = ActivityRowPullRow(id, kind, activityAt, group, position, unreadCount, hasMention, mentionOnly)
    }

    @Serializable
    @SerialName("delete")
    data class Delete(override val id: String, val position: String?, val reason: ActivityRowDeleteReason) : ActivityRowPullChange
}

@Serializable
internal enum class ActivityRowDeleteReason {
    @SerialName("done") Done,
    @SerialName("left") Left,
    @SerialName("not_listed") NotListed,
}

/** `pull.inboxRows` (slock `SyncInboxRowsServed`). Absent: a server answering as v1. */
@Serializable
internal data class ActivityRowInboxRowsServed(
    val version: Int,
    val state: ActivityRowInboxRowsState,
    val excludes: List<ActivityRowExcludedKind>? = null,
    val streamOnly: Boolean? = null,
)

@Serializable
internal enum class ActivityRowInboxRowsState {
    @SerialName("ok") Ok,
    @SerialName("held") Held,
    @SerialName("off") Off,
}

@Serializable
internal data class ActivityRowInboxReset(val reason: String)

@Serializable
internal data class ActivityRowTotalsPending(val from: String, val retryAfterMs: Long)

/** `logPull.changes[]`: what the row lane needs to know of a log-lane change; `entity` is the discriminator. */
@Serializable
@JsonClassDiscriminator("entity")
internal sealed interface ActivityRowLogChange {
    val id: String
    val seq: Long

    @Serializable
    @SerialName("conversation")
    data class Conversation(override val id: String, override val seq: Long) : ActivityRowLogChange

    /** `op` is always `removed` (the schema's const). */
    @Serializable
    @SerialName("scope")
    data class Scope(val op: String, override val id: String, override val seq: Long) : ActivityRowLogChange

    /** `op` is always `delete` (the schema's const). */
    @Serializable
    @SerialName("channel")
    data class Channel(val op: String, override val id: String, override val seq: Long) : ActivityRowLogChange
}

@Serializable
internal enum class ActivityRowPullTrigger {
    @SerialName("socket") Socket,
    @SerialName("reconnect") Reconnect,
    @SerialName("foreground") Foreground,
}

@Serializable
internal enum class ActivityRowOwnAction {
    @SerialName("markRead") MarkRead,
    @SerialName("done") Done,
    @SerialName("markAllRead") MarkAllRead,
}

/**
 * The `sync_inbox_pull` / `sync_inbox_stream_only` acts (slock runner `PullAct`); `wait` is the shared
 * [ActivityRowStep.Wait]. `sync_inbox_pull` takes only [Pull], [Snapshot] and [SnapshotFailed].
 */
@Serializable
internal sealed interface ActivityRowSessionStep : ActivityRowStep {
    @Serializable
    @SerialName("pull")
    data class Pull(
        val cursor: String,
        val logSeq: Long? = null,
        val inboxRows: ActivityRowInboxRowsServed? = null,
        val changes: List<ActivityRowPullChange>,
        val inboxReset: ActivityRowInboxReset? = null,
        val retryAfterMs: Long? = null,
        /** null and absent alike: no history window. */
        val historyCutoff: String? = null,
        val inboxTotals: ActivityRowInboxTotals? = null,
        val totalsPending: ActivityRowTotalsPending? = null,
    ) : ActivityRowSessionStep

    @Serializable
    @SerialName("snapshot")
    data class Snapshot(
        val syncCursor: String?,
        val retryAfterMs: Long? = null,
        val rows: List<ActivityRowPullRow>,
        val totals: ActivityRowInboxTotals? = null,
        val hasMore: Boolean? = null,
    ) : ActivityRowSessionStep

    @Serializable
    @SerialName("snapshotFailed")
    data object SnapshotFailed : ActivityRowSessionStep

    @Serializable
    @SerialName("snapshotSent")
    data object SnapshotSent : ActivityRowSessionStep

    @Serializable
    @SerialName("logPull")
    data class LogPull(val cursor: String, val changes: List<ActivityRowLogChange>) : ActivityRowSessionStep

    @Serializable
    @SerialName("knownRead")
    data class KnownRead(val id: String, val seq: String) : ActivityRowSessionStep

    /** [row] null: its list read no longer has it (required, nullable). */
    @Serializable
    @SerialName("excludedRow")
    data class ExcludedRow(val id: String, val row: ActivityRowPullRow?) : ActivityRowSessionStep

    @Serializable
    @SerialName("pullSent")
    data object PullSent : ActivityRowSessionStep

    @Serializable
    @SerialName("page")
    data class Page(val rows: List<ActivityRowPullRow>, val hasMore: Boolean? = null) : ActivityRowSessionStep

    @Serializable
    @SerialName("trigger")
    data class Trigger(val trigger: ActivityRowPullTrigger) : ActivityRowSessionStep

    @Serializable
    @SerialName("pullFailed")
    data object PullFailed : ActivityRowSessionStep

    /**
     * [counts]: absent = true (the default), JSON null = cannot be judged. [mentionsViewer] absent = false,
     * [moves] absent = true, as slock's reducer reads them.
     */
    @Serializable
    @SerialName("liveUnread")
    data class LiveUnread(
        val id: String,
        val seq: String? = null,
        val kind: ActivityRowExcludedKind? = null,
        val counts: Boolean? = true,
        val mentionsViewer: Boolean = false,
        val moves: Boolean = true,
        val at: String? = null,
    ) : ActivityRowSessionStep

    @Serializable
    @SerialName("ownAction")
    data class OwnAction(val action: ActivityRowOwnAction, val id: String? = null) : ActivityRowSessionStep

    @Serializable
    @SerialName("ownActionAccepted")
    data class OwnActionAccepted(val action: ActivityRowOwnAction, val id: String? = null) : ActivityRowSessionStep

    @Serializable
    @SerialName("ownActionFailed")
    data class OwnActionFailed(val action: ActivityRowOwnAction, val id: String? = null) : ActivityRowSessionStep

    @Serializable
    @SerialName("filteredList")
    data class FilteredList(val ids: List<String>) : ActivityRowSessionStep

    @Serializable
    @SerialName("leaveFilteredView")
    data object LeaveFilteredView : ActivityRowSessionStep
}

/** The acts of each session rule (slock runner: `PULL_ACTS`; `STREAM_ONLY_ACTS` only in `sync_inbox_stream_only`). */
internal val ActivityRowSyncInboxPullActs = setOf("pull", "snapshot", "snapshotFailed")

internal val ActivityRowStreamOnlyActs =
    ActivityRowSyncInboxPullActs +
        setOf(
            "snapshotSent", "logPull", "knownRead", "excludedRow", "pullSent", "page", "trigger", "wait", "pullFailed",
            "liveUnread", "ownAction", "ownActionAccepted", "ownActionFailed", "filteredList", "leaveFilteredView",
        )

internal val ActivityRowSessionRules = setOf("sync_inbox_pull", "sync_inbox_stream_only")

// ---- expect.session / checkpoints[].session -------------------------------------------------------------
//
// Kept as a JsonObject in the case (only the listed keys are asserted, and `cursor: null` / `totals: null` /
// `loadedThrough: null` / `filteredView: null` are assertions distinct from an absent key). The decoder also
// decodes it into these shapes, strictly, so an unknown key or a wrong type makes the case unreadable.

/** `sessionState` (schema), validation only. */
@Serializable
internal data class ActivityRowSessionExpectationShape(
    val cursor: String? = null,
    val logCursor: String? = null,
    val order: List<String>? = null,
    val checks: List<ActivityRowSyncRowCheck>? = null,
    val mode: ActivityRowSessionMode? = null,
    val rows: List<ActivityRowExpectedPullRow>? = null,
    val excludes: List<ActivityRowExcludedKind>? = null,
    val totals: ActivityRowInboxTotals? = null,
    val next: ActivityRowExpectedNext? = null,
    val streamOnly: Boolean? = null,
    val excludedReads: ActivityRowExpectedExcludedReads? = null,
    val caughtUp: Boolean? = null,
    val loadedThrough: String? = null,
    val filteredView: ActivityRowExpectedFilteredView? = null,
)

@Serializable
internal enum class ActivityRowSessionMode {
    @SerialName("sync") Sync,
    @SerialName("list") ListMode,
}

@Serializable
internal data class ActivityRowExpectedPullRow(
    val id: String,
    val position: String? = null,
    val unreadCount: Int? = null,
    val hasMention: Boolean? = null,
    val activityAt: String? = null,
    val shown: Boolean? = null,
)

@Serializable
internal data class ActivityRowExpectedNext(
    val request: String,
    val afterMs: Long? = null,
    val since: String? = null,
    val totalsFrom: String? = null,
)

/** `excludedReads`: the reads of rows the pull excludes that the step asks for (all three keys required). */
@Serializable
internal data class ActivityRowExpectedExcludedReads(val joint: Boolean, val ids: List<String>, val objects: Boolean)

@Serializable
internal data class ActivityRowExpectedFilteredView(val ids: List<String>? = null, val rereadAfterMs: Long? = null)

/** `syncRowCheck`: one `activity:inplace_check` with scope `sync_row` (README, the stream-only rule 16). */
@Serializable
internal data class ActivityRowSyncRowCheck(
    val id: String,
    val result: String,
    val outcome: String,
    val answerBehind: Boolean,
    val merged: ActivityRowInPlaceMerged? = null,
    val afterUpToAnswer: Boolean,
    val reported: String,
)
