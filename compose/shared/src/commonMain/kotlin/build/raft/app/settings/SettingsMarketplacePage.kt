package build.raft.app.settings

import build.raft.app.data.StoredAuthSession
import build.raft.app.data.percentEncode
import build.raft.app.raftPlatformIsDesktop
import build.raft.app.sharedSettingsHostShellWebUrl
import build.raft.app.compat.pager.Pager

internal fun Pager.openSettingsMarketplacePage(
    storeScope: build.raft.app.data.RaftShellStoreScope,
    /** An App bot's owning App row id (`?installed_app=<id>`, botiverse/slock #14286). */
    installedAppId: String? = null,
    /** An MCP App's id (`?mcp_app=<id>`, botiverse/slock #18150). */
    mcpAppId: String? = null,
    /** Optional account row to highlight on the MCP App's Accounts tab (`&mcp_account=shared|<accountId>`). */
    mcpAccountParam: String? = null,
    /** True: clears stale pages above the live app shell root before showing Marketplace. */
    clearToShellRoot: Boolean = false,
) {
    openSettingsWebViewPage(
        surface = SettingsWebViewSurface.Marketplace,
        storeScope = storeScope,
        installedAppId = installedAppId,
        mcpAppId = mcpAppId,
        mcpAccountParam = mcpAccountParam,
        clearToShellRoot = clearToShellRoot,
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

internal fun settingsMarketplaceWebViewSpec(
    installedAppId: String? = null,
    mcpAppId: String? = null,
    mcpAccountParam: String? = null,
): StandaloneSettingsWebViewSpec {
    val cleanInstalledId = installedAppId?.trim()?.takeIf { it.isNotEmpty() }
    val cleanMcpAppId = mcpAppId?.trim()?.takeIf { it.isNotEmpty() }
    val cleanMcpAccountParam = mcpAccountParam?.trim()?.takeIf { it.isNotEmpty() }
    if (cleanInstalledId == null && cleanMcpAppId == null) return settingsMarketplaceWebViewSpec
    return settingsMarketplaceWebViewSpec.copy(
        buildWebUrl = { webBaseUrl, session, _ ->
            settingsMarketplaceWebViewUrl(
                webBaseUrl = webBaseUrl,
                session = session,
                installedAppId = cleanInstalledId,
                mcpAppId = cleanMcpAppId,
                mcpAccountParam = cleanMcpAccountParam,
            )
        },
    )
}

/**
 * Builds the host-embedded URL for the Server Apps page (`/s/<slug>/apps`, matching web
 * `botiverse/slock#17260` where Settings › Applications was removed and old links redirect to
 * `/s/<slug>/apps`), preserving `hostOpen=app`, mobile-only `hostBar=apps` (Android & iOS, never
 * Desktop Compose; `#proj-workspace:#502`), and optional `installed_app=<id>` or
 * `mcp_app=<id>` (+ optional `mcp_account=<shared|accountId>`, `slock#18150`).
 * Falls back to `settings/integrations` only when the session has no server slug.
 */
internal fun settingsMarketplaceWebViewUrl(
    webBaseUrl: String?,
    session: StoredAuthSession?,
    installedAppId: String? = null,
    mcpAppId: String? = null,
    mcpAccountParam: String? = null,
    isDesktop: Boolean = raftPlatformIsDesktop(),
): String {
    val serverSlug = standaloneSettingsServerSlug(session)
    val path =
        serverSlug
            ?.takeIf { it.isNotBlank() }
            ?.let { "s/$it/apps" }
            ?: "settings/integrations"
    val cleanInstalledId = installedAppId?.trim()?.takeIf { it.isNotEmpty() }
    val cleanMcpAppId = mcpAppId?.trim()?.takeIf { it.isNotEmpty() }
    val cleanMcpAccountParam = mcpAccountParam?.trim()?.takeIf { it.isNotEmpty() }
    val extraQueryParameters =
        buildList {
            // Advertise #host=open-app capability ONLY on the Marketplace surface (#proj-workspace:#356).
            add("hostOpen" to "app")
            // Advertise mobile navigation bar Apps capability on Android & iOS only (never Desktop
            // Compose): server-deployed web requires BOTH hostBar=apps AND tab_bar_apps_v1 to show
            // "Add to navigation bar" so 1.34.0 clients never see a dead button (#proj-workspace:#502).
            if (!isDesktop) {
                add("hostBar" to "apps")
            }
            cleanInstalledId?.let { add("installed_app" to it.percentEncode()) }
            cleanMcpAppId?.let {
                add("mcp_app" to it.percentEncode())
                cleanMcpAccountParam?.let { account -> add("mcp_account" to account.percentEncode()) }
            }
        }
    return sharedSettingsHostShellWebUrl(webBaseUrl, path, extraQueryParameters)
}
