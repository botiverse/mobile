package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.data.generated.ReadMutationBusyResponseDto
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json

/**
 * `429 read_mutation_busy` (botiverse/slock #18911, `#triage:#824`): the person already has the
 * server's cap of read writes in flight (`READ_MUTATION_IN_FLIGHT_CAP`, default 4 when on) and this
 * one was refused before any database work. Nothing was written: the same request is sent again
 * after `Retry-After` (the server sends 1). Routes: read, read-all, conversation-read-all, unread,
 * inbox/read-all, inbox/done and threads/done (activity-v1 revision 4 `V1TooManyRequestsResponse`,
 * read-state OpenAPI `ReadMutationBusyResponse`).
 */
@RaftCoreInternalApi const val ReadMutationBusyCode: String = "read_mutation_busy"

/** Resends of one refused read write before its 429 is handed back as the answer. */
@RaftCoreInternalApi const val ReadMutationBusyMaxRetries: Int = 5

/** The wait when the 429 names none, and the shortest wait taken (the server's `Retry-After: 1`). */
@RaftCoreInternalApi const val ReadMutationBusyDefaultRetryAfterMillis: Long = 1_000L

/** The longest wait taken from one `Retry-After`. */
@RaftCoreInternalApi const val ReadMutationBusyMaxRetryAfterMillis: Long = 10_000L

private val readMutationBusyJson = Json { ignoreUnknownKeys = true }

/** True for a `429` whose refusal envelope names `read_mutation_busy` (`code`, else `errorCode`). */
@RaftCoreInternalApi fun HomeNetworkResponse.isReadMutationBusy(): Boolean =
    code == 429 && parseHttpErrorEnvelope()?.serverCode == ReadMutationBusyCode

/**
 * How long to wait before sending a `read_mutation_busy` refusal again: `Retry-After`, else the
 * body's `retryAfterSeconds`, else [ReadMutationBusyDefaultRetryAfterMillis]; kept within
 * [ReadMutationBusyDefaultRetryAfterMillis]..[ReadMutationBusyMaxRetryAfterMillis].
 */
@RaftCoreInternalApi fun HomeNetworkResponse.readMutationBusyRetryAfterMillis(): Long {
    val fromHeader = raftRetryAfterMillis()
    val fromBody =
        if (fromHeader == null) {
            val payload = errorBodyText?.takeIf { it.isNotBlank() } ?: bodyText?.takeIf { it.isNotBlank() }
            payload
                ?.let { runCatching { readMutationBusyJson.decodeFromString(ReadMutationBusyResponseDto.serializer(), it) }.getOrNull() }
                ?.retryAfterSeconds
                ?.takeIf { it > 0L }
                ?.let { seconds -> minOf(seconds, ReadMutationBusyMaxRetryAfterMillis / 1_000L) * 1_000L }
        } else {
            null
        }
    return (fromHeader ?: fromBody ?: ReadMutationBusyDefaultRetryAfterMillis)
        .coerceIn(ReadMutationBusyDefaultRetryAfterMillis, ReadMutationBusyMaxRetryAfterMillis)
}

/**
 * Whether a read write refused as busy may be sent again now. A caller that captured who pressed
 * (Activity's Done queue, slock #18915) installs one so a resend after an account switch is not
 * made as someone else; without one every resend is allowed.
 */
@RaftCoreInternalApi class ReadMutationResendGuard(
    val mayResend: suspend () -> Boolean,
) : AbstractCoroutineContextElement(ReadMutationResendGuard) {
    companion object Key : CoroutineContext.Key<ReadMutationResendGuard>
}

/**
 * Sends a capped read write and, while the server answers `429 read_mutation_busy` (nothing
 * written), sends it again after its `Retry-After`, at most [maxRetries] times. The refusal is
 * never the answer while a resend is left: the caller sees the resend's answer. Stops early (the
 * last 429 is the answer) when the coroutine's [ReadMutationResendGuard] says no.
 */
@RaftCoreInternalApi suspend fun retryingReadMutationBusy(
    maxRetries: Int = ReadMutationBusyMaxRetries,
    send: suspend () -> HomeNetworkResponse,
): HomeNetworkResponse {
    var response = send()
    var retries = 0
    while (retries < maxRetries && response.isReadMutationBusy()) {
        delay(response.readMutationBusyRetryAfterMillis())
        val guard = currentCoroutineContext()[ReadMutationResendGuard]
        if (guard != null && !guard.mayResend()) return response
        retries += 1
        response = send()
    }
    return response
}
