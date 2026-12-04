package build.raft.realtime.socket

import kotlin.time.Clock

/**
 * An HTTP-level refusal of the WebSocket upgrade handshake before Engine.IO or Socket.IO opens
 * (e.g. `503 Service Unavailable` with `Slock-Reason: server_busy` from the reconnect admission
 * gate, `botiverse/slock#18100`, or `Slock-Reason: server_draining` during a rolling deploy, plus
 * an optional `Retry-After` header).
 *
 * This is a transient server-capacity signal, never an authentication error: [RaftSocketIoClient]
 * backs off respecting [retryAfterMillis] with jitter and growing exponential backoff, never calls
 * `onConnectError`, never triggers a token refresh, and never signs the user out.
 */
class RaftWebSocketUpgradeRejectedException(
    val statusCode: Int,
    val slockReason: String? = null,
    val retryAfterMillis: Long? = null,
    cause: Throwable? = null,
) : Exception(
    buildString {
        append("WebSocket upgrade rejected: HTTP ")
        append(statusCode)
        slockReason?.trim()?.takeIf { it.isNotEmpty() }?.let { append(" reason=").append(it) }
        retryAfterMillis?.let { append(" retryAfterMs=").append(it) }
    },
    cause,
) {
    val isServerBusy: Boolean
        get() = statusCode == HTTP_SERVICE_UNAVAILABLE && slockReason.equals(SLOCK_REASON_SERVER_BUSY, ignoreCase = true)

    val isServerDraining: Boolean
        get() = statusCode == HTTP_SERVICE_UNAVAILABLE && slockReason.equals(SLOCK_REASON_SERVER_DRAINING, ignoreCase = true)

    val isTransientServerRefusal: Boolean
        get() = statusCode == HTTP_SERVICE_UNAVAILABLE || isServerBusy || isServerDraining

    companion object {
        const val HTTP_SERVICE_UNAVAILABLE: Int = 503
        const val SLOCK_REASON_HEADER: String = "Slock-Reason"
        const val RETRY_AFTER_HEADER: String = "Retry-After"
        const val SLOCK_REASON_SERVER_BUSY: String = "server_busy"
        const val SLOCK_REASON_SERVER_DRAINING: String = "server_draining"
    }
}

/**
 * Walks this throwable's cause chain (bounded to avoid cycles) to recover a
 * [RaftWebSocketUpgradeRejectedException] wrapped by a platform engine (e.g. OkHttp's `IOException`
 * wrapper).
 */
fun Throwable.findWebSocketUpgradeRejection(): RaftWebSocketUpgradeRejectedException? {
    var current: Throwable? = this
    var depth = 0
    while (current != null && depth < 16) {
        if (current is RaftWebSocketUpgradeRejectedException) return current
        val next = current.cause
        if (next === current) break
        current = next
        depth += 1
    }
    return null
}

private val SocketHttpDateMonths = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

/**
 * Parses an HTTP `Retry-After` header into a non-negative delay in milliseconds.
 * Accepts delta-seconds (integer or decimal, e.g. `"5"`, `"2.5"`) or an IMF-fixdate
 * (`Sun, 06 Nov 1994 08:49:37 GMT`). Returns `null` when absent, blank, negative, or unreadable.
 */
fun parseSocketRetryAfterMillis(
    headerValue: String?,
    nowEpochMillis: () -> Long = { Clock.System.now().toEpochMilliseconds() },
): Long? {
    val raw = headerValue?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    raw.toDoubleOrNull()?.let { seconds ->
        return if (seconds.isFinite() && seconds >= 0.0) (seconds * 1_000.0).toLong() else null
    }
    val dateMillis = parseSocketHttpDateMillis(raw) ?: return null
    return (dateMillis - nowEpochMillis()).coerceAtLeast(0L)
}

private fun parseSocketHttpDateMillis(value: String): Long? {
    val match =
        Regex("""^[A-Za-z]{3}, (\d{2}) ([A-Za-z]{3}) (\d{4}) (\d{2}):(\d{2}):(\d{2}) GMT$""").matchEntire(value.trim())
            ?: return null
    val (day, monthName, year, hour, minute, second) = match.destructured
    val month = SocketHttpDateMonths.indexOf(monthName) + 1
    if (month == 0) return null
    val y = year.toLong()
    val yy = if (month <= 2) y - 1 else y
    val era = (if (yy >= 0) yy else yy - 399) / 400
    val yoe = yy - era * 400
    val mp = (month + 9) % 12
    val doy = (153 * mp + 2) / 5 + day.toLong() - 1
    val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
    val days = era * 146_097 + doe - 719_468
    return ((days * 24 + hour.toLong()) * 60 + minute.toLong()) * 60_000 + second.toLong() * 1_000
}
