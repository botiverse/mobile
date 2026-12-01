package build.raft.app.network

import build.raft.app.RaftCoreInternalApi

import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.TimeSource
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * One `GET auth/me` per session at a time, for every caller in the process (Hands 6134cf15, artin
 * 12-01). A cold start sent it five times within 4 s: the Android connection prewarm, the session
 * restore that gates Home taps, and three account-setting readers (rail order, otter, send key …)
 * through the shared network client. Each went out on its own; the restore, on its own auth
 * transport, was the slowest (6.2 s against about 1 s for the others).
 *
 * Every `GET <base>/auth/me` with the same `Authorization` now shares one request:
 * - A caller that asks while one is on the wire waits for that answer.
 * - A 2xx answer is reused for [successReuseMillis] after it arrived, so readers that start just
 *   after the restore do not ask again.
 * - Any other method on `auth/me` or below it (`PATCH auth/me`, avatar uploads, complete-profile)
 *   drops the reused answer when it starts and when it ends, so a read after a write is fresh.
 * - The key is the token: after a refresh or a sign-out nothing is shared with the old session.
 *
 * Cancellation follows [build.raft.app.data.RaftInFlightGetDedupe]: the request runs in the coroutine
 * of the caller that sent it; if that caller goes away, the first waiter sends the request again.
 */
@RaftCoreInternalApi class RaftAuthMeSingleFlight(
    private val successReuseMillis: Long = RAFT_AUTH_ME_SUCCESS_REUSE_MILLIS,
    private val nowMillis: () -> Long = monotonicMillis(),
) {
    private data class Key(val url: String, val authorization: String)

    private class Flight(val writeSequence: Long) {
        val answer = CompletableDeferred<RaftHttpExecutorResponse>()
    }

    private class Reusable(val response: RaftHttpExecutorResponse, val atMillis: Long)

    private class SenderGone : CancellationException("auth/me sender cancelled")

    private val lock = SynchronizedObject()
    private val flights = mutableMapOf<Key, Flight>()
    private val answers = mutableMapOf<Key, Reusable>()
    private var writeSequence = 0L

    /** Requests sent / answers taken from another caller's request, for tests and diagnostics. */
    var sent: Long = 0L
        private set
    var shared: Long = 0L
        private set

    /**
     * Runs [send] for one request. `GET auth/me` is shared as described above; a write to `auth/me…`
     * invalidates; anything else runs [send] untouched.
     */
    suspend fun execute(
        method: String,
        url: String,
        headers: Map<String, String>,
        send: suspend () -> RaftHttpExecutorResponse,
    ): RaftHttpExecutorResponse {
        val path = url.authMePathOrNull() ?: return send()
        if (!method.equals("GET", ignoreCase = true)) {
            noteWrite()
            try {
                return send()
            } finally {
                noteWrite()
            }
        }
        // A query or a sub-path is not the plain read of the session's user: never shared.
        if (path != AUTH_ME_PATH || '?' in url) return send()
        val authorization =
            headers.entries.firstOrNull { it.key.equals(HEADER_AUTHORIZATION, ignoreCase = true) }?.value
        if (authorization.isNullOrBlank()) return send()
        return shareGet(Key(url.substringBefore('#').trimEnd('/'), authorization), send)
    }

    /** Forget every reused answer (sign-out, environment switch). In-flight requests are left alone. */
    fun clear() {
        synchronized(lock) {
            answers.clear()
            writeSequence += 1
        }
    }

    private fun noteWrite() {
        synchronized(lock) {
            answers.clear()
            writeSequence += 1
        }
    }

    private suspend fun shareGet(
        key: Key,
        send: suspend () -> RaftHttpExecutorResponse,
    ): RaftHttpExecutorResponse {
        while (true) {
            var mine: Flight? = null
            var reused: RaftHttpExecutorResponse? = null
            val joined =
                synchronized(lock) {
                    val now = nowMillis()
                    val answer = answers[key]
                    if (answer != null && now - answer.atMillis in 0..successReuseMillis) {
                        shared += 1
                        reused = answer.response
                        return@synchronized null
                    }
                    if (answer != null) answers.remove(key)
                    val existing = flights[key]
                    if (existing != null && !existing.answer.isCompleted && existing.writeSequence == writeSequence) {
                        shared += 1
                        existing
                    } else {
                        Flight(writeSequence).also {
                            flights[key] = it
                            mine = it
                            sent += 1
                        }
                        null
                    }
                }
            reused?.let { return it }
            if (joined != null) {
                try {
                    return joined.answer.await()
                } catch (cancellation: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    continue
                }
            }
            val flight = mine ?: continue
            try {
                val response = send()
                synchronized(lock) {
                    if (response.isSuccessful && flight.writeSequence == writeSequence) {
                        answers[key] = Reusable(response, nowMillis())
                    }
                }
                flight.answer.complete(response)
                return response
            } catch (cancellation: CancellationException) {
                flight.answer.completeExceptionally(SenderGone())
                throw cancellation
            } catch (error: Throwable) {
                flight.answer.completeExceptionally(error)
                throw error
            } finally {
                synchronized(lock) {
                    if (flights[key] === flight) flights.remove(key)
                }
            }
        }
    }

    companion object {
        /** The process-wide flight every production caller shares. */
        val Process: RaftAuthMeSingleFlight = RaftAuthMeSingleFlight()
    }
}

/**
 * How long a 2xx `GET auth/me` answers later readers of the same session. It covers a cold start
 * (prewarm, restore and the account-setting readers land within about 4 s) and stays short enough
 * that a foreground return still reads the account again.
 */
@RaftCoreInternalApi const val RAFT_AUTH_ME_SUCCESS_REUSE_MILLIS: Long = 10_000L

private const val AUTH_ME_PATH = "auth/me"

/** `auth/me` or `auth/me/…` when [this] URL addresses it (any base; query ignored), else null. */
private fun String.authMePathOrNull(): String? {
    val trimmed = substringBefore('#').substringBefore('?').trimEnd('/')
    val index = trimmed.indexOf("/$AUTH_ME_PATH")
    if (index < 0) return null
    val rest = trimmed.substring(index + 1)
    return when {
        rest == AUTH_ME_PATH -> AUTH_ME_PATH
        rest.startsWith("$AUTH_ME_PATH/") -> rest
        else -> null
    }
}

private fun monotonicMillis(): () -> Long {
    val origin = TimeSource.Monotonic.markNow()
    return { origin.elapsedNow().inWholeMilliseconds }
}
