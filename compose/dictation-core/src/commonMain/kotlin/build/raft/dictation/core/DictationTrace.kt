package build.raft.dictation.core

import kotlin.random.Random

// Pure W3C trace-id / span-id helpers and stream route-label sanitization for :dictation-core
// (no Raft network dependency).

/** Fallback `stream_url_source` label when the permit omitted it or sent a malformed token. */
const val DICTATION_STREAM_URL_SOURCE_UNKNOWN: String = "unknown"

private val DICTATION_STREAM_URL_SOURCE_PATTERN = Regex("^[a-z0-9_]{1,32}$")
private val DICTATION_TRACE_ID_PATTERN = Regex("^[0-9a-f]{32}$")
private val DICTATION_SPAN_ID_PATTERN = Regex("^[0-9a-f]{16}$")
private val DICTATION_ALL_ZERO_PATTERN = Regex("^0+$")
private val DICTATION_HEX_CHARS = "0123456789abcdef".toCharArray()

/**
 * Validates and trims a server-issued `streamUrlSource` label against `^[a-z0-9_]{1,32}$`,
 * returning `null` when absent or malformed.
 */
fun sanitizeDictationStreamUrlSource(raw: String?): String? =
    raw?.trim()?.takeIf { DICTATION_STREAM_URL_SOURCE_PATTERN.matches(it) }

/**
 * Validates a 32-hex W3C trace ID (rejecting all-zero IDs) and normalizes it to lowercase,
 * or returns `null` when absent or malformed.
 */
fun normalizeDictationTraceId(raw: String?): String? {
    val normalized = raw?.trim()?.lowercase() ?: return null
    if (!DICTATION_TRACE_ID_PATTERN.matches(normalized) || DICTATION_ALL_ZERO_PATTERN.matches(normalized)) {
        return null
    }
    return normalized
}

/** Generates a random non-zero 16-hex W3C span ID. */
fun generateDictationSpanId(random: Random = Random.Default): String {
    while (true) {
        val bytes = ByteArray(8)
        random.nextBytes(bytes)
        val chars = CharArray(16)
        var nonZero = false
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            if (v != 0) nonZero = true
            chars[i * 2] = DICTATION_HEX_CHARS[v ushr 4]
            chars[i * 2 + 1] = DICTATION_HEX_CHARS[v and 0x0F]
        }
        if (nonZero) return chars.concatToString()
    }
}

/**
 * Builds a W3C `traceparent` value (`00-<traceId>-<spanId>-01`) when [traceId] is a valid non-zero
 * 32-hex ID (normalized to lowercase), or returns `null` when absent or malformed.
 */
fun buildDictationTraceparent(
    traceId: String?,
    spanId: String? = null,
): String? {
    val validTraceId = normalizeDictationTraceId(traceId) ?: return null
    val normalizedSpanId =
        spanId
            ?.trim()
            ?.lowercase()
            ?.takeIf { DICTATION_SPAN_ID_PATTERN.matches(it) && !DICTATION_ALL_ZERO_PATTERN.matches(it) }
            ?: generateDictationSpanId()
    return "00-$validTraceId-$normalizedSpanId-01"
}

/**
 * Builds the native `/v1/stream` WebSocket URL, optionally attaching `?tp=00-<traceId>-<spanId>-01`
 * for W3C trace stitching. Never appends `?permit=` (native auth always goes via
 * `Authorization: Bearer <permit>` header).
 */
fun buildDictationStreamUrl(
    baseUrl: String,
    traceId: String? = null,
    spanId: String? = null,
    allowInsecureLocalhost: Boolean = false,
): String {
    require(isValidDictationStreamUrl(baseUrl, allowInsecureLocalhost = allowInsecureLocalhost)) {
        "Invalid voice dictation stream URL"
    }
    val traceparent = buildDictationTraceparent(traceId = traceId, spanId = spanId) ?: return baseUrl
    val hashIndex = baseUrl.indexOf('#')
    val beforeHash = if (hashIndex >= 0) baseUrl.substring(0, hashIndex) else baseUrl
    val fragment = if (hashIndex >= 0) baseUrl.substring(hashIndex) else ""
    val separator = if ('?' in beforeHash) '&' else '?'
    return "$beforeHash${separator}tp=$traceparent$fragment"
}

private val DICTATION_TP_VALUE_PATTERN = Regex("^00-([0-9a-f]{32})-[0-9a-f]{16}-[0-9a-f]{2}$")

/**
 * Extracts a trailing `tp=00-<traceId>-<spanId>-01` query parameter appended by
 * [buildDictationStreamUrl], returning `(baseUrl, traceId)` or `(url, null)` if absent.
 */
fun stripDictationStreamUrlTraceParam(url: String): Pair<String, String?> {
    val qIndex = url.indexOf('?')
    if (qIndex < 0) return url to null
    val hashIndex = url.indexOf('#', startIndex = qIndex)
    val query = if (hashIndex >= 0) url.substring(qIndex + 1, hashIndex) else url.substring(qIndex + 1)
    val fragment = if (hashIndex >= 0) url.substring(hashIndex) else ""
    val parts = query.split('&')
    var traceId: String? = null
    val kept = ArrayList<String>(parts.size)
    for (part in parts) {
        if (traceId == null && part.startsWith("tp=")) {
            val match = DICTATION_TP_VALUE_PATTERN.matchEntire(part.substring(3))
            if (match != null) {
                traceId = normalizeDictationTraceId(match.groupValues[1])
                continue
            }
        }
        kept += part
    }
    if (traceId == null) return url to null
    val prefix = url.substring(0, qIndex)
    val rebuilt =
        if (kept.isEmpty()) {
            "$prefix$fragment"
        } else {
            "$prefix?${kept.joinToString("&")}$fragment"
        }
    return rebuilt to traceId
}
