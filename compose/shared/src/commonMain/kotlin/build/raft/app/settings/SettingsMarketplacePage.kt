package build.raft.app.settings

import build.raft.app.data.StoredAuthSession
import build.raft.app.data.percentEncode
import build.raft.app.sharedSettingsHostShellWebUrl
import build.raft.app.compat.pager.Pager

internal fun Pager.openSettingsMarketplacePage(
    storeScope: build.raft.app.data.RaftShellStoreScope,
    /** An App bot's owning App row id (`?installed_app=<id>`, botiverse/slock #14286). */
    installedAppId: String? = null,
) {
    openSettingsWebViewPage(
        surface = SettingsWebViewSurface.Marketplace,
        storeScope = storeScope,
        installedAppId = installedAppId,
    )
}

private val SettingsMarketplaceBrandSuffixes = listOf(" — Raft", " - Raft", " · Raft", " | Raft")

/**
 * Maps `document.title` emitted by the embedded Server Apps page (`/s/<slug>/apps`) onto the native
 * top bar (`#wg-apps-ux:#44`, `mobile-01`):
 * - Blank or URL-shaped titles (`https://...`, `about:...`, `host.domain/path`) are ignored so raw
 *   addresses never flash during WebView loads.
 * - The resting shell title (`"Raft"`, case-insensitive) resets back to the localized fallback
 *   ("Apps") when on the list or returning from an App detail view.
 * - App detail titles (`"Hands"` or `"Hands — Raft"`) strip any trailing Raft brand suffix and
 *   display the App's own name in the native top bar.
 */
internal fun settingsMarketplaceDocumentTitleResolution(candidate: String): SettingsWebViewDocumentTitleResolution {
    val trimmed = candidate.trim()
    if (trimmed.isEmpty()) return SettingsWebViewDocumentTitleResolution.Ignore
    val lower = trimmed.lowercase()
    if (
        lower.startsWith("http://") ||
        lower.startsWith("https://") ||
        lower.startsWith("about:") ||
        trimmed.contains("://") ||
        (trimmed.contains('/') && !trimmed.any { it.isWhitespace() } && trimmed.substringBefore('/').contains('.'))
    ) {
        return SettingsWebViewDocumentTitleResolution.Ignore
    }
    if (lower == "raft") return SettingsWebViewDocumentTitleResolution.ResetToFallback
    for (suffix in SettingsMarketplaceBrandSuffixes) {
        if (trimmed.length > suffix.length && trimmed.endsWith(suffix, ignoreCase = true)) {
            val appName = trimmed.dropLast(suffix.length).trim()
            if (appName.isNotEmpty()) {
                return SettingsWebViewDocumentTitleResolution.Accept(appName)
            }
        }
    }
    return SettingsWebViewDocumentTitleResolution.Accept(trimmed)
}

internal val settingsMarketplaceWebViewSpec =
    StandaloneSettingsWebViewSpec(
        surface = SettingsWebViewSurface.Marketplace,
        headerFollowsDocumentTitle = true,
        resolveDocumentTitle = ::settingsMarketplaceDocumentTitleResolution,
        lockToWebOrigin = true,
        opensAppEntries = true,
        buildWebUrl = { webBaseUrl, session, _ -> settingsMarketplaceWebViewUrl(webBaseUrl, session) },
    )

internal fun settingsMarketplaceWebViewSpec(installedAppId: String? = null): StandaloneSettingsWebViewSpec {
    val cleanId = installedAppId?.trim()?.takeIf { it.isNotEmpty() } ?: return settingsMarketplaceWebViewSpec
    return settingsMarketplaceWebViewSpec.copy(
        buildWebUrl = { webBaseUrl, session, _ ->
            settingsMarketplaceWebViewUrl(webBaseUrl, session, installedAppId = cleanId)
        },
    )
}

/**
 * Builds the host-embedded URL for the Server Apps page (`/s/<slug>/apps`, matching web
 * `botiverse/slock#17260` where Settings › Applications was removed and old links redirect to
 * `/s/<slug>/apps`), preserving `hostOpen=app` and optional `installed_app=<id>`.
 * Falls back to `settings/integrations` only when the session has no server slug.
 */
internal fun settingsMarketplaceWebViewUrl(
    webBaseUrl: String?,
    session: StoredAuthSession?,
    installedAppId: String? = null,
): String {
    val serverSlug = standaloneSettingsServerSlug(session)
    val path =
        serverSlug
            ?.takeIf { it.isNotBlank() }
            ?.let { "s/$it/apps" }
            ?: "settings/integrations"
    val extraQueryParameters =
        buildList {
            // Advertise #host=open-app capability ONLY on the Marketplace surface (#proj-workspace:#356).
            add("hostOpen" to "app")
            installedAppId
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let { add("installed_app" to it.percentEncode()) }
        }
    return sharedSettingsHostShellWebUrl(webBaseUrl, path, extraQueryParameters)
}
