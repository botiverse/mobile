package build.raft.app

import build.raft.app.network.RaftRequestTimeoutException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

private val ThreadFailureReasonCoreJson = Json {
    ignoreUnknownKeys = true
}

@RaftCoreInternalApi fun threadSendExceptionErrorCode(throwable: Throwable): String {
    val type = throwable::class.simpleName.orEmpty()
    val message = throwable.message.orEmpty()
    return when {
        throwable is RaftRequestTimeoutException -> "thread_send_timeout"
        type.contains("Timeout", ignoreCase = true) -> "thread_send_timeout"
        type.contains("Cancel", ignoreCase = true) ||
            message.contains("cancel", ignoreCase = true) ->
            "thread_send_cancelled"
        type.equals("IOException", ignoreCase = true) ||
            type.endsWith("IOException", ignoreCase = true) ||
            type.contains("Network", ignoreCase = true) ->
            "thread_send_network"
        else -> "thread_send_exception"
    }
}

@RaftCoreInternalApi fun threadSendExceptionErrorMessage(throwable: Throwable): String? =
    throwable.message?.takeIf { it.isNotBlank() }

@RaftCoreInternalApi fun threadSendShouldSilentlyRetry(errorCode: String?, httpCode: Int? = null): Boolean {
    // 503 primary_unavailable: never blind-retry writes during a primary database outage (#proj-deploy:#50).
    if (errorCode?.trim().equals(build.raft.app.data.PRIMARY_UNAVAILABLE_CODE, ignoreCase = true)) return false
    if (httpCode == 408 || httpCode == 429 || httpCode in 500..599) return true
    return when (errorCode?.trim()) {
        "thread_send_timeout",
        "thread_send_network",
        "thread_send_exception" -> true
        else -> false
    }
}

@RaftCoreInternalApi fun threadSendFailureErrorCode(
    contractCode: String?,
    errorBodyText: String?,
    httpCode: Int
): String =
    contractCode
        ?: threadFailureDiagnosticCode(errorBodyText)
        ?: threadSendTransportFailureErrorCode(errorBodyText, httpCode)
        ?: "http_$httpCode"

private fun threadSendTransportFailureErrorCode(errorBodyText: String?, httpCode: Int): String? {
    if (httpCode != 0) return null
    val cleanBody = errorBodyText?.trim()?.takeIf { it.isNotBlank() } ?: return null
    val transportError =
        cleanBody
            .threadFailureJsonObjectOrNull()
            ?.threadFailureStringField("error")
            ?.trim()
    if (transportError.equals("network_timeout", ignoreCase = true)) {
        return "thread_send_timeout"
    }
    val curlCode =
        ThreadSendConnectionLostCurlCode
            .find(cleanBody)
            ?.groupValues
            ?.getOrNull(1)
            ?.toIntOrNull()
    return if (curlCode != null && curlCode > 0) "thread_send_network" else null
}

private val ThreadSendConnectionLostCurlCode =
    Regex("""^\[connection_lost]\s*[_-]?\s*CURLcode\s*:\s*([1-9][0-9]*)""", RegexOption.IGNORE_CASE)

@RaftCoreInternalApi class ThreadSendAttemptState(
    randomId: String?,
    private val maxSilentRetries: Int
) {
    val randomId: String? = randomId?.takeIf { it.isNotBlank() }

    var attempt: Int = 1
        private set

    fun advanceForSilentRetry(eligible: Boolean): Boolean {
        if (!eligible || randomId == null || attempt > maxSilentRetries) return false
        attempt += 1
        return true
    }
}

@RaftCoreInternalApi fun threadFailureReasonMessage(errorBodyText: String?): String? {
    val cleanBody = errorBodyText?.trim()?.takeIf { it.isNotBlank() } ?: return null
    val bodyObject = cleanBody.threadFailureJsonObjectOrNull()
    if (bodyObject != null) {
        return bodyObject.threadFailureStringField(
            "errorMessage",
            "message",
            "detail",
            "error_description"
        )
    }
    return cleanBody
}

@RaftCoreInternalApi fun threadFailureDiagnosticCode(errorBodyText: String?): String? =
    errorBodyText
        ?.trim()
        ?.takeIf { it.isNotBlank() }
        ?.threadFailureJsonObjectOrNull()
        ?.threadFailureStringField("code", "errorCode", "diagnosticCode")

@RaftCoreInternalApi fun redactThreadFailureReason(value: String): String =
    value
        .replace(Regex("sk_agent_[A-Za-z0-9_=-]+"), "sk_agent_<redacted>")
        .replace(Regex("sk_machine_[A-Za-z0-9_=-]+"), "sk_machine_<redacted>")
        .replace(Regex("Bearer\\s+[A-Za-z0-9._=-]+", RegexOption.IGNORE_CASE), "Bearer <redacted>")
        .replace(
            Regex("(?i)((?:authorization)\\s*[:=]\\s*)(?:(?:basic|bearer)\\s+)?([^\\s,;]+)"),
            "$1<redacted>"
        )
        .replace(
            Regex("(?i)((?:cookie|set-cookie)\\s*[:=]\\s*)([^\\s,]+)"),
            "$1<redacted>"
        )
        .replace(
            Regex("(?i)((?:x-api-key|api[_-]?key)\\s*[:=]\\s*)([^\\s,;]+)"),
            "$1<redacted>"
        )
        .replace(
            Regex("(?i)([?&](?:access_token|token|api_key|apikey|signature|sig)=)([^&\\s]+)"),
            "$1<redacted>"
        )
        .replace(
            Regex("(?<![A-Za-z0-9])/(?:Users|home|var|tmp|private|data)/[^\\s,;]+"),
            "<absolute-path-redacted>"
        )
        .replace(
            Regex("[A-Za-z]:\\\\[^\\s,;]+"),
            "<absolute-path-redacted>"
        )

private fun String.threadFailureJsonObjectOrNull(): JsonObject? =
    runCatching { ThreadFailureReasonCoreJson.parseToJsonElement(this).jsonObject }.getOrNull()

private fun JsonObject.threadFailureStringField(vararg names: String): String? =
    names.firstNotNullOfOrNull { name ->
        get(name)
            ?.jsonPrimitive
            ?.contentOrNull
            ?.trim()
            ?.takeIf { it.isNotBlank() }
    }

/**
 * Why a send never reached the server, in the few kinds the "Not sent" line names
 * (#proj-mobile:#733). The stored failure keeps the transport's own text for Details; the line
 * shows one short localized word for the kind instead of that text.
 */
@RaftCoreInternalApi enum class ThreadSendTransportFailure {
    Offline,
    ConnectionLost,
    TimedOut,
    ServerUnreachable,
    SecureConnectionFailed,
    Cancelled,
    Network,
}

/**
 * The transport kind of a failed send from what was stored for it: the send's own codes
 * (`thread_send_timeout`, `thread_send_network`, `thread_send_cancelled`), a code-0 response
 * (`http_0`, its body `network_<kind>: <engine text>`), or the engine's text itself: an iOS
 * `NSURLErrorDomain` code, or the Android/JVM `java.net` / `javax.net.ssl` exception it names.
 * Null when the failure is not a transport one: a server refusal (any other code) keeps its own sentence.
 */
@RaftCoreInternalApi fun threadSendTransportFailure(errorCode: String?, errorMessage: String?): ThreadSendTransportFailure? {
    val code = errorCode?.trim()?.lowercase().orEmpty()
    // A response the server gave (an HTTP status or its own code) keeps its own sentence.
    if (code.isNotEmpty() && code != "http_0" && !code.startsWith("thread_send_")) return null
    val text = errorMessage?.trim()?.lowercase().orEmpty()
    ThreadSendNsUrlErrorCode.find(text)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { nsCode ->
        return threadSendNsUrlTransportFailure(-nsCode)
    }
    ThreadSendTransportTokenPrefix.find(text)?.groupValues?.getOrNull(1)?.let { token ->
        threadSendTransportTokenFailure(token, text)?.let { return it }
    }
    threadSendJvmTransportFailure(text)?.let { return it }
    return when (code) {
        "thread_send_timeout" -> ThreadSendTransportFailure.TimedOut
        "thread_send_cancelled" -> ThreadSendTransportFailure.Cancelled
        "thread_send_network", "http_0" -> ThreadSendTransportFailure.Network
        "thread_send_exception" ->
            if (ThreadSendJvmIoExceptionName.containsMatchIn(text) || "exception in http request" in text) {
                ThreadSendTransportFailure.Network
            } else {
                null
            }
        else -> null
    }
}

/** `Domain=NSURLErrorDomain Code=-1009` (Ktor Darwin's text) or `NSURLErrorDomain:-1009` (our token). */
private val ThreadSendNsUrlErrorCode = Regex("""nsurlerrordomain(?:\s+code=|[ _]code=|:)\s*-([0-9]{1,5})(?![0-9])""")

/** [build.raft.app.network.RaftTransportFailureKind.errorToken] at the start of a code-0 body. */
private val ThreadSendTransportTokenPrefix =
    Regex("""^(network_timeout|network_dns|network_connect|network_tls|network_cancelled|network_error)\b""")

private val ThreadSendJvmIoExceptionName = Regex("""\b(?:[a-z0-9_]+\.)*[a-z0-9_]*ioexception\b""")

private fun threadSendNsUrlTransportFailure(code: Int): ThreadSendTransportFailure =
    when (code) {
        -1009, -1018, -1020 -> ThreadSendTransportFailure.Offline // NotConnectedToInternet, RoamingOff, DataNotAllowed
        -1005 -> ThreadSendTransportFailure.ConnectionLost // NetworkConnectionLost
        -1001 -> ThreadSendTransportFailure.TimedOut // TimedOut
        -1003, -1004, -1006 -> ThreadSendTransportFailure.ServerUnreachable // CannotFindHost, CannotConnectToHost, DNSLookupFailed
        -1200, -1201, -1202, -1203, -1204, -1205, -1206, -2000 ->
            ThreadSendTransportFailure.SecureConnectionFailed // secure connection / certificate errors
        -999 -> ThreadSendTransportFailure.Cancelled // Cancelled
        else -> ThreadSendTransportFailure.Network
    }

private fun threadSendTransportTokenFailure(token: String, text: String): ThreadSendTransportFailure? =
    when (token) {
        "network_timeout" -> ThreadSendTransportFailure.TimedOut
        "network_dns" -> threadSendJvmTransportFailure(text) ?: ThreadSendTransportFailure.ServerUnreachable
        "network_connect" -> threadSendJvmTransportFailure(text) ?: ThreadSendTransportFailure.ServerUnreachable
        "network_tls" -> ThreadSendTransportFailure.SecureConnectionFailed
        "network_cancelled" -> ThreadSendTransportFailure.Cancelled
        else -> threadSendJvmTransportFailure(text) ?: ThreadSendTransportFailure.Network
    }

/** The `java.net` / OkHttp / `javax.net.ssl` failure the text names, as Android and desktop report it. */
private fun threadSendJvmTransportFailure(text: String): ThreadSendTransportFailure? =
    when {
        text.isEmpty() -> null
        "network is unreachable" in text || "enetunreach" in text -> ThreadSendTransportFailure.Offline
        "sockettimeoutexception" in text || "connecttimeoutexception" in text ||
            "httprequesttimeoutexception" in text -> ThreadSendTransportFailure.TimedOut
        "unknownhostexception" in text || "unable to resolve host" in text ||
            "connectexception" in text || "noroutetohostexception" in text ||
            "failed to connect to" in text || "econnrefused" in text -> ThreadSendTransportFailure.ServerUnreachable
        "sslhandshakeexception" in text || "sslpeerunverifiedexception" in text ||
            "sslprotocolexception" in text || "sslexception" in text -> ThreadSendTransportFailure.SecureConnectionFailed
        "streamresetexception" in text || "connectionshutdownexception" in text ||
            "eofexception" in text || "econnreset" in text || "connection reset" in text ||
            "broken pipe" in text || "unexpected end of stream" in text -> ThreadSendTransportFailure.ConnectionLost
        else -> null
    }
