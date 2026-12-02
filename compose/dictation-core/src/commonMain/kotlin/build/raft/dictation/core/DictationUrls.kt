package build.raft.dictation.core

// Trust-boundary checks for server-provided dictation URLs and the client language hint, following the
// holt-live dictation vectors (`policy-and-urls`: wsUrlCases, httpDictateUrlCases).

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
 * Validates a server-provided WebSocket stream URL before the permit is sent to it: `wss://`, or plaintext
 * `ws://localhost` / `ws://127.0.0.1` only when [allowInsecureLocalhost] (a local HTTP dev setup; the apps
 * always pass `false`). Rejects whitespace and control characters, backslashes, fragments, any `@` in the
 * authority (credentials, `wss://@host`), an empty or slash-led authority (`wss:///…`) and a bad host or port.
 * A query is allowed (the client appends `?tp=` itself).
 */
fun isValidDictationStreamUrl(raw: String?, allowInsecureLocalhost: Boolean = false): Boolean {
    val url = raw ?: return false
    if (url.isEmpty() || url.any(::isForbiddenDictationUrlChar) || '#' in url) return false
    val insecure =
        when {
            url.startsWith("wss://", ignoreCase = true) -> false
            url.startsWith("ws://", ignoreCase = true) && allowInsecureLocalhost -> true
            else -> return false
        }
    val authority = parseDictationUrlAuthority(url.substring(if (insecure) 5 else 6)) ?: return false
    return !insecure || authority.isLocalhost
}

/**
 * Validates that [raw] is a strict `wss://` WebSocket URL (rejecting `ws://`, `http://`, `https://`),
 * used for the server-provided `fallbackUrl`.
 */
fun isValidDictationWssUrl(raw: String?): Boolean =
    raw != null && raw.startsWith("wss://", ignoreCase = true) && isValidDictationStreamUrl(raw, allowInsecureLocalhost = false)

/**
 * Validates the URL of a `mode: "http"` permit before the permit and audio are sent to it: `https://`, or
 * plaintext `http://localhost` / `http://127.0.0.1` only when [allowInsecureLocalhost] (the apps always pass
 * `false`); a host and no credentials; a path that ends with `/v1/dictate` (an optional prefix of plain
 * segments before it); no query (the permit must never ride in one), no fragment, no backslash, no `.` / `..`
 * segment, no empty segment, no percent-encoded `.`, `/` or `\`, and no whitespace or control characters.
 */
fun isValidDictationHttpUrl(raw: String?, allowInsecureLocalhost: Boolean = false): Boolean {
    val url = raw ?: return false
    if (url.isEmpty() || url.any(::isForbiddenDictationUrlChar) || '?' in url || '#' in url) return false
    val insecure =
        when {
            url.startsWith("https://", ignoreCase = true) -> false
            url.startsWith("http://", ignoreCase = true) && allowInsecureLocalhost -> true
            else -> return false
        }
    val rest = url.substring(if (insecure) 7 else 8)
    val authority = parseDictationUrlAuthority(rest) ?: return false
    if (insecure && !authority.isLocalhost) return false
    val path = rest.substring(authority.length)
    if (!path.startsWith('/') || !path.endsWith(DICTATION_HTTP_PATH_SUFFIX)) return false
    if (path.any { it !in DICTATION_HTTP_PATH_CHARS } || DICTATION_ENCODED_DOT_OR_SLASH.containsMatchIn(path)) return false
    return path.substring(1).split('/').none { it.isEmpty() || it == "." || it == ".." }
}

private const val DICTATION_HTTP_PATH_SUFFIX = "/v1/dictate"

/** RFC 3986 path characters (unreserved, sub-delims, `:`, `@`, `%`, `/`); anything else would be re-encoded by a URL parser. */
private val DICTATION_HTTP_PATH_CHARS: Set<Char> =
    (('A'..'Z') + ('a'..'z') + ('0'..'9') + "-._~!$&'()*+,;=:@%/".toList()).toSet()

private val DICTATION_ENCODED_DOT_OR_SLASH = Regex("%(?:2e|2f|5c)", RegexOption.IGNORE_CASE)

/** Whitespace (any Unicode space), C0 controls, DEL and the backslash. */
private fun isForbiddenDictationUrlChar(ch: Char): Boolean = ch <= ' ' || ch.code == 0x7F || ch == '\\' || ch.isWhitespace()

private class DictationUrlAuthority(val length: Int, val isLocalhost: Boolean)

/**
 * Reads the authority at the start of [afterScheme] (up to `/`, `?` or `#`): not empty, no `@`, a host
 * (`[v6]` or a name not starting with `.`) and an optional port in 1..65535. `null` when malformed.
 */
private fun parseDictationUrlAuthority(afterScheme: String): DictationUrlAuthority? {
    val end = afterScheme.indexOfAny(charArrayOf('/', '?', '#')).let { if (it < 0) afterScheme.length else it }
    val authority = afterScheme.substring(0, end)
    if (authority.isEmpty() || '@' in authority) return null
    val host: String
    val portText: String?
    if (authority.startsWith("[")) {
        val closing = authority.indexOf(']')
        if (closing <= 1) return null
        host = authority.substring(1, closing)
        val remainder = authority.substring(closing + 1)
        portText =
            when {
                remainder.isEmpty() -> null
                remainder.startsWith(":") -> remainder.substring(1)
                else -> return null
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
    if (host.isEmpty() || host.startsWith('.')) return null
    if (portText != null) {
        if (portText.isEmpty() || portText.any { it !in '0'..'9' }) return null
        val port = portText.toIntOrNull() ?: return null
        if (port !in 1..65_535) return null
    }
    val localhost = host.equals("localhost", ignoreCase = true) || host == "127.0.0.1"
    return DictationUrlAuthority(length = end, isLocalhost = localhost)
}
