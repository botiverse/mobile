package build.raft.dictation.core

// Trust-boundary checks for server-provided dictation URLs and the client language hint.
// Moved unchanged from :shared-data; the vectors' stricter rules (localhost-only `ws://` / `http://`,
// `/v1/dictate` path, query / fragment / traversal rejection) are tracked as known differences.

/**
 * ISO-639-1 language hints accepted by the Raft permit request (mirrors `VOICE_DICTATION_LANGUAGES`
 * in `@botiverse/raft-shared`).
 */
val DICTATION_SUPPORTED_LANGUAGES: Set<String> =
    setOf("zh", "en", "ja", "ko", "es", "pt", "ru", "fr", "de")

/**
 * Normalizes a BCP-47 or ISO-639-1 tag (e.g. `"zh-Hans-CN"`, `"en_US"`, `"JA"`) to the server's
 * strict [DICTATION_SUPPORTED_LANGUAGES] allowlist, returning `null` when unsupported so the client
 * omits `language` instead of triggering `400 invalid_request`.
 */
fun normalizeDictationLanguage(raw: String?): String? {
    val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val primary = trimmed.substringBefore('-').substringBefore('_').lowercase()
    return primary.takeIf { it in DICTATION_SUPPORTED_LANGUAGES }
}

/**
 * Validates that [raw] is a well-formed WebSocket URL (`wss://` or `ws://` for local dev/test)
 * with a non-empty host and no whitespace or control characters.
 */
fun isValidDictationStreamUrl(raw: String?): Boolean {
    val url = raw ?: return false
    if (url.isEmpty() || url.any { it <= ' ' }) return false
    val afterScheme =
        when {
            url.startsWith("wss://", ignoreCase = true) -> url.substring(6)
            url.startsWith("ws://", ignoreCase = true) -> url.substring(5)
            else -> return false
        }
    if (afterScheme.isEmpty()) return false
    val authorityEnd = afterScheme.indexOfAny(charArrayOf('/', '?', '#')).let { if (it < 0) afterScheme.length else it }
    val authority = afterScheme.substring(0, authorityEnd)
    if (authority.isEmpty()) return false
    val host: String
    val portText: String?
    if (authority.startsWith("[")) {
        val closing = authority.indexOf(']')
        if (closing <= 1) return false
        host = authority.substring(1, closing)
        val remainder = authority.substring(closing + 1)
        portText =
            when {
                remainder.isEmpty() -> null
                remainder.startsWith(":") -> remainder.substring(1)
                else -> return false
            }
    } else {
        val colonIndex = authority.indexOf(':')
        if (colonIndex < 0) {
            host = authority
            portText = null
        } else {
            host = authority.substring(0, colonIndex)
            portText = authority.substring(colonIndex + 1)
        }
    }
    if (host.isEmpty() || host.startsWith('.')) return false
    if (portText != null) {
        val port = portText.toIntOrNull() ?: return false
        if (port !in 1..65_535) return false
    }
    return true
}

/**
 * Validates that [raw] is a strict `wss://` WebSocket URL (rejecting `ws://`, `http://`, `https://`),
 * used for the server-provided `fallbackUrl`.
 */
fun isValidDictationWssUrl(raw: String?): Boolean =
    raw != null && raw.startsWith("wss://", ignoreCase = true) && isValidDictationStreamUrl(raw)

/**
 * Validates the `https://.../v1/dictate` URL of a `mode: "http"` permit: `https://` (or `http://` for a
 * local dev server), a host, no credentials, no whitespace or control characters.
 */
fun isValidDictationHttpUrl(raw: String?): Boolean {
    val url = raw ?: return false
    if (url.isEmpty() || url.any { it <= ' ' || it.code == 0x7F || it == '\\' }) return false
    val afterScheme =
        when {
            url.startsWith("https://", ignoreCase = true) -> url.substring(8)
            url.startsWith("http://", ignoreCase = true) -> url.substring(7)
            else -> return false
        }
    val authorityEnd = afterScheme.indexOfAny(charArrayOf('/', '?', '#')).let { if (it < 0) afterScheme.length else it }
    val authority = afterScheme.substring(0, authorityEnd)
    if (authority.isEmpty() || '@' in authority) return false
    // Same host/port rules as the WebSocket URL check.
    return isValidDictationStreamUrl("wss://$authority")
}
