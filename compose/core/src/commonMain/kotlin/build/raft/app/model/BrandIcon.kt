package build.raft.app.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * Server-served runtime or model brand SVG icon (`#oar-raft:#136`).
 *
 * The server is the single source of truth for brand icon URLs and model matching:
 * - [lightUrl] / [darkUrl]: public path relative to the API origin (`/api/brand-icons/...`)
 *   or an absolute `https://` URL.
 * - [version]: 12-char hex sha256 cache key (also embedded in the URL path so URLs are immutable).
 * - [tintable]: `true` = monochrome SVG silhouette tinted with foreground/muted/disabled ink;
 *   `false` = multi-color/fixed-color SVG rendered as-is for the current theme without tinting.
 */
@Serializable
data class BrandIcon(
    val lightUrl: String,
    val darkUrl: String,
    val version: String,
    val tintable: Boolean = true,
) {
    /**
     * Resolves [darkUrl] (when [isDark]) or [lightUrl] against [apiBaseUrl].
     * Returns `null` when the URL is blank/malformed or a relative path has no valid [apiBaseUrl].
     */
    fun resolveUrl(apiBaseUrl: String, isDark: Boolean): String? =
        resolveBrandIconUrl(if (isDark) darkUrl else lightUrl, apiBaseUrl)
}

/**
 * Resolves a [BrandIcon] URL ([rawUrl]) against [apiBaseUrl]:
 * - Absolute `https://` URLs with a valid host are returned as-is.
 * - Relative paths starting with `/` (and not `//`) are resolved against the API origin,
 *   stripping any trailing `/` and trailing `/api` from [apiBaseUrl] so `/api/api/...` never occurs.
 * - Anything else (blank, `http://` absolute, protocol-relative `//`, whitespace/control chars) returns `null`.
 */
fun resolveBrandIconUrl(rawUrl: String, apiBaseUrl: String): String? {
    val trimmed = rawUrl.trim()
    if (!isValidBrandIconRawUrl(trimmed)) return null
    if (trimmed.startsWith("https://", ignoreCase = true)) {
        return trimmed
    }
    val rawBase =
        apiBaseUrl
            .trim()
            .substringBefore('?')
            .substringBefore('#')
            .takeIf { it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true) }
            ?: return null
    val authorityStart = rawBase.indexOf("://") + 3
    val authorityEnd = rawBase.indexOf('/', startIndex = authorityStart).let { if (it < 0) rawBase.length else it }
    val authority = rawBase.substring(authorityStart, authorityEnd)
    if (authority.isBlank() || authority.startsWith(":") || authority.any { it.isWhitespace() || it.code < 0x20 || it.code == 0x7F }) {
        return null
    }
    val cleanBase = rawBase.trimEnd('/')
    val originBase =
        if (cleanBase.endsWith("/api", ignoreCase = true)) {
            cleanBase.dropLast(4)
        } else {
            cleanBase
        }
    return "$originBase$trimmed"
}

private fun isValidBrandIconRawUrl(trimmed: String): Boolean {
    if (trimmed.isEmpty() || trimmed.contains('\\')) return false
    if (trimmed.any { it.isWhitespace() || it.code < 0x20 || it.code == 0x7F }) return false
    if (trimmed.startsWith("https://", ignoreCase = true)) {
        val rest = trimmed.substring(8)
        val authority = rest.substringBefore('/').substringBefore('?').substringBefore('#')
        return authority.isNotBlank() && !authority.startsWith(":")
    }
    return trimmed.startsWith("/") && !trimmed.startsWith("//")
}

/**
 * Lenient decode of an optional `icon?: BrandIcon` wire object (`#oar-raft:#136`).
 *
 * Returns `null` when absent, `null`, or malformed (missing/blank/invalid URLs, blank version,
 * or non-boolean `tintable`) so an unexpected icon payload never fails decoding of the enclosing DTO.
 */
fun decodeBrandIcon(element: JsonElement?): BrandIcon? {
    val obj = element as? JsonObject ?: return null
    val lightUrl = (obj["lightUrl"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim().orEmpty()
    val darkUrl = (obj["darkUrl"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim().orEmpty()
    val version = (obj["version"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim().orEmpty()
    if (!isValidBrandIconRawUrl(lightUrl) || !isValidBrandIconRawUrl(darkUrl) || version.isEmpty()) {
        return null
    }
    val tintableElement = obj["tintable"]
    val tintable =
        when {
            tintableElement == null || tintableElement is JsonNull -> true
            tintableElement is JsonPrimitive && !tintableElement.isString -> tintableElement.booleanOrNull ?: return null
            else -> return null
        }
    return BrandIcon(
        lightUrl = lightUrl,
        darkUrl = darkUrl,
        version = version,
        tintable = tintable,
    )
}
