package build.raft.app.shared

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.webkit.MimeTypeMap
import android.webkit.WebChromeClient

private val MIME_PRIMARY_TYPE_REGEX = Regex("^[a-z0-9][a-z0-9!#\$&^_.+-]{0,63}$")
private val MIME_SUBTYPE_REGEX = Regex("^(?:\\*|[a-z0-9][a-z0-9!#\$&^_.+-]{0,126})$")

private val FALLBACK_WEB_EXTENSION_MIME_TYPES: Map<String, String> =
    mapOf(
        "jpg" to "image/jpeg",
        "jpeg" to "image/jpeg",
        "png" to "image/png",
        "webp" to "image/webp",
        "gif" to "image/gif",
        "bmp" to "image/bmp",
        "svg" to "image/svg+xml",
        "heic" to "image/heic",
        "heif" to "image/heif",
        "avif" to "image/avif",
        "pdf" to "application/pdf",
        "txt" to "text/plain",
        "md" to "text/markdown",
        "json" to "application/json",
        "csv" to "text/csv",
        "zip" to "application/zip",
    )

// Normalizes WebChromeClient.FileChooserParams.acceptTypes into concrete RFC 6838 Android MIME
// types. Returns an empty list when the chooser should stay unconstrained (universal wildcard),
// including when no accept types were declared, a wildcard is present, or an entry is an
// unrecognized extension or invalid token that would otherwise risk hiding valid user files.
internal fun normalizeWebViewFileChooserAcceptTypes(
    acceptTypes: Array<String>?,
    mimeTypeForExtension: (String) -> String? = ::defaultMimeTypeForExtension,
): List<String> {
    if (acceptTypes == null || acceptTypes.isEmpty()) return emptyList()
    val resolved = LinkedHashSet<String>()
    var sawNonBlankToken = false
    for (rawEntry in acceptTypes) {
        if (rawEntry.isBlank()) continue
        for (segment in rawEntry.split(',')) {
            val token = segment.substringBefore(';').trim().lowercase()
            if (token.isEmpty()) continue
            sawNonBlankToken = true
            if (token == "*/*" || token == "*") return emptyList()
            val normalized =
                if (token.startsWith('.')) {
                    val ext = token.removePrefix(".")
                    if (ext.isEmpty()) return emptyList()
                    val mapped = mimeTypeForExtension(ext)?.substringBefore(';')?.trim()?.lowercase()
                    if (mapped.isNullOrEmpty()) return emptyList()
                    if (mapped == "*/*") return emptyList()
                    if (!isValidMimeTypeToken(mapped)) return emptyList()
                    mapped
                } else if (isValidMimeTypeToken(token)) {
                    token
                } else {
                    return emptyList()
                }
            resolved.add(normalized)
        }
    }
    if (!sawNonBlankToken || resolved.isEmpty()) return emptyList()
    val wildcardPrefixes =
        resolved.mapNotNull { mime ->
            if (mime.endsWith("/*")) mime.substringBefore('/') else null
        }.toSet()
    if (wildcardPrefixes.isEmpty()) return resolved.toList()
    return resolved.filter { mime ->
        mime.endsWith("/*") || mime.substringBefore('/') !in wildcardPrefixes
    }
}

private fun isValidMimeTypeToken(value: String): Boolean {
    val slash = value.indexOf('/')
    if (slash <= 0 || slash != value.lastIndexOf('/') || slash >= value.lastIndex) return false
    val primary = value.substring(0, slash)
    val subtype = value.substring(slash + 1)
    return MIME_PRIMARY_TYPE_REGEX.matches(primary) && MIME_SUBTYPE_REGEX.matches(subtype)
}

private fun defaultMimeTypeForExtension(extension: String): String? {
    val normalized = extension.trim().lowercase()
    if (normalized.isEmpty()) return null
    val platform = runCatching { MimeTypeMap.getSingleton()?.getMimeTypeFromExtension(normalized) }.getOrNull()
    if (!platform.isNullOrBlank()) return platform
    return FALLBACK_WEB_EXTENSION_MIME_TYPES[normalized]
}

// Builds the system file picker Intent for WebView <input type="file"> requests.
// Unlike WebChromeClient.FileChooserParams.createIntent() (which on many WebView builds sets
// type to only the first accept entry such as image/png and may omit EXTRA_MIME_TYPES or
// EXTRA_ALLOW_MULTIPLE), this sets a broad primary type (e.g. image wildcard when all accepted
// types are images, otherwise universal wildcard), passes exact types in Intent.EXTRA_MIME_TYPES
// when multiple types exist, and sets Intent.EXTRA_ALLOW_MULTIPLE for MODE_OPEN_MULTIPLE.
internal fun buildWebViewFileChooserIntent(
    acceptTypes: Array<String>?,
    allowMultiple: Boolean,
    mimeTypeForExtension: (String) -> String? = ::defaultMimeTypeForExtension,
): Intent {
    val mimeTypes = normalizeWebViewFileChooserAcceptTypes(acceptTypes, mimeTypeForExtension)
    return Intent(Intent.ACTION_GET_CONTENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        when {
            mimeTypes.isEmpty() -> type = "*/*"
            mimeTypes.size == 1 -> type = mimeTypes[0]
            else -> {
                val prefixes = mimeTypes.map { it.substringBefore('/') }.distinct()
                val singlePrefix = prefixes.singleOrNull()?.takeIf { it != "*" }
                type = if (singlePrefix != null) "$singlePrefix/*" else "*/*"
                putExtra(Intent.EXTRA_MIME_TYPES, mimeTypes.toTypedArray())
            }
        }
        if (allowMultiple) {
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
    }
}

internal fun buildWebViewFileChooserIntent(params: WebChromeClient.FileChooserParams): Intent =
    buildWebViewFileChooserIntent(
        acceptTypes = params.acceptTypes,
        allowMultiple = params.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE,
    )

internal fun buildFallbackWebViewFileChooserIntent(allowMultiple: Boolean): Intent =
    buildWebViewFileChooserIntent(acceptTypes = null, allowMultiple = allowMultiple)

internal fun isConstrainedWebViewFileChooserIntent(intent: Intent): Boolean =
    intent.type != "*/*" || intent.hasExtra(Intent.EXTRA_MIME_TYPES)

/**
 * Launches [primaryIntent], falling back once to an unconstrained picker when [primaryIntent]
 * narrowed the MIME filter and no activity handles it.
 */
internal fun launchWebViewFileChooserWithFallback(
    primaryIntent: Intent,
    allowMultiple: Boolean,
    onFallback: () -> Unit = {},
    launch: (Intent) -> Unit,
) {
    try {
        launch(primaryIntent)
    } catch (notFound: ActivityNotFoundException) {
        if (!isConstrainedWebViewFileChooserIntent(primaryIntent)) throw notFound
        onFallback()
        launch(buildFallbackWebViewFileChooserIntent(allowMultiple))
    }
}

/**
 * Parses URIs returned from `ACTION_GET_CONTENT` / Android Photo Picker for WebView file inputs.
 *
 * Android's `WebChromeClient.FileChooserParams.parseResult()` only inspects `data.data` and drops
 * `data.clipData` completely. When `EXTRA_ALLOW_MULTIPLE` is set (such as `<input multiple>`),
 * Android's Photo Picker and DocumentsUI return selected items in `data.clipData` with
 * `data.data == null` — even when the user selects a single image.
 */
internal fun parseWebViewFileChooserResult(
    resultCode: Int,
    data: Intent?,
    allowMultiple: Boolean = true,
): Array<Uri>? {
    if (resultCode != Activity.RESULT_OK || data == null) return null
    val collected = LinkedHashSet<Uri>()
    fun addIfValid(uri: Uri?) {
        if (uri != null && uri != Uri.EMPTY && uri.toString().isNotBlank()) {
            collected.add(uri)
        }
    }
    val clip = data.clipData
    if (clip != null) {
        for (index in 0 until clip.itemCount) {
            addIfValid(clip.getItemAt(index)?.uri)
        }
    }
    addIfValid(data.data)
    if (collected.isEmpty()) return null
    return if (allowMultiple) collected.toTypedArray() else arrayOf(collected.first())
}
