package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * #raft-architecture:#81 (case 4): `activity:joint_remote_read` on `slock.state.transition`, for a listed Joint row
 * that a read from another device or tab names. It reports three things separately:
 * - [ActivityJointRemoteReadOutcome.Received]: the read reached this client, by `read_state:updated` or
 *   `read_state:updated_bulk`, or by the durable read-state projection a sync pull brings.
 * - [ActivityJointRemoteReadOutcome.Deferred]: what the row did with it, with [reason]. A Joint row is never cleared by
 *   seq (shared contract `joint_row_read_elsewhere_by_seq_rereads`), so it is re-read.
 * - [ActivityJointRemoteReadOutcome.Applied]: the re-read's answer was taken for the row ([unreadAfter]).
 * A received read with no deferred after it never got to the row: it was an older read-state version, or the row
 * showed nothing unread. Ids and seqs only, no names.
 */
@RaftCoreInternalApi data class ActivityJointRemoteRead(
    /** The row's inbox key (`channel:<id>`, `dm:<id>`, `thread:<id>`). */
    val entityId: String,
    val outcome: ActivityJointRemoteReadOutcome,
    val source: ActivityJointRemoteReadSource,
    /** The read's `maxReadSeq` (the Joint channel's storage seq). */
    val readSeq: Long,
    /** The row's served read-state frontier (`readState.latestActivity.seq`), null when it has none. */
    val rowFrontier: String?,
    val unreadBefore: Int,
    /** [ActivityJointRemoteReadOutcome.Deferred] only. */
    val reason: ActivityJointRemoteReadDeferReason? = null,
    /** [ActivityJointRemoteReadOutcome.Applied] only: the row's unread once the answer was taken. */
    val unreadAfter: Int? = null,
    /** [ActivityJointRemoteReadOutcome.Applied] only: the answer as served (#proj-mobile:#740). */
    val answer: ActivityJointRemoteReadAnswer? = null,
    val timestampMillis: Long,
) {
    fun stateTransitionTraceAttrs(): JsonObject =
        buildJsonObject {
            putJsonObject("key") {
                put("domain", ActivityInPlaceCheckTraceDomain)
                put("event", ActivityJointRemoteReadTraceEvent)
                put("outcome", outcome.wireValue)
                put("entityId", entityId)
            }
            putJsonObject("meta") {
                put("outcomeDetail", outcomeDetail())
                put("touched", 1)
                put("timestamp", timestampMillis)
            }
        }

    fun outcomeDetail(): String =
        "source=${source.wireValue};read_seq=$readSeq;row_frontier=${rowFrontier ?: "-"};unread=$unreadBefore" +
            (reason?.let { ";reason=${it.wireValue}" } ?: "") +
            (unreadAfter?.let { ";unread_after=$it" } ?: "") +
            (answer?.detail() ?: "")
}

/**
 * #proj-mobile:#740: what the re-read's answer served for the row, before any local hold or live keep, and how its
 * read state stands against the read ([knownReadVersion]). [behind]: the answer is older than the read, so it did not
 * decide; [rereads]: the row is read again for it. Ids, seqs and counts only.
 */
@RaftCoreInternalApi data class ActivityJointRemoteReadAnswer(
    val servedUnread: Int,
    val servedMessageId: String?,
    val servedSeq: String?,
    val servedReadVersion: Long?,
    val servedReadSeq: String?,
    val knownReadVersion: Long?,
    val shownMessageId: String?,
    val behind: Boolean,
    val rereads: Boolean,
) {
    fun detail(): String =
        ";served_unread=$servedUnread;served_msg=${servedMessageId ?: "-"};served_seq=${servedSeq ?: "-"}" +
            ";served_read_version=${servedReadVersion ?: "-"};served_read_seq=${servedReadSeq ?: "-"}" +
            ";read_version=${knownReadVersion ?: "-"};shown_msg=${shownMessageId ?: "-"}" +
            ";behind=${if (behind) 1 else 0};reread=${if (rereads) 1 else 0}"
}

/** The `slock.state.transition` event [ActivityJointRemoteRead] is sent as. */
@RaftCoreInternalApi const val ActivityJointRemoteReadTraceEvent = "activity:joint_remote_read"

@RaftCoreInternalApi enum class ActivityJointRemoteReadOutcome(val wireValue: String) {
    Received("received"),
    Deferred("deferred"),
    Applied("applied"),
}

@RaftCoreInternalApi enum class ActivityJointRemoteReadSource(val wireValue: String) {
    /** `read_state:updated` / `read_state:updated_bulk` (the legacy read-state path). */
    Realtime("realtime"),
    /** The durable read-state projection (`read_state` sync changes, read state v1). */
    DurableV1("durable_v1"),
}

@RaftCoreInternalApi enum class ActivityJointRemoteReadDeferReason(val wireValue: String) {
    /** The row alone is re-read (`?ids=`, after [ActivityRowRereadDelayMillis]); its answer decides. */
    RowReread("row_reread"),
    /** The row has no conversation id to re-read by: the list is re-read (throttled), as before. */
    ListReconcile("list_reconcile"),
}

/**
 * A Joint row's re-read asked because a remote read named it ([ActivityRowRereadPending.jointRemoteRead]): the read,
 * for the `applied` trace of its answer. Repeats for the row coalesce into one read; the newest read is kept.
 */
@RaftCoreInternalApi data class ActivityJointRemoteReadAsk(
    val readSeq: Long,
    val source: ActivityJointRemoteReadSource,
)
