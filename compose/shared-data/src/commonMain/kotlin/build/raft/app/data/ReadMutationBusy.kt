package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.data.generated.ReadMutationBusyResponseDto
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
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
 * Runs [block] with [mayResend] as its [ReadMutationResendGuard]. A guard already installed by the
 * caller (the Done queue's "who pressed") still applies: a resend goes out only when both allow it.
 */
@RaftCoreInternalApi suspend fun <T> withReadMutationResendGuard(
    mayResend: suspend () -> Boolean,
    block: suspend () -> T,
): T {
    val outer = currentCoroutineContext()[ReadMutationResendGuard]
    val guard =
        if (outer == null) {
            ReadMutationResendGuard(mayResend)
        } else {
            ReadMutationResendGuard { outer.mayResend() && mayResend() }
        }
    return withContext(guard) { block() }
}

/**
 * The signed-in person a read write was first sent as: the account, and the server the write is
 * for. [pinnedToSelectedServer] is true when the request carries no server of its own and so goes
 * to whichever server is selected when it is sent.
 */
@RaftCoreInternalApi data class ReadMutationSender(
    val accountId: String,
    val serverId: String,
    val pinnedToSelectedServer: Boolean,
) {
    /**
     * Whether a resend made from [session] now would still be made as this sender: the same account
     * is signed in, it still has the server, and (for a write to the selected server) that server
     * is still the selected one. No session means no.
     */
    fun matches(session: StoredAuthSession?): Boolean {
        if (session == null || session.user.id.trim() != accountId) return false
        if (session.servers.none { it.id == serverId }) return false
        return !pinnedToSelectedServer || session.currentServerId == serverId
    }

    companion object {
        /**
         * Who [session] would send a read write as, for [serverId] (null: the selected server).
         * Null when no one is signed in or no server is known.
         */
        fun of(session: StoredAuthSession?, serverId: String?): ReadMutationSender? {
            session ?: return null
            val accountId = session.user.id.trim().takeIf { it.isNotEmpty() } ?: return null
            val explicit = serverId?.trim()?.takeIf { it.isNotEmpty() }
            val target = explicit ?: session.currentServerId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return ReadMutationSender(accountId, target, pinnedToSelectedServer = explicit == null)
        }
    }
}

/**
 * Runs a read write with a resend guard holding who it is first sent as (from [readSession] now):
 * a `429 read_mutation_busy` resend after an account or server switch is not sent, and the last
 * 429 is the answer (slock #18915). With no one signed in now, no resend is sent either.
 */
@RaftCoreInternalApi suspend fun <T> withReadMutationSenderGuard(
    serverId: String?,
    readSession: suspend () -> StoredAuthSession?,
    block: suspend () -> T,
): T {
    val sender = ReadMutationSender.of(readSession(), serverId)
    return withReadMutationResendGuard(
        mayResend = { sender != null && sender.matches(readSession()) },
        block = block,
    )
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
