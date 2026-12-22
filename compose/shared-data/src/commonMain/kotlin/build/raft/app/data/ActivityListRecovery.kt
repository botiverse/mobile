package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * #raft-architecture:#81: `activity:list_recovery` on `slock.state.transition`, one round of the All list's
 * automatic re-read after its reset read failed ([SharedActivityStore] `recordListReadFailure`). A round starts
 * when a failed reset read arms the backoff re-read (`retry=scheduled`) and ends when a later answer disarms it.
 * Two events per round, with the same [roundId]:
 * - [ActivityListRecoveryPhase.Armed]: the round started, with the first failure's [failedClass].
 * - [ActivityListRecoveryPhase.Result]: the round ended, [result] `succeeded` (a fresh Content / Empty answer) or
 *   `failed` (a refusal or other non-transient failure, or a remembered page), [endedBy] `recovery` when the
 *   answer was the backoff re-read's and `other` when another read (pull, foreground, realtime) answered first,
 *   with [retryAttempts] (backoff re-reads answered in the round) and, when succeeded, [recoveredAfterMillis]
 *   (from the first failure to the answer).
 * A round dropped by a store reset or an owner (server / account) change sends no result.
 *
 * Sampled once per round ([sampleRate], trace `mobile.activity.list_recovery`): both events of a round are sent,
 * or neither. No ids but the round's, no names.
 */
@RaftCoreInternalApi data class ActivityListRecovery(
    val roundId: String,
    val phase: ActivityListRecoveryPhase,
    /** The first failure's class (`timeout`, `network`, `http_5xx`, `rw_overloaded`, `rate_limited`, `other`). */
    val failedClass: String,
    val sampleRate: Double,
    val timestampMillis: Long,
    /** [ActivityListRecoveryPhase.Result] only. */
    val result: ActivityListRecoveryResult? = null,
    /** [ActivityListRecoveryPhase.Result] only. */
    val endedBy: ActivityListRecoveryEndedBy? = null,
    /** [ActivityListRecoveryPhase.Result] only: backoff re-reads answered in the round. */
    val retryAttempts: Int? = null,
    /** [ActivityListRecoveryResult.Succeeded] only: from the first failure of the round to the fresh answer. */
    val recoveredAfterMillis: Long? = null,
) {
    fun stateTransitionTraceAttrs(): JsonObject =
        buildJsonObject {
            putJsonObject("key") {
                put("domain", ActivityInPlaceCheckTraceDomain)
                put("event", ActivityListRecoveryTraceEvent)
                put("outcome", phase.wireValue)
                put("entityId", roundId)
            }
            putJsonObject("meta") {
                put("outcomeDetail", outcomeDetail())
                put("touched", 1)
                put("timestamp", timestampMillis)
            }
            put("inbox.recovery.round_id", roundId)
            put("inbox.recovery.phase", phase.wireValue)
            put("inbox.recovery.failed_class", failedClass)
            put("inbox.recovery.sample_rate", sampleRate.toString())
            result?.let { put("inbox.recovery.result", it.wireValue) }
            endedBy?.let { put("inbox.recovery.ended_by", it.wireValue) }
            retryAttempts?.let { put("inbox.recovery.retry_attempts", it) }
            recoveredAfterMillis?.let { put("inbox.recovery.recovered_after_ms", it) }
        }

    fun outcomeDetail(): String =
        "round=$roundId;failed_class=$failedClass" +
            (result?.let { ";result=${it.wireValue}" } ?: "") +
            (endedBy?.let { ";ended_by=${it.wireValue}" } ?: "") +
            (retryAttempts?.let { ";retry_attempts=$it" } ?: "") +
            (recoveredAfterMillis?.let { ";recovered_after_ms=$it" } ?: "") +
            ";sample_rate=$sampleRate"
}

/** The `slock.state.transition` event [ActivityListRecovery] is sent as. */
@RaftCoreInternalApi const val ActivityListRecoveryTraceEvent = "activity:list_recovery"

/** The `trace_sample.<name>` the per-round sampling rate is read from (falls back to [TRACE_SAMPLE_ERROR_DEFAULT_RATE]). */
@RaftCoreInternalApi const val ActivityListRecoveryTraceName = "mobile.activity.list_recovery"

@RaftCoreInternalApi enum class ActivityListRecoveryPhase(val wireValue: String) {
    Armed("armed"),
    Result("result"),
}

@RaftCoreInternalApi enum class ActivityListRecoveryResult(val wireValue: String) {
    Succeeded("succeeded"),
    Failed("failed"),
}

@RaftCoreInternalApi enum class ActivityListRecoveryEndedBy(val wireValue: String) {
    /** The backoff re-read's own answer ended the round. */
    Recovery("recovery"),
    /** Another read of the list (pull, foreground return, realtime reconcile) answered first. */
    Other("other"),
}

/** One round in progress: its id, owner, sampling decision and first failure. */
internal data class ActivityListRecoveryRound(
    val id: String,
    val serverId: String,
    val userId: String?,
    val sampled: Boolean,
    val sampleRate: Double,
    val failedClass: String,
    val startedAtMillis: Long,
    val retryAttempts: Int = 0,
)
