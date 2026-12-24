package build.raft.app.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import build.raft.app.shell.LocalRaftLinkNavigator
import build.raft.app.shell.RaftLinkOpenIntent
import build.raft.app.shell.RaftLinkOpenTarget
import build.raft.app.RaftLucideIconName
import build.raft.app.SharedSettingsEmbedContract
import build.raft.app.SharedSettingsEmbedHostShell
import build.raft.app.base.Utils
import build.raft.app.RAFT_ARTIFACT_VIEWER_HOST_OPEN_PARAM
import build.raft.app.raftArtifactViewerHostOpenNames
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.module.RouterModule
import build.raft.app.compat.pager.Pager
import build.raft.app.data.ARTIFACT_CONTENT_DOMAIN
import build.raft.app.data.LinkOpenMode
import build.raft.app.data.RaftClientConfigAppHosts
import build.raft.app.data.RaftSharedStoreRegistry
import build.raft.app.data.RaftShellStoreScope
import build.raft.app.data.isArtifactContentHost
import build.raft.app.get
import build.raft.app.iconName
import build.raft.app.links.raftComparableHostname
import build.raft.app.members.iconName
import build.raft.app.nav.RAFT_REPLACE_CURRENT_PAGE
import build.raft.app.network.RaftContentCdnHost
import build.raft.app.network.RaftRetiredContentHost
import build.raft.app.shell.openRaftPage
import build.raft.app.optString
import build.raft.app.shell.raftOwnLinkIsNativeIntent
import build.raft.app.shell.raftOwnLinkIsWebPage
import build.raft.app.shell.raftOwnLinkRoute
import build.raft.app.raftOwnWebUrlForLog
import build.raft.app.raftPlatformFollowsAppStoreBillingRules
import build.raft.app.raftPlatformSupportsEmbeddedOwnWebView
import build.raft.app.raftPlatformUsesEphemeralAuthWebView
import build.raft.app.shell.raftShellStoreScopeOrNull
import build.raft.app.raftWebOriginOf
import build.raft.app.rememberRaftWebViewController
import build.raft.webcontainer.WebContainerSafeAreaColorMode
import build.raft.webcontainer.WebContainerSafeAreaPolicy
import build.raft.app.shell.resolveRaftLinkOpenDecision
import build.raft.app.settings.iconName
import build.raft.app.thread.RaftMessageLinkProductionHosts
import build.raft.app.thread.isRaftLinkIdentifier
import build.raft.app.thread.raftOwnWebLinkPath
import build.raft.app.thread.raftLinkPercentDecodeOrNull

internal const val SETTINGS_WEB_VIEW_TARGET_URL = "settingsWebViewTargetUrl"

/**
 * Validates and optionally embeds a Raft own-origin web URL for the authenticated in-app WebView
 * ([SettingsWebViewSurface.WebPage], #proj-mobile:#204).
 *
 * Strictly fail-closed:
 * - Must be a valid `http://` or `https://` URL (no whitespace, control chars, backslash, or userinfo).
 * - Rejects trailing-dot hostnames (`app.raft.build.`) whose browser `window.location.origin`
 *   disagrees with the normalized `mainFrameOrigin` / auth-guard origin.
 * - [activeWebBaseUrl] must be explicitly configured (never falls back to production for a custom
 *   environment with a blank web URL), and origin must match **exactly** so staging/dev credentials
 *   never reach production (or `open.raft.build`) and vice versa.
 * - Rejects Artifact content and CDN hosts ([isArtifactContentHost], [RaftRetiredContentHost],
 *   [RaftContentCdnHost]), any path whose normalized/percent-decoded segments contain `_raft`, and
 *   any query parameter whose percent-decoded key is `ticket`.
 * - Strips any `#host=...` command fragment and all reserved host-embed query params (`embed`,
 *   `shell`, `back`, `chrome`, `host*`) on entry so untrusted links cannot smuggle host actions or
 *   broken host chrome.
 * - When [blockAppStoreBilling] is true (iOS App Store Guideline 3.1.1), blocks all restricted
 *   purchase URLs and allowlists only verified paywall-free pages: standalone Artifact fallback
 *   pages (`/artifacts/<id>` and `/artifacts/<id>/v/<n>`) and the 2026 recap (`/recap/2026`).
 * - When [embedHostShell] is true, enforces `embed=raft-settings-v1&shell=host` while preserving
 *   other query params and non-`#host=` fragments; on the 2026 recap (`/recap/2026`) it also
 *   declares `back=host` (so the page's top-right `×` closes the chromeless host via `#host=close`)
 *   and `hostOpen=intent` ([RAFT_OWN_WEB_PAGE_HOST_OPEN_INTENT]), so the recap asks the app to
 *   open its native link intents with `#host=open&to=…` ([raftOwnWebPageHostOpenIntentTarget]).
 *   Only the app adds them: incoming `back` and `hostOpen` params are dropped above.
 */
internal fun raftAuthenticatedOwnWebPageUrlOrNull(
    rawUrl: String,
    activeWebBaseUrl: String?,
    embedHostShell: Boolean = true,
    blockAppStoreBilling: Boolean = raftPlatformFollowsAppStoreBillingRules(),
): String? {
    val trimmed = rawUrl.trim()
    if (trimmed.isBlank()) return null
    val decision = resolveRaftLinkOpenDecision(trimmed, LinkOpenMode.InAppBrowser)
    if (decision.target != RaftLinkOpenTarget.InAppBrowser) return null

    val url = decision.url
    val rawAuthority =
        url.substringAfter("://", "")
            .substringBefore('/')
            .substringBefore('?')
            .substringBefore('#')
    val rawHost = rawAuthority.substringBefore(':')
    if (rawHost.isEmpty() || rawHost.endsWith('.')) return null

    val configuredBase = activeWebBaseUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val expectedOrigin = raftWebOriginOf(configuredBase) ?: return null
    val actualOrigin = raftWebOriginOf(url) ?: return null
    if (actualOrigin != expectedOrigin) return null

    val host = actualOrigin.substringAfter("://").substringBefore(':').lowercase().trimEnd('.')
    if (isArtifactContentHost(host) || host == RaftRetiredContentHost || host == RaftContentCdnHost) {
        return null
    }

    val hashIndex = url.indexOf('#')
    val beforeFragment = if (hashIndex >= 0) url.substring(0, hashIndex) else url
    val rawFragment = if (hashIndex >= 0) url.substring(hashIndex + 1) else null
    val safeFragment = rawFragment?.takeUnless { it.startsWith("host=", ignoreCase = true) }

    val queryIndex = beforeFragment.indexOf('?')
    val baseAndPath = if (queryIndex >= 0) beforeFragment.substring(0, queryIndex) else beforeFragment
    val query = if (queryIndex >= 0) beforeFragment.substring(queryIndex + 1) else ""

    val afterScheme = baseAndPath.substringAfter("://", "")
    val slashIndex = afterScheme.indexOf('/')
    val path = if (slashIndex < 0) "/" else afterScheme.substring(slashIndex)
    val normalizedSegments = raftNormalizedOwnWebPathSegmentsOrNull(path) ?: return null
    if (normalizedSegments.any { it == "_raft" }) {
        return null
    }

    val queryParts = if (query.isEmpty()) emptyList() else query.split('&').filter { it.isNotEmpty() }
    val keptQueryParts = ArrayList<String>(queryParts.size)
    for (part in queryParts) {
        val decodedKey = strictPercentDecodeUtf8OrNull(part.substringBefore('=')) ?: return null
        if (decodedKey.equals("ticket", ignoreCase = true)) return null
        if (blockAppStoreBilling && isAppStoreUpgradeQueryKey(decodedKey)) return null
        if (!isReservedOwnWebEmbedQueryKey(decodedKey)) {
            keptQueryParts += part
        }
    }
    if (blockAppStoreBilling) {
        if (raftUrlIsAppStoreRestrictedPurchaseUrl(url, configuredBase)) return null
        if (!raftOwnWebPathSegmentsAllowedOnAppStore(normalizedSegments)) return null
    }

    val nextParts =
        if (embedHostShell) {
            buildList(keptQueryParts.size + 4) {
                addAll(keptQueryParts)
                add("embed=$SharedSettingsEmbedContract")
                add("shell=$SharedSettingsEmbedHostShell")
                // Only the app declares these (incoming `back` / `host*` params were dropped above).
                if (raftOwnWebPathSegmentsAreRecap(normalizedSegments)) {
                    add("back=$SharedSettingsEmbedHostShell")
                    add("$RAFT_ARTIFACT_VIEWER_HOST_OPEN_PARAM=$RAFT_OWN_WEB_PAGE_HOST_OPEN_INTENT")
                }
            }
        } else {
            keptQueryParts
        }
    val rebuilt = if (nextParts.isEmpty()) baseAndPath else "$baseAndPath?${nextParts.joinToString("&")}"
    return if (safeFragment != null) "$rebuilt#$safeFragment" else rebuilt
}

/**
 * Whether [rawUrl] points to a Raft billing path (`/settings/billing` or `/s/<slug>/settings/billing`,
 * after strict percent-decoding and dot-segment normalization) on the active environment or another
 * Raft own host.
 */
internal fun raftUrlIsOwnBillingPath(
    rawUrl: String,
    activeWebBaseUrl: String?,
    appHosts: Set<String> = RaftClientConfigAppHosts.current,
): Boolean {
    val trimmed = rawUrl.trim()
    if (trimmed.isBlank()) return false
    if (!raftUrlIsOnOwnRaftHost(trimmed, activeWebBaseUrl, appHosts)) return false
    val segments = raftNormalizedOwnWebPathSegmentsOrNull(raftRawPathOf(trimmed)) ?: return false
    return raftOwnWebPathSegmentsAreBilling(segments)
}

/**
 * Whether [rawUrl] exposes a payment or upgrade flow restricted under iOS App Store Guideline 3.1.1:
 * - Stripe checkout/payment/billing hosts (`checkout`, `buy`, `billing`, `invoice`, `pay` on
 *   `*.stripe.com`; non-billing hosts such as `docs.stripe.com` and `status.stripe.com` stay allowed).
 * - Any Raft own-host `/settings/billing` or `/s/<slug>/settings/billing` path.
 * - Any Raft own-host `/servers/<id>/upgrade` or `/s/<slug>/servers/<id>/upgrade` path.
 * - Any Raft own-host URL carrying an `upgrade` / `upgradeServer` query parameter (which opens
 *   web's `DeferredUpgradeDialogHost` on any route).
 * - Uses lenient slash/percent decoding so encoded slashes (`%2F`) cannot disguise a billing/upgrade
 *   path (e.g. `/settings%2Fbilling` is blocked) without falsely blocking ordinary own-host links
 *   that carry `%2F` in non-billing paths.
 */
internal fun raftUrlIsAppStoreRestrictedPurchaseUrl(
    rawUrl: String,
    activeWebBaseUrl: String?,
    appHosts: Set<String> = RaftClientConfigAppHosts.current,
): Boolean {
    val trimmed = rawUrl.trim()
    if (trimmed.isBlank()) return false
    val scheme = trimmed.substringBefore("://", "").lowercase()
    if (scheme != "http" && scheme != "https") return false
    val host = raftDefensiveHostOf(trimmed) ?: return false
    if (isAppStoreRestrictedStripeHost(host)) {
        return true
    }
    if (!raftUrlIsOnOwnRaftHost(trimmed, activeWebBaseUrl, appHosts)) return false
    val segments = raftLenientOwnWebPathSegmentsForPurchaseCheck(raftRawPathOf(trimmed))
    if (raftOwnWebPathSegmentsAreBilling(segments) || raftOwnWebPathSegmentsAreUpgrade(segments)) {
        return true
    }
    val beforeFragment = trimmed.substringBefore('#')
    val queryIndex = beforeFragment.indexOf('?')
    if (queryIndex >= 0) {
        val query = beforeFragment.substring(queryIndex + 1)
        for (part in query.split('&')) {
            if (part.isEmpty()) continue
            val rawKey = part.substringBefore('=')
            val decodedKey = strictPercentDecodeUtf8OrNull(rawKey) ?: rawKey
            if (isAppStoreUpgradeQueryKey(decodedKey)) return true
        }
    }
    return false
}

private val AppStoreRestrictedStripeSubdomains = setOf("checkout", "buy", "billing", "invoice", "pay")

private fun isAppStoreRestrictedStripeHost(host: String): Boolean {
    val normalized = host.lowercase().trimEnd('.')
    if (!normalized.endsWith(".stripe.com")) return false
    val prefix = normalized.removeSuffix(".stripe.com")
    val leadingLabel = prefix.substringAfterLast('.')
    return leadingLabel in AppStoreRestrictedStripeSubdomains
}

private fun raftLenientOwnWebPathSegmentsForPurchaseCheck(path: String): List<String> {
    val segments = ArrayList<String>()
    for (rawSegment in path.split('/', '\\')) {
        if (rawSegment.isEmpty()) continue
        val decoded = strictPercentDecodeUtf8OrNull(rawSegment) ?: rawSegment
        for (piece in decoded.split('/', '\\')) {
            if (piece.isEmpty()) continue
            when (piece) {
                "." -> Unit
                ".." -> if (segments.isNotEmpty()) segments.removeAt(segments.lastIndex)
                else -> segments.add(piece.lowercase())
            }
        }
    }
    return segments
}

/**
 * Strips host-shell embed parameters (`embed`, `shell`, `back`, `chrome`, `host*`) and any
 * `#host=...` command fragment before handing the current page URL to a browser.
 */
internal fun stripRaftOwnWebPageEmbedParams(rawUrl: String): String {
    val trimmed = rawUrl.trim()
    if (trimmed.isEmpty()) return trimmed
    val hashIndex = trimmed.indexOf('#')
    val beforeFragment = if (hashIndex >= 0) trimmed.substring(0, hashIndex) else trimmed
    val rawFragment = if (hashIndex >= 0) trimmed.substring(hashIndex + 1) else null
    val keptFragment = rawFragment?.takeUnless { it.startsWith("host=", ignoreCase = true) }

    val queryIndex = beforeFragment.indexOf('?')
    val baseAndPath = if (queryIndex >= 0) beforeFragment.substring(0, queryIndex) else beforeFragment
    val query = if (queryIndex >= 0) beforeFragment.substring(queryIndex + 1) else null

    val keptParts =
        query
            ?.split('&')
            ?.filter { part ->
                if (part.isEmpty()) return@filter false
                val rawKey = part.substringBefore('=')
                val decodedKey = strictPercentDecodeUtf8OrNull(rawKey) ?: rawKey
                !isReservedOwnWebEmbedQueryKey(decodedKey)
            }
            .orEmpty()

    val rebuilt = if (keptParts.isEmpty()) baseAndPath else "$baseAndPath?${keptParts.joinToString("&")}"
    return if (keptFragment != null) "$rebuilt#$keptFragment" else rebuilt
}

internal fun raftOwnWebPageNeedsArtifactContentFrame(url: String): Boolean {
    val segments = raftNormalizedOwnWebPathSegmentsOrNull(raftRawPathOf(url.trim())) ?: return false
    return (segments.isNotEmpty() && segments[0] == "artifacts") ||
        (segments.size >= 3 && segments[0] == "s" && segments[2] == "artifacts")
}

/**
 * Chooses the [RaftLinkOpenIntent] when [SettingsOwnWebViewPage] opens a link externally
 * (`#host=open-external` or an off-origin blocked navigation):
 * - Own Raft URLs use [RaftLinkOpenIntent.RaftWebPageInBrowser] so App Links / Universal Links
 *   cannot bounce them straight back into this WebView.
 * - Third-party URLs use [RaftLinkOpenIntent.Ordinary] so the user's [LinkOpenMode] preference
 *   still decides between in-app browser and system browser.
 */
internal fun settingsOwnWebExternalOpenIntent(
    targetUrl: String,
    expectedOrigin: String?,
    activeWebBaseUrl: String?,
    appHosts: Set<String> = RaftClientConfigAppHosts.current,
): RaftLinkOpenIntent {
    val isOwnRaftOrigin =
        (expectedOrigin != null && raftWebOriginOf(targetUrl) == expectedOrigin) ||
            raftOwnLinkRoute(targetUrl, activeWebBaseUrl, appHosts) != null
    return if (isOwnRaftOrigin) RaftLinkOpenIntent.RaftWebPageInBrowser else RaftLinkOpenIntent.Ordinary
}

/**
 * Render-time re-validation of the route payload against the live environment and platform rules
 * (fail-closed on restored routes, environment switches, blank custom web URLs, or App Store rules).
 */
internal fun resolveSettingsOwnWebViewRenderUrl(
    params: JSONObject,
    activeWebBaseUrl: String?,
    blockAppStoreBilling: Boolean = raftPlatformFollowsAppStoreBillingRules(),
): String? =
    settingsWebViewTargetUrlFromPageData(params)?.let { target ->
        raftAuthenticatedOwnWebPageUrlOrNull(
            rawUrl = target,
            activeWebBaseUrl = activeWebBaseUrl,
            embedHostShell = true,
            blockAppStoreBilling = blockAppStoreBilling,
        )
    }

private fun raftDefensiveHostOf(trimmedUrl: String): String? {
    val afterScheme = trimmedUrl.substringAfter("://", "")
    if (afterScheme.isEmpty()) return null
    val authorityEnd = afterScheme.indexOfFirst { it == '/' || it == '\\' || it == '?' || it == '#' }
    val authority = if (authorityEnd < 0) afterScheme else afterScheme.substring(0, authorityEnd)
    val host =
        authority
            .substringAfterLast('@')
            .substringBefore(':')
            .lowercase()
            .trimEnd('.')
    return host.takeIf { it.isNotEmpty() }
}

internal fun raftUrlIsOnOwnRaftHost(
    trimmedUrl: String,
    activeWebBaseUrl: String?,
    appHosts: Set<String> = RaftClientConfigAppHosts.current,
): Boolean {
    val host = raftDefensiveHostOf(trimmedUrl) ?: return false
    val activeHost = activeWebBaseUrl?.trim()?.takeIf { it.isNotEmpty() }?.let(::raftDefensiveHostOf)
    if (activeHost != null && host == activeHost) return true
    if (host in RaftMessageLinkProductionHosts) return true
    if (appHosts.any { raftComparableHostname(it.trim()) == host }) return true
    return raftOwnWebLinkPath(trimmedUrl, activeWebBaseUrl, appHosts) != null
}

private fun raftRawPathOf(trimmedUrl: String): String =
    trimmedUrl
        .substringBefore('#')
        .substringBefore('?')
        .substringAfter("://", "")
        .let { rest -> rest.indexOfFirst { it == '/' || it == '\\' }.let { if (it < 0) "/" else rest.substring(it) } }

private fun raftNormalizedOwnWebPathSegmentsOrNull(path: String): List<String>? {
    val segments = ArrayList<String>()
    for (rawSegment in path.split('/')) {
        if (rawSegment.isEmpty()) continue
        val decoded = strictPercentDecodeUtf8OrNull(rawSegment) ?: return null
        if (decoded.any { it == '/' || it == '\\' || it.code < 0x20 || it.code == 0x7f }) return null
        when (decoded) {
            "." -> Unit
            ".." -> if (segments.isNotEmpty()) segments.removeAt(segments.lastIndex)
            else -> segments.add(decoded.lowercase())
        }
    }
    return segments
}

private fun isReservedOwnWebEmbedQueryKey(decodedKey: String): Boolean {
    val lower = decodedKey.lowercase()
    return lower == "embed" ||
        lower == "shell" ||
        lower == "back" ||
        lower == "chrome" ||
        lower.startsWith("host")
}

private fun isAppStoreUpgradeQueryKey(decodedKey: String): Boolean {
    val lower = decodedKey.lowercase()
    return lower == "upgrade" || lower == "upgradeserver"
}

private fun raftOwnWebPathSegmentsAreBilling(segments: List<String>): Boolean =
    (segments.size >= 2 && segments[0] == "settings" && segments[1] == "billing") ||
        (segments.size >= 4 && segments[0] == "s" && segments[2] == "settings" && segments[3] == "billing")

private fun raftOwnWebPathSegmentsAreUpgrade(segments: List<String>): Boolean =
    (segments.size >= 3 && segments[0] == "servers" && segments[2] == "upgrade") ||
        (segments.size >= 5 && segments[0] == "s" && segments[2] == "servers" && segments[4] == "upgrade")

/**
 * Verified paywall-free routes allowed to open in [SettingsWebViewSurface.WebPage] on platforms
 * subject to App Store Guideline 3.1.1 (iOS): standalone Artifact fallback pages
 * (`/artifacts/<id>` and `/artifacts/<id>/v/<n>`) and the full-screen 2026 recap (`/recap/2026`,
 * slock #19568; no purchase flow, its buttons only link to Add Computer, Create Agent and an agent
 * DM, which [SettingsOwnWebViewPage] hands to the app). Server-shell routes (`/s/<slug>/...`) can
 * render 30-day history or limit upgrade banners and therefore stay excluded on iOS.
 */
private fun raftOwnWebPathSegmentsAllowedOnAppStore(segments: List<String>): Boolean =
    raftOwnWebPathSegmentsAreRecap(segments) ||
    (segments.size == 2 && segments[0] == "artifacts" && isRaftLinkIdentifier(segments[1])) ||
        (
            segments.size == 4 &&
                segments[0] == "artifacts" &&
                isRaftLinkIdentifier(segments[1]) &&
                segments[2] == "v" &&
                segments[3].toIntOrNull()?.let { it > 0 } == true
        )

/** `/recap/2026`, the signed-in full-screen 2026 recap page (slock #19568). */
private fun raftOwnWebPathSegmentsAreRecap(segments: List<String>): Boolean =
    segments.size == 2 && segments[0] == "recap" && segments[1] == "2026"

/** Whether [url] is the 2026 recap page (`/recap/2026`, any query). */
internal fun raftOwnWebPageIsRecap(url: String): Boolean =
    raftNormalizedOwnWebPathSegmentsOrNull(raftRawPathOf(url.trim()))?.let(::raftOwnWebPathSegmentsAreRecap) == true

/**
 * What an embedded own web page does when its page moves to [nextUrl] (a link or a client-side
 * route change, pushState included, or a fragment the page sets in place). The caller passes only
 * [nextUrl]s on the page's own origin.
 * - [RaftOwnWebPageNavigation.Close] for `#host=close`: the page asks the app to close it (the
 *   embed close contract the Artifact page's Back already uses, `RAFT_ARTIFACT_VIEWER_CLOSE_FRAGMENT`;
 *   slock #19588 writes it from the recap's × under `shell=host&back=host`). Any own web page, the
 *   fragment exactly `host=close`; the hash is set in place, so a polling WebView (iOS, Desktop)
 *   cannot miss it.
 * - [RaftOwnWebPageNavigation.HandToApp] for `#host=open&to=<encodeURIComponent(path and query)>`
 *   on a page opened with `hostOpen=intent` (only the 2026 recap, [raftAuthenticatedOwnWebPageUrlOrNull]):
 *   the recap's short-version buttons ask the app to open a native link intent while the page stays
 *   put ([raftOwnWebPageHostOpenIntentTarget]). Web strips `?dialog=` / `?intent=` right after it
 *   routes, so an iOS / Desktop WebView polling the address every 250 ms mostly missed those
 *   routes; the hash stays until the app acts. Checked before any other rule. A request the app
 *   does not accept (another origin, a non-intent path, a malformed value) stays.
 * - [RaftOwnWebPageNavigation.HandToApp]: the page routing to a link intent the app opens natively
 *   ([raftOwnLinkIsNativeIntent]: Add Computer, Create Agent, an agent DM with its draft, Send to
 *   agent, the server picker `/servers`): the page closes and the app opens it, on every platform
 *   (the recap on a web without `hostOpen=intent`, slock #19569), instead of the web dialog inside
 *   the embedded page.
 * - [RaftOwnWebPageNavigation.Close]: the recap leaving `/recap/2026` for any other page. Its ×
 *   on web builds before #19588 (and the recap not being available) does `navigate("/")`, which
 *   the web root at once replaces with `/s/<slug>/…` or `/servers`. iOS and Desktop poll the
 *   WebView's address every 250 ms and see only the redirect target, never `/`, so matching `/`
 *   alone sent iOS to the App Store allowlist branch, which opened the target in Safari. The recap
 *   links nowhere else but its native intents (above), so any other page means the recap is done
 *   (a `/servers` redirect target is the picker, above: the page still closes, over the picker).
 * - [RaftOwnWebPageNavigation.Stay]: anything else (the App Store allowlist check follows).
 */
internal fun raftOwnWebPageNavigation(
    openedUrl: String,
    nextUrl: String,
    activeWebBaseUrl: String?,
    appHosts: Set<String> = RaftClientConfigAppHosts.current,
): RaftOwnWebPageNavigation {
    if (raftOwnWebPageAsksHostClose(nextUrl)) return RaftOwnWebPageNavigation.Close
    if (raftOwnWebPageDeclaresHostOpenIntent(openedUrl)) {
        raftOwnWebPageHostOpenIntentTarget(nextUrl, activeWebBaseUrl, appHosts)?.let {
            return RaftOwnWebPageNavigation.HandToApp(it, hostOpen = true)
        }
    }
    val cleanNext = stripRaftOwnWebPageEmbedParams(nextUrl)
    if (raftOwnLinkIsNativeIntent(cleanNext, activeWebBaseUrl, appHosts)) return RaftOwnWebPageNavigation.HandToApp(cleanNext)
    if (raftOwnWebPageIsRecap(openedUrl)) {
        val nextSegments = raftNormalizedOwnWebPathSegmentsOrNull(raftRawPathOf(cleanNext.trim()))
        if (nextSegments != null && !raftOwnWebPathSegmentsAreRecap(nextSegments)) return RaftOwnWebPageNavigation.Close
    }
    return RaftOwnWebPageNavigation.Stay
}

/** The embed close request on an own web page's address: its fragment is exactly `host=close`. */
internal const val RAFT_OWN_WEB_PAGE_CLOSE_FRAGMENT = "host=close"

/** Whether [url] carries the embed close request ([RAFT_OWN_WEB_PAGE_CLOSE_FRAGMENT]). */
internal fun raftOwnWebPageAsksHostClose(url: String): Boolean {
    val hashIndex = url.indexOf('#')
    return hashIndex >= 0 && url.substring(hashIndex + 1) == RAFT_OWN_WEB_PAGE_CLOSE_FRAGMENT
}

/**
 * The `hostOpen` value (the Artifact viewer's [RAFT_ARTIFACT_VIEWER_HOST_OPEN_PARAM], comma-separated
 * names) by which the app tells the 2026 recap it opens native link intents itself: the page then
 * sets its fragment in place (replaced, no history entry) to `#host=open&to=<encodeURIComponent(address)>`
 * instead of routing, the address one of `/servers`, `/s/<slug>/computers?dialog=add-computer|create-agent`,
 * `/s/<slug>/agent/<id>?intent=dm[&draft=hello]` (slock `artifactHostOpenHash`'s format).
 */
internal const val RAFT_OWN_WEB_PAGE_HOST_OPEN_INTENT = "intent"

private const val RAFT_OWN_WEB_PAGE_HOST_OPEN_REQUEST_PREFIX = "host=open&to="

/** Whether a `#host=open&to=` request is one [encodeURIComponent] wrote: slock's `[\w.!~*'()%-]+`. */
private val RaftOwnWebPageHostOpenEncodedValue = Regex("^[A-Za-z0-9_.!~*'()%-]+$")

/** Whether the page was opened at [openedUrl] declaring `hostOpen=intent`: only the 2026 recap is. */
internal fun raftOwnWebPageDeclaresHostOpenIntent(openedUrl: String): Boolean =
    raftOwnWebPageIsRecap(openedUrl) && RAFT_OWN_WEB_PAGE_HOST_OPEN_INTENT in raftArtifactViewerHostOpenNames(openedUrl)

/** Whether [url]'s fragment is a `#host=open&to=…` request, accepted or not. */
internal fun raftOwnWebPageAsksHostOpen(url: String): Boolean =
    url.substringAfter('#', "").startsWith(RAFT_OWN_WEB_PAGE_HOST_OPEN_REQUEST_PREFIX)

/**
 * The absolute native link intent [url]'s `#host=open&to=…` asks the app to open, or null. `to` is
 * decoded once and resolved against [url]'s own origin; it must be a path (and query) only: no
 * scheme or host, not `//…`, no backslash, `#`, `@`, whitespace or control character, and the
 * origin must be unchanged once it is appended. Accepted only when [raftOwnLinkIsNativeIntent] holds
 * for the result (Add Computer, Create Agent, an agent DM with or without its draft, the server
 * picker `/servers`, Send to agent); anything else (Settings, `/servers/<id>/upgrade`, a message, …) is null.
 */
internal fun raftOwnWebPageHostOpenIntentTarget(
    url: String,
    activeWebBaseUrl: String?,
    appHosts: Set<String> = RaftClientConfigAppHosts.current,
): String? {
    val fragment = url.substringAfter('#', "")
    if (!fragment.startsWith(RAFT_OWN_WEB_PAGE_HOST_OPEN_REQUEST_PREFIX)) return null
    val encoded = fragment.removePrefix(RAFT_OWN_WEB_PAGE_HOST_OPEN_REQUEST_PREFIX)
    if (!RaftOwnWebPageHostOpenEncodedValue.matches(encoded)) return null
    val to = raftLinkPercentDecodeOrNull(encoded) ?: return null
    if (!to.startsWith("/") || to.startsWith("//")) return null
    if (to.any { it == '\\' || it == '#' || it == '@' || it.isWhitespace() || it.code < 0x20 || it.code == 0x7f }) return null
    val origin = raftWebOriginOf(url.trim()) ?: return null
    val target = origin + to
    if (raftWebOriginOf(target) != origin) return null
    return target.takeIf { raftOwnLinkIsNativeIntent(it, activeWebBaseUrl, appHosts) }
}

/** What [raftOwnWebPageNavigation] decided. */
internal sealed interface RaftOwnWebPageNavigation {
    val logName: String

    /** The page carries on (the App Store allowlist check follows). */
    data object Stay : RaftOwnWebPageNavigation {
        override val logName = "stay"
    }

    /** The page closes. */
    data object Close : RaftOwnWebPageNavigation {
        override val logName = "close"
    }

    /**
     * The page closes and the app opens [target] natively (an absolute own-origin link intent,
     * embed params and `#host=` stripped); [hostOpen] when the page asked with `#host=open&to=`.
     */
    data class HandToApp(val target: String, val hostOpen: Boolean = false) : RaftOwnWebPageNavigation {
        override val logName = "hand_to_app"
    }
}

internal fun settingsWebViewTargetUrlFromPageData(params: JSONObject): String? =
    params.optString(SETTINGS_WEB_VIEW_TARGET_URL).trim().takeIf { it.isNotEmpty() }

internal fun settingsOwnWebViewPageData(
    validatedUrl: String,
    replaceCurrentPage: Boolean = false,
): JSONObject =
    JSONObject().apply {
        put("pageName", SETTINGS_WEB_VIEW_PAGE)
        put(SETTINGS_WEB_VIEW_SURFACE, SettingsWebViewSurface.WebPage.diagnosticsName)
        put(SETTINGS_WEB_VIEW_TARGET_URL, validatedUrl)
        if (replaceCurrentPage) put(RAFT_REPLACE_CURRENT_PAGE, true)
    }

/**
 * Opens a validated active-environment Raft web page in the authenticated in-app WebView
 * ([SettingsWebViewSurface.WebPage]). Returns false without navigating when [rawUrl] fails
 * origin/safety validation or no shell scope is available so callers can fall back cleanly.
 */
internal fun Pager.openRaftOwnWebPage(
    rawUrl: String,
    storeScopeOverride: RaftShellStoreScope? = null,
    activeWebBaseUrl: String? = null,
    replaceCurrentPage: Boolean = false,
    supportsEmbeddedWebView: Boolean = raftPlatformSupportsEmbeddedOwnWebView(),
): Boolean {
    if (!supportsEmbeddedWebView) return false
    val webBaseUrl = activeWebBaseUrl ?: RaftSharedStoreRegistry.currentOrNull()?.apiEnvironmentStore?.current()?.webUrl
    val validatedUrl =
        raftAuthenticatedOwnWebPageUrlOrNull(
            rawUrl = rawUrl,
            activeWebBaseUrl = webBaseUrl,
            embedHostShell = false,
        ) ?: return false
    return openRaftPage(
        pageName = SETTINGS_WEB_VIEW_PAGE,
        pageData = settingsOwnWebViewPageData(validatedUrl, replaceCurrentPage = replaceCurrentPage),
        storeScopeOverride = storeScopeOverride,
    )
}

/**
 * Opening backdrop of the 2026 Recap (`RECAP_SECTION_THEMES.s1.bg`, `#F4EBE3`): used as the fixed
 * container safe-area gutter color so status-bar text stays dark on a light backdrop even when the
 * app runs in Dark Mode, and the page's top-right `×` sits cleanly below the status bar / Dynamic
 * Island on both Android and iOS (`#wg-mobile-sync:#612`).
 */
internal const val RAFT_RECAP_2026_SAFE_AREA_BACKDROP_ARGB: Int = 0xFFF4EBE3.toInt()

/**
 * Whether [url] renders chromeless full-screen without [RaftTopPageHeader] (`#wg-mobile-sync:#612`):
 * the 2026 recap draws its own top-right close button (`×` -> `#host=close` via `back=host`).
 */
internal fun raftOwnWebPageIsChromeless(url: String): Boolean =
    raftOwnWebPageIsRecap(url)

/**
 * Container safe-area policy for a [SettingsOwnWebViewPage]:
 * - Standard pages rendered below the native top header keep `null` (default
 *   [settingsWebViewSafeAreaPolicy]).
 * - Chromeless full-screen pages (`/recap/2026`) reserve top (status bar / Dynamic Island), bottom
 *   (navigation bar / Home indicator), horizontal cutout, and IME gutters at the container layer on
 *   both Android and iOS, painted with [RAFT_RECAP_2026_SAFE_AREA_BACKDROP_ARGB] (`#F4EBE3`) so
 *   `×` always clears the status bar and [RaftStatusBarBackdropClaim] keeps status-bar icons dark
 *   even when the app runs in Dark Mode.
 */
internal fun raftOwnWebPageSafeAreaPolicy(
    url: String,
): WebContainerSafeAreaPolicy? =
    if (!raftOwnWebPageIsChromeless(url)) {
        null
    } else {
        WebContainerSafeAreaPolicy(
            applyTop = true,
            applyBottom = true,
            applyHorizontal = true,
            applyIme = true,
            colorMode = WebContainerSafeAreaColorMode.Fixed,
            fallbackBackdropArgb = RAFT_RECAP_2026_SAFE_AREA_BACKDROP_ARGB,
        )
    }

@Composable
internal fun SettingsOwnWebViewPage(pager: Pager) {
    val bridge = Utils.bridgeModule(pager.pagerId)
    val sharedStores = remember(bridge) { RaftSharedStoreRegistry.get(bridge) }
    val activeEnvironment by sharedStores.apiEnvironmentStore.state.collectAsState()
    val webBaseUrl = activeEnvironment.webUrl
    val storeScope = remember(pager.pageData.params.toString()) { pager.pageData.params.raftShellStoreScopeOrNull() }
    val appStoreBillingRules = raftPlatformFollowsAppStoreBillingRules()
    // Re-validate against the live active environment at render time (fail closed on restore/env switch).
    val validatedUrl =
        remember(pager.pageData.params.toString(), webBaseUrl, appStoreBillingRules) {
            resolveSettingsOwnWebViewRenderUrl(
                params = pager.pageData.params,
                activeWebBaseUrl = webBaseUrl,
                blockAppStoreBilling = appStoreBillingRules,
            )
        }
    if (validatedUrl == null) {
        SettingsWebViewInvalidRoute(pager)
        return
    }
    val expectedOrigin = remember(validatedUrl) { raftWebOriginOf(validatedUrl) }
    val linkNavigator = LocalRaftLinkNavigator.current
    val webViewController = rememberRaftWebViewController()
    var currentUrl by remember(validatedUrl) { mutableStateOf(validatedUrl) }
    var deflectedNavigation by remember(validatedUrl) { mutableStateOf(false) }

    fun handleAppStoreRestrictedPurchase(targetUrl: String, closeCurrentPage: Boolean): Boolean {
        if (!appStoreBillingRules || !raftUrlIsAppStoreRestrictedPurchaseUrl(targetUrl, webBaseUrl)) return false
        bridge.logWarn("settings_web-page_appstore_purchase_blocked url=${raftOwnWebUrlForLog(targetUrl)}")
        if (
            raftUrlIsOwnBillingPath(targetUrl, webBaseUrl) &&
            storeScope != null &&
            settingsBillingOpenTarget() != SettingsBillingOpenTarget.ExternalBrowser
        ) {
            pager.openSettingsBillingPage(storeScope, replaceCurrentPage = closeCurrentPage)
        } else if (closeCurrentPage) {
            pager.acquireModule<RouterModule>(RouterModule.MODULE_NAME).closePage()
        }
        return true
    }

    fun openExternally(targetUrl: String) {
        val isSameOrigin = raftWebOriginOf(targetUrl) == expectedOrigin
        val cleanUrl = if (isSameOrigin) stripRaftOwnWebPageEmbedParams(targetUrl) else targetUrl
        if (handleAppStoreRestrictedPurchase(cleanUrl, closeCurrentPage = false)) return
        val intent = settingsOwnWebExternalOpenIntent(cleanUrl, expectedOrigin, webBaseUrl)
        if (linkNavigator != null) {
            linkNavigator.open(cleanUrl, intent)
        } else {
            bridge.openUrl(cleanUrl, inBrowser = intent == RaftLinkOpenIntent.RaftWebPageInBrowser)
        }
    }

    val spec =
        remember(validatedUrl, webBaseUrl, appStoreBillingRules) {
            StandaloneSettingsWebViewSpec(
                surface = SettingsWebViewSurface.WebPage,
                headerFollowsDocumentTitle = true,
                allowNavigation = true,
                allowedNavigationSchemes = setOf("http", "https"),
                lockToWebOrigin = true,
                allowDownloads = true,
                allowUrlDownload = { candidateUrl ->
                    raftAuthenticatedOwnWebPageUrlOrNull(
                        rawUrl = candidateUrl,
                        activeWebBaseUrl = webBaseUrl,
                        embedHostShell = false,
                        blockAppStoreBilling = appStoreBillingRules,
                    ) != null
                },
                frameHosts =
                    if (raftOwnWebPageNeedsArtifactContentFrame(validatedUrl)) {
                        setOf(ARTIFACT_CONTENT_DOMAIN)
                    } else {
                        emptySet()
                    },
                hostEventsEnabled = false,
                // Desktop uses incognito storage (so macOS Wry never persists tokens into
                // ~/Library/WebKit); iOS uses non-persistent storage so the Artifact fallback page
                // never leaks slock_access_token into WKWebsiteDataStore.defaultDataStore().
                ephemeral = appStoreBillingRules || raftPlatformUsesEphemeralAuthWebView(),
                chromeless = raftOwnWebPageIsChromeless(validatedUrl),
                safeAreaPolicy = raftOwnWebPageSafeAreaPolicy(validatedUrl),
                buildWebUrl = { _, _, _ -> validatedUrl },
            )
        }

    StandaloneSettingsWebViewPage(
        pager = pager,
        title = "Raft",
        iconName = RaftLucideIconName.Globe,
        spec = spec,
        controller = webViewController,
        onNavigationStateChange = { update ->
            val nextUrl = update.state.url.trim()
            val navigation =
                if (nextUrl.isNotEmpty() && raftWebOriginOf(nextUrl) == expectedOrigin && !deflectedNavigation) {
                    raftOwnWebPageNavigation(openedUrl = validatedUrl, nextUrl = nextUrl, activeWebBaseUrl = webBaseUrl)
                } else {
                    RaftOwnWebPageNavigation.Stay
                }
            if (navigation != RaftOwnWebPageNavigation.Stay) {
                deflectedNavigation = true
                if (update.state.isLoading) {
                    webViewController.stop()
                }
                val logTarget =
                    (navigation as? RaftOwnWebPageNavigation.HandToApp)?.target ?: stripRaftOwnWebPageEmbedParams(nextUrl)
                bridge.log(
                    "settings_web-page_navigation_${navigation.logName} " +
                        "hostClose=${raftOwnWebPageAsksHostClose(nextUrl)} " +
                        "hostOpen=${(navigation as? RaftOwnWebPageNavigation.HandToApp)?.hostOpen == true} " +
                        "url=${raftOwnWebUrlForLog(logTarget)}"
                )
                pager.acquireModule<RouterModule>(RouterModule.MODULE_NAME).closePage()
                if (navigation is RaftOwnWebPageNavigation.HandToApp) {
                    if (linkNavigator != null) {
                        linkNavigator.open(navigation.target)
                    } else {
                        bridge.log("settings_web-page_hand_to_app_skip reason=no_link_navigator")
                    }
                }
            } else if (nextUrl.isNotEmpty() && raftWebOriginOf(nextUrl) == expectedOrigin) {
                if (!deflectedNavigation && raftOwnWebPageAsksHostOpen(nextUrl)) {
                    // A `#host=open&to=` the app did not accept (undeclared page, non-intent or
                    // foreign address): the page stays.
                    bridge.logWarn(
                        "settings_web-page_host_open_ignored declared=${raftOwnWebPageDeclaresHostOpenIntent(validatedUrl)} " +
                            "url=${raftOwnWebUrlForLog(stripRaftOwnWebPageEmbedParams(nextUrl))}"
                    )
                }
                // iOS App Store Guideline 3.1.1: catch client-side SPA pushState navigations that
                // leave the iOS allowlist (e.g. "Linked from" navigating to a channel, or billing/
                // upgrade routes). Stop immediately, check restricted purchase rules, hand off to
                // linkNavigator (native destination or unauthenticated fallback), then close.
                val disallowedOnAppStore =
                    appStoreBillingRules &&
                        raftAuthenticatedOwnWebPageUrlOrNull(
                            rawUrl = nextUrl,
                            activeWebBaseUrl = webBaseUrl,
                            embedHostShell = false,
                            blockAppStoreBilling = true,
                        ) == null
                if (disallowedOnAppStore && !deflectedNavigation) {
                    deflectedNavigation = true
                    if (update.state.isLoading) {
                        webViewController.stop()
                    }
                    val cleanTarget = stripRaftOwnWebPageEmbedParams(nextUrl)
                    if (!handleAppStoreRestrictedPurchase(cleanTarget, closeCurrentPage = true)) {
                        bridge.logWarn("settings_web-page_appstore_route_blocked url=${raftOwnWebUrlForLog(cleanTarget)}")
                        if (raftOwnLinkIsWebPage(cleanTarget, webBaseUrl)) {
                            // Non-native Raft web route on iOS: close the embedded web view and
                            // open in the system in-app browser (SFSafariViewController).
                            pager.acquireModule<RouterModule>(RouterModule.MODULE_NAME).closePage()
                            bridge.openUrl(cleanTarget, inBrowser = true)
                        } else {
                            // Native Raft destination (e.g. "Linked from" channel/thread/task) or
                            // external link: close this WebView first, then dispatch through linkNavigator.
                            pager.acquireModule<RouterModule>(RouterModule.MODULE_NAME).closePage()
                            if (linkNavigator != null) {
                                linkNavigator.open(cleanTarget)
                            } else {
                                bridge.openUrl(cleanTarget, inBrowser = true)
                            }
                        }
                    }
                } else {
                    currentUrl = nextUrl
                }
            }
        },
        // #host=open-external: own Raft URLs avoid bouncing back; third-party URLs honor LinkOpenMode.
        onOpenExternalLink = ::openExternally,
        // Off-origin blocked navigations (and iOS restricted purchase / disallowed same-origin navigations)
        // never carry auth; same-origin target="_blank" links route through linkNavigator unless targeting
        // the same URL.
        onOpenBlockedNavigation = { targetUrl ->
            if (handleAppStoreRestrictedPurchase(targetUrl, closeCurrentPage = false)) {
                return@StandaloneSettingsWebViewPage
            }
            if (raftWebOriginOf(targetUrl) == expectedOrigin) {
                val cleanTarget = stripRaftOwnWebPageEmbedParams(targetUrl)
                val cleanCurrent = stripRaftOwnWebPageEmbedParams(currentUrl)
                if (cleanTarget == cleanCurrent) {
                    bridge.openUrl(cleanTarget, inBrowser = true)
                } else if (linkNavigator != null) {
                    linkNavigator.open(cleanTarget)
                } else {
                    bridge.openUrl(cleanTarget, inBrowser = true)
                }
            } else {
                openExternally(targetUrl)
            }
        },
        // Enforce entry safety checks (`_raft`, `?ticket=`, trailing dot, origin, plus iOS App Store
        // allowlist when `appStoreBillingRules` is true) on every main-frame navigation across all
        // platforms so in-page links cannot bypass entry guards.
        routesMainFrameNavigation = { candidateUrl ->
            raftAuthenticatedOwnWebPageUrlOrNull(
                rawUrl = candidateUrl,
                activeWebBaseUrl = webBaseUrl,
                embedHostShell = false,
                blockAppStoreBilling = appStoreBillingRules,
            ) == null
        },
    )
}
